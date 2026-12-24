/**
 * 手机端 VoxMusic App <-> Cloudflare D1 双向增量/全量同步接口：
 * 1. 拉取 sinceSeq 之后由 Muse 产生的推荐歌单与定时播歌任务变更，以及尚未过期且未消费的后台播控指令；
 * 2. 接收手机端上传的音乐品味画像（红心喜欢、自建歌单、最近播放、已登录音源、当前播放状态）以及本地对推荐/定时的增删改；
 * 3. 标记手机端已消费的播控指令，避免重复拉起。
 */
import {
  type ChangeRecord,
  type EntityName,
  type MusicProfileDto,
  type MusicScheduleDto,
  type PlaybackCommandDto,
  type RecommendationDto,
  getBridgeSettings,
  getLatestSeq,
  getTableCounts,
  normalizePreferredService,
  normalizeRepeat,
  normalizeSongs,
  normalizeSourceType,
  rowToCommand,
  stmtInsertChange,
  stmtUpsertProfile,
  stmtUpsertRecommendation,
  stmtUpsertSchedule,
} from "./db";

export interface SyncRequestPayload {
  sinceSeq?: number;
  fullReplace?: boolean;
  settings?: {
    timezone?: string;
  };
  profile?: Partial<MusicProfileDto>;
  upserts?: {
    recommendations?: RecommendationDto[];
    schedules?: MusicScheduleDto[];
  };
  deletes?: {
    recommendations?: string[];
    schedules?: string[];
  };
  consumedCommandIds?: string[];
}

const SYNC_ENTITIES: readonly ("recommendations" | "schedules")[] = [
  "recommendations",
  "schedules",
];

async function executeChunked(db: D1Database, stmts: D1PreparedStatement[]): Promise<void> {
  const CHUNK = 80;
  for (let i = 0; i < stmts.length; i += CHUNK) {
    await db.batch(stmts.slice(i, i + CHUNK));
  }
}

export async function handlePing(db: D1Database, defaultTz: string): Promise<Response> {
  const [counts, latestSeq, settings] = await Promise.all([
    getTableCounts(db),
    getLatestSeq(db),
    getBridgeSettings(db, defaultTz),
  ]);
  return Response.json({
    ok: true,
    service: "voxmusic-muse-bridge",
    latestSeq,
    lastPhoneSyncAt: settings.lastPhoneSyncAt,
    timezone: settings.timezone,
    counts,
  });
}

