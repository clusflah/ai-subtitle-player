package com.voxmusic.app.muse

import com.voxmusic.app.meta.DiscoverItem
import com.voxmusic.app.meta.PlatformSource
import org.json.JSONArray
import org.json.JSONObject

/** Muse 推荐或定时播歌中的单曲条目。 */
data class MuseSong(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val reason: String = "",
    val coverUrl: String? = null,
    val appleUrl: String? = null,
    val durationMs: Long = 0L,
) {
    fun toDiscoverItem(seedPrefix: String = "muse"): DiscoverItem {
        val stableId = "$seedPrefix:${(title + "|" + artist).hashCode()}"
        val platforms = buildList {
            if (!appleUrl.isNullOrBlank()) add(PlatformSource("Apple Music", appleUrl))
        }
        return DiscoverItem(
            id = stableId,
            kind = "music",
            title = title,
            overview = reason,
            posterUrl = coverUrl,
            platforms = platforms,
            artist = artist,
            album = album,
            durationMs = durationMs,
            appleUrl = appleUrl,
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("artist", artist)
        .put("album", album)
        .put("reason", reason)
        .put("durationMs", durationMs)
        .apply {
            if (!coverUrl.isNullOrBlank()) put("coverUrl", coverUrl)
            if (!appleUrl.isNullOrBlank()) put("appleUrl", appleUrl)
        }

    companion object {
        fun fromJson(o: JSONObject): MuseSong? {
            val title = o.optString("title").trim()
            if (title.isEmpty()) return null
            return MuseSong(
                title = title,
                artist = o.optString("artist").trim(),
                album = o.optString("album").trim(),
                reason = o.optString("reason").trim(),
                coverUrl = o.optString("coverUrl").trim().takeIf { it.isNotEmpty() && it != "null" },
                appleUrl = o.optString("appleUrl").trim().takeIf { it.isNotEmpty() && it != "null" },
                durationMs = o.optLong("durationMs", 0L).coerceAtLeast(0L),
            )
        }
    }
}

/** Muse 推送到 VoxMusic 的推荐歌单卡片。 */
data class MuseRecommendation(
    val id: String,
    val title: String,
    val mood: String = "",
    val note: String = "",
    val songs: List<MuseSong> = emptyList(),
    val source: String = "muse",
    val playedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("mood", mood)
        .put("note", note)
        .put("songs", JSONArray(songs.map { it.toJson() }))
        .put("source", source)
        .put("playedAt", playedAt ?: JSONObject.NULL)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): MuseRecommendation? {
            val id = o.optString("id").trim()
            val title = o.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) return null
            val songsArr = o.optJSONArray("songs")
            val songs = if (songsArr != null) {
                (0 until songsArr.length()).mapNotNull { songsArr.optJSONObject(it)?.let(MuseSong::fromJson) }
            } else emptyList()
            val now = System.currentTimeMillis()
            return MuseRecommendation(
                id = id,
                title = title,
                mood = o.optString("mood").trim(),
                note = o.optString("note").trim(),
                songs = songs,
                source = o.optString("source").ifBlank { "muse" },
                playedAt = if (o.isNull("playedAt")) null else o.optLong("playedAt", 0L).takeIf { it > 0L },
                createdAt = o.optLong("createdAt", now).takeIf { it > 0L } ?: now,
                updatedAt = o.optLong("updatedAt", now).takeIf { it > 0L } ?: now,
            )
        }
    }
}

