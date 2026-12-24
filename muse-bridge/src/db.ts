/**
 * D1 数据库结构自愈、实体类型定义与读写封装。
 * 所有由 Muse 发起的推荐、定时播歌与播放控制操作都会同时写入镜像表和 changes 变更日志（source = 'muse'），
 * 手机端 VoxMusic 同步时拉取 changes 即可增量合并、刷新推荐卡片、重排系统精确闹钟并在后台拉起播放器。
 */
import type { MuseSongDto } from "./itunes";

export type EntityName = "recommendations" | "schedules" | "playback_commands";

export interface ProfileTrackDto {
  title: string;
  artist: string;
  album: string;
  service: string;
  durationMs: number;
  playedAt?: number;
}

export interface ProfilePlaylistDto {
  id: string;
  name: string;
  count: number;
  sampleTracks: ProfileTrackDto[];
}

export interface MusicProfileDto {
  likedSongs: ProfileTrackDto[];
  playlists: ProfilePlaylistDto[];
  recentHistory: ProfileTrackDto[];
  stats: {
    musicMs: number;
    starts: number;
  };
  loggedInServices: string[];
  activeService: string;
  nowPlaying: {
    title: string;
    artist: string;
    album: string;
    service: string;
    playing: boolean;
  } | null;
  updatedAt: number;
}

export interface RecommendationDto {
  id: string;
  title: string;
  mood: string;
  note: string;
  songs: MuseSongDto[];
  source: string;
  playedAt: number | null;
  createdAt: number;
  updatedAt: number;
}

export type ScheduleRepeat = "once" | "daily" | "workday" | "restday" | "custom";
export type PlaybackSourceType = "songs" | "recommendation" | "playlist" | "resume";

export interface MusicScheduleDto {
  id: string;
  label: string;
  time: string; // HH:mm
  date: string; // YYYY-MM-DD（仅 repeat === 'once' 时可选）
  repeat: ScheduleRepeat;
  days: number[]; // 0=周日 .. 6=周六（repeat === 'custom'）
  enabled: boolean;
  sourceType: PlaybackSourceType;
  songs: MuseSongDto[];
  recommendationId: string;
  playlistName: string;
  preferredService: string; // "" | "APPLE_MUSIC" | "SPOTIFY" | "YOUTUBE_MUSIC"
  sleepMinutes: number | null;
  volumePercent: number | null;
  shuffle: boolean;
  onceAt: number | null;
  lastTriggeredAt: number | null;
  updatedAt: number;
}

export type PlaybackCommandAction =
  | "play_songs"
  | "play_recommendation"
  | "play_playlist"
  | "resume"
  | "pause"
  | "next"
  | "previous"
  | "stop";

export interface PlaybackCommandDto {
  id: string;
  action: PlaybackCommandAction;
  label: string;
  sourceType: PlaybackSourceType;
  songs: MuseSongDto[];
  recommendationId: string;
  playlistName: string;
  preferredService: string;
  sleepMinutes: number | null;
  volumePercent: number | null;
  shuffle: boolean;
  createdAt: number;
  expiresAt: number;
  consumedAt: number | null;
  status: "pending" | "consumed" | "expired";
}

export interface ChangeRecord {
  seq: number;
  entity: EntityName;
  itemId: string;
  op: "upsert" | "delete";
  payload: unknown | null;
  source: "muse" | "phone";
  at: number;
}

