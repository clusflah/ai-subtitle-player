package com.aisub.player.media

import android.content.Context
import android.net.Uri
import com.aisub.player.manga.NaturalOrder
import com.aisub.player.meta.NameParser
import com.aisub.player.remote.OpenListClient
import com.aisub.player.remote.RemoteClient
import com.aisub.player.remote.RemoteItem
import com.aisub.player.remote.Server
import com.aisub.player.remote.ServerType
import com.aisub.player.remote.WebDavClient
import com.aisub.player.remote.cloud.CloudClient
import com.aisub.player.remote.cloud.CloudRegistry
import com.aisub.player.remote.cloud.MediaBrowser
import com.aisub.player.remote.cloud.ServerItem
import com.aisub.player.remote.cloud.ServerProgress
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/**
 * 当用户从「继续观看 / 继续播放 / 历史记录」仅传入单集视频时，恢复完整剧集/同目录播放队列：
 * 1. 同步阶段（零网络阻塞）：优先查找自定义媒体库剧集、上次持久化保存的视频队列、本地 `file://` 同目录视频；
 * 2. 异步阶段（IO 线程）：针对 WebDAV / OpenList NAS、Emby / Jellyfin / Plex 媒体服务器以及本机媒体库动态补全同目录/同季剧集。
 */
object VideoQueueResolver {

    data class ResolvedQueue(
        val entries: List<MediaEntry>,
        val index: Int,
    )

    internal data class MatchedRemoteTarget(
        val server: Server,
        val parentDir: String,
        val itemPath: String,
        val fileName: String,
    )

    fun resolveSync(
        context: Context,
        library: AppStore,
        start: MediaEntry,
    ): ResolvedQueue? {
        if (!start.isVideo || start.isLive || start.uri.isBlank()) return null

        // 1) 自定义刮削媒体库：若该单集属于多集剧集，直接恢复整部剧集队列
        resolveFromCustomLibrary(context, start)?.let { return it }

        // 2) 上次播放时持久化的视频队列（覆盖 NAS / 网盘 / 媒体服务器 / Telegram / 本地文件夹）
        val hiddenLocal = library.hiddenFolders()
            .asSequence()
            .filter { it.serverId == null }
            .map { it.path.trim('/') }
            .filter { it.isNotEmpty() }
            .toSet()
        library.videoQueueFor(start.uri)?.let { saved ->
            val filtered = if (hiddenLocal.isEmpty()) saved else saved.filter { item ->
                item.uri == start.uri || hiddenLocal.none { h ->
                    val f = item.folder.trim('/')
                    f == h || f.startsWith("$h/")
                }
            }
            val idx = filtered.indexOfFirst { it.uri == start.uri }
            if (idx >= 0 && filtered.size > 1) {
                val merged = filtered.toMutableList()
                merged[idx] = start
                return ResolvedQueue(merged, idx)
            }
        }

        // 3) 本地 file:// 或绝对路径：直接列出同级目录视频文件
        resolveLocalFileSiblings(start)?.let { return it }

        return null
    }

    suspend fun resolveAsync(
        context: Context,
        library: AppStore,
        start: MediaEntry,
        clientProvider: (Server) -> RemoteClient = { defaultRemoteClient(it) },
        browserProvider: (Server) -> MediaBrowser? = { CloudRegistry.client(it) as? MediaBrowser },
    ): ResolvedQueue? {
        if (!start.isVideo || start.isLive || start.uri.isBlank()) return null

        // 1) 媒体服务器（Emby / Jellyfin / Plex）
        if (CloudClient.SCHEME.equals(Uri.parse(start.uri).scheme, ignoreCase = true) || ServerProgress.find(start.uri) != null) {
            resolveFromMediaServer(library, start, browserProvider)?.let { return it }
        }

        // 2) WebDAV / OpenList NAS
        if (start.uri.startsWith("http://", ignoreCase = true) || start.uri.startsWith("https://", ignoreCase = true)) {
            resolveFromNas(library.servers(), start, clientProvider)?.let { return it }
        }

        // 3) 本地 MediaStore / 文件夹视频
        if (!isRemoteUri(start.uri)) {
            resolveFromLocalLibrary(context, library, start)?.let { return it }
        }

        return null
    }

