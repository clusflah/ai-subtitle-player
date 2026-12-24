/**
 * Meta Muse 远程 Streamable HTTP MCP 工具集（VoxMusic 音乐播放器）：
 * 1. 读取用户音乐品味画像（红心喜欢、自建歌单、最近播放、常听歌手、已登录流媒体与当前播放状态）；
 * 2. 检索曲库并生成个性化推荐歌单推送至 VoxMusic（可附带立即播放或定时播放）；
 * 3. 管理定时播歌任务（单次/每天/工作日/休息日/自定义星期，支持指定歌曲、推荐歌单、本地歌单或续播，支持睡眠定时与音量）；
 * 4. 下发后台拉起播放器与立即播放/切歌/暂停指令。
 */
import {
  type MusicScheduleDto,
  type PlaybackCommandAction,
  type PlaybackCommandDto,
  type RecommendationDto,
  getBridgeSettings,
  getMusicProfile,
  normalizePreferredService,
  normalizeRepeat,
  normalizeSongs,
  normalizeSourceType,
  recordMuseDelete,
  recordMuseUpsert,
  rowToCommand,
  rowToRecommendation,
  rowToSchedule,
  stmtInsertChange,
  stmtUpsertCommand,
  stmtUpsertRecommendation,
  stmtUpsertSchedule,
} from "./db";
import { type MuseSongDto, enrichSongsMetadata, searchItunesCatalog } from "./itunes";
import type { McpToolDef, StatelessMcpServerConfig, ToolResult } from "./mcp_protocol";

function okJson(data: unknown): ToolResult {
  return {
    content: [{ type: "text", text: JSON.stringify(data, null, 2) }],
  };
}

function errJson(message: string): ToolResult {
  return {
    isError: true,
    content: [{ type: "text", text: JSON.stringify({ error: message }) }],
  };
}

function optStr(args: Record<string, unknown>, key: string): string | undefined {
  return typeof args[key] === "string" ? (args[key] as string) : undefined;
}

function optNum(args: Record<string, unknown>, key: string): number | undefined {
  return typeof args[key] === "number" ? (args[key] as number) : undefined;
}

function optBool(args: Record<string, unknown>, key: string): boolean | undefined {
  return typeof args[key] === "boolean" ? (args[key] as boolean) : undefined;
}

function makeId(prefix: string): string {
  return `${prefix}_${Date.now().toString(36)}_${crypto.randomUUID().slice(0, 8)}`;
}

function nowInTimezone(tz: string): { date: string; time: string; dow: number } {
  const now = new Date();
  const fmt = new Intl.DateTimeFormat("en-CA", {
    timeZone: tz,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    weekday: "short",
    hour12: false,
  });
  const parts = Object.fromEntries(fmt.formatToParts(now).map((p) => [p.type, p.value]));
  const dowMap: Record<string, number> = {
    Sun: 0,
    Mon: 1,
    Tue: 2,
    Wed: 3,
    Thu: 4,
    Fri: 5,
    Sat: 6,
  };
  const hh = parts.hour === "24" ? "00" : parts.hour;
  return {
    date: `${parts.year}-${parts.month}-${parts.day}`,
    time: `${hh}:${parts.minute}`,
    dow: dowMap[parts.weekday] ?? 0,
  };
}

const SONG_ITEM_SCHEMA = {
  type: "object",
  properties: {
    title: { type: "string", description: "歌曲名（必填）" },
    artist: { type: "string", description: "歌手名（强烈建议填写以提高跨平台匹配准确度）" },
    album: { type: "string", description: "专辑名（可选）" },
    reason: { type: "string", description: "推荐理由或场景说明（可选）" },
    coverUrl: { type: "string", description: "封面图片 URL（可选，不填可自动补全）" },
    appleUrl: { type: "string", description: "Apple Music 歌曲链接（可选，不填可自动补全）" },
    durationMs: { type: "integer", description: "歌曲时长毫秒数（可选）" },
  },
  required: ["title"],
} as const;