export async function handleSync(
  request: Request,
  db: D1Database,
  defaultTz: string,
): Promise<Response> {
  const body = (await request.json()) as SyncRequestPayload;
  const sinceSeq = Math.max(0, Number(body.sinceSeq ?? 0));
  const nowMs = Date.now();

  // 0. 标记手机已执行的播控指令，清理已过期指令
  const consumedIds = Array.isArray(body.consumedCommandIds)
    ? body.consumedCommandIds.map(String).filter((s) => s.trim().length > 0)
    : [];
  if (consumedIds.length > 0) {
    await executeChunked(
      db,
      consumedIds.map((id) =>
        db
          .prepare(
            `UPDATE playback_commands SET status = 'consumed', consumed_at = ? WHERE id = ? AND status = 'pending'`,
          )
          .bind(nowMs, id),
      ),
    );
  }
  await db
    .prepare(
      `UPDATE playback_commands SET status = 'expired' WHERE status = 'pending' AND expires_at <= ?`,
    )
    .bind(nowMs)
    .run();

  // 1. 拉取 sinceSeq 之后由 Muse 发起的推荐/定时变更
  const remoteChanges: ChangeRecord[] = [];
  if (!body.fullReplace) {
    const changeRows = await db
      .prepare(
        `SELECT seq, entity, item_id, op, payload, source, at
         FROM changes
         WHERE seq > ? AND source = 'muse' AND entity IN ('recommendations', 'schedules')
         ORDER BY seq ASC
         LIMIT 500`,
      )
      .bind(sinceSeq)
      .all();

    const dedup = new Map<string, ChangeRecord>();
    for (const r of changeRows.results ?? []) {
      const row = r as Record<string, unknown>;
      const entity = String(row.entity) as EntityName;
      if (entity !== "recommendations" && entity !== "schedules") continue;
      const itemId = String(row.item_id);
      let parsedPayload: unknown | null = null;
      if (typeof row.payload === "string" && row.payload.length > 0) {
        try {
          parsedPayload = JSON.parse(row.payload);
        } catch {
          parsedPayload = null;
        }
      }
      dedup.set(`${entity}:${itemId}`, {
        seq: Number(row.seq),
        entity,
        itemId,
        op: row.op === "delete" ? "delete" : "upsert",
        payload: parsedPayload,
        source: "muse",
        at: Number(row.at ?? 0),
      });
    }
    remoteChanges.push(...dedup.values());
  }

  // 拉取尚未消费且仍在有效期内的播控指令（按时间升序，手机端执行最新一条或顺序处理）
  const cmdRows = await db
    .prepare(
      `SELECT * FROM playback_commands
       WHERE status = 'pending' AND expires_at > ?
       ORDER BY created_at ASC
       LIMIT 20`,
    )
    .bind(nowMs)
    .all();
  const pendingCommands: PlaybackCommandDto[] = (cmdRows.results ?? []).map((r) =>
    rowToCommand(r as Record<string, unknown>),
  );

  // 2. 应用手机端设置、品味画像以及推荐/定时的增量或全量同步
  const stmts: D1PreparedStatement[] = [];
  const tz = body.settings?.timezone || defaultTz || "Asia/Shanghai";
  stmts.push(
    db.prepare(`INSERT OR REPLACE INTO bridge_meta (key, val) VALUES ('timezone', ?)`).bind(tz),
  );
  stmts.push(
    db
      .prepare(`INSERT OR REPLACE INTO bridge_meta (key, val) VALUES ('last_phone_sync_at', ?)`)
      .bind(String(nowMs)),
  );

  if (body.profile && typeof body.profile === "object") {
    const p = body.profile;
    const normalizedProfile: MusicProfileDto = {
      likedSongs: Array.isArray(p.likedSongs) ? p.likedSongs.slice(0, 120) : [],
      playlists: Array.isArray(p.playlists) ? p.playlists.slice(0, 40) : [],
      recentHistory: Array.isArray(p.recentHistory) ? p.recentHistory.slice(0, 80) : [],
      stats: {
        musicMs: Math.max(0, Number(p.stats?.musicMs ?? 0) || 0),
        starts: Math.max(0, Number(p.stats?.starts ?? 0) || 0),
      },
      loggedInServices: Array.isArray(p.loggedInServices)
        ? p.loggedInServices.map(String).slice(0, 10)
        : [],
      activeService: String(p.activeService ?? ""),
      nowPlaying: p.nowPlaying
        ? {
            title: String(p.nowPlaying.title ?? ""),
            artist: String(p.nowPlaying.artist ?? ""),
            album: String(p.nowPlaying.album ?? ""),
            service: String(p.nowPlaying.service ?? ""),
            playing: Boolean(p.nowPlaying.playing),
          }
        : null,
      updatedAt: nowMs,
    };
    stmts.push(stmtUpsertProfile(db, normalizedProfile));
  }

  const newerMuseMap = new Map<string, number>();
  for (const rc of remoteChanges) {
    newerMuseMap.set(`${rc.entity}:${rc.itemId}`, rc.at);
  }
  const shouldKeepMuse = (entity: EntityName, id: string, phoneAt?: number) => {
    const museAt = newerMuseMap.get(`${entity}:${id}`);
    return museAt !== undefined && museAt > (phoneAt ?? 0);
  };

  if (body.fullReplace) {
    for (const e of SYNC_ENTITIES) {
      stmts.push(db.prepare(`DELETE FROM ${e}`));
    }
    stmts.push(db.prepare(`DELETE FROM changes`));
  }

  if (!body.fullReplace && body.deletes) {
    for (const e of SYNC_ENTITIES) {
      for (const id of body.deletes[e] ?? []) {
        if (!id || shouldKeepMuse(e, id, nowMs)) continue;
        stmts.push(db.prepare(`DELETE FROM ${e} WHERE id = ?`).bind(id));
        stmts.push(stmtInsertChange(db, e, id, "delete", null, "phone", nowMs));
      }
    }
  }

  if (body.upserts?.recommendations) {
    for (const item of body.upserts.recommendations) {
      if (!item?.id) continue;
      if (!body.fullReplace && shouldKeepMuse("recommendations", item.id, item.updatedAt)) continue;
      const normalized: RecommendationDto = {
        id: String(item.id),
        title: String(item.title ?? "Muse 推荐"),
        mood: String(item.mood ?? ""),
        note: String(item.note ?? ""),
        songs: normalizeSongs(item.songs),
        source: String(item.source || "muse"),
        playedAt: item.playedAt != null ? Number(item.playedAt) : null,
        createdAt: Number(item.createdAt || nowMs),
        updatedAt: Number(item.updatedAt || nowMs),
      };
      stmts.push(stmtUpsertRecommendation(db, normalized));
      if (!body.fullReplace) {
        stmts.push(stmtInsertChange(db, "recommendations", normalized.id, "upsert", normalized, "phone", nowMs));
      }
    }
  }

  if (body.upserts?.schedules) {
    for (const item of body.upserts.schedules) {
      if (!item?.id) continue;
      if (!body.fullReplace && shouldKeepMuse("schedules", item.id, item.updatedAt)) continue;
      const normalized: MusicScheduleDto = {
        id: String(item.id),
        label: String(item.label ?? ""),
        time: String(item.time ?? "08:00"),
        date: String(item.date ?? ""),
        repeat: normalizeRepeat(item.repeat),
        days: Array.isArray(item.days)
          ? item.days.map(Number).filter((d) => Number.isInteger(d) && d >= 0 && d <= 6)
          : [1, 2, 3, 4, 5],
        enabled: item.enabled !== false,
        sourceType: normalizeSourceType(item.sourceType),
        songs: normalizeSongs(item.songs),
        recommendationId: String(item.recommendationId ?? ""),
        playlistName: String(item.playlistName ?? ""),
        preferredService: normalizePreferredService(item.preferredService),
        sleepMinutes: item.sleepMinutes != null ? Number(item.sleepMinutes) : null,
        volumePercent: item.volumePercent != null ? Number(item.volumePercent) : null,
        shuffle: Boolean(item.shuffle),
        onceAt: item.onceAt != null ? Number(item.onceAt) : null,
        lastTriggeredAt: item.lastTriggeredAt != null ? Number(item.lastTriggeredAt) : null,
        updatedAt: Number(item.updatedAt || nowMs),
      };
      stmts.push(stmtUpsertSchedule(db, normalized));
      if (!body.fullReplace) {
        stmts.push(stmtInsertChange(db, "schedules", normalized.id, "upsert", normalized, "phone", nowMs));
      }
    }
  }

  if (body.fullReplace) {
    stmts.push(stmtInsertChange(db, "schedules", "_snapshot_", "delete", null, "phone", nowMs));
  } else {
    stmts.push(db.prepare(`DELETE FROM changes WHERE at < ?`).bind(nowMs - 30 * 86_400_000));
    stmts.push(
      db.prepare(`DELETE FROM playback_commands WHERE created_at < ?`).bind(nowMs - 7 * 86_400_000),
    );
  }

  if (stmts.length > 0) {
    await executeChunked(db, stmts);
  }

  const [newSeq, counts] = await Promise.all([getLatestSeq(db), getTableCounts(db)]);
  return Response.json({
    ok: true,
    remoteChanges,
    pendingCommands,
    newSeq,
    serverTime: nowMs,
    counts,
  });
}
