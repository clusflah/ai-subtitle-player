package com.voxmusic.app.muse

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 基线结构：entity -> (itemId -> 规范化 JSON 指纹) */
typealias MuseBaseline = Map<String, Map<String, String>>

/**
 * VoxMusic <-> Cloudflare Workers (Meta Muse 桥接服务) 双向同步纯逻辑编解码、差异计算与定时播歌触发时刻推算。
 * 不依赖 Android 类，便于 JVM 单元测试完整覆盖。
 */
object MuseSyncCodec {
    val ENTITIES = listOf("recommendations", "schedules")

    data class PingInfo(
        val latestSeq: Long,
        val lastPhoneSyncAt: Long,
        val recommendations: Int,
        val schedules: Int,
        val pendingCommands: Int,
    ) {
        val totalItems: Int get() = recommendations + schedules
    }

    data class RemoteChange(
        val seq: Long,
        val entity: String,
        val itemId: String,
        val op: String, // "upsert" | "delete"
        val payload: JSONObject?,
        val at: Long,
    )

    data class SyncResponse(
        val remoteChanges: List<RemoteChange>,
        val pendingCommands: List<MusePlaybackCommand>,
        val newSeq: Long,
        val serverTime: Long,
        val recommendationsCount: Int,
        val schedulesCount: Int,
    )

    data class DiffResult(
        val recommendationUpserts: List<MuseRecommendation>,
        val scheduleUpserts: List<MuseSchedule>,
        val recommendationDeletes: List<String>,
        val scheduleDeletes: List<String>,
    ) {
        val totalChanges: Int
            get() = recommendationUpserts.size + scheduleUpserts.size +
                recommendationDeletes.size + scheduleDeletes.size
    }

    // ---------------- 指纹与增量差异 ----------------

    fun fingerprintOf(rec: MuseRecommendation): String = JSONObject()
        .put("id", rec.id)
        .put("title", rec.title)
        .put("mood", rec.mood)
        .put("note", rec.note)
        .put("songs", JSONArray(rec.songs.map { it.toJson() }))
        .put("playedAt", rec.playedAt ?: JSONObject.NULL)
        .toString()

    fun fingerprintOf(s: MuseSchedule): String = JSONObject()
        .put("id", s.id)
        .put("label", s.label)
        .put("time", s.time)
        .put("date", s.date)
        .put("repeat", s.repeat)
        .put("days", JSONArray(s.days.sorted()))
        .put("enabled", s.enabled)
        .put("sourceType", s.sourceType)
        .put("songs", JSONArray(s.songs.map { it.toJson() }))
        .put("recommendationId", s.recommendationId)
        .put("playlistName", s.playlistName)
        .put("preferredService", s.preferredService)
        .put("sleepMinutes", s.sleepMinutes ?: JSONObject.NULL)
        .put("volumePercent", s.volumePercent ?: JSONObject.NULL)
        .put("shuffle", s.shuffle)
        .put("lastTriggeredAt", s.lastTriggeredAt ?: JSONObject.NULL)
        .toString()

    fun toBaseline(
        recommendations: List<MuseRecommendation>,
        schedules: List<MuseSchedule>,
    ): MuseBaseline = mapOf(
        "recommendations" to recommendations.associate { it.id to fingerprintOf(it) },
        "schedules" to schedules.associate { it.id to fingerprintOf(it) },
    )

    fun computeDiff(
        recommendations: List<MuseRecommendation>,
        schedules: List<MuseSchedule>,
        baseline: MuseBaseline,
    ): DiffResult {
        val baseRec = baseline["recommendations"].orEmpty()
        val baseSched = baseline["schedules"].orEmpty()

        val curRecIds = HashSet<String>(recommendations.size)
        val recUpserts = ArrayList<MuseRecommendation>()
        for (r in recommendations) {
            curRecIds += r.id
            if (baseRec[r.id] != fingerprintOf(r)) recUpserts += r
        }
        val recDeletes = baseRec.keys.filter { it !in curRecIds }

        val curSchedIds = HashSet<String>(schedules.size)
        val schedUpserts = ArrayList<MuseSchedule>()
        for (s in schedules) {
            curSchedIds += s.id
            if (baseSched[s.id] != fingerprintOf(s)) schedUpserts += s
        }
        val schedDeletes = baseSched.keys.filter { it !in curSchedIds }

        return DiffResult(
            recommendationUpserts = recUpserts,
            scheduleUpserts = schedUpserts,
            recommendationDeletes = recDeletes,
            scheduleDeletes = schedDeletes,
        )
    }