    private fun resolveFromCustomLibrary(context: Context, start: MediaEntry): ResolvedQueue? {
        runCatching { CustomMediaLibraryStore.ensureInit(context) }
        val allItems = CustomMediaLibraryStore.itemsByLibrary.value.values.asSequence().flatten()
        for (item in allItems) {
            if (item.episodes.size <= 1) continue
            val epIdx = item.episodes.indexOfFirst { it.playUrl == start.uri }
            if (epIdx < 0) continue
            val seriesTitle = if (item.kind == "tv") item.title else null
            val entries = item.episodes.mapIndexed { i, ep ->
                if (i == epIdx) start else ep.toMediaEntry(seriesTitle)
            }
            if (entries.size > 1) return ResolvedQueue(entries, epIdx)
        }
        return null
    }

    internal fun resolveLocalFileSiblings(start: MediaEntry): ResolvedQueue? {
        val file = localFileOf(start.uri) ?: return null
        val dir = file.parentFile?.takeIf { it.isDirectory } ?: return null
        val siblings = dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && MediaEntry.isVideoName(it.name) }
            ?.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            ?.toList()
            .orEmpty()
        if (siblings.size <= 1) return null
        val targetPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val idx = siblings.indexOfFirst { f ->
            runCatching { f.canonicalPath }.getOrDefault(f.absolutePath).equals(targetPath, ignoreCase = true) ||
                f.name.equals(file.name, ignoreCase = true)
        }
        if (idx < 0) return null
        val entries = siblings.mapIndexed { i, f ->
            if (i == idx) start
            else MediaEntry(
                uri = Uri.fromFile(f).toString(),
                title = f.name,
                isVideo = true,
                folder = start.folder,
                sizeBytes = f.length(),
            )
        }
        return ResolvedQueue(entries, idx)
    }

    private fun resolveFromLocalLibrary(
        context: Context,
        library: AppStore,
        start: MediaEntry,
    ): ResolvedQueue? {
        val videos = runCatching { MediaLibrary.videos(context) }.getOrDefault(emptyList())
        if (videos.size <= 1) return null
        val hiddenLocal = library.hiddenFolders()
            .asSequence()
            .filter { it.serverId == null }
            .map { it.path.trim('/') }
            .filter { it.isNotEmpty() }
            .toSet()
        val visible = if (hiddenLocal.isEmpty()) videos else videos.filter { v ->
            v.uri == start.uri || hiddenLocal.none { h ->
                val f = v.folder.trim('/')
                f == h || f.startsWith("$h/")
            }
        }
        val matched = visible.firstOrNull { it.uri == start.uri }
        val folder = start.folder.ifBlank { matched?.folder.orEmpty() }
        val sameFolder = if (folder.isNotBlank()) visible.filter { it.folder == folder } else emptyList()
        val candidates = when {
            sameFolder.size > 1 -> sameFolder
            else -> {
                val key = PlaybackStore.seriesKey(start) ?: return null
                visible.filter { PlaybackStore.seriesKey(it) == key }
            }
        }
        if (candidates.size <= 1) return null
        val sorted = candidates.sortedWith { a, b -> NaturalOrder.compare(a.title, b.title) }
        val idx = sorted.indexOfFirst { it.uri == start.uri }
        if (idx < 0) return null
        val merged = sorted.toMutableList()
        merged[idx] = start
        return ResolvedQueue(merged, idx)
    }

    internal suspend fun resolveFromNas(
        servers: List<Server>,
        start: MediaEntry,
        clientProvider: (Server) -> RemoteClient = { defaultRemoteClient(it) },
    ): ResolvedQueue? {
        val target = matchNasServer(servers, start.uri) ?: return null
        val items = runCatching { clientProvider(target.server).list(target.parentDir) }.getOrNull().orEmpty()
        val videos = items
            .filter { !it.isDir && it.playUrl != null && MediaEntry.isVideoName(it.name) }
            .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        if (videos.size <= 1) return null

        val idx = findMatchingRemoteIndex(videos, start.uri, target)
        if (idx < 0) return null
        val entries = videos.mapIndexed { i, item ->
            if (i == idx) start
            else MediaEntry(
                uri = item.playUrl!!,
                title = item.name,
                isVideo = true,
                sizeBytes = item.size,
            )
        }
        return ResolvedQueue(entries, idx)
    }

    internal suspend fun resolveFromMediaServer(
        library: AppStore,
        start: MediaEntry,
        browserProvider: (Server) -> MediaBrowser? = { CloudRegistry.client(it) as? MediaBrowser },
    ): ResolvedQueue? {
        val progress = ServerProgress.find(start.uri)
        val parsed = Uri.parse(start.uri)
        val serverId = progress?.serverId ?: parsed.host?.takeIf { it.isNotBlank() } ?: return null
        val server = library.servers().firstOrNull { it.id == serverId && it.type.isMediaServer }
            ?: CloudRegistry.serverLookup(serverId)?.takeIf { it.type.isMediaServer }
            ?: return null
        val browser = browserProvider(server) ?: return null

        var ratingKey = progress?.ratingKey
        if (ratingKey.isNullOrBlank() && (server.type == ServerType.EMBY || server.type == ServerType.JELLYFIN)) {
            val fileRef = Uri.decode(parsed.encodedPath.orEmpty().removePrefix("/"))
            ratingKey = fileRef.substringBefore('|').takeIf { it.isNotBlank() }
        }
        var currentItem = ratingKey?.let { rk -> runCatching { browser.item(rk) }.getOrNull() }
        if (currentItem == null) {
            // Plex 冷启动历史记录的 cloud:// 地址里是 part 路径，兜底从媒体服务器首页「继续观看」中匹配
            val hubHit = runCatching { browser.hubs() }.getOrDefault(emptyList())
                .asSequence()
                .flatMap { it.items.asSequence() }
                .firstOrNull { it.playUrl == start.uri }
            if (hubHit != null) {
                ratingKey = hubHit.ratingKey
                currentItem = runCatching { browser.item(hubHit.ratingKey) }.getOrNull() ?: hubHit
            }
        }
        if (currentItem == null) {
            // 若该旧历史记录已不在媒体服务器首页「继续观看」中（例如同剧集已看到后面集数），按剧名搜索匹配所属剧集与季
            val searchResolved = resolveMediaServerEpisodeBySearch(browser, start)
            if (searchResolved != null) return searchResolved
        }
        val ep = currentItem ?: return null
        if (ep.type != "episode") return null

        val episodes = fetchSeasonEpisodes(browser, ep)
        if (episodes.size <= 1) return null
        val idx = episodes.indexOfFirst { it.playUrl == start.uri || it.ratingKey == ep.ratingKey }
        if (idx < 0) return null
        val entries = episodes.mapIndexed { i, item ->
            if (i == idx) start
            else MediaEntry(
                uri = item.playUrl!!,
                title = item.fileName ?: item.title,
                isVideo = item.type != "track",
                durationMs = item.durationMs,
                sizeBytes = item.sizeBytes,
            )
        }
        return ResolvedQueue(entries, idx)
    }

    private suspend fun resolveMediaServerEpisodeBySearch(
        browser: MediaBrowser,
        start: MediaEntry,
    ): ResolvedQueue? {
        val parsed = NameParser.parse(start.title)
        val query = parsed.title.ifBlank { start.displayTitle.substringBefore(" - ").trim() }
        if (query.isBlank()) return null
        val hits = runCatching { browser.search(query) }.getOrDefault(emptyList())
        if (hits.isEmpty()) return null

        val directEp = hits.firstOrNull { it.type == "episode" && it.playUrl == start.uri }
        if (directEp != null) {
            val fullEp = runCatching { browser.item(directEp.ratingKey) }.getOrNull() ?: directEp
            val eps = fetchSeasonEpisodes(browser, fullEp)
            val idx = eps.indexOfFirst { it.playUrl == start.uri || it.ratingKey == fullEp.ratingKey }
            if (idx >= 0 && eps.size > 1) return serverItemsToQueue(eps, idx, start)
        }

        val shows = hits.filter { it.type == "show" }.take(3)
        for (show in shows) {
            val seasons = runCatching { browser.children(show.ratingKey) }.getOrDefault(emptyList())
            val directShowEps = seasons.filter { it.playUrl != null }
            val directIdx = directShowEps.indexOfFirst { it.playUrl == start.uri }
            if (directIdx >= 0 && directShowEps.size > 1) {
                return serverItemsToQueue(directShowEps, directIdx, start)
            }
            val orderedSeasons = seasons.filter { it.type == "season" }.sortedByDescending { s ->
                if (parsed.season != null && s.index == parsed.season) 1 else 0
            }.take(4)
            for (season in orderedSeasons) {
                val eps = runCatching { browser.children(season.ratingKey) }.getOrDefault(emptyList())
                    .filter { it.playUrl != null }
                val idx = eps.indexOfFirst { it.playUrl == start.uri }
                if (idx >= 0 && eps.size > 1) {
                    return serverItemsToQueue(eps, idx, start)
                }
            }
        }
        return null
    }

    private fun serverItemsToQueue(episodes: List<ServerItem>, idx: Int, start: MediaEntry): ResolvedQueue {
        val entries = episodes.mapIndexed { i, item ->
            if (i == idx) start
            else MediaEntry(
                uri = item.playUrl!!,
                title = item.fileName ?: item.title,
                isVideo = item.type != "track",
                durationMs = item.durationMs,
                sizeBytes = item.sizeBytes,
            )
        }
        return ResolvedQueue(entries, idx)
    }

    internal suspend fun fetchSeasonEpisodes(browser: MediaBrowser, ep: ServerItem): List<ServerItem> {
        val direct = ep.parentRatingKey
            ?.let { p -> runCatching { browser.children(p) }.getOrNull() }
            ?.filter { it.playUrl != null }
            .orEmpty()
        if (direct.size > 1) return direct

        val gpChildren = ep.grandparentRatingKey
            ?.let { gp -> runCatching { browser.children(gp) }.getOrNull() }
            .orEmpty()
        val directShowEps = gpChildren.filter { it.playUrl != null }
        if (directShowEps.size > 1) return directShowEps

        val matchedSeason = gpChildren.firstOrNull { s ->
            s.ratingKey == ep.parentRatingKey || (ep.parentIndex != null && s.index == ep.parentIndex)
        } ?: gpChildren.firstOrNull()
        val seasonEps = matchedSeason?.let { s ->
            runCatching { browser.children(s.ratingKey) }.getOrNull()?.filter { it.playUrl != null }
        }.orEmpty()
        return seasonEps.ifEmpty { direct }
    }

    internal fun matchNasServer(servers: List<Server>, rawUri: String): MatchedRemoteTarget? {
        val entryUrl = rawUri.toHttpUrlOrNull() ?: return null
        val entrySegs = cleanSegments(entryUrl)
        if (entrySegs.isEmpty()) return null

        var bestMatch: Pair<Int, MatchedRemoteTarget>? = null
        for (server in servers) {
            if (server.type != ServerType.WEBDAV && server.type != ServerType.OPENLIST) continue
            val bases = listOf(server.normalizedBase, server.normalizedLan).filter { it.isNotEmpty() }
            for (rawBase in bases) {
                val baseUrl = rawBase.toHttpUrlOrNull() ?: continue
                if (!entryUrl.scheme.equals(baseUrl.scheme, ignoreCase = true)) continue
                if (!entryUrl.host.equals(baseUrl.host, ignoreCase = true)) continue
                if (entryUrl.port != baseUrl.port) continue
                val baseSegs = cleanSegments(baseUrl)
                if (entrySegs.size <= baseSegs.size) continue
                if (entrySegs.subList(0, baseSegs.size) != baseSegs) continue
                val relSegs = entrySegs.drop(baseSegs.size)
                val target = when (server.type) {
                    ServerType.WEBDAV -> {
                        val itemPath = "/" + relSegs.joinToString("/")
                        val parentDir = if (relSegs.size <= 1) "/" else "/" + relSegs.dropLast(1).joinToString("/")
                        MatchedRemoteTarget(server, parentDir, itemPath, relSegs.last())
                    }
                    ServerType.OPENLIST -> {
                        if (relSegs.size < 2 || relSegs[0] != "d") null
                        else {
                            val itemSegs = relSegs.drop(1)
                            val itemPath = "/" + itemSegs.joinToString("/")
                            val parentDir = if (itemSegs.size <= 1) "/" else "/" + itemSegs.dropLast(1).joinToString("/")
                            MatchedRemoteTarget(server, parentDir, itemPath, itemSegs.last())
                        }
                    }
                    else -> null
                } ?: continue
                val score = baseSegs.size * 10 + if (server.type == ServerType.OPENLIST) 1 else 0
                if (bestMatch == null || score > bestMatch.first) {
                    bestMatch = score to target
                }
            }
        }
        return bestMatch?.second
    }

    private fun findMatchingRemoteIndex(
        videos: List<RemoteItem>,
        startUri: String,
        target: MatchedRemoteTarget,
    ): Int {
        videos.indexOfFirst { it.playUrl == startUri }.takeIf { it >= 0 }?.let { return it }
        val startWithoutQuery = startUri.substringBefore('?')
        videos.indexOfFirst { it.playUrl?.substringBefore('?') == startWithoutQuery }.takeIf { it >= 0 }?.let { return it }
        val normTargetPath = target.itemPath.trimEnd('/')
        videos.indexOfFirst { it.path.trimEnd('/') == normTargetPath }.takeIf { it >= 0 }?.let { return it }
        return videos.indexOfFirst { it.name.equals(target.fileName, ignoreCase = true) }
    }

    private fun cleanSegments(url: HttpUrl): List<String> =
        url.pathSegments.filter { it.isNotEmpty() }

    private fun defaultRemoteClient(server: Server): RemoteClient = when (server.type) {
        ServerType.WEBDAV -> WebDavClient(server)
        ServerType.OPENLIST -> OpenListClient(server)
        else -> CloudRegistry.client(server) ?: WebDavClient(server)
    }

    private fun isRemoteUri(uri: String): Boolean =
        uri.startsWith("http://", ignoreCase = true) ||
            uri.startsWith("https://", ignoreCase = true) ||
            uri.startsWith("${CloudClient.SCHEME}://", ignoreCase = true) ||
            uri.startsWith("tg://", ignoreCase = true)

    private fun localFileOf(rawUri: String): File? {
        if (rawUri.startsWith("file://", ignoreCase = true)) {
            val path = runCatching { Uri.parse(rawUri).path }.getOrNull()
                ?: runCatching { java.net.URI(rawUri).path }.getOrNull()
            return path?.takeIf { it.isNotBlank() }?.let(::File)
        }
        if (rawUri.length >= 3 && rawUri[1] == ':' && (rawUri[2] == '\\' || rawUri[2] == '/')) {
            return File(rawUri)
        }
        if (rawUri.startsWith('/')) {
            return File(rawUri)
        }
        return null
    }
}