const SCHEMA_STATEMENTS = [
  `CREATE TABLE IF NOT EXISTS music_profile (id TEXT PRIMARY KEY, payload_json TEXT NOT NULL DEFAULT '{}', updated_at INTEGER NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS recommendations (id TEXT PRIMARY KEY, title TEXT NOT NULL, mood TEXT NOT NULL DEFAULT '', note TEXT NOT NULL DEFAULT '', songs_json TEXT NOT NULL DEFAULT '[]', source TEXT NOT NULL DEFAULT 'muse', played_at INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)`,
  `CREATE INDEX IF NOT EXISTS idx_recommendations_updated ON recommendations(updated_at DESC)`,
  `CREATE TABLE IF NOT EXISTS schedules (id TEXT PRIMARY KEY, label TEXT NOT NULL DEFAULT '', time TEXT NOT NULL DEFAULT '08:00', date TEXT NOT NULL DEFAULT '', repeat TEXT NOT NULL DEFAULT 'once', days_json TEXT NOT NULL DEFAULT '[1,2,3,4,5]', enabled INTEGER NOT NULL DEFAULT 1, source_type TEXT NOT NULL DEFAULT 'songs', songs_json TEXT NOT NULL DEFAULT '[]', recommendation_id TEXT NOT NULL DEFAULT '', playlist_name TEXT NOT NULL DEFAULT '', preferred_service TEXT NOT NULL DEFAULT '', sleep_minutes INTEGER, volume_percent INTEGER, shuffle INTEGER NOT NULL DEFAULT 0, once_at INTEGER, last_triggered_at INTEGER, updated_at INTEGER NOT NULL)`,
  `CREATE INDEX IF NOT EXISTS idx_schedules_enabled ON schedules(enabled, time)`,
  `CREATE TABLE IF NOT EXISTS playback_commands (id TEXT PRIMARY KEY, action TEXT NOT NULL, label TEXT NOT NULL DEFAULT '', source_type TEXT NOT NULL DEFAULT 'songs', songs_json TEXT NOT NULL DEFAULT '[]', recommendation_id TEXT NOT NULL DEFAULT '', playlist_name TEXT NOT NULL DEFAULT '', preferred_service TEXT NOT NULL DEFAULT '', sleep_minutes INTEGER, volume_percent INTEGER, shuffle INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, consumed_at INTEGER, status TEXT NOT NULL DEFAULT 'pending')`,
  `CREATE INDEX IF NOT EXISTS idx_playback_commands_status ON playback_commands(status, created_at DESC)`,
  `CREATE TABLE IF NOT EXISTS bridge_meta (key TEXT PRIMARY KEY, val TEXT NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS changes (seq INTEGER PRIMARY KEY AUTOINCREMENT, entity TEXT NOT NULL, item_id TEXT NOT NULL, op TEXT NOT NULL, payload TEXT, source TEXT NOT NULL, at INTEGER NOT NULL)`,
  `CREATE INDEX IF NOT EXISTS idx_changes_seq_source ON changes(seq, source)`,
];

/** 幂等建表：即使用户忘记跑 d1 migrations apply，首次请求也会自动建好表 */
export async function ensureSchema(db: D1Database): Promise<void> {
  await db.batch(SCHEMA_STATEMENTS.map((sql) => db.prepare(sql)));
}