/** 定时播放任务（支持后台精确闹钟拉起播放器并自动播放指定歌曲 / Muse 推荐 / 本地歌单 / 续播）。 */
data class MuseSchedule(
    val id: String,
    val label: String,
    val time: String, // HH:mm
    val date: String = "", // YYYY-MM-DD（仅 repeat == "once" 时可选）
    val repeat: String = "once", // once | daily | workday | restday | custom
    val days: List<Int> = listOf(1, 2, 3, 4, 5), // 0=周日 .. 6=周六
    val enabled: Boolean = true,
    val sourceType: String = "songs", // songs | recommendation | playlist | resume
    val songs: List<MuseSong> = emptyList(),
    val recommendationId: String = "",
    val playlistName: String = "",
    val preferredService: String = "", // "" | APPLE_MUSIC | SPOTIFY | YOUTUBE_MUSIC
    val sleepMinutes: Int? = null,
    val volumePercent: Int? = null,
    val shuffle: Boolean = false,
    val onceAt: Long? = null,
    val lastTriggeredAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun repeatSummary(): String = when (repeat) {
        "daily" -> "每天"
        "workday" -> "工作日（周一至周五）"
        "restday" -> "周末（周六、周日）"
        "custom" -> {
            val names = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
            days.distinct().filter { it in 0..6 }.sorted().joinToString("、") { names[it] }.ifEmpty { "自定义" }
        }
        else -> if (date.isNotBlank()) "单次 · $date" else "单次"
    }

    fun sourceSummary(): String = when (sourceType) {
        "recommendation" -> if (songs.isNotEmpty()) "Muse 推荐 · ${songs.size} 首" else "Muse 推荐歌单"
        "playlist" -> "歌单：${playlistName.ifBlank { "我喜欢的音乐" }}"
        "resume" -> "续播上次队列"
        else -> if (songs.isNotEmpty()) {
            val first = songs.first().let { if (it.artist.isNotBlank()) "${it.title} - ${it.artist}" else it.title }
            if (songs.size == 1) first else "$first 等 ${songs.size} 首"
        } else "续播上次队列"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("time", time)
        .put("date", date)
        .put("repeat", repeat)
        .put("days", JSONArray(days))
        .put("enabled", enabled)
        .put("sourceType", sourceType)
        .put("songs", JSONArray(songs.map { it.toJson() }))
        .put("recommendationId", recommendationId)
        .put("playlistName", playlistName)
        .put("preferredService", preferredService)
        .put("sleepMinutes", sleepMinutes ?: JSONObject.NULL)
        .put("volumePercent", volumePercent ?: JSONObject.NULL)
        .put("shuffle", shuffle)
        .put("onceAt", onceAt ?: JSONObject.NULL)
        .put("lastTriggeredAt", lastTriggeredAt ?: JSONObject.NULL)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): MuseSchedule? {
            val id = o.optString("id").trim()
            val time = o.optString("time").trim()
            if (id.isEmpty() || !TIME_REGEX.matches(time)) return null
            val daysArr = o.optJSONArray("days")
            val days = if (daysArr != null) {
                (0 until daysArr.length()).mapNotNull { daysArr.optInt(it, -1).takeIf { d -> d in 0..6 } }
            } else listOf(1, 2, 3, 4, 5)
            val songsArr = o.optJSONArray("songs")
            val songs = if (songsArr != null) {
                (0 until songsArr.length()).mapNotNull { songsArr.optJSONObject(it)?.let(MuseSong::fromJson) }
            } else emptyList()
            val repeat = o.optString("repeat", "once").lowercase().let {
                if (it in setOf("once", "daily", "workday", "restday", "custom")) it else "once"
            }
            val sourceType = o.optString("sourceType", "songs").lowercase().let {
                if (it in setOf("songs", "recommendation", "playlist", "resume")) it else "songs"
            }
            val now = System.currentTimeMillis()
            return MuseSchedule(
                id = id,
                label = o.optString("label").trim().ifEmpty { "定时播歌" },
                time = time,
                date = o.optString("date").trim(),
                repeat = repeat,
                days = days.ifEmpty { listOf(1, 2, 3, 4, 5) },
                enabled = o.optBoolean("enabled", true),
                sourceType = sourceType,
                songs = songs,
                recommendationId = o.optString("recommendationId").trim(),
                playlistName = o.optString("playlistName").trim(),
                preferredService = o.optString("preferredService").trim().uppercase(),
                sleepMinutes = if (o.isNull("sleepMinutes")) null else o.optInt("sleepMinutes", 0).takeIf { it > 0 },
                volumePercent = if (o.isNull("volumePercent")) null else o.optInt("volumePercent", -1).takeIf { it in 5..100 },
                shuffle = o.optBoolean("shuffle", false),
                onceAt = if (o.isNull("onceAt")) null else o.optLong("onceAt", 0L).takeIf { it > 0L },
                lastTriggeredAt = if (o.isNull("lastTriggeredAt")) null else o.optLong("lastTriggeredAt", 0L).takeIf { it > 0L },
                updatedAt = o.optLong("updatedAt", now).takeIf { it > 0L } ?: now,
            )
        }

        val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    }
}

/** Muse 下发的即时远程播控指令（如后台拉起立即播放推荐歌单、切歌、暂停等）。 */
data class MusePlaybackCommand(
    val id: String,
    val action: String, // play_songs | play_recommendation | play_playlist | resume | pause | next | previous | stop
    val label: String = "",
    val sourceType: String = "songs",
    val songs: List<MuseSong> = emptyList(),
    val recommendationId: String = "",
    val playlistName: String = "",
    val preferredService: String = "",
    val sleepMinutes: Int? = null,
    val volumePercent: Int? = null,
    val shuffle: Boolean = false,
    val createdAt: Long = 0L,
    val expiresAt: Long = 0L,
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAt > 0L && nowMs >= expiresAt

    companion object {
        fun fromJson(o: JSONObject): MusePlaybackCommand? {
            val id = o.optString("id").trim()
            val action = o.optString("action").trim()
            if (id.isEmpty() || action.isEmpty()) return null
            val songsArr = o.optJSONArray("songs")
            val songs = if (songsArr != null) {
                (0 until songsArr.length()).mapNotNull { songsArr.optJSONObject(it)?.let(MuseSong::fromJson) }
            } else emptyList()
            return MusePlaybackCommand(
                id = id,
                action = action,
                label = o.optString("label").trim(),
                sourceType = o.optString("sourceType", "songs").trim().lowercase(),
                songs = songs,
                recommendationId = o.optString("recommendationId").trim(),
                playlistName = o.optString("playlistName").trim(),
                preferredService = o.optString("preferredService").trim().uppercase(),
                sleepMinutes = if (o.isNull("sleepMinutes")) null else o.optInt("sleepMinutes", 0).takeIf { it > 0 },
                volumePercent = if (o.isNull("volumePercent")) null else o.optInt("volumePercent", -1).takeIf { it in 5..100 },
                shuffle = o.optBoolean("shuffle", false),
                createdAt = o.optLong("createdAt", 0L),
                expiresAt = o.optLong("expiresAt", 0L),
            )
        }
    }
}