    fun encodeBaseline(baseline: MuseBaseline): String {
        val root = JSONObject()
        for (e in ENTITIES) {
            val sub = JSONObject()
            baseline[e].orEmpty().forEach { (k, v) -> sub.put(k, v) }
            root.put(e, sub)
        }
        return root.toString()
    }

    fun decodeBaseline(json: String?): MuseBaseline? {
        if (json.isNullOrBlank()) return null
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val out = LinkedHashMap<String, Map<String, String>>()
        for (e in ENTITIES) {
            val sub = root.optJSONObject(e)
            val map = LinkedHashMap<String, String>()
            if (sub != null) {
                val keys = sub.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = sub.optString(k)
                }
            }
            out[e] = map
        }
        return out
    }

    fun buildSyncRequestJson(
        sinceSeq: Long,
        fullReplace: Boolean,
        timezone: String,
        profile: JSONObject?,
        diff: DiffResult,
        consumedCommandIds: List<String>,
    ): String {
        val upserts = JSONObject()
        if (diff.recommendationUpserts.isNotEmpty()) {
            upserts.put("recommendations", JSONArray(diff.recommendationUpserts.map { it.toJson() }))
        }
        if (diff.scheduleUpserts.isNotEmpty()) {
            upserts.put("schedules", JSONArray(diff.scheduleUpserts.map { it.toJson() }))
        }

        val deletes = JSONObject()
        if (diff.recommendationDeletes.isNotEmpty()) {
            deletes.put("recommendations", JSONArray(diff.recommendationDeletes))
        }
        if (diff.scheduleDeletes.isNotEmpty()) {
            deletes.put("schedules", JSONArray(diff.scheduleDeletes))
        }

        return JSONObject()
            .put("sinceSeq", sinceSeq)
            .put("fullReplace", fullReplace)
            .put("settings", JSONObject().put("timezone", timezone))
            .apply { if (profile != null) put("profile", profile) }
            .put("upserts", upserts)
            .put("deletes", deletes)
            .put("consumedCommandIds", JSONArray(consumedCommandIds))
            .toString()
    }

    fun parsePingResponse(text: String): PingInfo {
        val root = JSONObject(text)
        val counts = root.optJSONObject("counts") ?: JSONObject()
        return PingInfo(
            latestSeq = root.optLong("latestSeq", 0L),
            lastPhoneSyncAt = root.optLong("lastPhoneSyncAt", 0L),
            recommendations = counts.optInt("recommendations", 0),
            schedules = counts.optInt("schedules", 0),
            pendingCommands = counts.optInt("pendingCommands", 0),
        )
    }

    fun parseSyncResponse(text: String): SyncResponse {
        val root = JSONObject(text)
        if (!root.optBoolean("ok", false)) {
            throw IllegalStateException(root.optString("error").ifBlank { "服务端返回失败" })
        }
        val changesArr = root.optJSONArray("remoteChanges")
        val changes = ArrayList<RemoteChange>()
        if (changesArr != null) {
            for (i in 0 until changesArr.length()) {
                val m = changesArr.optJSONObject(i) ?: continue
                val entity = m.optString("entity")
                val itemId = m.optString("itemId")
                if (entity !in ENTITIES || itemId.isBlank()) continue
                changes += RemoteChange(
                    seq = m.optLong("seq", 0L),
                    entity = entity,
                    itemId = itemId,
                    op = if (m.optString("op") == "delete") "delete" else "upsert",
                    payload = m.optJSONObject("payload"),
                    at = m.optLong("at", System.currentTimeMillis()),
                )
            }
        }
        val cmdArr = root.optJSONArray("pendingCommands")
        val cmds = ArrayList<MusePlaybackCommand>()
        if (cmdArr != null) {
            for (i in 0 until cmdArr.length()) {
                val c = cmdArr.optJSONObject(i)?.let(MusePlaybackCommand::fromJson) ?: continue
                cmds += c
            }
        }
        val counts = root.optJSONObject("counts") ?: JSONObject()
        return SyncResponse(
            remoteChanges = changes,
            pendingCommands = cmds,
            newSeq = root.optLong("newSeq", 0L),
            serverTime = root.optLong("serverTime", System.currentTimeMillis()),
            recommendationsCount = counts.optInt("recommendations", 0),
            schedulesCount = counts.optInt("schedules", 0),
        )
    }

    // ---------------- 定时播歌下一次触发时刻推算 ----------------

    /**
     * 计算一条启用中的 [MuseSchedule] 在 [nowMs] 之后的下一次触发 Epoch 毫秒值；
     * 若未启用、格式非法、或指定日期的单次任务已过期，返回 null。
     */
    fun computeNextTriggerAtMs(
        schedule: MuseSchedule,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!schedule.enabled) return null
        if (!MuseSchedule.TIME_REGEX.matches(schedule.time)) return null
        val parts = schedule.time.split(":")
        val targetTime = LocalTime.of(parts[0].toInt(), parts[1].toInt())
        val nowZdt = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zone)
        // 给 1 秒缓冲，防止刚触发完同一秒内立刻再次命中
        val thresholdMs = nowMs + 1_000L

        if (schedule.repeat == "once") {
            if (schedule.onceAt != null && schedule.onceAt > thresholdMs) {
                return schedule.onceAt
            }
            if (schedule.date.isNotBlank()) {
                val d = runCatching { LocalDate.parse(schedule.date) }.getOrNull() ?: return null
                val candidate = d.atTime(targetTime).atZone(zone).toInstant().toEpochMilli()
                return candidate.takeIf { it > thresholdMs }
            }
            // 未指定日期的单次定时：如果刚触发过且更新时间不晚于触发时间，视为已完成不再重排
            if (schedule.lastTriggeredAt != null && schedule.lastTriggeredAt >= schedule.updatedAt) {
                return null
            }
            val todayCandidate = nowZdt.toLocalDate().atTime(targetTime).atZone(zone).toInstant().toEpochMilli()
            if (todayCandidate > thresholdMs) return todayCandidate
            return nowZdt.toLocalDate().plusDays(1).atTime(targetTime).atZone(zone).toInstant().toEpochMilli()
        }

        val baseDate = nowZdt.toLocalDate()
        for (offset in 0L..7L) {
            val d = baseDate.plusDays(offset)
            val sun0Dow = if (d.dayOfWeek == DayOfWeek.SUNDAY) 0 else d.dayOfWeek.value
            val matches = when (schedule.repeat) {
                "daily" -> true
                "workday" -> sun0Dow in 1..5
                "restday" -> sun0Dow == 0 || sun0Dow == 6
                "custom" -> sun0Dow in schedule.days
                else -> false
            }
            if (!matches) continue
            val candidate = d.atTime(targetTime).atZone(zone).toInstant().toEpochMilli()
            if (candidate > thresholdMs) return candidate
        }
        return null
    }

    // ---------------- URL 规范化与 Meta Muse 一键指令 ----------------

    fun normalizeBaseUrl(raw: String): String =
        raw.trim().removeSuffix("/").removeSuffix("/mcp").removeSuffix("/api/sync")

    fun mcpEndpointUrl(raw: String): String {
        val base = normalizeBaseUrl(raw)
        return if (base.isEmpty()) "https://<你的Worker地址>/mcp" else "$base/mcp"
    }

    /** 发给 Meta Muse 以绑定 Custom Connector 并保存为「VoxMusic 音乐播放器」技能的指令 */
    fun museConnectorPrompt(baseUrl: String): String {
        val mcpUrl = mcpEndpointUrl(baseUrl)
        return """
Create a Custom Connector for a remote MCP server called "VoxMusic 音乐播放器".
Transport: remote streamable HTTP
URL: $mcpUrl
Authentication: Bearer token (Authorization: Bearer <token>).
Please ask me for the Bearer token through your secure credentials prompt (do not ask me to paste it in chat).
Once connected, inspect all available tools (`get_music_profile`, `list_library`, `search_music_catalog`, `recommend_songs`, `list_recommendations`, `list_music_schedules`, `save_music_schedule`, `delete_music_schedule`, `trigger_playback`), and save this connector as a reusable skill so you can recommend songs tailored to my taste, wake up my phone player in the background, and schedule timed music playback anytime.
        """.trimIndent()
    }

    /** 发给 Meta Muse 的每日定时荐歌 / 定时播歌示例任务指令 */
    fun museAutoRecommendPrompt(): String = """
Set up a daily Scheduled Task using my "VoxMusic 音乐播放器" connector:
1. Every morning at 07:15, call `get_music_profile` and `list_recommendations` to understand my recent music taste and avoid repeating songs I already got recently.
2. Pick 6 fresh songs that fit my taste and morning mood, verify metadata if needed, and call `recommend_songs` (with `enrich_metadata: true`, plus `schedule_time: "07:30"`, `schedule_repeat: "once"`) so VoxMusic wakes up in the background at 07:30 and plays my personalized morning playlist.
3. Also send me a short Chinese message listing today's recommended songs and why you picked them.
    """.trimIndent()
}