function safeJsonParse<T>(raw: unknown, fallback: T): T {
  if (typeof raw !== "string" || raw.length === 0) return fallback;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

export function normalizeSong(raw: unknown): MuseSongDto | null {
  if (!raw || typeof raw !== "object") return null;
  const r = raw as Record<string, unknown>;
  const title = String(r.title ?? "").trim();
  if (!title) return null;
  return {
    title,
    artist: String(r.artist ?? "").trim(),
    album: String(r.album ?? "").trim(),
    reason: String(r.reason ?? "").trim(),
    coverUrl: typeof r.coverUrl === "string" && r.coverUrl.trim() ? r.coverUrl.trim() : null,
    appleUrl: typeof r.appleUrl === "string" && r.appleUrl.trim() ? r.appleUrl.trim() : null,
    durationMs: Math.max(0, Number(r.durationMs ?? 0) || 0),
  };
}

export function normalizeSongs(raw: unknown): MuseSongDto[] {
  if (!Array.isArray(raw)) return [];
  const out: MuseSongDto[] = [];
  for (const item of raw) {
    const s = normalizeSong(item);
    if (s) out.push(s);
  }
  return out.slice(0, 50);
}

export function normalizeRepeat(raw: unknown): ScheduleRepeat {
  const s = String(raw ?? "once").trim().toLowerCase();
  if (s === "daily" || s === "workday" || s === "restday" || s === "custom") return s;
  return "once";
}

export function normalizeSourceType(raw: unknown): PlaybackSourceType {
  const s = String(raw ?? "songs").trim().toLowerCase();
  if (s === "recommendation" || s === "playlist" || s === "resume") return s;
  return "songs";
}

export function normalizePreferredService(raw: unknown): string {
  const s = String(raw ?? "").trim().toUpperCase().replace(/[\s-]+/g, "_");
  if (s === "APPLE" || s === "APPLE_MUSIC") return "APPLE_MUSIC";
  if (s === "SPOTIFY") return "SPOTIFY";
  if (s === "YOUTUBE" || s === "YOUTUBE_MUSIC" || s === "YTMUSIC") return "YOUTUBE_MUSIC";
  return "";
}

// ---------------- 行 -> DTO ----------------

export function rowToRecommendation(r: Record<string, unknown>): RecommendationDto {
  return {
    id: String(r.id),
    title: String(r.title ?? ""),
    mood: String(r.mood ?? ""),
    note: String(r.note ?? ""),
    songs: normalizeSongs(safeJsonParse<unknown[]>(r.songs_json, [])),
    source: String(r.source ?? "muse"),
    playedAt: r.played_at != null ? Number(r.played_at) : null,
    createdAt: Number(r.created_at ?? 0),
    updatedAt: Number(r.updated_at ?? 0),
  };
}

export function rowToSchedule(r: Record<string, unknown>): MusicScheduleDto {
  return {
    id: String(r.id),
    label: String(r.label ?? ""),
    time: String(r.time ?? "08:00"),
    date: String(r.date ?? ""),
    repeat: normalizeRepeat(r.repeat),
    days: safeJsonParse<number[]>(r.days_json, [1, 2, 3, 4, 5])
      .map(Number)
      .filter((d) => Number.isInteger(d) && d >= 0 && d <= 6),
    enabled: Number(r.enabled ?? 1) !== 0,
    sourceType: normalizeSourceType(r.source_type),
    songs: normalizeSongs(safeJsonParse<unknown[]>(r.songs_json, [])),
    recommendationId: String(r.recommendation_id ?? ""),
    playlistName: String(r.playlist_name ?? ""),
    preferredService: normalizePreferredService(r.preferred_service),
    sleepMinutes: r.sleep_minutes != null ? Number(r.sleep_minutes) : null,
    volumePercent: r.volume_percent != null ? Number(r.volume_percent) : null,
    shuffle: Number(r.shuffle ?? 0) !== 0,
    onceAt: r.once_at != null ? Number(r.once_at) : null,
    lastTriggeredAt: r.last_triggered_at != null ? Number(r.last_triggered_at) : null,
    updatedAt: Number(r.updated_at ?? 0),
  };
}

export function rowToCommand(r: Record<string, unknown>): PlaybackCommandDto {
  const act = String(r.action ?? "resume") as PlaybackCommandAction;
  const st = String(r.status ?? "pending");
  return {
    id: String(r.id),
    action: act,
    label: String(r.label ?? ""),
    sourceType: normalizeSourceType(r.source_type),
    songs: normalizeSongs(safeJsonParse<unknown[]>(r.songs_json, [])),
    recommendationId: String(r.recommendation_id ?? ""),
    playlistName: String(r.playlist_name ?? ""),
    preferredService: normalizePreferredService(r.preferred_service),
    sleepMinutes: r.sleep_minutes != null ? Number(r.sleep_minutes) : null,
    volumePercent: r.volume_percent != null ? Number(r.volume_percent) : null,
    shuffle: Number(r.shuffle ?? 0) !== 0,
    createdAt: Number(r.created_at ?? 0),
    expiresAt: Number(r.expires_at ?? 0),
    consumedAt: r.consumed_at != null ? Number(r.consumed_at) : null,
    status: st === "consumed" || st === "expired" ? st : "pending",
  };
}

// ---------------- PreparedStatement 构造 ----------------

export function stmtUpsertProfile(db: D1Database, profile: MusicProfileDto): D1PreparedStatement {
  return db
    .prepare(
      `INSERT OR REPLACE INTO music_profile (id, payload_json, updated_at) VALUES ('default', ?, ?)`,
    )
    .bind(JSON.stringify(profile), profile.updatedAt);
}

export function stmtUpsertRecommendation(
  db: D1Database,
  item: RecommendationDto,
): D1PreparedStatement {
  return db
    .prepare(
      `INSERT OR REPLACE INTO recommendations (id, title, mood, note, songs_json, source, played_at, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
    .bind(
      item.id,
      item.title,
      item.mood,
      item.note,
      JSON.stringify(item.songs ?? []),
      item.source || "muse",
      item.playedAt,
      item.createdAt,
      item.updatedAt,
    );
}

export function stmtUpsertSchedule(db: D1Database, item: MusicScheduleDto): D1PreparedStatement {
  return db
    .prepare(
      `INSERT OR REPLACE INTO schedules
       (id, label, time, date, repeat, days_json, enabled, source_type, songs_json, recommendation_id, playlist_name, preferred_service, sleep_minutes, volume_percent, shuffle, once_at, last_triggered_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
    .bind(
      item.id,
      item.label,
      item.time,
      item.date,
      item.repeat,
      JSON.stringify(item.days ?? [1, 2, 3, 4, 5]),
      item.enabled ? 1 : 0,
      item.sourceType,
      JSON.stringify(item.songs ?? []),
      item.recommendationId,
      item.playlistName,
      item.preferredService,
      item.sleepMinutes,
      item.volumePercent,
      item.shuffle ? 1 : 0,
      item.onceAt,
      item.lastTriggeredAt,
      item.updatedAt,
    );
}

export function stmtUpsertCommand(db: D1Database, item: PlaybackCommandDto): D1PreparedStatement {
  return db
    .prepare(
      `INSERT OR REPLACE INTO playback_commands
       (id, action, label, source_type, songs_json, recommendation_id, playlist_name, preferred_service, sleep_minutes, volume_percent, shuffle, created_at, expires_at, consumed_at, status)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    )
    .bind(
      item.id,
      item.action,
      item.label,
      item.sourceType,
      JSON.stringify(item.songs ?? []),
      item.recommendationId,
      item.playlistName,
      item.preferredService,
      item.sleepMinutes,
      item.volumePercent,
      item.shuffle ? 1 : 0,
      item.createdAt,
      item.expiresAt,
      item.consumedAt,
      item.status,
    );
}

export function stmtInsertChange(
  db: D1Database,
  entity: EntityName,
  itemId: string,
  op: "upsert" | "delete",
  payload: unknown | null,
  source: "muse" | "phone",
  at: number,
): D1PreparedStatement {
  return db
    .prepare(
      `INSERT INTO changes (entity, item_id, op, payload, source, at) VALUES (?, ?, ?, ?, ?, ?)`,
    )
    .bind(entity, itemId, op, payload != null ? JSON.stringify(payload) : null, source, at);
}

export async function recordMuseUpsert(
  db: D1Database,
  entity: EntityName,
  itemId: string,
  upsertStmt: D1PreparedStatement,
  payload: unknown,
  at: number = Date.now(),
): Promise<void> {
  await db.batch([upsertStmt, stmtInsertChange(db, entity, itemId, "upsert", payload, "muse", at)]);
}

export async function recordMuseDelete(
  db: D1Database,
  entity: "recommendations" | "schedules",
  itemId: string,
  at: number = Date.now(),
): Promise<boolean> {
  const existing = await db
    .prepare(`SELECT id FROM ${entity} WHERE id = ?`)
    .bind(itemId)
    .first();
  if (!existing) return false;
  await db.batch([
    db.prepare(`DELETE FROM ${entity} WHERE id = ?`).bind(itemId),
    stmtInsertChange(db, entity, itemId, "delete", null, "muse", at),
  ]);
  return true;
}

export async function getMusicProfile(db: D1Database): Promise<MusicProfileDto | null> {
  const row = await db
    .prepare(`SELECT payload_json, updated_at FROM music_profile WHERE id = 'default'`)
    .first();
  if (!row || typeof row.payload_json !== "string") return null;
  const parsed = safeJsonParse<Partial<MusicProfileDto>>(row.payload_json, {});
  return {
    likedSongs: Array.isArray(parsed.likedSongs) ? parsed.likedSongs : [],
    playlists: Array.isArray(parsed.playlists) ? parsed.playlists : [],
    recentHistory: Array.isArray(parsed.recentHistory) ? parsed.recentHistory : [],
    stats: parsed.stats ?? { musicMs: 0, starts: 0 },
    loggedInServices: Array.isArray(parsed.loggedInServices) ? parsed.loggedInServices : [],
    activeService: String(parsed.activeService ?? ""),
    nowPlaying: parsed.nowPlaying ?? null,
    updatedAt: Number(row.updated_at ?? parsed.updatedAt ?? 0),
  };
}

export async function getBridgeSettings(
  db: D1Database,
  defaultTz: string,
): Promise<{ timezone: string; lastPhoneSyncAt: number }> {
  const rows = await db.prepare(`SELECT key, val FROM bridge_meta`).all();
  const map = new Map<string, string>();
  for (const r of rows.results ?? []) {
    map.set(String(r.key), String(r.val));
  }
  return {
    timezone: map.get("timezone") || defaultTz || "Asia/Shanghai",
    lastPhoneSyncAt: Number(map.get("last_phone_sync_at") || 0),
  };
}

export async function getLatestSeq(db: D1Database): Promise<number> {
  const row = await db.prepare(`SELECT COALESCE(MAX(seq), 0) AS max_seq FROM changes`).first();
  return Number(row?.max_seq ?? 0);
}

export async function getTableCounts(
  db: D1Database,
): Promise<{ recommendations: number; schedules: number; pendingCommands: number }> {
  const now = Date.now();
  const res = await db.batch([
    db.prepare(`SELECT COUNT(*) AS c FROM recommendations`),
    db.prepare(`SELECT COUNT(*) AS c FROM schedules`),
    db
      .prepare(`SELECT COUNT(*) AS c FROM playback_commands WHERE status = 'pending' AND expires_at > ?`)
      .bind(now),
  ]);
  return {
    recommendations: Number((res[0]?.results?.[0] as Record<string, unknown> | undefined)?.c ?? 0),
    schedules: Number((res[1]?.results?.[0] as Record<string, unknown> | undefined)?.c ?? 0),
    pendingCommands: Number((res[2]?.results?.[0] as Record<string, unknown> | undefined)?.c ?? 0),
  };
}