export function buildVoxMusicMcpConfig(env: Env): StatelessMcpServerConfig {
  const db = env.DB;
  const defaultTz = env.DEFAULT_TIMEZONE || "Asia/Shanghai";

  const tools: McpToolDef[] = [
    // =========================================================================
    // 1. 音乐品味画像与曲库浏览
    // =========================================================================
    {
      name: "get_music_profile",
      description:
        "获取用户在 VoxMusic 的完整音乐品味画像：最常听的歌手、红心喜欢的歌曲摘要、自建歌单列表、最近播放记录、累计听歌时长、已登录的流媒体平台（Apple Music / Spotify / YouTube Music）、当前播放状态，以及已设置的定时播歌任务和最近推荐。荐歌或安排定时播歌前建议先调用此工具。",
      inputSchema: {
        type: "object",
        properties: {},
      },
      handler: async () => {
        const [profile, settings, recRows, schedRows] = await Promise.all([
          getMusicProfile(db),
          getBridgeSettings(db, defaultTz),
          db.prepare(`SELECT * FROM recommendations ORDER BY updated_at DESC LIMIT 8`).all(),
          db.prepare(`SELECT * FROM schedules ORDER BY enabled DESC, time ASC LIMIT 20`).all(),
        ]);

        const now = nowInTimezone(settings.timezone);
        const artistCounter = new Map<string, number>();
        for (const t of [...(profile?.likedSongs ?? []), ...(profile?.recentHistory ?? [])]) {
          const a = (t.artist || "").trim();
          if (a) artistCounter.set(a, (artistCounter.get(a) ?? 0) + 1);
        }
        const topArtists = [...artistCounter.entries()]
          .sort((a, b) => b[1] - a[1])
          .slice(0, 15)
          .map(([artist, count]) => ({ artist, count }));

        const recommendations = (recRows.results ?? []).map((r) => {
          const rec = rowToRecommendation(r as Record<string, unknown>);
          return {
            id: rec.id,
            title: rec.title,
            mood: rec.mood,
            songCount: rec.songs.length,
            songsPreview: rec.songs.slice(0, 5).map((s) => `${s.title} - ${s.artist}`),
            updatedAt: rec.updatedAt,
          };
        });

        const schedules = (schedRows.results ?? []).map((r) =>
          rowToSchedule(r as Record<string, unknown>),
        );

        return okJson({
          nowLocal: `${now.date} ${now.time}`,
          timezone: settings.timezone,
          lastPhoneSyncAt: settings.lastPhoneSyncAt,
          synced: profile !== null,
          loggedInServices: profile?.loggedInServices ?? [],
          activeService: profile?.activeService ?? "",
          nowPlaying: profile?.nowPlaying ?? null,
          stats: {
            totalMinutes: Math.round((profile?.stats.musicMs ?? 0) / 60_000),
            totalStarts: profile?.stats.starts ?? 0,
          },
          topArtists,
          likedSongsCount: profile?.likedSongs.length ?? 0,
          likedSongsSample: (profile?.likedSongs ?? []).slice(0, 20),
          recentHistorySample: (profile?.recentHistory ?? []).slice(0, 20),
          playlists: (profile?.playlists ?? []).map((p) => ({
            id: p.id,
            name: p.name,
            count: p.count,
          })),
          recentRecommendations: recommendations,
          schedules,
        });
      },
    },
    {
      name: "list_library",
      description:
        "按类别查看用户手机 VoxMusic 里的红心歌曲（liked）、最近播放（history）或歌单详情（playlists），支持关键词筛选。",
      inputSchema: {
        type: "object",
        properties: {
          section: {
            type: "string",
            enum: ["liked", "history", "playlists"],
            description: "要查看的栏目：liked（我喜欢的音乐）、history（最近播放）、playlists（自建歌单）",
          },
          query: { type: "string", description: "按歌名、歌手或歌单名筛选（可选）" },
          limit: { type: "integer", minimum: 1, maximum: 100, description: "返回条数，默认 30" },
        },
        required: ["section"],
      },
      handler: async (args) => {
        const profile = await getMusicProfile(db);
        if (!profile) {
          return okJson({
            synced: false,
            message: "手机端 VoxMusic 尚未同步曲库，请先在 App 的「设置 → Muse 接入」点击立即同步。",
            items: [],
          });
        }
        const section = optStr(args, "section") || "liked";
        const q = (optStr(args, "query") || "").trim().toLowerCase();
        const limit = Math.min(100, Math.max(1, optNum(args, "limit") ?? 30));

        if (section === "playlists") {
          const filtered = profile.playlists.filter(
            (p) => !q || p.name.toLowerCase().includes(q),
          );
          return okJson({ section, total: filtered.length, items: filtered.slice(0, limit) });
        }

        const list = section === "history" ? profile.recentHistory : profile.likedSongs;
        const filtered = list.filter(
          (t) =>
            !q ||
            t.title.toLowerCase().includes(q) ||
            t.artist.toLowerCase().includes(q) ||
            t.album.toLowerCase().includes(q),
        );
        return okJson({ section, total: filtered.length, items: filtered.slice(0, limit) });
      },
    },
    {
      name: "search_music_catalog",
      description:
        "在公开曲库（iTunes / Apple Music 目录）中搜索歌曲，用于核验准确的歌名、歌手、专辑、封面与链接，便于后续荐歌或定时播歌。",
      inputSchema: {
        type: "object",
        properties: {
          query: { type: "string", description: "搜索关键词（歌名、歌手或专辑）" },
          limit: { type: "integer", minimum: 1, maximum: 20, description: "返回条数，默认 8" },
          country: { type: "string", description: "地区代码，默认 TW（华语与国际曲库最全）" },
        },
        required: ["query"],
      },
      handler: async (args) => {
        const query = optStr(args, "query")?.trim() || "";
        if (!query) return errJson("请提供搜索关键词 query");
        const limit = optNum(args, "limit") ?? 8;
        const country = optStr(args, "country")?.trim().toUpperCase() || "TW";
        const songs = await searchItunesCatalog(query, limit, country);
        return okJson({ query, count: songs.length, songs });
      },
    },

    // =========================================================================
    // 2. Muse 推荐歌曲（推送推荐卡片到 VoxMusic，可选立即播放或设为定时播歌）
    // =========================================================================
    {
      name: "recommend_songs",
      description:
        "向 VoxMusic 推送一组由 Muse 精选的推荐歌曲卡片（支持附带主题、氛围标签、整体推荐语与每首歌的推荐理由）。可选 enrich_metadata=true 自动补齐高清封面与 Apple Music 链接；可选 play_now=true 立即下发后台拉起播放器指令；可选 schedule_time 直接同时排入定时播歌！",
      inputSchema: {
        type: "object",
        properties: {
          id: { type: "string", description: "推荐卡片 ID（新建留空，更新时传入）" },
          title: { type: "string", description: "推荐歌单主题标题，例如「深夜独处爵士」「雨天治愈华语」" },
          mood: { type: "string", description: "氛围/场景标签，例如「专注」「放松」「通勤」「晨间唤醒」" },
          note: { type: "string", description: "Muse 对这组推荐的整体导语或选曲思路" },
          songs: {
            type: "array",
            description: "推荐歌曲列表（建议 3~12 首）",
            items: SONG_ITEM_SCHEMA,
          },
          enrich_metadata: {
            type: "boolean",
            description: "是否自动从公开曲库补齐封面、专辑与时长，默认 true",
          },
          play_now: {
            type: "boolean",
            description: "是否在推送推荐的同时，立即下发一条后台播放指令让手机端拉起播放这组歌曲（默认 false）",
          },
          preferred_service: {
            type: "string",
            enum: ["", "APPLE_MUSIC", "SPOTIFY", "YOUTUBE_MUSIC"],
            description: "指定播放音源（留空则自动使用手机端当前默认已登录音源）",
          },
          sleep_minutes: {
            type: "integer",
            minimum: 1,
            maximum: 480,
            description: "配合 play_now 或定时播歌使用的睡眠定时（分钟），到点自动暂停",
          },
          schedule_time: {
            type: "string",
            description: "可选：顺便为这组推荐创建定时播歌的时间 HH:mm（如 07:30）",
          },
          schedule_repeat: {
            type: "string",
            enum: ["once", "daily", "workday", "restday", "custom"],
            description: "配合 schedule_time 使用的重复规则，默认 once",
          },
          schedule_date: {
            type: "string",
            description: "配合 schedule_repeat=once 使用的指定日期 YYYY-MM-DD（可选）",
          },
        },
        required: ["title", "songs"],
      },
      handler: async (args) => {
        const title = optStr(args, "title")?.trim() || "";
        if (!title) return errJson("推荐标题 title 不能为空");
        let songs = normalizeSongs(args.songs);
        if (songs.length === 0) return errJson("请至少推荐 1 首有效歌曲（包含 title）");

        const shouldEnrich = optBool(args, "enrich_metadata") !== false;
        if (shouldEnrich) {
          songs = await enrichSongsMetadata(songs);
        }

        const nowMs = Date.now();
        const id = optStr(args, "id")?.trim() || makeId("rec");
        const existingRow = await db
          .prepare(`SELECT created_at, played_at FROM recommendations WHERE id = ?`)
          .bind(id)
          .first();

        const rec: RecommendationDto = {
          id,
          title,
          mood: optStr(args, "mood")?.trim() || "",
          note: optStr(args, "note")?.trim() || "",
          songs,
          source: "muse",
          playedAt: existingRow?.played_at != null ? Number(existingRow.played_at) : null,
          createdAt: existingRow?.created_at != null ? Number(existingRow.created_at) : nowMs,
          updatedAt: nowMs,
        };

        await recordMuseUpsert(db, "recommendations", rec.id, stmtUpsertRecommendation(db, rec), rec, nowMs);

        const preferredService = normalizePreferredService(args.preferred_service);
        const sleepMinutes = optNum(args, "sleep_minutes") ?? null;

        let command: PlaybackCommandDto | null = null;
        if (optBool(args, "play_now") === true) {
          command = {
            id: makeId("cmd"),
            action: "play_recommendation",
            label: rec.title,
            sourceType: "recommendation",
            songs: rec.songs,
            recommendationId: rec.id,
            playlistName: "",
            preferredService,
            sleepMinutes,
            volumePercent: null,
            shuffle: false,
            createdAt: nowMs,
            expiresAt: nowMs + 30 * 60_000,
            consumedAt: null,
            status: "pending",
          };
          await db.batch([
            stmtUpsertCommand(db, command),
            stmtInsertChange(db, "playback_commands", command.id, "upsert", command, "muse", nowMs),
          ]);
        }

        let schedule: MusicScheduleDto | null = null;
        const scheduleTime = optStr(args, "schedule_time")?.trim() || "";
        if (scheduleTime) {
          if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(scheduleTime)) {
            return errJson("schedule_time 格式应为 HH:mm（例如 07:30）");
          }
          schedule = {
            id: makeId("sched"),
            label: rec.title,
            time: scheduleTime,
            date: optStr(args, "schedule_date")?.trim() || "",
            repeat: normalizeRepeat(args.schedule_repeat),
            days: [1, 2, 3, 4, 5],
            enabled: true,
            sourceType: "recommendation",
            songs: rec.songs,
            recommendationId: rec.id,
            playlistName: "",
            preferredService,
            sleepMinutes,
            volumePercent: null,
            shuffle: false,
            onceAt: null,
            lastTriggeredAt: null,
            updatedAt: nowMs,
          };
          await recordMuseUpsert(db, "schedules", schedule.id, stmtUpsertSchedule(db, schedule), schedule, nowMs);
        }

        return okJson({
          ok: true,
          recommendation: rec,
          queuedCommand: command,
          createdSchedule: schedule,
          tip: "已同步到云端，VoxMusic 下次同步（前台每 25 秒、后台自动同步或手动点同步）会立即展示推荐卡片并排好定时播放。",
        });
      },
    },
    {
      name: "list_recommendations",
      description: "查看之前 Muse 推送给 VoxMusic 的推荐歌单列表，避免重复推荐相同歌曲。",
      inputSchema: {
        type: "object",
        properties: {
          limit: { type: "integer", minimum: 1, maximum: 50, description: "返回条数，默认 15" },
        },
      },
      handler: async (args) => {
        const limit = Math.min(50, Math.max(1, optNum(args, "limit") ?? 15));
        const rows = await db
          .prepare(`SELECT * FROM recommendations ORDER BY updated_at DESC LIMIT ?`)
          .bind(limit)
          .all();
        const items = (rows.results ?? []).map((r) =>
          rowToRecommendation(r as Record<string, unknown>),
        );
        return okJson({ count: items.length, recommendations: items });
      },
    },
    {
      name: "delete_recommendation",
      description: "删除一条已推送的 Muse 推荐歌单。",
      inputSchema: {
        type: "object",
        properties: {
          id: { type: "string", description: "推荐歌单 ID" },
        },
        required: ["id"],
      },
      handler: async (args) => {
        const id = optStr(args, "id")?.trim() || "";
        if (!id) return errJson("请提供推荐歌单 id");
        const deleted = await recordMuseDelete(db, "recommendations", id);
        return okJson({ ok: true, deleted, id });
      },
    },

    // =========================================================================
    // 3. 定时播放音乐（后台系统精确闹钟拉起播放器）
    // =========================================================================
    {
      name: "list_music_schedules",
      description: "列出所有 VoxMusic 定时播放任务（音乐闹钟 / 定时助眠 / 每日晨曲等）。",
      inputSchema: {
        type: "object",
        properties: {
          enabled_only: { type: "boolean", description: "是否只列出已启用的任务，默认 false" },
        },
      },
      handler: async (args) => {
        const enabledOnly = optBool(args, "enabled_only") === true;
        const sql = enabledOnly
          ? `SELECT * FROM schedules WHERE enabled = 1 ORDER BY time ASC`
          : `SELECT * FROM schedules ORDER BY enabled DESC, time ASC`;
        const rows = await db.prepare(sql).all();
        const schedules = (rows.results ?? []).map((r) =>
          rowToSchedule(r as Record<string, unknown>),
        );
        const settings = await getBridgeSettings(db, defaultTz);
        const now = nowInTimezone(settings.timezone);
        return okJson({
          nowLocal: `${now.date} ${now.time}`,
          timezone: settings.timezone,
          count: schedules.length,
          schedules,
        });
      },
    },
    {
      name: "save_music_schedule",
      description:
        "新建或修改一条 VoxMusic 定时播放任务。手机同步后会自动设置系统精确闹钟（AlarmManager.setAlarmClock），即使 App 已关闭或锁屏，到点也能在后台自动拉起 VoxMusic 播放器开始播放音乐。",
      inputSchema: {
        type: "object",
        properties: {
          id: { type: "string", description: "任务 ID（新建留空，修改时传入已有 id）" },
          label: { type: "string", description: "任务名称，例如「晨间唤醒」「睡前轻音乐」「下午茶爵士」" },
          time: { type: "string", description: "触发时间 HH:mm（24 小时制，例如 07:30、22:45）" },
          date: {
            type: "string",
            description: "仅当 repeat=once 时可选，指定具体日期 YYYY-MM-DD；留空则自动选下一次到达该 HH:mm 的日期",
          },
          repeat: {
            type: "string",
            enum: ["once", "daily", "workday", "restday", "custom"],
            description: "重复规则：once（仅一次）、daily（每天）、workday（周一至周五）、restday（周末）、custom（自定义星期）",
          },
          days: {
            type: "array",
            description: "repeat=custom 时生效的星期数组：0=周日, 1=周一 .. 6=周六",
            items: { type: "integer", minimum: 0, maximum: 6 },
          },
          enabled: { type: "boolean", description: "是否启用，默认 true" },
          source_type: {
            type: "string",
            enum: ["songs", "recommendation", "playlist", "resume"],
            description:
              "播放内容来源：songs（指定歌曲列表）、recommendation（指定某条 Muse 推荐）、playlist（按名称播放手机歌单，如「我喜欢的音乐」）、resume（续播上次队列）",
          },
          songs: {
            type: "array",
            description: "当 source_type=songs 时要播放的歌曲列表",
            items: SONG_ITEM_SCHEMA,
          },
          recommendation_id: {
            type: "string",
            description: "当 source_type=recommendation 时的推荐 ID",
          },
          playlist_name: {
            type: "string",
            description: "当 source_type=playlist 时的歌单名，如「我喜欢的音乐」",
          },
          preferred_service: {
            type: "string",
            enum: ["", "APPLE_MUSIC", "SPOTIFY", "YOUTUBE_MUSIC"],
            description: "指定音源，留空自动使用手机默认已登录音源",
          },
          sleep_minutes: {
            type: "integer",
            minimum: 1,
            maximum: 480,
            nullable: true,
            description: "播放多少分钟后自动停止（例如睡前助眠设 30 分钟），null 表示不自动停止",
          },
          volume_percent: {
            type: "integer",
            minimum: 5,
            maximum: 100,
            nullable: true,
            description: "可选：开始定时播放时自动将媒体音量调整到该百分比（5~100），null 表示保持系统当前音量",
          },
          shuffle: { type: "boolean", description: "是否随机打乱顺序播放，默认 false" },
          enrich_metadata: {
            type: "boolean",
            description: "当传入 songs 时是否自动补齐封面与链接，默认 true",
          },
        },
        required: ["label", "time"],
      },
      handler: async (args) => {
        const time = optStr(args, "time")?.trim() || "";
        if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(time)) {
          return errJson("time 格式应为 24 小时制 HH:mm（例如 07:30）");
        }
        const date = optStr(args, "date")?.trim() || "";
        if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
          return errJson("date 格式应为 YYYY-MM-DD");
        }

        const nowMs = Date.now();
        const id = optStr(args, "id")?.trim() || makeId("sched");
        const existingRow = await db.prepare(`SELECT * FROM schedules WHERE id = ?`).bind(id).first();
        const existing = existingRow ? rowToSchedule(existingRow as Record<string, unknown>) : null;

        let sourceType = args.source_type !== undefined
          ? normalizeSourceType(args.source_type)
          : existing?.sourceType ?? (Array.isArray(args.songs) && args.songs.length > 0
            ? "songs"
            : optStr(args, "recommendation_id")
              ? "recommendation"
              : optStr(args, "playlist_name")
                ? "playlist"
                : "resume");

        let songs: MuseSongDto[] = args.songs !== undefined
          ? normalizeSongs(args.songs)
          : existing?.songs ?? [];

        const recommendationId = optStr(args, "recommendation_id")?.trim() ?? existing?.recommendationId ?? "";
        const playlistName = optStr(args, "playlist_name")?.trim() ?? existing?.playlistName ?? "";

        if (sourceType === "recommendation" && recommendationId && songs.length === 0) {
          const recRow = await db
            .prepare(`SELECT * FROM recommendations WHERE id = ?`)
            .bind(recommendationId)
            .first();
          if (recRow) {
            songs = rowToRecommendation(recRow as Record<string, unknown>).songs;
          }
        }

        if (sourceType === "songs" && songs.length === 0) {
          if (recommendationId) sourceType = "recommendation";
          else if (playlistName) sourceType = "playlist";
          else return errJson("source_type 为 songs 时请至少提供 1 首歌曲");
        }

        if (songs.length > 0 && optBool(args, "enrich_metadata") !== false) {
          songs = await enrichSongsMetadata(songs);
        }

        const repeat = args.repeat !== undefined ? normalizeRepeat(args.repeat) : existing?.repeat ?? "once";
        const days = Array.isArray(args.days)
          ? args.days.map(Number).filter((d) => Number.isInteger(d) && d >= 0 && d <= 6)
          : existing?.days ?? [1, 2, 3, 4, 5];

        const schedule: MusicScheduleDto = {
          id,
          label: optStr(args, "label")?.trim() || existing?.label || "定时播歌",
          time,
          date: repeat === "once" ? date : "",
          repeat,
          days: days.length > 0 ? days : [1, 2, 3, 4, 5],
          enabled: optBool(args, "enabled") ?? existing?.enabled ?? true,
          sourceType,
          songs,
          recommendationId,
          playlistName,
          preferredService:
            args.preferred_service !== undefined
              ? normalizePreferredService(args.preferred_service)
              : existing?.preferredService ?? "",
          sleepMinutes:
            args.sleep_minutes === null
              ? null
              : optNum(args, "sleep_minutes") ?? existing?.sleepMinutes ?? null,
          volumePercent:
            args.volume_percent === null
              ? null
              : optNum(args, "volume_percent") ?? existing?.volumePercent ?? null,
          shuffle: optBool(args, "shuffle") ?? existing?.shuffle ?? false,
          onceAt: null,
          lastTriggeredAt: existing?.lastTriggeredAt ?? null,
          updatedAt: nowMs,
        };

        await recordMuseUpsert(db, "schedules", schedule.id, stmtUpsertSchedule(db, schedule), schedule, nowMs);

        return okJson({
          ok: true,
          schedule,
          tip: "定时播歌已保存。手机同步后会自动排入系统精确闹钟，到点即使在后台或锁屏也会自动拉起 VoxMusic 播放。",
        });
      },
    },
    {
      name: "delete_music_schedule",
      description: "删除一条定时播放任务（同步到手机后会自动取消对应的系统闹钟）。",
      inputSchema: {
        type: "object",
        properties: {
          id: { type: "string", description: "定时任务 ID" },
        },
        required: ["id"],
      },
      handler: async (args) => {
        const id = optStr(args, "id")?.trim() || "";
        if (!id) return errJson("请提供定时任务 id");
        const deleted = await recordMuseDelete(db, "schedules", id);
        return okJson({ ok: true, deleted, id });
      },
    },

    // =========================================================================
    // 4. 后台拉起播放器 / 远程播放控制指令
    // =========================================================================
    {
      name: "trigger_playback",
      description:
        "向手机端 VoxMusic 下发一条即时播放或控制指令（用于在后台拉起播放器立即播放指定歌曲/推荐/歌单，或执行续播/暂停/上一首/下一首/停止）。指令默认有效期 30 分钟。",
      inputSchema: {
        type: "object",
        properties: {
          action: {
            type: "string",
            enum: [
              "play_songs",
              "play_recommendation",
              "play_playlist",
              "resume",
              "pause",
              "next",
              "previous",
              "stop",
            ],
            description: "执行动作",
          },
          label: { type: "string", description: "本次播放的主题说明（可选，会显示在通知栏）" },
          songs: {
            type: "array",
            description: "当 action=play_songs 时要播放的歌曲列表",
            items: SONG_ITEM_SCHEMA,
          },
          recommendation_id: {
            type: "string",
            description: "当 action=play_recommendation 时的推荐 ID",
          },
          playlist_name: {
            type: "string",
            description: "当 action=play_playlist 时的歌单名，如「我喜欢的音乐」",
          },
          preferred_service: {
            type: "string",
            enum: ["", "APPLE_MUSIC", "SPOTIFY", "YOUTUBE_MUSIC"],
            description: "指定音源（可选）",
          },
          sleep_minutes: {
            type: "integer",
            minimum: 1,
            maximum: 480,
            description: "播放多少分钟后自动停止（可选）",
          },
          volume_percent: {
            type: "integer",
            minimum: 5,
            maximum: 100,
            description: "可选媒体音量百分比（5~100）",
          },
          shuffle: { type: "boolean", description: "是否随机打乱队列，默认 false" },
          ttl_minutes: {
            type: "integer",
            minimum: 1,
            maximum: 180,
            description: "指令有效期（分钟），默认 30，超过时间未同步则自动作废",
          },
        },
        required: ["action"],
      },
      handler: async (args) => {
        const action = optStr(args, "action") as PlaybackCommandAction;
        const nowMs = Date.now();
        let songs = normalizeSongs(args.songs);
        const recommendationId = optStr(args, "recommendation_id")?.trim() || "";
        const playlistName = optStr(args, "playlist_name")?.trim() || "";

        if (action === "play_songs" && songs.length === 0) {
          return errJson("action 为 play_songs 时请至少传入 1 首歌曲");
        }
        if (action === "play_recommendation") {
          if (!recommendationId) return errJson("action 为 play_recommendation 时请提供 recommendation_id");
          if (songs.length === 0) {
            const recRow = await db
              .prepare(`SELECT * FROM recommendations WHERE id = ?`)
              .bind(recommendationId)
              .first();
            if (recRow) songs = rowToRecommendation(recRow as Record<string, unknown>).songs;
          }
        }
        if (action === "play_playlist" && !playlistName) {
          return errJson("action 为 play_playlist 时请提供 playlist_name");
        }
        if (songs.length > 0) {
          songs = await enrichSongsMetadata(songs);
        }

        const sourceType =
          action === "play_recommendation"
            ? "recommendation"
            : action === "play_playlist"
              ? "playlist"
              : action === "play_songs"
                ? "songs"
                : "resume";

        const ttlMs = (optNum(args, "ttl_minutes") ?? 30) * 60_000;
        const cmd: PlaybackCommandDto = {
          id: makeId("cmd"),
          action,
          label: optStr(args, "label")?.trim() || playlistName || "Muse 点播",
          sourceType,
          songs,
          recommendationId,
          playlistName,
          preferredService: normalizePreferredService(args.preferred_service),
          sleepMinutes: optNum(args, "sleep_minutes") ?? null,
          volumePercent: optNum(args, "volume_percent") ?? null,
          shuffle: optBool(args, "shuffle") === true,
          createdAt: nowMs,
          expiresAt: nowMs + ttlMs,
          consumedAt: null,
          status: "pending",
        };

        await db.batch([
          stmtUpsertCommand(db, cmd),
          stmtInsertChange(db, "playback_commands", cmd.id, "upsert", cmd, "muse", nowMs),
        ]);

        const recentCmds = await db
          .prepare(`SELECT * FROM playback_commands ORDER BY created_at DESC LIMIT 3`)
          .all();

        return okJson({
          ok: true,
          command: cmd,
          recentCount: (recentCmds.results ?? []).map((r) => rowToCommand(r as Record<string, unknown>)).length,
          tip: "播控指令已入队。VoxMusic 前台/播放中每 25 秒自动拉取，后台每 15 分钟自动同步；也可在 App 里点立即同步马上触发。",
        });
      },
    },
  ];

  return {
    name: "voxmusic-muse-bridge",
    version: "1.0.0",
    instructions: [
      "你是用户的私人音乐助手，通过远程 MCP 连接到用户手机上的 VoxMusic 音乐播放器。",
      "1. 荐歌前建议先调用 `get_music_profile`（必要时调用 `list_library`）了解用户红心喜欢的歌、常听歌手、最近播放和已登录的流媒体平台（Apple Music / Spotify / YouTube Music）。",
      "2. 推荐使用 `recommend_songs` 把精选歌单推送到 VoxMusic 的「Muse 推荐」页；每首歌尽量提供准确的 title、artist 和走心的中文推荐理由 reason。",
      "3. 当用户希望某个时间自动放歌（如明天早上 7:30 放轻快音乐、每晚 22:30 放助眠歌 30 分钟后停止），调用 `save_music_schedule`（或在 `recommend_songs` 里带上 `schedule_time`）；手机同步后会自动设好系统精确闹钟，到点后台拉起播放器。",
      "4. 当用户希望现在就放歌或切歌/暂停时，调用 `trigger_playback`（或在 `recommend_songs` 里设 `play_now: true`）。",
    ].join("\n"),
    tools,
  };
}
