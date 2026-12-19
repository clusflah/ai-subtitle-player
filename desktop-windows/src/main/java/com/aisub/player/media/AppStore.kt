package com.aisub.player.media

import android.content.Context
import com.aisub.player.remote.AuthRegistry
import com.aisub.player.remote.Endpoints
import com.aisub.player.remote.Server
import com.aisub.player.remote.cloud.CloudRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class HistoryItem(val entry: MediaEntry, val positionMs: Long, val playedAt: Long)

data class PlaybackStats(val videoMs: Long = 0, val musicMs: Long = 0, val liveMs: Long = 0, val starts: Long = 0) {
    val totalMs get() = videoMs + musicMs + liveMs
}

data class Playlist(val id: String, val name: String, val items: List<MediaEntry>, val updatedAt: Long = 0)

/** 收藏的文件夹：serverId 为 null 是本机文件夹（path 是相对存储根目录的路径），否则是网络服务器上的目录 */
data class FavoriteFolder(val serverId: String?, val path: String, val title: String, val addedAt: Long) {
    val key: String get() = "${serverId ?: "local"}|$path"
}

/** 播放页点「♡」、小组件点「♡」的歌放在这个播放列表里 */
const val LIKED_PLAYLIST = "我喜欢的音乐"

/** 「稍后观看」也是一个播放列表，在「我的」里单独显示 */
const val WATCH_LATER_PLAYLIST = "稍后观看"
const val FAVORITE_VIDEOS_PLAYLIST = "收藏的视频"

