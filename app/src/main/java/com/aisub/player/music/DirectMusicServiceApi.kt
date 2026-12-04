package com.aisub.player.music

import android.webkit.CookieManager
import com.aisub.player.meta.DiscoverItem
import com.aisub.player.meta.MusicDiscoverRepository
import com.aisub.player.net.AppProxy
import com.aisub.player.remote.cloud.ServerItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * YouTube Music、网易云音乐、QQ音乐 原生直连曲库、搜索与高音质音频流解析客户端：
 * - 复用内置登录弹窗落盘的 Cookie（自动走全局代理 [AppProxy]），无需隐形 WebView 即可秒级拉取个人歌单、红心歌曲、专辑与全目录搜索；
 * - 播放时直接向官方接口请求最高可用音质直链（YouTube Music 256k AAC/Opus、网易云音乐 无损 FLAC / 320k、QQ音乐 无损 FLAC / 320k）
 *   交给原生 Media3 ExoPlayer 极速秒播；若遇到加密/PO-Token 限制导致暂无直链，由 [WebStreamingMusic] 自动无缝回退网页播放。
 */
object DirectMusicServiceApi {

    data class ResolvedAudioStream(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val qualityLabel: String = "",
        val durationMs: Long = 0L,
    )

    private const val BROWSER_UA = WebStreamingMusic.DESKTOP_CHROME_UA
    private const val YT_ANDROID_VR_UA = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val YT_ANDROID_MUSIC_UA = "com.google.android.apps.youtube.music/8.05.51 (Linux; U; Android 14) gzip"
    private const val YT_IOS_MUSIC_UA = "com.google.ios.youtubemusic/8.05 (iPhone16,2; U; CPU iOS 18_3 like Mac OS X)"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private const val YT_DIRECT_CIRCUIT_COOLDOWN_MS = 5 * 60_000L
    @Volatile
    private var ytDirectStreamBlockedUntilMs: Long = 0L

    fun resetYouTubeDirectCircuit() {
        ytDirectStreamBlockedUntilMs = 0L
    }

    internal fun shouldSkipYouTubeDirectProbe(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < ytDirectStreamBlockedUntilMs

    internal fun recordYouTubeDirectProbeOutcome(succeeded: Boolean, nowMs: Long = System.currentTimeMillis()) {
        ytDirectStreamBlockedUntilMs = if (succeeded) 0L else nowMs + YT_DIRECT_CIRCUIT_COOLDOWN_MS
    }

    private val http by lazy {
        AppProxy.builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .build()
    }

    private val neteaseUidCache = ConcurrentHashMap<String, Long>()

    // ---------------- Cookie 读取工具 ----------------

    internal fun readCookiesFor(service: WebMusicService): String {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return ""
        val urls = when (service) {
            WebMusicService.YOUTUBE_MUSIC -> listOf("https://music.youtube.com", "https://youtube.com", "https://www.youtube.com")
            WebMusicService.NETEASE_MUSIC -> listOf("https://music.163.com", "https://interface3.music.163.com")
            WebMusicService.QQ_MUSIC -> listOf("https://y.qq.com", "https://c.y.qq.com", "https://u.y.qq.com", "https://i.y.qq.com", "https://qq.com")
            else -> listOf(service.homeUrl)
        }
        val merged = LinkedHashMap<String, String>()
        for (u in urls) {
            val raw = runCatching { cm.getCookie(u).orEmpty() }.getOrDefault("")
            if (raw.isBlank()) continue
            for (part in raw.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                val prev = merged[k]
                val prevTrivial = prev == null || prev == "0" || prev == "o0" || prev == "o0000000000"
                if (k.isNotEmpty() && v.isNotEmpty() && prevTrivial) {
                    merged[k] = v
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun buildSapisidHash(cookies: String, origin: String = "https://music.youtube.com", nowSec: Long = System.currentTimeMillis() / 1000L): String? {
        val sapisid = WebStreamingMusic.extractCookieValue(cookies, "SAPISID")
            ?: WebStreamingMusic.extractCookieValue(cookies, "__Secure-3PAPISID")
            ?: WebStreamingMusic.extractCookieValue(cookies, "__Secure-1PAPISID")
            ?: return null
        val digest = MessageDigest.getInstance("SHA-1")
            .digest("$nowSec $sapisid $origin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${nowSec}_$digest"
    }

    internal fun extractQqUinAndKey(cookies: String): Pair<String, String> {
        val cleanUin = listOf("p_uin", "uin", "wxuin", "luin")
            .mapNotNull { WebStreamingMusic.extractCookieValue(cookies, it) }
            .map { it.trim().removePrefix("o").removePrefix("O").trimStart('0') }
            .firstOrNull { it.isNotEmpty() && it != "0" }
            ?: "0"
        val key = listOf("qqmusic_key", "qm_keyst")
            .mapNotNull { WebStreamingMusic.extractCookieValue(cookies, it) }
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: ""
        return cleanUin to key
    }

    private fun httpText(req: Request): String? = runCatching {
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()
        }
    }.getOrNull()

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (i in 0 until length()) {
                optJSONObject(i)?.let(::add)
            }
        }
    }

    private fun toTrackServerItem(
        service: WebMusicService,
        trackId: String,
        title: String,
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L,
        coverUrl: String? = null,
        webUrl: String? = null,
        year: Int? = null,
    ): ServerItem {
        val entry = WebStreamingMusic.buildTrackEntry(
            service = service,
            trackId = trackId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            coverUrl = coverUrl,
            webUrl = webUrl,
        )
        return ServerItem(
            ratingKey = trackId,
            type = "track",
            title = title,
            year = year,
            thumb = coverUrl,
            durationMs = durationMs,
            parentTitle = album.ifBlank { null },
            grandparentTitle = artist.ifBlank { null },
            fileName = entry.title,
            playUrl = entry.uri,
        )
    }

    private fun discoverToServerItem(service: WebMusicService, item: DiscoverItem): ServerItem {
        val tid = when (service) {
            WebMusicService.NETEASE_MUSIC -> item.neteaseId
                ?: item.id.takeIf { it.startsWith("netease:") }?.substringAfter(':')
            WebMusicService.QQ_MUSIC -> item.id.takeIf { it.startsWith("qq:") }?.substringAfter(':')
                ?: item.platforms.firstOrNull { it.name.contains("QQ", ignoreCase = true) }?.url
                    ?.substringAfter("songDetail/")?.substringBefore('?')?.substringBefore('/')
            else -> null
        }
        val webUrl = when (service) {
            WebMusicService.NETEASE_MUSIC -> tid?.let { "https://music.163.com/#/song?id=$it" }
            WebMusicService.QQ_MUSIC -> tid?.let { "https://y.qq.com/n/ryqq/songDetail/$it" }
            WebMusicService.YOUTUBE_MUSIC -> tid?.let { "https://music.youtube.com/watch?v=$it" }
            else -> null
        }
        return toTrackServerItem(
            service = service,
            trackId = tid.orEmpty(),
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.durationMs,
            coverUrl = item.posterUrl ?: item.backdropUrl,
            webUrl = webUrl,
            year = item.year,
        )
    }

    // =========================================================================
    // 1. 统一对外入口（供 WebStreamingMusic 调度）
    // =========================================================================

    suspend fun loadTracks(service: WebMusicService): List<ServerItem> = withContext(Dispatchers.IO) {
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> loadYouTubeTracks(cookies)
            WebMusicService.NETEASE_MUSIC -> loadNetEaseTracks(cookies)
            WebMusicService.QQ_MUSIC -> loadQqTracks(cookies)
            else -> emptyList()
        }
    }

    suspend fun loadAlbums(service: WebMusicService): List<ServerItem> = withContext(Dispatchers.IO) {
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> loadYouTubeAlbums(cookies)
            WebMusicService.NETEASE_MUSIC -> loadNetEaseAlbums(cookies)
            WebMusicService.QQ_MUSIC -> loadQqAlbums(cookies)
            else -> emptyList()
        }
    }

    suspend fun loadPlaylists(service: WebMusicService): List<ServerItem> = withContext(Dispatchers.IO) {
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> loadYouTubePlaylists(cookies)
            WebMusicService.NETEASE_MUSIC -> loadNetEasePlaylists(cookies)
            WebMusicService.QQ_MUSIC -> loadQqPlaylists(cookies)
            else -> emptyList()
        }
    }