/** 播放历史、播放列表、网络服务器的持久化（SharedPreferences + JSON）。 */
class AppStore(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    init {
        servers().forEach { AuthRegistry.register(it); Endpoints.register(it) }
    }

    // ---- 历史 ----

    fun history(): List<HistoryItem> = readArray("history").map {
        HistoryItem(MediaEntry.fromJson(it.getJSONObject("entry")), it.optLong("position"), it.optLong("playedAt"))
    }

    fun recordHistory(entry: MediaEntry, positionMs: Long) {
        val items = history().filter { it.entry.uri != entry.uri }.toMutableList()
        items.add(0, HistoryItem(entry, positionMs, System.currentTimeMillis()))
        writeArray("history", items.take(MAX_HISTORY).map {
            JSONObject().put("entry", it.entry.toJson()).put("position", it.positionMs).put("playedAt", it.playedAt)
        })
    }

    fun positionOf(uri: String): Long = history().firstOrNull { it.entry.uri == uri }?.positionMs ?: 0L

    /** 删掉一条播放记录 */
    fun removeHistory(uri: String) = writeArray(
        "history",
        history().filter { it.entry.uri != uri }.map {
            JSONObject().put("entry", it.entry.toJson()).put("position", it.positionMs).put("playedAt", it.playedAt)
        },
    )

    /** 只清空音乐（music = true）或视频的播放记录 */
    fun clearHistory(music: Boolean) {
        writeArray(
            "history",
            history().filter { it.entry.isMusic != music }.map {
                JSONObject().put("entry", it.entry.toJson()).put("position", it.positionMs).put("playedAt", it.playedAt)
            },
        )
        if (!music) {
            prefs.edit().remove(KEY_VIDEO_QUEUES).apply()
        }
    }

    // ---- 视频剧集/目录播放队列快照（用于「继续观看」恢复播放列表与自动连播） ----

    @Synchronized
    fun saveVideoQueue(entries: List<MediaEntry>, currentIndex: Int) {
        val videos = entries.filter { it.isVideo && !it.isLive }
        if (videos.size <= 1) return
        val origCur = entries.getOrNull(currentIndex)
        val mappedIdx = origCur?.let { c -> videos.indexOfFirst { it.uri == c.uri }.takeIf { it >= 0 } }
            ?: currentIndex.coerceIn(videos.indices)
        val cur = videos[mappedIdx]
        val scoped = scopeVideoQueueForPersistence(videos, cur) ?: return
        val scopedIdx = scoped.indexOfFirst { it.uri == cur.uri }.coerceAtLeast(0)
        val trimmed = trimVideoQueueAroundIndex(scoped, scopedIdx, MAX_SAVED_VIDEO_QUEUE)
        if (trimmed.size <= 1) return
        val newUris = trimmed.mapTo(HashSet()) { it.uri }
        val existing = readArray(KEY_VIDEO_QUEUES).filterNot { obj ->
            val arr = obj.optJSONArray("items") ?: return@filterNot true
            var overlaps = false
            for (i in 0 until arr.length()) {
                val uri = arr.optJSONObject(i)?.optString("uri").orEmpty()
                if (uri in newUris) {
                    overlaps = true
                    break
                }
            }
            overlaps
        }
        val entryObj = JSONObject()
            .put("updatedAt", System.currentTimeMillis())
            .put("items", JSONArray(trimmed.map { it.toJson() }))
        writeArray(KEY_VIDEO_QUEUES, (listOf(entryObj) + existing).take(MAX_SAVED_VIDEO_QUEUES))
    }

    @Synchronized
    fun videoQueueFor(uri: String): List<MediaEntry>? {
        if (uri.isBlank()) return null
        for (obj in readArray(KEY_VIDEO_QUEUES)) {
            val arr = obj.optJSONArray("items") ?: continue
            val list = ArrayList<MediaEntry>(arr.length())
            var found = false
            for (i in 0 until arr.length()) {
                val item = runCatching { MediaEntry.fromJson(arr.getJSONObject(i)) }.getOrNull() ?: continue
                if (item.uri == uri) found = true
                list += item
            }
            if (found && list.size > 1) return list
        }
        return null
    }

    // ---- 播放列表 ----

    fun playlists(): List<Playlist> = readArray("playlists").map { o ->
        val arr = o.getJSONArray("items")
        Playlist(o.getString("id"), o.getString("name"), List(arr.length()) { MediaEntry.fromJson(arr.getJSONObject(it)) }, o.optLong("updatedAt"))
    }

    fun savePlaylists(list: List<Playlist>) = writeArray("playlists", list.map { p ->
        JSONObject().put("id", p.id).put("name", p.name).put("items", JSONArray(p.items.map { it.toJson() })).put("updatedAt", p.updatedAt)
    })

    fun createPlaylist(name: String): Playlist {
        val p = Playlist(UUID.randomUUID().toString(), name, emptyList(), System.currentTimeMillis())
        savePlaylists(playlists() + p)
        return p
    }

    /** 「我喜欢的音乐」里有没有这首（播放页的 ♡、桌面小组件的 ♡ 共用） */
    fun isLiked(uri: String): Boolean = playlists().firstOrNull { it.name == LIKED_PLAYLIST }?.items?.any { it.uri == uri } == true

    /** 喜欢 / 取消喜欢，返回现在是否喜欢 */
    fun toggleLiked(entry: MediaEntry): Boolean {
        val liked = playlists().firstOrNull { it.name == LIKED_PLAYLIST } ?: createPlaylist(LIKED_PLAYLIST)
        val now = liked.items.none { it.uri == entry.uri }
        val items = if (now) listOf(entry) + liked.items else liked.items.filter { it.uri != entry.uri }
        val updated = liked.copy(items = items, updatedAt = System.currentTimeMillis())
        savePlaylists(playlists().map { if (it.id == liked.id) updated else it })
        return now
    }

    /** 加入 / 移出「稍后观看」，返回现在是否在里面 */
    fun toggleWatchLater(entry: MediaEntry): Boolean {
        val list = playlists().firstOrNull { it.name == WATCH_LATER_PLAYLIST } ?: createPlaylist(WATCH_LATER_PLAYLIST)
        val now = list.items.none { it.uri == entry.uri }
        val items = if (now) list.items + entry else list.items.filter { it.uri != entry.uri }
        val updated = list.copy(items = items, updatedAt = System.currentTimeMillis())
        savePlaylists(playlists().map { if (it.id == list.id) updated else it })
        return now
    }

    fun isFavoriteVideo(uri: String) = playlists().firstOrNull { it.name == FAVORITE_VIDEOS_PLAYLIST }?.items?.any { it.uri == uri } == true

    fun toggleFavoriteVideo(entry: MediaEntry): Boolean {
        val list = playlists().firstOrNull { it.name == FAVORITE_VIDEOS_PLAYLIST } ?: createPlaylist(FAVORITE_VIDEOS_PLAYLIST)
        val now = list.items.none { it.uri == entry.uri }
        val items = if (now) listOf(entry) + list.items else list.items.filter { it.uri != entry.uri }
        val updated = list.copy(items = items, updatedAt = System.currentTimeMillis())
        savePlaylists(playlists().map { if (it.id == list.id) updated else it })
        return now
    }

    // ---- 网络服务上次打开的时间：id → 毫秒，负数表示那次连接失败 ----

    fun serverVisits(): Map<String, Long> = runCatching {
        val o = JSONObject(prefs.getString("serverVisits", "{}")!!)
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    fun recordServerVisit(id: String, ok: Boolean) {
        val o = runCatching { JSONObject(prefs.getString("serverVisits", "{}")!!) }.getOrDefault(JSONObject())
        val now = System.currentTimeMillis()
        o.put(id, if (ok) now else -now)
        prefs.edit().putString("serverVisits", o.toString()).apply()
    }

    @Synchronized
    fun playbackStats(): PlaybackStats = runCatching {
        val o = JSONObject(prefs.getString("playbackStats", "{}")!!)
        PlaybackStats(o.optLong("video"), o.optLong("music"), o.optLong("live"), o.optLong("starts"))
    }.getOrDefault(PlaybackStats())

    @Synchronized
    fun recordPlayback(entry: MediaEntry, elapsedMs: Long, started: Boolean = false) {
        if (elapsedMs <= 0 && !started) return
        val stats = playbackStats()
        val updated = when {
            entry.isLive -> stats.copy(liveMs = stats.liveMs + elapsedMs, starts = stats.starts + if (started) 1 else 0)
            entry.isMusic -> stats.copy(musicMs = stats.musicMs + elapsedMs, starts = stats.starts + if (started) 1 else 0)
            else -> stats.copy(videoMs = stats.videoMs + elapsedMs, starts = stats.starts + if (started) 1 else 0)
        }
        prefs.edit().putString("playbackStats", JSONObject().put("video", updated.videoMs).put("music", updated.musicMs)
            .put("live", updated.liveMs).put("starts", updated.starts).toString()).apply()
    }

    // ---- 收藏的文件夹 ----

    fun favoriteFolders(): List<FavoriteFolder> = readArray("favoriteFolders").map { o ->
        FavoriteFolder(o.optString("server").ifEmpty { null }, o.getString("path"), o.optString("title"), o.optLong("addedAt"))
    }

    fun saveFavoriteFolders(list: List<FavoriteFolder>) = writeArray("favoriteFolders", list.map { f ->
        JSONObject().put("server", f.serverId.orEmpty()).put("path", f.path).put("title", f.title).put("addedAt", f.addedAt)
    })

    // ---- 隐藏的文件夹（和收藏同样的结构；addedAt 是隐藏的时间） ----

    fun hiddenFolders(): List<FavoriteFolder> = readArray("hiddenFolders").map { o ->
        FavoriteFolder(o.optString("server").ifEmpty { null }, o.getString("path"), o.optString("title"), o.optLong("addedAt"))
    }

    fun saveHiddenFolders(list: List<FavoriteFolder>) = writeArray("hiddenFolders", list.map { f ->
        JSONObject().put("server", f.serverId.orEmpty()).put("path", f.path).put("title", f.title).put("addedAt", f.addedAt)
    })

    /** 查看、取消隐藏要输入的密码（存的是摘要）；空 = 没设 */
    var hiddenPinHash: String
        get() = prefs.getString("hiddenPin", "")!!
        set(v) { prefs.edit().putString("hiddenPin", v).apply() }

    // ---- 网络服务器 ----

    fun servers(): List<Server> = readArray("servers").map(Server::fromJson)

    /** 用户添加或编辑服务器：配置变了，丢弃旧的网盘客户端。 */
    fun saveServer(server: Server) {
        writeServer(server)
        CloudRegistry.forget(server.id)
    }

    /** 网盘客户端刷新 token 后回写，保留客户端。 */
    fun updateServerCredentials(server: Server) = writeServer(server)

    @Synchronized
    private fun writeServer(server: Server) {
        val list = servers().map { if (it.id == server.id) server else it }
            .let { if (it.any { s -> s.id == server.id }) it else it + server }
        writeArray("servers", list.map { it.toJson() })
        AuthRegistry.register(server)
        Endpoints.register(server)
    }

    fun deleteServer(id: String) {
        servers().firstOrNull { it.id == id }?.let { AuthRegistry.unregister(it); Endpoints.unregister(it) }
        CloudRegistry.forget(id)
        writeArray("servers", servers().filter { it.id != id }.map { it.toJson() })
        saveFavoriteFolders(favoriteFolders().filter { it.serverId != id })
        saveHiddenFolders(hiddenFolders().filter { it.serverId != id })
    }

    private fun readArray(key: String): List<JSONObject> = try {
        val arr = JSONArray(prefs.getString(key, "[]"))
        List(arr.length()) { arr.getJSONObject(it) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeArray(key: String, items: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray(items).toString()).apply()
    }

    companion object {
        private const val MAX_HISTORY = 50
        private const val MAX_SAVED_VIDEO_QUEUES = 24
        private const val MAX_SAVED_VIDEO_QUEUE = 200
        private const val KEY_VIDEO_QUEUES = "videoQueues"

        internal fun scopeVideoQueueForPersistence(videos: List<MediaEntry>, current: MediaEntry): List<MediaEntry>? {
            if (videos.size <= 1) return null
            // 若队列来自跨目录的「全部本地视频」，仅保留同一文件夹或同一剧集，避免把无关视频存成连播列表
            if (current.folder.isNotBlank() && videos.any { it.folder.isNotBlank() && it.folder != current.folder }) {
                val sameFolder = videos.filter { it.folder == current.folder }
                if (sameFolder.size > 1) return sameFolder
                val key = PlaybackStore.seriesKey(current)
                val sameSeries = if (key != null) videos.filter { PlaybackStore.seriesKey(it) == key } else emptyList()
                return sameSeries.takeIf { it.size > 1 }
            }
            return videos
        }

        internal fun trimVideoQueueAroundIndex(
            queue: List<MediaEntry>,
            index: Int,
            maxItems: Int = MAX_SAVED_VIDEO_QUEUE,
        ): List<MediaEntry> {
            if (queue.size <= maxItems) return queue
            val safeIdx = index.coerceIn(queue.indices)
            val start = (safeIdx - maxItems / 2).coerceIn(0, queue.size - maxItems)
            return queue.subList(start, start + maxItems).toList()
        }
    }
}

/** 浏览偏好：排序方式、网格/列表，按页面保存。 */
enum class SortOrder(val label: String) { RECENT("最近添加"), NAME("名称"), DURATION("时长"), SIZE("大小") }

class ViewPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)

    fun sort(page: String): SortOrder =
        runCatching { SortOrder.valueOf(prefs.getString("$page.sort", "")!!) }.getOrDefault(SortOrder.RECENT)

    fun setSort(page: String, order: SortOrder) = prefs.edit().putString("$page.sort", order.name).apply()

    fun grid(page: String): Boolean = prefs.getBoolean("$page.grid", true)

    fun setGrid(page: String, grid: Boolean) = prefs.edit().putBoolean("$page.grid", grid).apply()
}