    suspend fun loadContainerChildren(service: WebMusicService, container: ServerItem): List<ServerItem> = withContext(Dispatchers.IO) {
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> loadYouTubeChildren(cookies, container.ratingKey)
            WebMusicService.NETEASE_MUSIC -> loadNetEaseChildren(cookies, container.ratingKey)
            WebMusicService.QQ_MUSIC -> loadQqChildren(cookies, container.ratingKey)
            else -> emptyList()
        }
    }

    suspend fun search(service: WebMusicService, query: String): List<ServerItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> searchYouTube(cookies, q)
            WebMusicService.NETEASE_MUSIC -> searchNetEase(cookies, q)
            WebMusicService.QQ_MUSIC -> searchQq(cookies, q)
            else -> emptyList()
        }
    }

    suspend fun resolveAudioStream(
        service: WebMusicService,
        trackId: String,
        title: String,
        artist: String,
    ): ResolvedAudioStream? = withContext(Dispatchers.IO) {
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> {
                if (shouldSkipYouTubeDirectProbe()) return@withContext null
                val resolved = resolveYouTubeStreamParallel(cookies, trackId, title, artist)
                recordYouTubeDirectProbeOutcome(resolved != null)
                resolved
            }
            WebMusicService.NETEASE_MUSIC -> resolveNetEaseStream(cookies, trackId, title, artist)
            WebMusicService.QQ_MUSIC -> resolveQqStream(cookies, trackId, title, artist)
            else -> null
        }
    }

    /** 同步喜爱 / 取消喜爱至 YouTube Music、网易云音乐、QQ音乐。 */
    suspend fun setTrackLiked(
        service: WebMusicService,
        trackId: String,
        liked: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("缺少 ${service.label} 曲目 ID"))
        }
        val cookies = readCookiesFor(service)
        when (service) {
            WebMusicService.YOUTUBE_MUSIC -> setYouTubeTrackLiked(cookies, cleanId, liked)
            WebMusicService.NETEASE_MUSIC -> setNetEaseTrackLiked(cookies, cleanId, liked)
            WebMusicService.QQ_MUSIC -> setQqTrackLiked(cookies, cleanId, liked)
            else -> Result.failure(UnsupportedOperationException("不支持的服务: ${service.label}"))
        }
    }

    internal fun buildYouTubeLikePayload(videoId: String): JSONObject = JSONObject()
        .put("context", ytWebRemixContext())
        .put("target", JSONObject().put("videoId", videoId.trim()))

    internal fun youtubeLikeEndpoint(liked: Boolean): String =
        if (liked) "like/like" else "like/removelike"

    internal fun parseYouTubeError(rawJson: String?): String? {
        if (rawJson.isNullOrBlank()) return null
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val err = root.optJSONObject("error") ?: return null
        val msg = err.optString("message").trim()
        val code = err.optInt("code", 0)
        return msg.ifEmpty { if (code > 0) "HTTP $code" else "接口返回错误" }
    }

    private fun setYouTubeTrackLiked(cookies: String, videoId: String, liked: Boolean): Result<Unit> {
        val auth = buildSapisidHash(cookies)
            ?: return Result.failure(IllegalStateException("YouTube Music 登录已失效，请重新登录"))
        val endpoint = youtubeLikeEndpoint(liked)
        val payload = buildYouTubeLikePayload(videoId)
        val req = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", BROWSER_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Origin", "https://music.youtube.com")
            .header("X-Goog-AuthUser", "0")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20251110.01.00")
            .header("Cookie", cookies)
            .header("Authorization", auth)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 || resp.code == 403) {
                    throw IllegalStateException("YouTube Music 登录态已过期，请重新登录")
                }
                if (!resp.isSuccessful) {
                    val detail = parseYouTubeError(text) ?: "HTTP ${resp.code}"
                    throw IllegalStateException("YouTube Music 同步失败（$detail）")
                }
                parseYouTubeError(text)?.let { err ->
                    throw IllegalStateException("YouTube Music 同步失败（$err）")
                }
                Unit
            }
        }
    }

    internal fun isNetEaseLikeSuccess(root: JSONObject?, liked: Boolean): Boolean {
        if (root == null) return false
        val code = root.optInt("code", -1)
        return code == 200 || (liked && code == 502)
    }

    private fun setNetEaseTrackLiked(cookies: String, songId: String, liked: Boolean): Result<Unit> {
        val musicU = WebStreamingMusic.extractCookieValue(cookies, "MUSIC_U")
        if (musicU.isNullOrBlank()) {
            return Result.failure(IllegalStateException("网易云音乐登录已失效，请重新登录"))
        }
        val csrf = WebStreamingMusic.extractCookieValue(cookies, "__csrf").orEmpty()
        val likeUrl = "https://music.163.com/api/radio/like".toHttpUrl().newBuilder()
            .addQueryParameter("alg", "itembased")
            .addQueryParameter("trackId", songId)
            .addQueryParameter("like", liked.toString())
            .addQueryParameter("time", "0")
            .apply { if (csrf.isNotEmpty()) addQueryParameter("csrf_token", csrf) }
            .build()
        val likeBody = FormBody.Builder()
            .add("trackId", songId)
            .add("like", liked.toString())
            .add("alg", "itembased")
            .add("time", "0")
            .apply { if (csrf.isNotEmpty()) add("csrf_token", csrf) }
            .build()
        val likeReq = Request.Builder()
            .url(likeUrl)
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(likeBody)
            .build()
        val primaryJson = httpText(likeReq)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (isNetEaseLikeSuccess(primaryJson, liked)) {
            return Result.success(Unit)
        }

        // 兜底：直接向账号的「我喜欢的音乐」歌单（specialType == 5，已排在列表首位）执行增删曲目
        val favPid = loadNetEasePlaylists(cookies).firstOrNull()?.ratingKey?.substringAfter('|')?.trim().orEmpty()
        if (favPid.isNotEmpty()) {
            val plUrl = "https://music.163.com/api/playlist/tracks".toHttpUrl().newBuilder()
                .apply { if (csrf.isNotEmpty()) addQueryParameter("csrf_token", csrf) }
                .build()
            val plBody = FormBody.Builder()
                .add("op", if (liked) "add" else "del")
                .add("pid", favPid)
                .add("trackIds", "[$songId]")
                .apply { if (csrf.isNotEmpty()) add("csrf_token", csrf) }
                .build()
            val plReq = Request.Builder()
                .url(plUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://music.163.com/")
                .header("Origin", "https://music.163.com")
                .header("Cookie", neteaseCookieHeader(cookies))
                .post(plBody)
                .build()
            val plJson = httpText(plReq)?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (isNetEaseLikeSuccess(plJson, liked)) {
                return Result.success(Unit)
            }
            val plCode = plJson?.optInt("code", -1) ?: -1
            if (plCode == 301) {
                return Result.failure(IllegalStateException("网易云音乐登录态已失效，请重新登录"))
            }
        }

        val errCode = primaryJson?.optInt("code", -1) ?: -1
        val errMsg = primaryJson?.optString("message")?.trim().orEmpty()
            .ifEmpty { primaryJson?.optString("msg")?.trim().orEmpty() }
        return Result.failure(
            IllegalStateException(
                when {
                    errCode == 301 -> "网易云音乐登录态已失效，请重新登录"
                    errMsg.isNotEmpty() -> "网易云音乐同步失败（$errMsg）"
                    errCode > 0 -> "网易云音乐同步失败（错误码 $errCode）"
                    else -> "网易云音乐同步失败，请检查网络或重新登录"
                },
            ),
        )
    }

    internal fun buildQqFavoriteWritePayload(
        numericSongId: Long,
        liked: Boolean,
        cookies: String,
    ): JSONObject = JSONObject()
        .put(
            "req_0",
            JSONObject()
                .put("module", "music.musicasset.PlaylistBaseWrite")
                .put("method", if (liked) "AddSongToPlaylist" else "DelSongFromPlaylist")
                .put(
                    "param",
                    JSONObject()
                        .put("dirId", 201)
                        .put(
                            "v_songInfo",
                            JSONArray().put(
                                JSONObject()
                                    .put("songType", 0)
                                    .put("songId", numericSongId),
                            ),
                        ),
                ),
        )
        .put("comm", qqComm(cookies))

    internal fun isQqWriteSuccess(root: JSONObject?): Boolean {
        if (root == null) return false
        if (root.optInt("code", -1) != 0) return false
        val req0 = root.optJSONObject("req_0") ?: return true
        val reqCode = req0.optInt("code", -1)
        if (reqCode != 0) return false
        val data = req0.optJSONObject("data") ?: return true
        val dataCode = data.optInt("code", 0)
        return dataCode == 0 || dataCode == 200
    }

    private fun resolveQqNumericSongId(cookies: String, songIdOrMid: String): Long? {
        songIdOrMid.trim().toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        val mid = songIdOrMid.trim()
        if (mid.isEmpty()) return null
        val detailPayload = JSONObject()
            .put(
                "req_0",
                JSONObject()
                    .put("module", "music.pf_song_detail_svr")
                    .put("method", "get_song_detail_yqq")
                    .put("param", JSONObject().put("song_mid", mid).put("song_type", 0)),
            )
            .put("comm", qqComm(cookies))
        qqMusicuRequest(detailPayload, cookies)
            ?.optJSONObject("req_0")
            ?.optJSONObject("data")
            ?.optJSONObject("track_info")
            ?.optLong("id", 0L)
            ?.takeIf { it > 0L }
            ?.let { return it }

        val legacyUrl = "https://c.y.qq.com/v8/fcg-bin/fcg_play_single_song.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("songmid", mid)
            .addQueryParameter("format", "json")
            .build()
        val legacyText = httpText(
            Request.Builder()
                .url(legacyUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://y.qq.com/")
                .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                .build(),
        )
        return legacyText?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONArray("data")?.optJSONObject(0)
            ?.optLong("id", 0L)
            ?.takeIf { it > 0L }
    }

    private fun setQqTrackLiked(cookies: String, songIdOrMid: String, liked: Boolean): Result<Unit> {
        val (uin, key) = extractQqUinAndKey(cookies)
        if (uin == "0" || key.isBlank()) {
            return Result.failure(IllegalStateException("QQ音乐登录态已失效，请重新登录"))
        }
        val gtk = qqGtk(cookies)
        val numericId = resolveQqNumericSongId(cookies, songIdOrMid)
        if (numericId != null) {
            val payload = buildQqFavoriteWritePayload(numericId, liked, cookies)
            val resp = qqMusicuRequest(payload, cookies)
            if (isQqWriteSuccess(resp)) {
                return Result.success(Unit)
            }
        }

        // 兜底：传统 QQ 音乐歌单写接口（dirid=201 对应「我喜欢」）
        val fallbackReq = if (liked) {
            val body = FormBody.Builder()
                .add("loginUin", uin)
                .add("hostUin", "0")
                .add("format", "json")
                .add("inCharset", "utf8")
                .add("outCharset", "utf-8")
                .add("notice", "0")
                .add("platform", "yqq.post")
                .add("needNewCode", "0")
                .add("uin", uin)
                .add("midlist", songIdOrMid)
                .add("typelist", "13")
                .add("dirid", "201")
                .add("addtype", "")
                .add("formsender", "4")
                .add("source", "153")
                .add("r2", "0")
                .add("r3", "1")
                .add("utf8", "1")
                .add("g_tk", gtk.toString())
                .build()
            Request.Builder()
                .url("https://c.y.qq.com/splcloud/fcgi-bin/fcg_music_add2songdir.fcg?g_tk=$gtk")
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com")
                .header("Cookie", cookies)
                .post(body)
                .build()
        } else if (numericId != null) {
            val body = FormBody.Builder()
                .add("loginUin", uin)
                .add("hostUin", "0")
                .add("format", "json")
                .add("inCharset", "utf8")
                .add("outCharset", "utf-8")
                .add("notice", "0")
                .add("platform", "yqq.post")
                .add("needNewCode", "0")
                .add("uin", uin)
                .add("dirid", "201")
                .add("ids", numericId.toString())
                .add("source", "103")
                .add("types", "3")
                .add("formsender", "4")
                .add("flag", "2")
                .add("utf8", "1")
                .add("from", "3")
                .add("g_tk", gtk.toString())
                .build()
            Request.Builder()
                .url("https://c.y.qq.com/qzone/fcg-bin/fcg_music_delbatchsong.fcg?g_tk=$gtk")
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com")
                .header("Cookie", cookies)
                .post(body)
                .build()
        } else {
            null
        }
        if (fallbackReq != null) {
            val fbJson = httpText(fallbackReq)?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (fbJson?.optInt("code", -1) == 0) {
                return Result.success(Unit)
            }
        }
        return Result.failure(IllegalStateException("QQ音乐同步失败，可能需要重新登录 QQ 音乐"))
    }

    // =========================================================================
    // 2. YouTube Music (InnerTube WEB_REMIX + ANDROID_MUSIC / IOS_MUSIC)
    // =========================================================================

    private fun ytInnerTubeRequest(endpoint: String, body: JSONObject, cookies: String): JSONObject? {
        val reqBuilder = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", BROWSER_UA)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Origin", "https://music.youtube.com")
            .header("X-Goog-AuthUser", "0")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20251110.01.00")
            .post(body.toString().toRequestBody(JSON_MEDIA))
        if (cookies.isNotBlank()) {
            reqBuilder.header("Cookie", cookies)
            buildSapisidHash(cookies)?.let { reqBuilder.header("Authorization", it) }
        }
        val text = httpText(reqBuilder.build()) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun ytWebRemixContext(): JSONObject = JSONObject().put(
        "client",
        JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.20251110.01.00")
            .put("hl", "zh-CN")
            .put("gl", "US"),
    )

    private fun loadYouTubeTracks(cookies: String): List<ServerItem> {
        val liked = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_liked_videos"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "track") }.orEmpty()
        if (liked.isNotEmpty()) return liked

        val history = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_history"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "track") }.orEmpty()
        if (history.isNotEmpty()) return history

        val home = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_home"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "track") }.orEmpty()
        if (home.isNotEmpty()) return home

        return searchYouTube(cookies, "热门华语流行音乐").filter { it.type == "track" }
    }

    private fun loadYouTubeAlbums(cookies: String): List<ServerItem> {
        val liked = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_liked_albums"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "album") }.orEmpty()
        if (liked.isNotEmpty()) return liked

        return ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_explore"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "album") }.orEmpty()
    }

    private fun loadYouTubePlaylists(cookies: String): List<ServerItem> {
        val raw = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_liked_playlists"),
            cookies,
        )?.let { parseYouTubeItems(it, wantType = "playlist") }.orEmpty().ifEmpty {
            ytInnerTubeRequest(
                "browse",
                JSONObject().put("context", ytWebRemixContext()).put("browseId", "FEmusic_explore"),
                cookies,
            )?.let { parseYouTubeItems(it, wantType = "playlist") }.orEmpty()
        }
        val likedIdx = raw.indexOfFirst { p ->
            p.ratingKey.contains("FEmusic_liked_videos", ignoreCase = true) ||
                p.ratingKey.endsWith("|VLLM", ignoreCase = true) ||
                p.ratingKey.endsWith("|LM", ignoreCase = true) ||
                p.title.contains("赞过") ||
                p.title.contains("Liked", ignoreCase = true)
        }
        return if (likedIdx >= 0) {
            listOf(raw[likedIdx]) + raw.filterIndexed { i, _ -> i != likedIdx }
        } else {
            val likedEntry = ServerItem(
                ratingKey = "playlist|FEmusic_liked_videos",
                type = "playlist",
                title = "已点赞的歌曲",
                summary = "YouTube Music 点赞收藏",
            )
            listOf(likedEntry) + raw
        }
    }

    private fun loadYouTubeChildren(cookies: String, ratingKey: String): List<ServerItem> {
        val rawId = ratingKey.substringAfter('|', ratingKey).trim()
        if (rawId.isEmpty()) return emptyList()
        if (rawId == "liked") return loadYouTubeTracks(cookies)
        val browseId = when {
            rawId.startsWith("VL") || rawId.startsWith("MPRE") || rawId.startsWith("FEmusic_") -> rawId
            rawId.startsWith("PL") || rawId.startsWith("OLAK") || rawId.startsWith("RD") || rawId == "LM" -> "VL$rawId"
            else -> rawId
        }
        val json = ytInnerTubeRequest(
            "browse",
            JSONObject().put("context", ytWebRemixContext()).put("browseId", browseId),
            cookies,
        ) ?: return emptyList()
        return parseYouTubeItems(json, wantType = "track")
    }

    private fun searchYouTube(cookies: String, query: String): List<ServerItem> {
        val json = ytInnerTubeRequest(
            "search",
            JSONObject().put("context", ytWebRemixContext()).put("query", query),
            cookies,
        ) ?: return emptyList()
        val tracks = parseYouTubeItems(json, wantType = "track").take(25)
        val albums = parseYouTubeItems(json, wantType = "album").take(10)
        val playlists = parseYouTubeItems(json, wantType = "playlist").take(10)
        return tracks + albums + playlists
    }

    internal fun parseYouTubeItems(root: JSONObject, wantType: String? = null): List<ServerItem> {
        val out = ArrayList<ServerItem>()
        val seen = HashSet<String>()

        fun extractText(obj: JSONObject?): String {
            if (obj == null) return ""
            val runs = obj.optJSONArray("runs")
            if (runs != null) {
                return buildString {
                    for (i in 0 until runs.length()) {
                        append(runs.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }.trim()
            }
            return obj.optString("simpleText").trim()
        }

        fun extractThumb(obj: JSONObject?): String? {
            val arr = obj?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
                ?: obj?.optJSONArray("thumbnails")
                ?: return null
            if (arr.length() == 0) return null
            val raw = arr.optJSONObject(arr.length() - 1)?.optString("url")?.trim().orEmpty()
            return raw.takeIf { it.startsWith("http") }
                ?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
        }

        fun parseDurationText(s: String): Long {
            val parts = s.trim().split(':').mapNotNull { it.toLongOrNull() }
            return when (parts.size) {
                2 -> (parts[0] * 60L + parts[1]) * 1000L
                3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
                else -> 0L
            }
        }

        fun handleResponsiveItem(item: JSONObject) {
            val cols = item.optJSONArray("flexColumns") ?: return
            val colTexts = ArrayList<String>()
            for (i in 0 until cols.length()) {
                val txt = extractText(cols.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
                if (txt.isNotEmpty()) colTexts += txt
            }
            val title = colTexts.firstOrNull().orEmpty()
            if (title.isEmpty()) return

            var videoId = item.optJSONObject("playlistItemData")?.optString("videoId")?.trim().orEmpty()
            if (videoId.isEmpty()) {
                videoId = item.optJSONObject("overlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                    ?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")?.trim().orEmpty()
            }
            if (videoId.isEmpty()) {
                val firstRuns = cols.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")
                    ?.optJSONArray("runs")
                videoId = firstRuns?.optJSONObject(0)
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId")?.trim().orEmpty()
            }

            val navBrowse = item.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            val browseId = navBrowse?.optString("browseId")?.trim().orEmpty()
            val pageType = navBrowse?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")?.trim().orEmpty()

            val thumb = extractThumb(item.optJSONObject("thumbnail"))
            val subTokens = colTexts.drop(1).flatMap { it.split(" • ", " · ") }.map { it.trim() }.filter { it.isNotEmpty() }
            var durationMs = 0L
            val fixedCols = item.optJSONArray("fixedColumns")
            if (fixedCols != null) {
                for (i in 0 until fixedCols.length()) {
                    val ft = extractText(fixedCols.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.optJSONObject("text"))
                    val parsed = parseDurationText(ft)
                    if (parsed > 0L) durationMs = parsed
                }
            }
            if (durationMs == 0L) {
                durationMs = subTokens.firstNotNullOfOrNull { parseDurationText(it).takeIf { d -> d > 0L } } ?: 0L
            }

            val metaTokens = subTokens.filterNot {
                parseDurationText(it) > 0L ||
                    it.equals("歌曲", ignoreCase = true) ||
                    it.equals("Song", ignoreCase = true) ||
                    it.equals("视频", ignoreCase = true) ||
                    it.equals("Video", ignoreCase = true) ||
                    it.equals("专辑", ignoreCase = true) ||
                    it.equals("Album", ignoreCase = true) ||
                    it.equals("单曲", ignoreCase = true) ||
                    it.equals("Single", ignoreCase = true) ||
                    it.equals("EP", ignoreCase = true) ||
                    it.equals("播放列表", ignoreCase = true) ||
                    it.equals("Playlist", ignoreCase = true) ||
                    it.contains("次播放") || it.contains("plays", ignoreCase = true)
            }
            val artist = metaTokens.firstOrNull().orEmpty()
            val album = metaTokens.getOrNull(1).orEmpty()

            when {
                videoId.isNotEmpty() -> {
                    if (wantType != null && wantType != "track") return
                    if (!seen.add("t:$videoId")) return
                    out += toTrackServerItem(
                        service = WebMusicService.YOUTUBE_MUSIC,
                        trackId = videoId,
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationMs,
                        coverUrl = thumb,
                        webUrl = "https://music.youtube.com/watch?v=$videoId",
                    )
                }
                browseId.isNotEmpty() && (pageType.contains("ALBUM") || browseId.startsWith("MPRE")) -> {
                    if (wantType != null && wantType != "album") return
                    if (!seen.add("a:$browseId")) return
                    out += ServerItem(
                        ratingKey = "album|$browseId",
                        type = "album",
                        title = title,
                        thumb = thumb,
                        parentTitle = artist.ifBlank { null },
                        grandparentTitle = artist.ifBlank { null },
                    )
                }
                browseId.isNotEmpty() && (pageType.contains("PLAYLIST") || browseId.startsWith("VL") || browseId.startsWith("FEmusic_liked")) -> {
                    if (wantType != null && wantType != "playlist") return
                    if (!seen.add("p:$browseId")) return
                    out += ServerItem(
                        ratingKey = "playlist|$browseId",
                        type = "playlist",
                        title = title,
                        thumb = thumb,
                        summary = metaTokens.joinToString(" · "),
                    )
                }
            }
        }

        fun handleTwoRowItem(item: JSONObject) {
            val title = extractText(item.optJSONObject("title"))
            if (title.isEmpty()) return
            val subtitle = extractText(item.optJSONObject("subtitle"))
            val thumb = extractThumb(item.optJSONObject("thumbnailRenderer"))
            val nav = item.optJSONObject("navigationEndpoint")
            val videoId = nav?.optJSONObject("watchEndpoint")?.optString("videoId")?.trim().orEmpty()
            val browse = nav?.optJSONObject("browseEndpoint")
            val browseId = browse?.optString("browseId")?.trim().orEmpty()
            val pageType = browse?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")?.trim().orEmpty()

            val subClean = subtitle.split(" • ", " · ").map { it.trim() }.filterNot {
                it.isEmpty() || it.equals("专辑", true) || it.equals("Album", true) ||
                    it.equals("单曲", true) || it.equals("Single", true) || it.equals("EP", true) ||
                    it.equals("播放列表", true) || it.equals("Playlist", true)
            }
            val artist = subClean.firstOrNull().orEmpty()

            when {
                videoId.isNotEmpty() -> {
                    if (wantType != null && wantType != "track") return
                    if (!seen.add("t:$videoId")) return
                    out += toTrackServerItem(
                        service = WebMusicService.YOUTUBE_MUSIC,
                        trackId = videoId,
                        title = title,
                        artist = artist,
                        coverUrl = thumb,
                        webUrl = "https://music.youtube.com/watch?v=$videoId",
                    )
                }
                browseId.isNotEmpty() && (pageType.contains("ALBUM") || browseId.startsWith("MPRE")) -> {
                    if (wantType != null && wantType != "album") return
                    if (!seen.add("a:$browseId")) return
                    out += ServerItem(
                        ratingKey = "album|$browseId",
                        type = "album",
                        title = title,
                        thumb = thumb,
                        parentTitle = artist.ifBlank { null },
                        grandparentTitle = artist.ifBlank { null },
                    )
                }
                browseId.isNotEmpty() && (pageType.contains("PLAYLIST") || browseId.startsWith("VL") || browseId.startsWith("FEmusic_liked")) -> {
                    if (wantType != null && wantType != "playlist") return
                    if (!seen.add("p:$browseId")) return
                    out += ServerItem(
                        ratingKey = "playlist|$browseId",
                        type = "playlist",
                        title = title,
                        thumb = thumb,
                        summary = subClean.joinToString(" · "),
                    )
                }
            }
        }

        fun walk(node: Any?, depth: Int) {
            if (node == null || depth > 22 || out.size >= 120) return
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("musicResponsiveListItemRenderer")?.let(::handleResponsiveItem)
                    node.optJSONObject("musicTwoRowItemRenderer")?.let(::handleTwoRowItem)
                    val keys = node.keys()
                    while (keys.hasNext() && out.size < 120) {
                        val k = keys.next()
                        if (k == "musicResponsiveListItemRenderer" || k == "musicTwoRowItemRenderer" || k == "trackingParams") continue
                        walk(node.opt(k), depth + 1)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        if (out.size >= 120) break
                        walk(node.opt(i), depth + 1)
                    }
                }
            }
        }
        walk(root, 0)
        return out
    }

    private suspend fun resolveYouTubeStreamParallel(
        cookies: String,
        trackId: String,
        title: String,
        artist: String,
    ): ResolvedAudioStream? {
        var videoId = trackId.trim()
        if (videoId.isEmpty() && title.isNotBlank()) {
            for (q in TrackMatchVerifier.buildSearchQueries(title, artist)) {
                val hit = TrackMatchVerifier.selectBestServerTrack(
                    candidates = searchYouTube(cookies, q),
                    wantTitle = title,
                    wantArtist = artist,
                )
                if (hit != null) {
                    videoId = hit.ratingKey
                    break
                }
            }
        }
        if (videoId.isEmpty()) return null

        val clientConfigs = listOf(
            Triple(
                "ANDROID_VR",
                YT_ANDROID_VR_UA,
                JSONObject()
                    .put("clientName", "ANDROID_VR")
                    .put("clientVersion", "1.61.48")
                    .put("deviceMake", "Oculus")
                    .put("deviceModel", "Quest 3")
                    .put("androidSdkVersion", 32)
                    .put("osName", "Android")
                    .put("osVersion", "12L")
                    .put("hl", "zh-CN")
                    .put("gl", "US"),
            ),
            Triple(
                "ANDROID_MUSIC",
                YT_ANDROID_MUSIC_UA,
                JSONObject()
                    .put("clientName", "ANDROID_MUSIC")
                    .put("clientVersion", "8.05.51")
                    .put("androidSdkVersion", 34)
                    .put("osName", "Android")
                    .put("osVersion", "14")
                    .put("hl", "zh-CN")
                    .put("gl", "US"),
            ),
            Triple(
                "IOS_MUSIC",
                YT_IOS_MUSIC_UA,
                JSONObject()
                    .put("clientName", "IOS_MUSIC")
                    .put("clientVersion", "8.05")
                    .put("deviceModel", "iPhone16,2")
                    .put("osName", "iPhone")
                    .put("osVersion", "18.3.0.22D63")
                    .put("hl", "zh-CN")
                    .put("gl", "US"),
            ),
        )

        return withTimeoutOrNull(2_600L) {
            coroutineScope {
                val winner = CompletableDeferred<ResolvedAudioStream?>()
                val remaining = AtomicInteger(clientConfigs.size)
                val jobs = clientConfigs.map { (clientName, ua, clientJson) ->
                    launch(Dispatchers.IO) {
                        val found = runCatching {
                            val payload = JSONObject()
                                .put("context", JSONObject().put("client", clientJson))
                                .put("videoId", videoId)
                                .put("contentCheckOk", true)
                                .put("racyCheckOk", true)
                            val host = if (clientName == "ANDROID_VR") "https://www.youtube.com" else "https://music.youtube.com"
                            val reqBuilder = Request.Builder()
                                .url("$host/youtubei/v1/player?prettyPrint=false")
                                .header("User-Agent", ua)
                                .header("Origin", host)
                                .header("Referer", "$host/")
                                .header("X-Origin", host)
                                .header("X-Goog-AuthUser", "0")
                                .post(payload.toString().toRequestBody(JSON_MEDIA))
                            if (cookies.isNotBlank() && clientName != "ANDROID_VR") {
                                reqBuilder.header("Cookie", cookies)
                                buildSapisidHash(cookies)?.let { reqBuilder.header("Authorization", it) }
                            }
                            val text = httpText(reqBuilder.build()) ?: return@runCatching null
                            val root = runCatching { JSONObject(text) }.getOrNull() ?: return@runCatching null
                            parseBestYouTubeAudioFormat(root, ua)
                        }.getOrNull()
                        if (found != null) {
                            winner.complete(found)
                        } else if (remaining.decrementAndGet() == 0) {
                            winner.complete(null)
                        }
                    }
                }
                try {
                    winner.await()
                } finally {
                    jobs.forEach { it.cancel() }
                }
            }
        }
    }

    internal fun parseBestYouTubeAudioFormat(root: JSONObject, ua: String = YT_ANDROID_MUSIC_UA): ResolvedAudioStream? {
        val status = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if (status.isNotEmpty() && status != "OK") return null
        val streaming = root.optJSONObject("streamingData") ?: return null
        val adaptive = streaming.optJSONArray("adaptiveFormats").objects()
        val durationSec = root.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toLongOrNull() ?: 0L

        val candidates = adaptive.filter { fmt ->
            val mime = fmt.optString("mimeType").lowercase()
            val url = fmt.optString("url").trim()
            mime.startsWith("audio/") && url.startsWith("http")
        }
        if (candidates.isEmpty()) return null

        // 音质优先级：256k Opus (774) > 256k AAC Premium (141) > 160k Opus (251) > 128k AAC (140) > 其余最高码率
        val best = candidates.maxByOrNull { fmt ->
            val itag = fmt.optInt("itag", 0)
            val br = fmt.optInt("averageBitrate", 0).takeIf { it > 0 } ?: fmt.optInt("bitrate", 0)
            val tierBonus = when (itag) {
                774 -> 5_000_000
                141 -> 4_500_000
                251 -> 3_000_000
                140 -> 2_500_000
                250 -> 1_500_000
                else -> 0
            }
            tierBonus + br
        } ?: return null

        val url = best.optString("url").trim()
        val itag = best.optInt("itag", 0)
        val brKbps = (best.optInt("averageBitrate", 0).takeIf { it > 0 } ?: best.optInt("bitrate", 0)) / 1000
        val label = when (itag) {
            774 -> "256k Opus"
            141 -> "256k AAC"
            251 -> "${brKbps.coerceAtLeast(128)}k Opus"
            140 -> "128k AAC"
            else -> if (brKbps > 0) "${brKbps}k" else "YouTube Audio"
        }
        val durMs = best.optString("approxDurationMs").toLongOrNull()
            ?: (durationSec * 1000L).takeIf { it > 0L }
            ?: 0L
        return ResolvedAudioStream(
            url = url,
            headers = mapOf(
                "User-Agent" to ua,
                "Origin" to "https://music.youtube.com",
                "Referer" to "https://music.youtube.com/",
            ),
            qualityLabel = label,
            durationMs = durMs,
        )
    }

    // =========================================================================
    // 3. 网易云音乐 (music.163.com / interface3.music.163.com)
    // =========================================================================

    private fun neteaseCookieHeader(cookies: String): String =
        if (cookies.isBlank()) "os=pc; appver=8.10.0" else "$cookies; os=pc; appver=8.10.0"

    private fun fetchNetEaseUid(cookies: String): Long? {
        val musicU = WebStreamingMusic.extractCookieValue(cookies, "MUSIC_U") ?: return null
        neteaseUidCache[musicU]?.let { return it }
        val req = Request.Builder()
            .url("https://music.163.com/api/nuser/account/get")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(FormBody.Builder().build())
            .build()
        val text = httpText(req) ?: return null
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val uid = root.optJSONObject("account")?.optLong("id", 0L)?.takeIf { it > 0L }
            ?: root.optJSONObject("profile")?.optLong("userId", 0L)?.takeIf { it > 0L }
            ?: return null
        neteaseUidCache[musicU] = uid
        return uid
    }

    private fun parseNetEaseTrackObj(s: JSONObject): ServerItem? {
        val id = s.optLong("id", 0L)
        val title = s.optString("name").trim()
        if (id <= 0L || title.isEmpty()) return null
        val artistsArr = s.optJSONArray("ar") ?: s.optJSONArray("artists")
        val artist = artistsArr.objects().mapNotNull { it.optString("name").trim().takeIf(String::isNotEmpty) }.joinToString(" / ")
        val al = s.optJSONObject("al") ?: s.optJSONObject("album")
        val album = al?.optString("name")?.trim().orEmpty()
        val cover = al?.optString("picUrl")?.trim()
            ?.takeIf { it.startsWith("http") }
            ?.replace("http://", "https://")
            ?.let { if ("?param=" in it) it else "$it?param=500y500" }
        val dur = s.optLong("dt", 0L).takeIf { it > 0L } ?: s.optLong("duration", 0L)
        return toTrackServerItem(
            service = WebMusicService.NETEASE_MUSIC,
            trackId = id.toString(),
            title = title,
            artist = artist,
            album = album,
            durationMs = dur.coerceAtLeast(0L),
            coverUrl = cover,
            webUrl = "https://music.163.com/#/song?id=$id",
        )
    }

    private fun fetchNetEasePlaylistTracks(cookies: String, playlistId: String, limit: Int = 100): List<ServerItem> {
        val body = FormBody.Builder()
            .add("id", playlistId)
            .add("n", limit.coerceIn(10, 100).toString())
            .add("s", "0")
            .build()
        val req = Request.Builder()
            .url("https://music.163.com/api/v6/playlist/detail")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(body)
            .build()
        val text = httpText(req) ?: return emptyList()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val pl = root.optJSONObject("playlist") ?: return emptyList()
        val direct = pl.optJSONArray("tracks").objects().mapNotNull(::parseNetEaseTrackObj)
        val ids = pl.optJSONArray("trackIds").objects()
            .mapNotNull { it.optLong("id", 0L).takeIf { v -> v > 0L }?.toString() }
            .take(limit)
        if (direct.size >= limit || ids.size <= direct.size) return direct.take(limit)

        val have = direct.map { it.ratingKey }.toSet()
        val missing = ids.filterNot { it in have }.take(limit - direct.size)
        if (missing.isEmpty()) return direct.take(limit)

        val cArr = JSONArray().apply { missing.forEach { id -> id.toLongOrNull()?.let { put(JSONObject().put("id", it)) } } }
        val detailReq = Request.Builder()
            .url("https://music.163.com/api/v3/song/detail")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(FormBody.Builder().add("c", cArr.toString()).build())
            .build()
        val detailText = httpText(detailReq)
        val extra = detailText?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONArray("songs").objects().mapNotNull(::parseNetEaseTrackObj)
        val byId = (direct + extra).associateBy { it.ratingKey }
        return ids.mapNotNull { byId[it] }.ifEmpty { direct }.take(limit)
    }

    private fun loadNetEasePlaylists(cookies: String): List<ServerItem> {
        val uid = fetchNetEaseUid(cookies)
        if (uid != null) {
            val req = Request.Builder()
                .url("https://music.163.com/api/user/playlist")
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://music.163.com/")
                .header("Cookie", neteaseCookieHeader(cookies))
                .post(
                    FormBody.Builder()
                        .add("uid", uid.toString())
                        .add("limit", "100")
                        .add("offset", "0")
                        .build(),
                )
                .build()
            val text = httpText(req)
            val arr = text?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONArray("playlist").objects()
            val parsed = arr.mapNotNull { pl ->
                val id = pl.optLong("id", 0L)
                val name = pl.optString("name").trim()
                if (id <= 0L || name.isEmpty()) return@mapNotNull null
                val cover = pl.optString("coverImgUrl").trim().takeIf { it.startsWith("http") }?.replace("http://", "https://")
                val count = pl.optInt("trackCount", 0).coerceAtLeast(0)
                val desc = pl.optString("description").trim().takeIf { it != "null" }.orEmpty()
                val isLiked = pl.optInt("specialType", 0) == 5 || name.contains("喜欢的音乐")
                isLiked to ServerItem(
                    ratingKey = "playlist|$id",
                    type = "playlist",
                    title = name,
                    summary = desc,
                    thumb = cover,
                    leafCount = count,
                    childCount = count,
                )
            }
            if (parsed.isNotEmpty()) {
                val likedFirst = parsed.filter { it.first }.map { it.second } + parsed.filterNot { it.first }.map { it.second }
                return likedFirst
            }
        }
        return emptyList()
    }

    private fun loadNetEaseTracks(cookies: String): List<ServerItem> {
        val playlists = loadNetEasePlaylists(cookies)
        val favId = playlists.firstOrNull()?.ratingKey?.substringAfter('|')
        if (!favId.isNullOrBlank()) {
            val liked = fetchNetEasePlaylistTracks(cookies, favId, 100)
            if (liked.isNotEmpty()) return liked
        }
        val recReq = Request.Builder()
            .url("https://music.163.com/api/v1/discovery/recommend/songs")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(FormBody.Builder().build())
            .build()
        val recText = httpText(recReq)
        val recSongs = recText?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.let { it.optJSONObject("data")?.optJSONArray("dailySongs") ?: it.optJSONArray("recommend") }
            .objects().mapNotNull(::parseNetEaseTrackObj)
        if (recSongs.isNotEmpty()) return recSongs

        return MusicDiscoverRepository.fetchNeteaseNewExpress(40).map { discoverToServerItem(WebMusicService.NETEASE_MUSIC, it) }
    }

    private fun loadNetEaseAlbums(cookies: String): List<ServerItem> {
        val subReq = Request.Builder()
            .url("https://music.163.com/api/album/sublist")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .post(FormBody.Builder().add("limit", "100").add("offset", "0").build())
            .build()
        val subText = httpText(subReq)
        val subList = subText?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONArray("data").objects().mapNotNull(::parseNetEaseAlbumObj)
        if (subList.isNotEmpty()) return subList

        val newReq = Request.Builder()
            .url("https://music.163.com/api/album/new?limit=30&offset=0")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", neteaseCookieHeader(cookies))
            .build()
        return httpText(newReq)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONArray("albums").objects().mapNotNull(::parseNetEaseAlbumObj)
    }

    private fun parseNetEaseAlbumObj(al: JSONObject): ServerItem? {
        val id = al.optLong("id", 0L)
        val name = al.optString("name").trim()
        if (id <= 0L || name.isEmpty()) return null
        val artists = al.optJSONArray("artists").objects()
            .mapNotNull { it.optString("name").trim().takeIf(String::isNotEmpty) }
            .joinToString(" / ")
            .ifBlank { al.optJSONObject("artist")?.optString("name")?.trim().orEmpty() }
        val cover = al.optString("picUrl").trim().takeIf { it.startsWith("http") }?.replace("http://", "https://")
        val size = al.optInt("size", 0).coerceAtLeast(0)
        return ServerItem(
            ratingKey = "album|$id",
            type = "album",
            title = name,
            thumb = cover,
            leafCount = size,
            childCount = size,
            parentTitle = artists.ifBlank { null },
            grandparentTitle = artists.ifBlank { null },
        )
    }

    private fun loadNetEaseChildren(cookies: String, ratingKey: String): List<ServerItem> {
        val kind = ratingKey.substringBefore('|', "")
        val id = ratingKey.substringAfter('|', ratingKey).trim()
        if (id.isEmpty()) return emptyList()
        return if (kind == "album") {
            val req = Request.Builder()
                .url("https://music.163.com/api/v1/album/$id")
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://music.163.com/")
                .header("Cookie", neteaseCookieHeader(cookies))
                .build()
            val text = httpText(req) ?: return emptyList()
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
            root.optJSONArray("songs").objects().mapNotNull(::parseNetEaseTrackObj)
        } else {
            fetchNetEasePlaylistTracks(cookies, id, 100)
        }
    }

    private fun searchNetEase(cookies: String, query: String): List<ServerItem> {
        val out = ArrayList<ServerItem>()
        fun cloudSearch(type: Int, limit: Int): JSONObject? {
            val url = "https://music.163.com/api/cloudsearch/pc".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .addQueryParameter("type", type.toString())
                .addQueryParameter("limit", limit.toString())
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://music.163.com/")
                .header("Cookie", neteaseCookieHeader(cookies))
                .build()
            val text = httpText(req) ?: return null
            return runCatching { JSONObject(text) }.getOrNull()?.optJSONObject("result")
        }
        cloudSearch(1, 25)?.optJSONArray("songs").objects().mapNotNull(::parseNetEaseTrackObj).let(out::addAll)
        cloudSearch(10, 8)?.optJSONArray("albums").objects().mapNotNull(::parseNetEaseAlbumObj).let(out::addAll)
        cloudSearch(1000, 8)?.optJSONArray("playlists").objects().mapNotNull { pl ->
            val id = pl.optLong("id", 0L)
            val name = pl.optString("name").trim()
            if (id <= 0L || name.isEmpty()) return@mapNotNull null
            val cover = pl.optString("coverImgUrl").trim().takeIf { it.startsWith("http") }?.replace("http://", "https://")
            val count = pl.optInt("trackCount", 0).coerceAtLeast(0)
            ServerItem(
                ratingKey = "playlist|$id",
                type = "playlist",
                title = name,
                thumb = cover,
                leafCount = count,
                childCount = count,
            )
        }.let(out::addAll)
        return out
    }

    private fun resolveNetEaseStream(
        cookies: String,
        trackId: String,
        title: String,
        artist: String,
    ): ResolvedAudioStream? {
        var songId = trackId.trim()
        if (songId.isEmpty() && title.isNotBlank()) {
            for (q in TrackMatchVerifier.buildSearchQueries(title, artist)) {
                val hit = TrackMatchVerifier.selectBestDiscoverTrack(
                    candidates = MusicDiscoverRepository.fetchNeteaseSearch(q, 8),
                    wantTitle = title,
                    wantArtist = artist,
                )
                val id = hit?.neteaseId.orEmpty()
                if (id.isNotEmpty()) {
                    songId = id
                    break
                }
            }
        }
        if (songId.isEmpty()) return null

        val levels = listOf(
            "lossless" to "flac",
            "exhigh" to "mp3",
            "standard" to "mp3",
        )
        for ((level, enc) in levels) {
            val req = Request.Builder()
                .url("https://interface3.music.163.com/api/song/enhance/player/url/v1")
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://music.163.com/")
                .header("Cookie", neteaseCookieHeader(cookies))
                .post(
                    FormBody.Builder()
                        .add("ids", "[$songId]")
                        .add("level", level)
                        .add("encodeType", enc)
                        .build(),
                )
                .build()
            val text = httpText(req) ?: continue
            val root = runCatching { JSONObject(text) }.getOrNull() ?: continue
            val stream = parseNetEasePlayerUrlResponse(root)
            if (stream != null) return stream
        }
        return null
    }

    internal fun parseNetEasePlayerUrlResponse(root: JSONObject): ResolvedAudioStream? {
        val item = root.optJSONArray("data")?.optJSONObject(0) ?: return null
        val url = item.optString("url").trim().takeIf { it.startsWith("http") } ?: return null
        val level = item.optString("level").trim()
        val br = item.optInt("br", 0)
        val durMs = item.optLong("time", 0L).coerceAtLeast(0L)
        val label = when {
            level.equals("lossless", true) || level.equals("hires", true) -> "无损 FLAC"
            br >= 300_000 -> "极高 320k"
            br > 0 -> "${br / 1000}k"
            else -> "网易云直连"
        }
        return ResolvedAudioStream(
            url = url.replace("http://", "https://"),
            headers = mapOf(
                "User-Agent" to BROWSER_UA,
                "Referer" to "https://music.163.com/",
            ),
            qualityLabel = label,
            durationMs = durMs,
        )
    }

    // =========================================================================
    // 4. QQ音乐 (u.y.qq.com / c.y.qq.com)
    // =========================================================================

    private fun qqGtk(cookies: String): Long {
        val rawKey = listOf("qqmusic_key", "qm_keyst", "p_skey", "skey")
            .mapNotNull { WebStreamingMusic.extractCookieValue(cookies, it) }
            .firstOrNull { it.isNotBlank() }
            ?: return 5381L
        var hash = 5381
        for (ch in rawKey) {
            hash += (hash shl 5) + ch.code
        }
        return (hash and 0x7fffffff).toLong()
    }

    private fun qqMusicuRequest(payload: JSONObject, cookies: String): JSONObject? {
        val gtk = qqGtk(cookies)
        val reqBuilder = Request.Builder()
            .url("https://u.y.qq.com/cgi-bin/musicu.fcg?g_tk=$gtk&format=json&inCharset=utf8&outCharset=utf-8")
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        if (cookies.isNotBlank()) reqBuilder.header("Cookie", cookies)
        val text = httpText(reqBuilder.build()) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun qqComm(cookies: String, ct: Int = 24, cv: Int = 0): JSONObject {
        val (uin, key) = extractQqUinAndKey(cookies)
        val tmeLoginCookie = WebStreamingMusic.extractCookieValue(cookies, "tmeLoginType")?.trim()?.toIntOrNull()
        val loginTypeCookie = WebStreamingMusic.extractCookieValue(cookies, "login_type")?.trim().orEmpty()
        val isWx = key.startsWith("W_X_", ignoreCase = true) ||
            loginTypeCookie == "2" ||
            (cookies.contains("wxuin=") && !key.startsWith("Q_H_L_", ignoreCase = true) && !cookies.contains("p_uin="))
        val effectiveLoginType = tmeLoginCookie?.takeIf { it in 1..2 } ?: if (isWx) 1 else 2
        val openid = WebStreamingMusic.extractCookieValue(cookies, "wxopenid")
            ?: WebStreamingMusic.extractCookieValue(cookies, "psrf_qqopenid")
            ?: ""
        val comm = JSONObject()
            // u.y.qq.com musicu.fcg 严格要求 comm.uin 为字符串，传整型会返回 code=500001
            .put("uin", uin)
            .put("qq", uin)
            .put("authst", key)
            .put("tmeLoginType", effectiveLoginType)
            .put("tmeAppID", "qqmusic")
            .put("g_tk", qqGtk(cookies))
            .put("format", "json")
            .put("ct", ct)
            .put("cv", cv)
        if (openid.isNotBlank()) comm.put("openid", openid)
        return comm
    }

    private fun parseQqTrackObj(s: JSONObject): ServerItem? {
        val item = MusicDiscoverRepository.parseQqSongJson(s) ?: return null
        return discoverToServerItem(WebMusicService.QQ_MUSIC, item)
    }

    private fun fetchQqProfileHomepage(cookies: String): JSONObject? {
        val (uin, _) = extractQqUinAndKey(cookies)
        if (uin == "0") return null
        val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("cid", "205360838")
            .addQueryParameter("userid", uin)
            .addQueryParameter("reqfrom", "1")
            .addQueryParameter("reqtype", "0")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://y.qq.com/")
            .header("Cookie", cookies)
            .build()
        val text = httpText(req) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()?.optJSONObject("data")
    }

    private fun fetchQqPlaylistTracks(cookies: String, disstid: String): List<ServerItem> {
        val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1")
            .addQueryParameter("json", "1")
            .addQueryParameter("utf8", "1")
            .addQueryParameter("onlysong", "0")
            .addQueryParameter("disstid", disstid)
            .addQueryParameter("format", "json")
            .build()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Referer", "https://y.qq.com/")
        if (cookies.isNotBlank()) reqBuilder.header("Cookie", cookies)
        val text = httpText(reqBuilder.build()) ?: return emptyList()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val cd = root.optJSONArray("cdlist")?.optJSONObject(0) ?: return emptyList()
        return cd.optJSONArray("songlist").objects().mapNotNull(::parseQqTrackObj).take(100)
    }

    private fun loadQqPlaylists(cookies: String): List<ServerItem> {
        val out = ArrayList<ServerItem>()
        val seen = HashSet<String>()
        val home = fetchQqProfileHomepage(cookies)
        if (home != null) {
            home.optJSONArray("mymusic").objects().forEach { mm ->
                val id = mm.optString("id").trim()
                val title = mm.optString("title").trim().ifEmpty { "我喜欢" }
                if (id.isNotEmpty() && id != "0" && seen.add(id)) {
                    out += ServerItem(
                        ratingKey = "playlist|$id",
                        type = "playlist",
                        title = title,
                        thumb = mm.optString("laypic").trim().takeIf { it.startsWith("http") },
                        leafCount = mm.optString("num0").toIntOrNull() ?: 0,
                        childCount = mm.optString("num0").toIntOrNull() ?: 0,
                    )
                }
            }
            home.optJSONObject("mydiss")?.optJSONArray("list").objects().forEach { d ->
                val id = d.optString("dissid").trim()
                val title = d.optString("title").trim()
                if (id.isNotEmpty() && title.isNotEmpty() && seen.add(id)) {
                    val count = d.optString("subtitle").filter(Char::isDigit).toIntOrNull() ?: 0
                    out += ServerItem(
                        ratingKey = "playlist|$id",
                        type = "playlist",
                        title = title,
                        thumb = d.optString("picurl").trim().takeIf { it.startsWith("http") },
                        leafCount = count,
                        childCount = count,
                    )
                }
            }
        }
        val (uin, _) = extractQqUinAndKey(cookies)
        if (uin != "0") {
            val favUrl = "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("format", "json")
                .addQueryParameter("cid", "205360956")
                .addQueryParameter("userid", uin)
                .addQueryParameter("reqtype", "3")
                .addQueryParameter("sin", "0")
                .addQueryParameter("ein", "50")
                .build()
            val favText = httpText(
                Request.Builder()
                    .url(favUrl)
                    .header("User-Agent", BROWSER_UA)
                    .header("Referer", "https://y.qq.com/")
                    .header("Cookie", cookies)
                    .build(),
            )
            favText?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.optJSONObject("data")?.optJSONArray("cdlist").objects().forEach { cd ->
                    val id = cd.optString("dissid").trim()
                    val title = cd.optString("dissname").trim()
                    if (id.isNotEmpty() && title.isNotEmpty() && seen.add(id)) {
                        val cnt = cd.optInt("songnum", 0).coerceAtLeast(0)
                        out += ServerItem(
                            ratingKey = "playlist|$id",
                            type = "playlist",
                            title = title,
                            thumb = cd.optString("logo").trim().takeIf { it.startsWith("http") },
                            leafCount = cnt,
                            childCount = cnt,
                        )
                    }
                }
        }
        return out
    }

    private fun loadQqTracks(cookies: String): List<ServerItem> {
        val playlists = loadQqPlaylists(cookies)
        val favId = playlists.firstOrNull()?.ratingKey?.substringAfter('|')
        if (!favId.isNullOrBlank() && favId != "liked") {
            val liked = fetchQqPlaylistTracks(cookies, favId)
            if (liked.isNotEmpty()) return liked
        }
        return MusicDiscoverRepository.fetchQqToplist(26, 40).map { discoverToServerItem(WebMusicService.QQ_MUSIC, it) }
    }

    private fun loadQqAlbums(cookies: String): List<ServerItem> {
        val (uin, _) = extractQqUinAndKey(cookies)
        if (uin != "0") {
            val favUrl = "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("format", "json")
                .addQueryParameter("cid", "205360956")
                .addQueryParameter("userid", uin)
                .addQueryParameter("reqtype", "1")
                .addQueryParameter("sin", "0")
                .addQueryParameter("ein", "50")
                .build()
            val favText = httpText(
                Request.Builder()
                    .url(favUrl)
                    .header("User-Agent", BROWSER_UA)
                    .header("Referer", "https://y.qq.com/")
                    .header("Cookie", cookies)
                    .build(),
            )
            val favAlbums = favText?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.optJSONObject("data")?.optJSONArray("albumlist").objects().mapNotNull { al ->
                    val mid = al.optString("albummid").trim()
                    val name = al.optString("albumname").trim()
                    if (mid.isEmpty() || name.isEmpty()) return@mapNotNull null
                    val singer = al.optString("singername").trim()
                    ServerItem(
                        ratingKey = "album|$mid",
                        type = "album",
                        title = name,
                        thumb = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg",
                        parentTitle = singer.ifBlank { null },
                        grandparentTitle = singer.ifBlank { null },
                    )
                }
            if (!favAlbums.isNullOrEmpty()) return favAlbums
        }
        return emptyList()
    }

    private fun loadQqChildren(cookies: String, ratingKey: String): List<ServerItem> {
        val kind = ratingKey.substringBefore('|', "")
        val id = ratingKey.substringAfter('|', ratingKey).trim()
        if (id.isEmpty()) return emptyList()
        if (id == "liked") return loadQqTracks(cookies)
        return if (kind == "album") {
            val payload = JSONObject()
                .put(
                    "req_0",
                    JSONObject()
                        .put("module", "music.musichallAlbum.AlbumSongList")
                        .put("method", "GetAlbumSongList")
                        .put(
                            "param",
                            JSONObject()
                                .put("albumMid", id)
                                .put("begin", 0)
                                .put("num", 100)
                                .put("order", 2),
                        ),
                )
                .put("comm", qqComm(cookies))
            val root = qqMusicuRequest(payload, cookies) ?: return emptyList()
            val list = root.optJSONObject("req_0")?.optJSONObject("data")?.optJSONArray("songList").objects()
            list.mapNotNull { entry -> parseQqTrackObj(entry.optJSONObject("songInfo") ?: entry) }
        } else {
            fetchQqPlaylistTracks(cookies, id)
        }
    }

    private fun searchQq(cookies: String, query: String): List<ServerItem> {
        val out = ArrayList<ServerItem>()
        val payload = JSONObject()
            .put(
                "songs",
                JSONObject()
                    .put("module", "music.search.SearchCgiService")
                    .put("method", "DoSearchForQQMusicDesktop")
                    .put("param", JSONObject().put("num_per_page", 25).put("page_num", 1).put("query", query).put("search_type", 0)),
            )
            .put(
                "albums",
                JSONObject()
                    .put("module", "music.search.SearchCgiService")
                    .put("method", "DoSearchForQQMusicDesktop")
                    .put("param", JSONObject().put("num_per_page", 8).put("page_num", 1).put("query", query).put("search_type", 2)),
            )
            .put(
                "playlists",
                JSONObject()
                    .put("module", "music.search.SearchCgiService")
                    .put("method", "DoSearchForQQMusicDesktop")
                    .put("param", JSONObject().put("num_per_page", 8).put("page_num", 1).put("query", query).put("search_type", 3)),
            )
            .put("comm", qqComm(cookies))
        val root = qqMusicuRequest(payload, cookies)

        root?.optJSONObject("songs")?.optJSONObject("data")?.optJSONObject("body")
            ?.optJSONObject("song")?.optJSONArray("list").objects()
            .mapNotNull(::parseQqTrackObj).let(out::addAll)

        // 当 DoSearchForQQMusicDesktop 被风控返回空列表时，自动切至 client_search_cp 获取完整 QQ 音乐曲目
        if (out.isEmpty()) {
            val cpUrl = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
                .addQueryParameter("p", "1")
                .addQueryParameter("n", "25")
                .addQueryParameter("w", query)
                .addQueryParameter("format", "json")
                .addQueryParameter("new_json", "1")
                .build()
            val cpReq = Request.Builder()
                .url(cpUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://y.qq.com/")
            if (cookies.isNotBlank()) cpReq.header("Cookie", cookies)
            val cpText = httpText(cpReq.build())
            cpText?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list").objects()
                .mapNotNull(::parseQqTrackObj).let(out::addAll)
        }

        val albumsAdded = root?.optJSONObject("albums")?.optJSONObject("data")?.optJSONObject("body")
            ?.optJSONObject("album")?.optJSONArray("list").objects()
            .mapNotNull { al ->
                val mid = al.optString("albumMID").ifBlank { al.optString("albummid") }.trim()
                val name = al.optString("albumName").ifBlank { al.optString("albumname") }.trim()
                if (mid.isEmpty() || name.isEmpty()) return@mapNotNull null
                val singer = al.optString("singerName").ifBlank { al.optString("singername") }.trim()
                ServerItem(
                    ratingKey = "album|$mid",
                    type = "album",
                    title = name,
                    thumb = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg",
                    parentTitle = singer.ifBlank { null },
                    grandparentTitle = singer.ifBlank { null },
                )
            }.orEmpty()
        out += albumsAdded

        if (albumsAdded.isEmpty()) {
            val sbUrl = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("key", query)
                .addQueryParameter("format", "json")
                .build()
            val sbText = httpText(
                Request.Builder()
                    .url(sbUrl)
                    .header("User-Agent", BROWSER_UA)
                    .header("Referer", "https://y.qq.com/")
                    .build(),
            )
            sbText?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.optJSONObject("data")?.optJSONObject("album")?.optJSONArray("itemlist").objects()
                .mapNotNull { al ->
                    val mid = al.optString("mid").trim()
                    val name = al.optString("name").trim()
                    if (mid.isEmpty() || name.isEmpty()) return@mapNotNull null
                    val singer = al.optString("singer").trim()
                    ServerItem(
                        ratingKey = "album|$mid",
                        type = "album",
                        title = name,
                        thumb = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg",
                        parentTitle = singer.ifBlank { null },
                        grandparentTitle = singer.ifBlank { null },
                    )
                }.let(out::addAll)
        }

        root?.optJSONObject("playlists")?.optJSONObject("data")?.optJSONObject("body")
            ?.optJSONObject("songlist")?.optJSONArray("list").objects()
            .mapNotNull { pl ->
                val id = pl.optString("dissid").trim()
                val name = pl.optString("dissname").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val cnt = pl.optInt("song_count", 0).coerceAtLeast(0)
                ServerItem(
                    ratingKey = "playlist|$id",
                    type = "playlist",
                    title = name,
                    thumb = pl.optString("imgurl").trim().takeIf { it.startsWith("http") },
                    leafCount = cnt,
                    childCount = cnt,
                )
            }.let(out::addAll)
        return out
    }

    private fun resolveQqStream(
        cookies: String,
        trackId: String,
        title: String,
        artist: String,
    ): ResolvedAudioStream? {
        var songMid = trackId.trim()
        if (songMid.isEmpty() && title.isNotBlank()) {
            for (q in TrackMatchVerifier.buildSearchQueries(title, artist)) {
                val hit = TrackMatchVerifier.selectBestServerTrack(
                    candidates = searchQq(cookies, q),
                    wantTitle = title,
                    wantArtist = artist,
                )
                if (hit != null) {
                    songMid = hit.ratingKey
                    break
                }
            }
        }
        if (songMid.isEmpty()) return null

        val (uin, _) = extractQqUinAndKey(cookies)
        val guid = WebStreamingMusic.extractCookieValue(cookies, "pgv_pvid")
            ?.trim()?.filter(Char::isDigit)?.take(10)?.takeIf { it.length >= 6 }
            ?: "1429839143"

        // 第 1 次探针：获取准确的 mediaMid（及普通音质默认 purl）
        val probePayload = JSONObject()
            .put(
                "req_0",
                JSONObject()
                    .put("module", "vkey.GetVkeyServer")
                    .put("method", "CgiGetVkey")
                    .put(
                        "param",
                        JSONObject()
                            .put("guid", guid)
                            .put("songmid", JSONArray().put(songMid))
                            .put("songtype", JSONArray().put(0))
                            .put("uin", uin)
                            .put("loginflag", 1)
                            .put("platform", "20"),
                    ),
            )
            .put("comm", qqComm(cookies))
        val probeRoot = qqMusicuRequest(probePayload, cookies) ?: return null
        val probeReq0 = probeRoot.optJSONObject("req_0")
        val probeData = probeReq0?.optJSONObject("data")
        val probeInfo0 = probeData?.optJSONArray("midurlinfo")?.optJSONObject(0)
        val rawFn0 = probeInfo0?.optString("filename")?.trim().orEmpty()
        val mediaMidFromFn = Regex("""^[A-Za-z0-9]{4}([A-Za-z0-9]{10,})\.[a-z0-9]+$""")
            .find(rawFn0)?.groupValues?.getOrNull(1)
        val mediaMid = probeInfo0?.optString("mid")?.trim()?.takeIf { it.isNotEmpty() }
            ?: mediaMidFromFn
            ?: songMid

        // 第 2 次批量按音质从高到低请求：FLAC 无损 > 320k MP3 > 128k MP3 > 96k M4A > OGG 192k
        val fnList = buildList {
            add("F000$mediaMid.flac")
            add("M800$mediaMid.mp3")
            add("M500$mediaMid.mp3")
            add("C400$mediaMid.m4a")
            add("O600$mediaMid.ogg")
            if (mediaMid != songMid) {
                add("M500$songMid.mp3")
                add("C400$songMid.m4a")
            }
        }
        fun buildVkeyPayload(module: String, method: String, files: List<String>, ct: Int, cv: Int): JSONObject {
            val filenames = JSONArray().apply { files.forEach(::put) }
            val mids = JSONArray().apply { repeat(files.size) { put(songMid) } }
            val types = JSONArray().apply { repeat(files.size) { put(0) } }
            return JSONObject()
                .put(
                    "req_0",
                    JSONObject()
                        .put("module", module)
                        .put("method", method)
                        .put(
                            "param",
                            JSONObject()
                                .put("guid", guid)
                                .put("filename", filenames)
                                .put("songmid", mids)
                                .put("songtype", types)
                                .put("uin", uin)
                                .put("loginflag", 1)
                                .put("platform", "20"),
                        ),
                )
                .put("comm", qqComm(cookies, ct = ct, cv = cv))
        }

        // 先尝试移动端客户端通道 (music.vkey.GetVkey.UrlGetVkey, ct=11)，对绿钻/微信登录态与无损音质兼容最好
        val mobileRoot = qqMusicuRequest(buildVkeyPayload("music.vkey.GetVkey", "UrlGetVkey", fnList, ct = 11, cv = 13020508), cookies)
        mobileRoot?.let(::parseQqVkeyResponse)?.let { return it }

        // 再尝试网页端 vkey.GetVkeyServer.CgiGetVkey (ct=24)
        val hqRoot = qqMusicuRequest(buildVkeyPayload("vkey.GetVkeyServer", "CgiGetVkey", fnList, ct = 24, cv = 0), cookies)
        hqRoot?.let(::parseQqVkeyResponse)?.let { return it }
        parseQqVkeyResponse(probeRoot)?.let { return it }

        // 兜底：若该曲目无绿钻完整直链，尝试获取官方 60s 试听流 (RS02) 以避免直接报错无法发声
        val previewFiles = buildList {
            add("RS02$mediaMid.mp3")
            if (mediaMid != songMid) add("RS02$songMid.mp3")
        }
        val previewRoot = qqMusicuRequest(buildVkeyPayload("vkey.GetVkeyServer", "CgiGetVkey", previewFiles, ct = 24, cv = 0), cookies)
        return previewRoot?.let(::parseQqVkeyResponse)
    }

    internal fun parseQqVkeyResponse(root: JSONObject): ResolvedAudioStream? {
        val data = root.optJSONObject("req_0")?.optJSONObject("data") ?: return null
        val sip = data.optJSONArray("sip")
            ?.let { arr -> (0 until arr.length()).firstNotNullOfOrNull { arr.optString(it).trim().takeIf { u -> u.startsWith("http") } } }
            ?: "http://aqqmusic.tc.qq.com/"
        val infos = data.optJSONArray("midurlinfo").objects()
        for (info in infos) {
            val purl = info.optString("purl").trim()
            if (purl.isEmpty()) continue
            val fn = info.optString("filename").trim()
            val label = when {
                fn.startsWith("F000", ignoreCase = true) || fn.endsWith(".flac", ignoreCase = true) -> "无损 FLAC"
                fn.startsWith("M800", ignoreCase = true) -> "HQ 320k"
                fn.startsWith("M500", ignoreCase = true) -> "标准 128k"
                fn.startsWith("O600", ignoreCase = true) -> "HQ OGG"
                fn.startsWith("RS02", ignoreCase = true) -> "试听版"
                else -> "QQ音乐直连"
            }
            val fullUrl = if (purl.startsWith("http")) purl else (sip.trimEnd('/') + "/" + purl.trimStart('/'))
            return ResolvedAudioStream(
                url = fullUrl,
                headers = mapOf(
                    "User-Agent" to BROWSER_UA,
                    "Referer" to "https://y.qq.com/",
                ),
                qualityLabel = label,
            )
        }
        // 非会员曲目若无完整直链但返回了 30 秒试听链接，优先用原生播放器试听（保留进度条与拖拽能力）
        for (info in infos) {
            val preview = info.optString("opi30surl").trim()
            if (preview.isEmpty()) continue
            val fullUrl = if (preview.startsWith("http")) preview else (sip.trimEnd('/') + "/" + preview.trimStart('/'))
            return ResolvedAudioStream(
                url = fullUrl,
                headers = mapOf(
                    "User-Agent" to BROWSER_UA,
                    "Referer" to "https://y.qq.com/",
                ),
                qualityLabel = "试听 30s",
            )
        }
        return null
    }
}
