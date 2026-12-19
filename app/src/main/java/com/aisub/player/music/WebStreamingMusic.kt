package com.aisub.player.music

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.aisub.player.MusicDiscoverSource
import com.aisub.player.media.MediaEntry
import com.aisub.player.meta.DiscoverItem
import com.aisub.player.meta.MusicDiscoverRepository
import com.aisub.player.meta.PlatformSource
import com.aisub.player.net.AppProxy
import com.aisub.player.remote.cloud.ServerItem
import com.aisub.player.remote.cloud.ServerProgress
import com.aisub.player.ui.AppIcons
import com.aisub.player.ui.LocalTv
import com.aisub.player.ui.Orange
import com.aisub.player.ui.WebMusicServiceIcon
import com.aisub.player.ui.tvFocusRing
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * 安卓端流媒体音乐（Apple Music / Spotify / YouTube Music / 网易云音乐 / QQ音乐）应用内登录与多引擎播放调度器：
 * - Spotify 优先采用官方客户端联动（`Client ID` + OAuth PKCE + `SpotifyAppRemote` 本机高音质/无损发声），
 *   不可用时自动无缝回退至内置隐形 Widevine DRM 网页播放引擎；
 * - Apple Music 采用 `media-user-token` 直连 `amp-api.music.apple.com` + 内置 Widevine DRM 播放引擎；
 * - YouTube Music / 网易云音乐 / QQ音乐 优先通过 [DirectMusicServiceApi] 原生直连个人曲库并解析高音质音频流
 *   （256k AAC/Opus、VIP/绿钻无损 FLAC / 320k）交给原生 Media3 ExoPlayer 秒播，受限时自动无缝回退内置网页播放；
 * - 实时播放进度、封面、切歌与个人曲库统一桥接至应用原生「音乐」播放界面（MusicView）。
 */
object WebStreamingMusic {
    const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val AUTH_PREFS = "web_music_auth"
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val prewarmScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    data class PlaybackSnapshot(
        val service: WebMusicService,
        val playSeq: Long = 0L,
        val switching: Boolean = false,
        val playing: Boolean = false,
        val buffering: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val coverUrl: String? = null,
        val ended: Boolean = false,
        val error: String? = null,
        val trackIdentityVerified: Boolean = false,
    )

    data class FavoriteSyncResult(
        val attempted: Boolean = false,
        val synced: Boolean = false,
        val sourceLabel: String = "",
        val message: String? = null,
    )

    internal data class ResolvedStreamingTrack(
        val service: WebMusicService,
        val trackId: String,
    )

    private val _loggedIn = MutableStateFlow<Set<WebMusicService>>(emptySet())
    val loggedInServices: StateFlow<Set<WebMusicService>> = _loggedIn.asStateFlow()

    private val engines = ConcurrentHashMap<WebMusicService, ServiceWebEngine>()
    private val pendingRpc = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val containerChildrenCache = ConcurrentHashMap<String, List<ServerItem>>()
    private val mergedDiscoverSearchCache = ConcurrentHashMap<String, List<DiscoverItem>>()
    private val resolvedTrackByUri = ConcurrentHashMap<String, ResolvedStreamingTrack>()
    private val syncHttp by lazy {
        AppProxy.builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    internal var activePlaySeq: Long = 0L

    @Volatile
    private var snapshotListener: ((PlaybackSnapshot) -> Unit)? = null

    val isSupportedOnPlatform: Boolean = true

    fun setSnapshotListener(listener: ((PlaybackSnapshot) -> Unit)?) {
        snapshotListener = listener
    }

    fun isWebSpotifyLoggedIn(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        val spotifyOpenCookies = runCatching { cm?.getCookie("https://open.spotify.com").orEmpty() }.getOrDefault("")
        val spotifyAcctCookies = runCatching { cm?.getCookie("https://accounts.spotify.com").orEmpty() }.getOrDefault("")
        val allSpotifyCookies = "$spotifyOpenCookies; $spotifyAcctCookies"
        return allSpotifyCookies.contains("sp_dc=") ||
            (prefs.getBoolean("logged_SPOTIFY", false) && spotifyOpenCookies.isNotBlank())
    }

    private fun isDirectService(service: WebMusicService): Boolean = when (service) {
        WebMusicService.YOUTUBE_MUSIC,
        WebMusicService.NETEASE_MUSIC,
        WebMusicService.QQ_MUSIC,
        -> true
        else -> false
    }

    fun refreshAuthState(context: Context): Set<WebMusicService> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        val active = HashSet<WebMusicService>()

        val webSpotify = isWebSpotifyLoggedIn(app)
        val remoteSpotify = SpotifyAppRemoteBridge.isReadyAsLoggedIn(app)
        if (webSpotify) {
            prefs.edit().putBoolean("logged_SPOTIFY", true).apply()
        } else {
            prefs.edit().putBoolean("logged_SPOTIFY", false).apply()
        }
        if (webSpotify || remoteSpotify) {
            active += WebMusicService.SPOTIFY
        }

        val appleCookies = runCatching { cm?.getCookie("https://music.apple.com").orEmpty() }.getOrDefault("")
        if (appleCookies.contains("media-user-token=") ||
            appleCookies.contains("music-user-token=") ||
            prefs.getBoolean("logged_APPLE_MUSIC", false)
        ) {
            active += WebMusicService.APPLE_MUSIC
        }

        val ytCookies = listOf("https://music.youtube.com", "https://youtube.com")
            .joinToString("; ") { u -> runCatching { cm?.getCookie(u).orEmpty() }.getOrDefault("") }
        if (ytCookies.contains("SAPISID=") ||
            ytCookies.contains("__Secure-3PAPISID=") ||
            prefs.getBoolean("logged_YOUTUBE_MUSIC", false)
        ) {
            active += WebMusicService.YOUTUBE_MUSIC
        }

        val neteaseCookies = runCatching { cm?.getCookie("https://music.163.com").orEmpty() }.getOrDefault("")
        if (neteaseCookies.contains("MUSIC_U=") ||
            prefs.getBoolean("logged_NETEASE_MUSIC", false)
        ) {
            active += WebMusicService.NETEASE_MUSIC
        }

        val qqCookies = listOf("https://y.qq.com", "https://qq.com")
            .joinToString("; ") { u -> runCatching { cm?.getCookie(u).orEmpty() }.getOrDefault("") }
        if (qqCookies.contains("qqmusic_key=") ||
            qqCookies.contains("qm_keyst=") ||
            prefs.getBoolean("logged_QQ_MUSIC", false)
        ) {
            active += WebMusicService.QQ_MUSIC
        }

        _loggedIn.value = active
        return active
    }

    fun isLoggedIn(context: Context, service: WebMusicService): Boolean =
        service in refreshAuthState(context)

    fun serviceStatusSubtitle(context: Context, service: WebMusicService, logged: Boolean): String {
        return when (service) {
            WebMusicService.SPOTIFY -> {
                val st = SpotifyAppRemoteBridge.refreshStatus(context)
                val webLogged = isWebSpotifyLoggedIn(context)
                when {
                    st.canAttemptRemotePlayback && webLogged -> "已登录 · 官方客户端联动（异常时自动网页兜底）"
                    st.canAttemptRemotePlayback -> "已启用官方客户端联动 · 本机 Spotify 高音质发声"
                    st.hasOAuthToken && !st.spotifyAppInstalled && webLogged -> "已登录 · 未装官方App，已自动回退网页播放"
                    logged -> "已登录 · 网页播放（可配置 Client ID 启用高音质）"
                    else -> "支持官方客户端联动 (高音质) 与网页直连"
                }
            }
            WebMusicService.APPLE_MUSIC ->
                if (logged) "已登录 · 应用内直接播放与同步歌词" else "点击登录账号 · 应用内直接播放"
            WebMusicService.YOUTUBE_MUSIC ->
                if (logged) "已登录 · 原生直连播放（最高 256k AAC/Opus）" else "点击登录 Google 账号 · 原生直连播放"
            WebMusicService.NETEASE_MUSIC ->
                if (logged) "已登录 · 原生直连播放（支持 VIP 无损 FLAC / 320k）" else "点击登录网易云账号 · 应用内直接播放"
            WebMusicService.QQ_MUSIC ->
                if (logged) "已登录 · 原生直连播放（支持绿钻无损 FLAC / 320k）" else "点击登录 QQ/微信账号 · 应用内直接播放"
        }
    }

    fun hasHighQualityConfigOption(service: WebMusicService): Boolean =
        service == WebMusicService.SPOTIFY

    fun highQualityConfigBadgeText(context: Context, service: WebMusicService): String {
        if (service != WebMusicService.SPOTIFY) return ""
        val st = SpotifyAppRemoteBridge.refreshStatus(context)
        return when {
            st.canAttemptRemotePlayback -> "官方客户端联动已启用 · 点击管理 Client ID / 兜底登录"
            st.isConfigured && !st.spotifyAppInstalled -> "已保存 Client ID · 未装官方App，当前自动使用网页播放"
            else -> "配置 Client ID 启用官方客户端联动（极高 / 无损音质）"
        }
    }

    fun markLoggedIn(context: Context, service: WebMusicService, loggedIn: Boolean) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        if (service == WebMusicService.SPOTIFY) {
            // 仅在确实持有网页 Cookie 时标记网页登录态，纯官方客户端联动登录由 SpotifyAppRemoteBridge 独立维护
            if (!loggedIn || isWebSpotifyLoggedIn(app)) {
                prefs.edit().putBoolean("logged_SPOTIFY", loggedIn).apply()
            }
        } else {
            prefs.edit().putBoolean("logged_${service.name}", loggedIn).apply()
        }
        runCatching { CookieManager.getInstance().flush() }
        if (service == WebMusicService.YOUTUBE_MUSIC) {
            DirectMusicServiceApi.resetYouTubeDirectCircuit()
        }
        if (loggedIn) {
            // 重建后台引擎以确保立即携带最新登录 Cookie 初始化令牌与曲库
            mainHandler.post { engines.remove(service)?.destroy() }
        }
        refreshAuthState(app)
    }

    fun logout(context: Context, service: WebMusicService) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putBoolean("logged_${service.name}", false)
            if (service == WebMusicService.APPLE_MUSIC) remove("apple_storefront")
        }.apply()
        if (service == WebMusicService.SPOTIFY) {
            SpotifyAppRemoteBridge.logoutAll(app)
        } else if (service == WebMusicService.YOUTUBE_MUSIC) {
            DirectMusicServiceApi.resetYouTubeDirectCircuit()
        }
        NativeDirectAudioPlayer.pauseIfActive(onlyService = service)
        mainHandler.post {
            engines.remove(service)?.destroy()
            val cm = runCatching { CookieManager.getInstance() }.getOrNull()
            if (cm != null) {
                val domains = when (service) {
                    WebMusicService.APPLE_MUSIC -> listOf(
                        "https://music.apple.com",
                        "https://authorize.music.apple.com",
                        "https://idmsa.apple.com",
                        "https://appleid.apple.com",
                    )
                    WebMusicService.SPOTIFY -> listOf(
                        "https://open.spotify.com",
                        "https://accounts.spotify.com",
                        "https://spotify.com",
                    )
                    WebMusicService.YOUTUBE_MUSIC -> listOf(
                        "https://music.youtube.com",
                        "https://youtube.com",
                        "https://www.youtube.com",
                        "https://accounts.google.com",
                    )
                    WebMusicService.NETEASE_MUSIC -> listOf(
                        "https://music.163.com",
                        "https://interface3.music.163.com",
                        "https://163.com",
                    )
                    WebMusicService.QQ_MUSIC -> listOf(
                        "https://y.qq.com",
                        "https://c.y.qq.com",
                        "https://u.y.qq.com",
                        "https://qq.com",
                    )
                }
                for (d in domains) {
                    val raw = cm.getCookie(d).orEmpty()
                    raw.split(';').forEach { pair ->
                        val name = pair.substringBefore('=').trim()
                        if (name.isNotEmpty()) {
                            cm.setCookie(d, "$name=; Max-Age=0; Path=/")
                            val host = Uri.parse(d).host.orEmpty()
                            val baseDomain = host.substringAfter('.', host)
                            cm.setCookie(d, "$name=; Max-Age=0; Domain=.$baseDomain; Path=/")
                        }
                    }
                }
                cm.flush()
            }
            refreshAuthState(app)
        }
    }

    fun isStreamingUri(uri: String?): Boolean = WebMusicService.fromUri(uri) != null

    /** 构建供 MainViewModel.play 直接播放的流媒体 MediaEntry，并注册歌名/歌手/专辑/封面至 ServerProgress。 */
    fun buildTrackEntry(
        service: WebMusicService,
        trackId: String?,
        title: String,
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L,
        coverUrl: String? = null,
        webUrl: String? = null,
    ): MediaEntry {
        val cleanId = trackId?.trim().orEmpty()
        val uri = buildString {
            append(service.uriScheme).append("://")
            if (cleanId.isNotEmpty()) {
                append("track/").append(encodeParam(cleanId))
            } else {
                append("search")
            }
            val params = ArrayList<String>()
            if (title.isNotBlank()) params += "title=${encodeParam(title)}"
            if (artist.isNotBlank()) params += "artist=${encodeParam(artist)}"
            if (album.isNotBlank()) params += "album=${encodeParam(album)}"
            if (!webUrl.isNullOrBlank()) params += "url=${encodeParam(webUrl)}"
            if (params.isNotEmpty()) {
                append('?').append(params.joinToString("&"))
            }
        }
        val subtitle = listOfNotNull(artist.takeIf { it.isNotBlank() }, album.takeIf { it.isNotBlank() })
            .joinToString(" - ")
            .ifBlank { service.label }
        ServerProgress.register(
            uri,
            ServerProgress.Entry(
                serverId = "web:${service.name}",
                ratingKey = cleanId.ifEmpty { "$title|$artist" },
                durationMs = durationMs,
                viewOffsetMs = 0L,
                title = title.ifBlank { service.label },
                artist = artist.takeIf { it.isNotBlank() },
                album = album.takeIf { it.isNotBlank() },
                coverUrl = coverUrl,
            ),
        )
        return MediaEntry(
            uri = uri,
            title = "${title.ifBlank { "未知歌曲" }.replace('/', '_')}.mp3",
            folder = subtitle,
            durationMs = durationMs,
            isVideo = false,
        )
    }

    /** 将发现页歌曲转换为指定流媒体服务的应用内直连 MediaEntry。 */
    fun buildEntryFromDiscoverItem(service: WebMusicService, item: DiscoverItem): MediaEntry {
        val directId: String? = when (service) {
            WebMusicService.APPLE_MUSIC -> extractAppleSongId(item)
            WebMusicService.SPOTIFY -> extractSpotifyTrackId(item)
            WebMusicService.YOUTUBE_MUSIC -> extractYouTubeVideoId(item)
            WebMusicService.NETEASE_MUSIC -> extractNetEaseSongId(item)
            WebMusicService.QQ_MUSIC -> extractQqSongMid(item)
        }
        val directUrl: String? = when (service) {
            WebMusicService.APPLE_MUSIC -> item.appleUrl
            WebMusicService.SPOTIFY -> item.platforms.firstOrNull { it.name.equals("Spotify", ignoreCase = true) }?.url
            WebMusicService.YOUTUBE_MUSIC -> item.platforms.firstOrNull { it.name.contains("YouTube", ignoreCase = true) }?.url
                ?: directId?.let { "https://music.youtube.com/watch?v=$it" }
            WebMusicService.NETEASE_MUSIC -> item.platforms.firstOrNull {
                it.name.contains("网易") || it.name.contains("NetEase", ignoreCase = true)
            }?.url ?: directId?.let { "https://music.163.com/#/song?id=$it" }
            WebMusicService.QQ_MUSIC -> item.platforms.firstOrNull { it.name.contains("QQ", ignoreCase = true) }?.url
                ?: directId?.let { "https://y.qq.com/n/ryqq/songDetail/$it" }
        }
        return buildTrackEntry(
            service = service,
            trackId = directId,
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.durationMs,
            coverUrl = item.posterUrl ?: item.backdropUrl,
            webUrl = directUrl,
        )
    }

    /**
     * 将发现页榜单/列表批量转换为指定流媒体服务的可连续播放队列，并返回 (队列, 起始播放下标)。
     */
    fun buildQueueFromDiscoverItems(
        service: WebMusicService,
        currentItem: DiscoverItem,
        queueItems: List<DiscoverItem>,
        preferredIndex: Int = 0,
    ): Pair<List<MediaEntry>, Int> {
        if (queueItems.isEmpty()) {
            return listOf(buildEntryFromDiscoverItem(service, currentItem)) to 0
        }
        val matchedIndex = queueItems.indices
            .firstOrNull { it == preferredIndex && queueItems[it].id == currentItem.id }
            ?: queueItems.indexOfFirst { it.id == currentItem.id }.takeIf { it >= 0 }
            ?: preferredIndex.coerceIn(queueItems.indices)
        val entries = queueItems.mapIndexed { i, q ->
            val src = if (i == matchedIndex) currentItem else q
            val itemService = if (i == matchedIndex) {
                service
            } else {
                SmartMusicSourceResolver.exclusiveServiceOf(src)
                    ?.takeIf { it in _loggedIn.value }
                    ?: service
            }
            buildEntryFromDiscoverItem(itemService, src)
        }
        return entries to matchedIndex
    }

    internal fun extractAppleSongId(item: DiscoverItem): String? {
        if (item.id.startsWith("apple:") || item.id.startsWith("itunes:")) {
            val raw = item.id.substringAfter(':').trim()
            if (raw.all(Char::isDigit) && raw.isNotEmpty()) return raw
        }
        val url = item.appleUrl?.trim().orEmpty()
        if (url.isNotEmpty()) {
            val parsed = runCatching { Uri.parse(url) }.getOrNull()
            val iParam = parsed?.getQueryParameter("i")?.trim()
            if (!iParam.isNullOrEmpty() && iParam.all(Char::isDigit)) return iParam
            val segs = parsed?.pathSegments.orEmpty()
            if (segs.contains("song")) {
                val last = segs.lastOrNull()?.trim().orEmpty()
                if (last.all(Char::isDigit) && last.isNotEmpty()) return last
            }
        }
        return null
    }

    internal fun extractSpotifyTrackId(item: DiscoverItem): String? {
        if (item.id.startsWith("spotify:")) {
            val raw = item.id.substringAfterLast(':').trim()
            if (raw.isNotEmpty()) return raw
        }
        val url = item.platforms.firstOrNull { it.name.equals("Spotify", ignoreCase = true) }?.url.orEmpty()
        if (url.contains("open.spotify.com/track/")) {
            return url.substringAfter("open.spotify.com/track/").substringBefore('?').substringBefore('/').trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    internal fun extractYouTubeVideoId(item: DiscoverItem): String? {
        if (item.id.startsWith("yt:") || item.id.startsWith("youtube:") || item.id.startsWith("ytmusic:")) {
            val raw = item.id.substringAfter(':').trim()
            if (raw.isNotEmpty()) return raw
        }
        val url = item.platforms.firstOrNull { it.name.contains("YouTube", ignoreCase = true) }?.url.orEmpty()
        if (url.isNotEmpty()) {
            val v = runCatching { Uri.parse(url).getQueryParameter("v") }.getOrNull()?.trim()
            if (!v.isNullOrEmpty()) return v
            if (url.contains("youtu.be/")) {
                return url.substringAfter("youtu.be/").substringBefore('?').substringBefore('/').trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    internal fun extractNetEaseSongId(item: DiscoverItem): String? {
        item.neteaseId?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let { return it }
        if (item.id.startsWith("netease:")) {
            val raw = item.id.substringAfter(':').trim()
            if (raw.isNotEmpty() && raw.all(Char::isDigit)) return raw
        }
        val url = item.platforms.firstOrNull {
            it.name.contains("网易") || it.name.contains("NetEase", ignoreCase = true)
        }?.url.orEmpty()
        if (url.contains("id=")) {
            val raw = url.substringAfter("id=").substringBefore('&').trim()
            if (raw.isNotEmpty() && raw.all(Char::isDigit)) return raw
        }
        return null
    }

    internal fun extractQqSongMid(item: DiscoverItem): String? {
        if (item.id.startsWith("qq:")) {
            val raw = item.id.substringAfter(':').trim()
            if (raw.isNotEmpty()) return raw
        }
        val url = item.platforms.firstOrNull { it.name.contains("QQ", ignoreCase = true) }?.url.orEmpty()
        if (url.contains("songDetail/")) {
            return url.substringAfter("songDetail/").substringBefore('?').substringBefore('/').trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun encodeParam(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun decodeParam(s: String?): String =
        if (s.isNullOrEmpty()) "" else runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    internal fun extractCookieValue(rawCookies: String, cookieName: String): String? {
        if (rawCookies.isBlank()) return null
        for (part in rawCookies.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val k = trimmed.substring(0, eq).trim()
            if (k.equals(cookieName, ignoreCase = true)) {
                val rawVal = trimmed.substring(eq + 1).trim().trim('"')
                if (rawVal.isEmpty()) continue
                return if ('%' in rawVal) {
                    runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                } else {
                    rawVal
                }
            }
        }
        return null
    }

    // ---------------- 个人曲库浏览与目录搜索（供「音乐 → 乐库」调用） ----------------

    suspend fun loadLibraryTracks(context: Context, service: WebMusicService): List<ServerItem> {
        if (isDirectService(service)) {
            val direct = runCatching { DirectMusicServiceApi.loadTracks(service) }.getOrDefault(emptyList())
            if (direct.isNotEmpty()) return direct
        } else if (service == WebMusicService.SPOTIFY) {
            val canRemote = SpotifyAppRemoteBridge.refreshStatus(context).canAttemptRemotePlayback
            val oauthTracks = withTimeoutOrNull(if (canRemote) 4_500L else 10_000L) {
                runCatching { SpotifyAppRemoteBridge.loadTracksViaOAuth(context) }.getOrDefault(emptyList())
            }.orEmpty()
            if (oauthTracks.isNotEmpty()) return oauthTracks
            if (canRemote) {
                val likedViaRemote = runCatching {
                    SpotifyAppRemoteBridge.loadChildrenViaRemote(
                        context,
                        ServerItem(ratingKey = "playlist|liked", type = "playlist", title = "已点赞的歌曲"),
                    ).filter { it.type == "track" }
                }.getOrDefault(emptyList())
                if (likedViaRemote.isNotEmpty()) return likedViaRemote
                val recTracks = runCatching {
                    SpotifyAppRemoteBridge.loadRecommendedViaRemote(context).filter { it.type == "track" }
                }.getOrDefault(emptyList())
                if (recTracks.isNotEmpty()) return recTracks
            }
            if (isWebSpotifyLoggedIn(context)) {
                val engine = ensureEngine(context, service)
                val raw = engine.callRpc("loadTracks", JSONObject(), timeoutMs = 15_000L)
                val parsed = parseServerItemsJson(service, raw)
                if (parsed.isNotEmpty()) return parsed
            }
        } else {
            val engine = ensureEngine(context, service)
            val raw = engine.callRpc("loadTracks", JSONObject(), timeoutMs = 22_000L)
            val parsed = parseServerItemsJson(service, raw)
            if (parsed.isNotEmpty()) return parsed
        }
        // 新账号或暂未收藏单曲时，自动兜底加载精选热门单曲列表（点击直接通过当前流媒体服务播放）
        return withContext(Dispatchers.IO) {
            val primaryStore = if (service == WebMusicService.APPLE_MUSIC ||
                service == WebMusicService.SPOTIFY ||
                service == WebMusicService.YOUTUBE_MUSIC
            ) MusicDiscoverRepository.APPLE_DEFAULT_COUNTRY else "cn"
            MusicDiscoverRepository.fetchAppleMostPlayed(primaryStore, 40)
                .ifEmpty { MusicDiscoverRepository.fetchItunesTopSongsRss(primaryStore, 40) }
                .ifEmpty { MusicDiscoverRepository.fetchAppleMostPlayed("us", 40) }
                .map { discoverToServerItem(service, it) }
        }
    }

    suspend fun loadLibraryAlbums(context: Context, service: WebMusicService): List<ServerItem> {
        if (isDirectService(service)) {
            return runCatching { DirectMusicServiceApi.loadAlbums(service) }.getOrDefault(emptyList())
        }
        if (service == WebMusicService.SPOTIFY) {
            val canRemote = SpotifyAppRemoteBridge.refreshStatus(context).canAttemptRemotePlayback
            val oauthAlbums = withTimeoutOrNull(if (canRemote) 4_500L else 10_000L) {
                runCatching { SpotifyAppRemoteBridge.loadAlbumsViaOAuth(context) }.getOrDefault(emptyList())
            }.orEmpty()
            if (oauthAlbums.isNotEmpty()) return oauthAlbums
            if (canRemote) {
                val recAlbums = runCatching {
                    SpotifyAppRemoteBridge.loadRecommendedViaRemote(context).filter { it.type == "album" }
                }.getOrDefault(emptyList())
                if (recAlbums.isNotEmpty()) return recAlbums
            }
            if (isWebSpotifyLoggedIn(context)) {
                val engine = ensureEngine(context, service)
                val raw = engine.callRpc("loadAlbums", JSONObject(), timeoutMs = 15_000L)
                val parsed = parseServerItemsJson(service, raw)
                if (parsed.isNotEmpty()) return parsed
            }
            return emptyList()
        }
        val engine = ensureEngine(context, service)
        val raw = engine.callRpc("loadAlbums", JSONObject(), timeoutMs = 20_000L)
        return parseServerItemsJson(service, raw)
    }

    internal fun pinLikedPlaylistAtTop(service: WebMusicService, playlists: List<ServerItem>): List<ServerItem> {
        val likedIdx = playlists.indexOfFirst { p ->
            val rk = p.ratingKey.lowercase()
            val t = p.title.trim()
            rk == "playlist|liked" ||
                rk.contains("femusic_liked_videos") ||
                rk.endsWith("|vllm") ||
                rk.endsWith("|lm") ||
                t.contains("已点赞") ||
                t.contains("赞过") ||
                t.contains("我喜欢") ||
                t.contains("喜欢的音乐") ||
                t.contains("喜爱歌曲") ||
                t.equals("Liked Songs", ignoreCase = true) ||
                t.equals("Liked Music", ignoreCase = true) ||
                t.equals("Favorite Songs", ignoreCase = true)
        }
        if (likedIdx >= 0) {
            return if (likedIdx == 0) playlists else listOf(playlists[likedIdx]) + playlists.filterIndexed { i, _ -> i != likedIdx }
        }
        val pinned = ServerItem(
            ratingKey = "playlist|liked",
            type = "playlist",
            title = "已点赞的歌曲",
            summary = "${service.label} 红心 / 点赞收藏歌曲",
        )
        return listOf(pinned) + playlists
    }

    suspend fun loadLibraryPlaylists(context: Context, service: WebMusicService): List<ServerItem> {
        val rawList: List<ServerItem> = when {
            isDirectService(service) ->
                runCatching { DirectMusicServiceApi.loadPlaylists(service) }.getOrDefault(emptyList())
            service == WebMusicService.SPOTIFY -> {
                val canRemote = SpotifyAppRemoteBridge.refreshStatus(context).canAttemptRemotePlayback
                val oauthPlaylists = withTimeoutOrNull(if (canRemote) 4_500L else 10_000L) {
                    runCatching { SpotifyAppRemoteBridge.loadPlaylistsViaOAuth(context) }.getOrDefault(emptyList())
                }.orEmpty()
                if (oauthPlaylists.isNotEmpty()) {
                    oauthPlaylists
                } else {
                    val remotePlaylists = if (canRemote) {
                        runCatching {
                            SpotifyAppRemoteBridge.loadRecommendedViaRemote(context).filter { it.type == "playlist" }
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                    if (remotePlaylists.isNotEmpty()) {
                        remotePlaylists
                    } else if (isWebSpotifyLoggedIn(context)) {
                        val engine = ensureEngine(context, service)
                        val raw = engine.callRpc("loadPlaylists", JSONObject(), timeoutMs = 15_000L)
                        parseServerItemsJson(service, raw)
                    } else {
                        emptyList()
                    }
                }
            }
            else -> {
                val engine = ensureEngine(context, service)
                val raw = engine.callRpc("loadPlaylists", JSONObject(), timeoutMs = 20_000L)
                parseServerItemsJson(service, raw)
            }
        }
        return pinLikedPlaylistAtTop(service, rawList)
    }

    suspend fun loadContainerChildren(context: Context, service: WebMusicService, container: ServerItem): List<ServerItem> {
        if (container.ratingKey == "playlist|liked") {
            return loadLibraryTracks(context, service)
        }
        val cacheKey = "${service.name}|${container.ratingKey}"
        if (isDirectService(service)) {
            return runCatching { DirectMusicServiceApi.loadContainerChildren(service, container) }.getOrDefault(emptyList())
                .also { if (it.isNotEmpty()) containerChildrenCache[cacheKey] = it }
        }
        if (service == WebMusicService.SPOTIFY) {
            val canRemote = SpotifyAppRemoteBridge.refreshStatus(context).canAttemptRemotePlayback
            if (canRemote) {
                // OAuth 网页接口与本机官方客户端 ContentApi IPC 并行请求：
                // 代理畅通时优先采用 OAuth 完整元数据，无代理/接口受限时立即回退本机官方客户端 IPC 秒开歌单
                val resolved = coroutineScope {
                    val oauthJob = async {
                        runCatching { SpotifyAppRemoteBridge.loadChildrenViaOAuth(context, container) }.getOrDefault(emptyList())
                    }
                    val remoteJob = async {
                        runCatching { SpotifyAppRemoteBridge.loadChildrenViaRemote(context, container) }.getOrDefault(emptyList())
                    }
                    val fastOauth = withTimeoutOrNull(3_500L) { oauthJob.await() }
                    if (!fastOauth.isNullOrEmpty()) {
                        remoteJob.cancel()
                        return@coroutineScope fastOauth
                    }
                    val fromRemote = remoteJob.await()
                    if (fromRemote.isNotEmpty()) {
                        oauthJob.cancel()
                        return@coroutineScope fromRemote
                    }
                    val lateOauth = withTimeoutOrNull(4_000L) { oauthJob.await() }.orEmpty()
                    if (lateOauth.isNotEmpty()) return@coroutineScope lateOauth
                    emptyList()
                }
                if (resolved.isNotEmpty()) {
                    containerChildrenCache[cacheKey] = resolved
                    return resolved
                }
                if (!isWebSpotifyLoggedIn(context)) {
                    return containerChildrenCache[cacheKey].orEmpty()
                }
            } else {
                val oauthChildren = runCatching { SpotifyAppRemoteBridge.loadChildrenViaOAuth(context, container) }.getOrDefault(emptyList())
                if (oauthChildren.isNotEmpty()) {
                    containerChildrenCache[cacheKey] = oauthChildren
                    return oauthChildren
                }
                if (!isWebSpotifyLoggedIn(context)) {
                    return containerChildrenCache[cacheKey].orEmpty()
                }
            }
        }
        val engine = ensureEngine(context, service)
        val args = JSONObject()
            .put("ratingKey", container.ratingKey)
            .put("type", container.type)
        val raw = engine.callRpc("loadChildren", args, timeoutMs = 15_000L)
        val parsed = parseServerItemsJson(service, raw)
        if (parsed.isNotEmpty()) {
            containerChildrenCache[cacheKey] = parsed
            return parsed
        }
        return containerChildrenCache[cacheKey].orEmpty()
    }

    suspend fun searchMusic(context: Context, service: WebMusicService, query: String): List<ServerItem> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (isDirectService(service)) {
            val direct = runCatching { DirectMusicServiceApi.search(service, q) }.getOrDefault(emptyList())
            if (direct.isNotEmpty()) return direct
        } else {
            if (service == WebMusicService.SPOTIFY) {
                val oauthHits = runCatching { SpotifyAppRemoteBridge.searchViaOAuth(context, q) }.getOrDefault(emptyList())
                if (oauthHits.isNotEmpty()) return oauthHits
            }
            val engine = ensureEngine(context, service)
            val raw = engine.callRpc("search", JSONObject().put("query", q), timeoutMs = 16_000L)
            val parsed = parseServerItemsJson(service, raw)
            if (parsed.isNotEmpty()) return parsed
        }
        return withContext(Dispatchers.IO) {
            MusicDiscoverRepository.fetchItunesSearch(q, 25).map { discoverToServerItem(service, it) }
        }
    }

    private fun discoverSearchCacheKey(
        query: String,
        sourcePref: MusicDiscoverSource,
        loggedIn: Set<WebMusicService>,
    ): String {
        val loggedTag = loggedIn.map { it.name }.sorted().joinToString(",")
        return "${sourcePref.name}|$loggedTag|${query.trim().lowercase()}"
    }

    fun peekDiscoverSearchMerged(
        query: String,
        sourcePref: MusicDiscoverSource,
        loggedIn: Set<WebMusicService> = _loggedIn.value,
    ): List<DiscoverItem>? {
        val q = query.trim()
        if (q.isEmpty()) return null
        return mergedDiscoverSearchCache[discoverSearchCacheKey(q, sourcePref, loggedIn)]
    }

    /**
     * 发现页全源融合搜索：
     * 并行查询榜单目录（Apple Music / 网易云 / QQ）与所有已登录流媒体（Spotify / YouTube Music / 网易云 / QQ），
     * 合并去重并保留跨平台直达链接；即使首选目录（如 Apple Music）没有该曲目，只要任一已登录音源有即可展示并直连播放。
     */
    suspend fun searchDiscoverMerged(
        context: Context,
        query: String,
        sourcePref: MusicDiscoverSource = MusicDiscoverSource.AUTO,
        limit: Int = 40,
    ): List<DiscoverItem> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val loggedIn = refreshAuthState(context)
        val cacheKey = discoverSearchCacheKey(q, sourcePref, loggedIn)
        mergedDiscoverSearchCache[cacheKey]?.let { return it }

        val active = MusicSourceStore.active(context).webService
        val extraServices = buildList {
            val ordered = listOf(
                WebMusicService.SPOTIFY,
                WebMusicService.YOUTUBE_MUSIC,
                WebMusicService.NETEASE_MUSIC,
                WebMusicService.QQ_MUSIC,
            )
            if (active != null && active in ordered && active in loggedIn) {
                add(active)
            }
            ordered.forEach { svc ->
                if (svc in loggedIn && svc !in this) add(svc)
            }
        }

        val (catalogHits, streamingGroups) = coroutineScope {
            val catalogDeferred = async(Dispatchers.IO) {
                runCatching {
                    MusicDiscoverRepository.search(q, limit = 30, sourcePref = sourcePref)
                }.getOrDefault(emptyList())
            }
            val extraDeferreds = extraServices.map { svc ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(4_500L) {
                        val raw = when (svc) {
                            WebMusicService.SPOTIFY -> {
                                val oauth = runCatching { SpotifyAppRemoteBridge.searchViaOAuth(context, q) }.getOrDefault(emptyList())
                                if (oauth.isNotEmpty()) {
                                    oauth
                                } else if (isWebSpotifyLoggedIn(context)) {
                                    runCatching {
                                        val eng = ensureEngine(context, WebMusicService.SPOTIFY)
                                        val resp = eng.callRpc("search", JSONObject().put("query", q), timeoutMs = 4_000L)
                                        parseServerItemsJson(WebMusicService.SPOTIFY, resp)
                                    }.getOrDefault(emptyList())
                                } else {
                                    emptyList()
                                }
                            }
                            else -> runCatching { DirectMusicServiceApi.search(svc, q) }.getOrDefault(emptyList())
                        }
                        raw.filter { it.type == "track" }.take(20).map { serverTrackToDiscoverItem(svc, it) }
                    }.orEmpty()
                }
            }
            catalogDeferred.await() to extraDeferreds.map { it.await() }
        }

        val merged = mergeDiscoverSearchResults(
            query = q,
            catalog = catalogHits,
            streamingGroups = streamingGroups,
            limit = limit,
        )
        if (merged.isNotEmpty()) {
            mergedDiscoverSearchCache[cacheKey] = merged
        }
        return merged
    }

    private fun serverTrackToDiscoverItem(service: WebMusicService, c: ServerItem): DiscoverItem {
        val idPrefix = when (service) {
            WebMusicService.APPLE_MUSIC -> "apple"
            WebMusicService.SPOTIFY -> "spotify"
            WebMusicService.YOUTUBE_MUSIC -> "yt"
            WebMusicService.NETEASE_MUSIC -> "netease"
            WebMusicService.QQ_MUSIC -> "qq"
        }
        val webUrl = when (service) {
            WebMusicService.APPLE_MUSIC -> "https://music.apple.com/tw/song/${c.ratingKey}"
            WebMusicService.SPOTIFY -> "https://open.spotify.com/track/${c.ratingKey}"
            WebMusicService.YOUTUBE_MUSIC -> "https://music.youtube.com/watch?v=${c.ratingKey}"
            WebMusicService.NETEASE_MUSIC -> "https://music.163.com/song?id=${c.ratingKey}"
            WebMusicService.QQ_MUSIC -> "https://y.qq.com/n/ryqq/songDetail/${c.ratingKey}"
        }
        return DiscoverItem(
            id = "$idPrefix:${c.ratingKey}",
            kind = "music",
            title = c.title,
            originalTitle = c.grandparentTitle.orEmpty(),
            year = c.year,
            posterUrl = c.thumb,
            backdropUrl = c.thumb,
            artist = c.grandparentTitle.orEmpty(),
            album = c.parentTitle.orEmpty(),
            durationMs = c.durationMs,
            neteaseId = if (service == WebMusicService.NETEASE_MUSIC) c.ratingKey else null,
            appleUrl = if (service == WebMusicService.APPLE_MUSIC) webUrl else null,
            platforms = listOf(PlatformSource(service.label, webUrl)),
        )
    }

    internal fun mergeDiscoverSearchResults(
        query: String,
        catalog: List<DiscoverItem>,
        streamingGroups: List<List<DiscoverItem>>,
        limit: Int = 40,
    ): List<DiscoverItem> {
        val combined = ArrayList<DiscoverItem>(catalog.size + streamingGroups.sumOf { it.size })
        combined.addAll(catalog)
        streamingGroups.forEach { combined.addAll(it) }
        val deduped = MusicDiscoverRepository.deduplicateSongs(combined)
        val normQ = MusicDiscoverRepository.normMusicText(query)
        if (normQ.isEmpty()) return deduped.take(limit)

        val ranked = deduped.sortedBy { item ->
            val normT = MusicDiscoverRepository.normMusicText(item.title)
            val normA = MusicDiscoverRepository.normMusicText(item.artist)
            when {
                normT == normQ -> 0
                normT.contains(normQ) || (normT.length >= 2 && normQ.contains(normT)) -> 1
                normA.isNotEmpty() && (normA.contains(normQ) || normQ.contains(normA)) -> 2
                else -> 3
            }
        }
        return ranked.take(limit)
    }

    private fun discoverToServerItem(service: WebMusicService, item: DiscoverItem): ServerItem {
        val tid = when (service) {
            WebMusicService.APPLE_MUSIC -> extractAppleSongId(item)
            WebMusicService.SPOTIFY -> extractSpotifyTrackId(item)
            WebMusicService.YOUTUBE_MUSIC -> extractYouTubeVideoId(item)
            WebMusicService.NETEASE_MUSIC -> extractNetEaseSongId(item)
            WebMusicService.QQ_MUSIC -> extractQqSongMid(item)
        }
        val entry = buildEntryFromDiscoverItem(service, item)
        return ServerItem(
            ratingKey = tid ?: item.id,
            type = "track",
            title = item.title,
            year = item.year,
            thumb = item.posterUrl ?: item.backdropUrl,
            durationMs = item.durationMs,
            parentTitle = item.album.ifBlank { null },
            grandparentTitle = item.artist.ifBlank { null },
            fileName = entry.title,
            playUrl = entry.uri,
        )
    }

    private fun parseServerItemsJson(service: WebMusicService, raw: String?): List<ServerItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<ServerItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val type = o.optString("type").trim().ifEmpty { "track" }
            val title = o.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val artist = o.optString("artist").trim()
            val album = o.optString("album").trim()
            val summary = o.optString("summary").trim()
            val cover = o.optString("cover").trim().takeIf { it.startsWith("http") }
            val durationMs = o.optLong("durationMs", 0L).coerceAtLeast(0L)
            val leafCount = o.optInt("count", 0).coerceAtLeast(0)
            val year = o.optInt("year", 0).takeIf { it in 1900..2100 }
            val webUrl = o.optString("webUrl").trim().takeIf { it.startsWith("http") }

            if (type == "track") {
                val entry = buildTrackEntry(
                    service = service,
                    trackId = id,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    coverUrl = cover,
                    webUrl = webUrl,
                )
                out += ServerItem(
                    ratingKey = id,
                    type = "track",
                    title = title,
                    year = year,
                    summary = summary,
                    thumb = cover,
                    durationMs = durationMs,
                    parentTitle = album.ifBlank { null },
                    grandparentTitle = artist.ifBlank { null },
                    fileName = entry.title,
                    playUrl = entry.uri,
                )
            } else {
                out += ServerItem(
                    ratingKey = id,
                    type = type,
                    title = title,
                    year = year,
                    summary = summary,
                    thumb = cover,
                    durationMs = durationMs,
                    leafCount = leafCount,
                    childCount = leafCount,
                    parentTitle = artist.ifBlank { null },
                    grandparentTitle = artist.ifBlank { null },
                )
            }
        }
        return out
    }

    // ---------------- 播放控制入口（供 WebStreamingMusicPlayer 调用） ----------------

    suspend fun playUri(
        context: Context,
        uriString: String,
        startPositionMs: Long = 0L,
        playSeq: Long = 0L,
        onServiceAttempt: ((WebMusicService) -> Unit)? = null,
    ): Result<WebMusicService> {
        val primaryService = WebMusicService.fromUri(uriString)
            ?: return Result.failure(IllegalArgumentException("不支持的流媒体协议: $uriString"))
        val effectiveSeq = if (playSeq > 0L) playSeq else (activePlaySeq + 1L)
        activePlaySeq = effectiveSeq

        val parsed = Uri.parse(uriString)
        val rawTrackId = if (parsed.host == "track") parsed.pathSegments.firstOrNull()?.let(::decodeParam).orEmpty() else ""
        val meta = ServerProgress.find(uriString)
        val effectiveTitle = parsed.getQueryParameter("title")?.let(::decodeParam).orEmpty()
            .ifBlank { meta?.title.orEmpty() }
        val effectiveArtist = parsed.getQueryParameter("artist")?.let(::decodeParam).orEmpty()
            .ifBlank { meta?.artist.orEmpty() }
        val effectiveAlbum = parsed.getQueryParameter("album")?.let(::decodeParam).orEmpty()
            .ifBlank { meta?.album.orEmpty() }
        val rawWebUrl = parsed.getQueryParameter("url")?.let(::decodeParam).orEmpty()

        val loggedIn = refreshAuthState(context)
        val spotifyRemoteReady = SpotifyAppRemoteBridge.refreshStatus(context).canAttemptRemotePlayback
        val fallbacks = if (effectiveTitle.isNotBlank()) {
            SmartMusicSourceResolver.fallbackOrder(primaryService, loggedIn, spotifyRemoteReady)
        } else {
            emptyList()
        }
        val candidates = buildList {
            if (primaryService in loggedIn) add(primaryService)
            addAll(fallbacks)
        }
        if (candidates.isEmpty()) {
            return Result.failure(IllegalStateException("请先登录 ${primaryService.label} 账号后再播放"))
        }

        var primaryFailure: Throwable? = null
        val attemptedFallbacks = ArrayList<String>()

        for (candidate in candidates) {
            if (activePlaySeq != effectiveSeq) {
                return Result.failure(IllegalStateException("播放请求已被新切歌取代"))
            }
            onServiceAttempt?.invoke(candidate)
            val isPrimary = candidate == primaryService
            val attemptRes = playOnSingleService(
                context = context,
                sourceUri = uriString,
                service = candidate,
                effectiveSeq = effectiveSeq,
                initialTrackId = if (isPrimary) rawTrackId else "",
                title = effectiveTitle,
                artist = effectiveArtist,
                album = effectiveAlbum,
                webUrl = if (isPrimary) rawWebUrl else "",
                meta = meta,
                startPositionMs = startPositionMs,
            )
            if (attemptRes.isSuccess) {
                if (!isPrimary && activePlaySeq == effectiveSeq) {
                    val notice = if (primaryService in loggedIn) {
                        "${primaryService.label} 暂不可播，已自动切换 ${candidate.label} 播放"
                    } else {
                        "${primaryService.label} 未登录，已自动通过 ${candidate.label} 播放"
                    }
                    mainHandler.post {
                        Toast.makeText(context.applicationContext, notice, Toast.LENGTH_SHORT).show()
                    }
                }
                return Result.success(candidate)
            }
            val err = attemptRes.exceptionOrNull()
            if (isPrimary) {
                primaryFailure = err
            } else {
                attemptedFallbacks += candidate.label
                if (primaryFailure == null) primaryFailure = err
            }
        }

        val baseMsg = primaryFailure?.message?.takeIf { it.isNotBlank() }
            ?: "无法播放该曲目，请确认账号会员状态或网络后重试"
        val fullMsg = if (attemptedFallbacks.isNotEmpty()) {
            "$baseMsg（已自动尝试 ${attemptedFallbacks.joinToString(" / ")} 兜底仍未播成）"
        } else {
            baseMsg
        }
        return Result.failure(IllegalStateException(fullMsg, primaryFailure))
    }

    private suspend fun playOnSingleService(
        context: Context,
        sourceUri: String,
        service: WebMusicService,
        effectiveSeq: Long,
        initialTrackId: String,
        title: String,
        artist: String,
        album: String,
        webUrl: String,
        meta: ServerProgress.Entry?,
        startPositionMs: Long,
    ): Result<Unit> {
        var trackId = initialTrackId

        // 先停止原生直连播放器、本机 Spotify 遥控快照以及所有后台网页引擎的未完成起播任务，彻底阻断旧曲目出声与旧进度/旧歌名上报
        NativeDirectAudioPlayer.pauseIfActive()
        SpotifyAppRemoteBridge.pauseIfActive()
        engines[service]?.pauseOnly()

        if (service == WebMusicService.SPOTIFY && trackId.isEmpty() && webUrl.contains("open.spotify.com/track/")) {
            trackId = webUrl.substringAfter("open.spotify.com/track/").substringBefore('?').substringBefore('/').trim()
        }

        // Apple Music 若尚未携带数字单曲 ID，先通过 iTunes 免鉴权搜索快速补齐精确 trackId（严格核验歌名/歌手相关性）
        if (service == WebMusicService.APPLE_MUSIC && trackId.isEmpty() && title.isNotBlank()) {
            trackId = withContext(Dispatchers.IO) {
                val queries = TrackMatchVerifier.buildSearchQueries(title, artist)
                var matchedId = ""
                for (q in queries) {
                    val hits = runCatching { MusicDiscoverRepository.fetchItunesSearch(q, 8) }.getOrDefault(emptyList())
                    val matched = TrackMatchVerifier.selectBestDiscoverTrack(
                        candidates = hits,
                        wantTitle = title,
                        wantArtist = artist,
                        wantDurationMs = meta?.durationMs ?: 0L,
                    )
                    val id = matched?.let(::extractAppleSongId).orEmpty()
                    if (id.isNotEmpty()) {
                        matchedId = id
                        break
                    }
                }
                matchedId
            }
        }

        // 暂停另一流媒体音源的后台引擎
        WebMusicService.entries.filter { it != service }.forEach { other ->
            engines[other]?.pauseOnly()
        }
        if (service != WebMusicService.SPOTIFY) {
            SpotifyAppRemoteBridge.pauseIfActive()
        }

        // YouTube Music / 网易云音乐 / QQ音乐：优先原生直连解析高音质音频流交给 ExoPlayer 秒播；受限时自动回退网页引擎
        if (isDirectService(service)) {
            if (trackId.isEmpty() && title.isNotBlank()) {
                val queries = TrackMatchVerifier.buildSearchQueries(title, artist)
                for (q in queries) {
                    val hit = runCatching {
                        val hits = DirectMusicServiceApi.search(service, q)
                        TrackMatchVerifier.selectBestServerTrack(
                            candidates = hits,
                            wantTitle = title,
                            wantArtist = artist,
                            wantDurationMs = meta?.durationMs ?: 0L,
                        )
                    }.getOrNull()
                    if (hit != null) {
                        trackId = hit.ratingKey
                        break
                    }
                }
                if (trackId.isEmpty()) {
                    return Result.failure(IllegalStateException("未在 ${service.label} 中找到《$title》"))
                }
            }
            val resolved = runCatching {
                DirectMusicServiceApi.resolveAudioStream(service, trackId, title, artist)
            }.getOrNull()
            if (resolved != null) {
                engines[service]?.pauseOnly()
                val enriched = if (resolved.durationMs > 0L) {
                    resolved
                } else {
                    resolved.copy(durationMs = meta?.durationMs ?: 0L)
                }
                val nativeRes = NativeDirectAudioPlayer.play(
                    context = context,
                    service = service,
                    seq = effectiveSeq,
                    stream = enriched,
                    startPositionMs = startPositionMs,
                    title = title,
                    artist = artist,
                    album = album,
                    coverUrl = meta?.coverUrl,
                )
                if (nativeRes.isSuccess) {
                    recordResolvedTrack(sourceUri, service, trackId)
                    return Result.success(Unit)
                }
            } else if (service == WebMusicService.QQ_MUSIC) {
                return Result.failure(
                    IllegalStateException("QQ音乐暂无该曲目可播放音频流（可能需要绿钻会员、购买数字专辑或暂缺版权）"),
                )
            }
        }

        // Spotify 优先通道（官方客户端联动）：已配置 Client ID 且安装了官方 Spotify 客户端时，联动本机高音质/无损发声
        if (service == WebMusicService.SPOTIFY) {
            val remoteSt = SpotifyAppRemoteBridge.refreshStatus(context)
            if (remoteSt.canAttemptRemotePlayback) {
                if (trackId.isEmpty() && title.isNotBlank()) {
                    val queries = TrackMatchVerifier.buildSearchQueries(title, artist)
                    for (q in queries) {
                        val hit = runCatching {
                            val hits = SpotifyAppRemoteBridge.searchViaOAuth(context, q)
                            TrackMatchVerifier.selectBestServerTrack(
                                candidates = hits,
                                wantTitle = title,
                                wantArtist = artist,
                                wantDurationMs = meta?.durationMs ?: 0L,
                            )
                        }.getOrNull()
                        if (hit != null) {
                            trackId = hit.ratingKey
                            break
                        }
                    }
                    if (trackId.isEmpty() && isWebSpotifyLoggedIn(context)) {
                        for (q in queries) {
                            val hit = runCatching {
                                val eng = ensureEngine(context, WebMusicService.SPOTIFY)
                                val rawSearch = eng.callRpc("search", JSONObject().put("query", q), timeoutMs = 10_000L)
                                TrackMatchVerifier.selectBestServerTrack(
                                    candidates = parseServerItemsJson(WebMusicService.SPOTIFY, rawSearch),
                                    wantTitle = title,
                                    wantArtist = artist,
                                    wantDurationMs = meta?.durationMs ?: 0L,
                                )
                            }.getOrNull()
                            if (hit != null) {
                                trackId = hit.ratingKey
                                break
                            }
                        }
                    }
                    if (trackId.isEmpty()) {
                        return Result.failure(IllegalStateException("未在 Spotify 曲库中找到《$title》"))
                    }
                }
                engines[WebMusicService.SPOTIFY]?.pauseOnly()
                val remoteRes = SpotifyAppRemoteBridge.tryPlayTrack(
                    context = context,
                    trackId = trackId,
                    title = title,
                    artist = artist,
                    startPositionMs = startPositionMs,
                    playSeq = effectiveSeq,
                )
                if (remoteRes.isSuccess) {
                    recordResolvedTrack(sourceUri, WebMusicService.SPOTIFY, trackId)
                    return Result.success(Unit)
                }
                // 客户端联动不可用时，自动无缝回退至下方现有网页 DRM 播放方案
            } else {
                SpotifyAppRemoteBridge.pauseIfActive()
            }

            // 回退前确认是否具备网页版 Spotify 会话 Cookie
            if (!isWebSpotifyLoggedIn(context)) {
                val fallbackWhy = SpotifyAppRemoteBridge.status.value.lastFallbackReason
                val msg = when {
                    remoteSt.isConfigured && !remoteSt.spotifyAppInstalled ->
                        "未检测到本机安装的官方 Spotify 客户端，且尚未登录网页兜底会话；请在 Spotify 登录页补充网页登录"
                    !fallbackWhy.isNullOrBlank() ->
                        "官方客户端联动暂不可用（$fallbackWhy），且尚未登录网页兜底会话；请检查本机 Spotify 或在登录页补充网页登录"
                    else -> "请先登录 Spotify 账号后再播放"
                }
                return Result.failure(IllegalStateException(msg))
            }
        }

        if (activePlaySeq != effectiveSeq) {
            return Result.failure(IllegalStateException("播放请求已被新切歌取代"))
        }
        val engine = ensureEngine(context, service)
        if (activePlaySeq != effectiveSeq) {
            return Result.failure(IllegalStateException("播放请求已被新切歌取代"))
        }
        engine.evalFireAndForget(
            "window.__voxBridge && window.__voxBridge.beginSwitch($effectiveSeq, ${JSONObject.quote(trackId)}, ${startPositionMs.coerceAtLeast(0L)}, ${JSONObject.quote(title)})",
        )
        val args = JSONObject()
            .put("playSeq", effectiveSeq)
            .put("trackId", trackId)
            .put("title", title)
            .put("artist", artist)
            .put("webUrl", webUrl)
            .put("startPositionMs", startPositionMs.coerceAtLeast(0L))
        val resp = engine.callRpc("playTrack", args, timeoutMs = 24_000L)
            ?: return Result.failure(IllegalStateException("${service.label} 播放器响应超时，请检查网络或重新登录"))
        val obj = runCatching { JSONObject(resp) }.getOrNull()
        val ok = obj?.optBoolean("ok", false) == true
        return if (ok) {
            val resolvedId = obj?.optString("trackId")?.trim().orEmpty().ifEmpty { trackId }
            if (resolvedId.isNotEmpty()) {
                recordResolvedTrack(sourceUri, service, resolvedId)
            }
            Result.success(Unit)
        } else {
            val err = obj?.optString("error").orEmpty().ifBlank { "无法播放该曲目，请确认账号已开通 ${service.label} 会员或重新登录" }
            Result.failure(IllegalStateException(err))
        }
    }

    internal fun recordResolvedTrack(uri: String, service: WebMusicService, trackId: String) {
        val cleanUri = uri.trim()
        val cleanId = trackId.trim()
        if (cleanUri.isEmpty() || cleanId.isEmpty()) return
        resolvedTrackByUri[cleanUri] = ResolvedStreamingTrack(service = service, trackId = cleanId)
    }

    internal fun resolvedTrackFor(uri: String): ResolvedStreamingTrack? =
        resolvedTrackByUri[uri.trim()]

    internal fun clearResolvedTracksForTest() {
        resolvedTrackByUri.clear()
    }

    internal fun extractTrackIdFromStreamingUri(
        service: WebMusicService,
        uriString: String,
    ): String {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return ""
        val hostTrackId = if (parsed.host == "track") {
            parsed.pathSegments.firstOrNull()?.let(::decodeParam)?.trim().orEmpty()
        } else {
            ""
        }
        if (hostTrackId.isNotEmpty()) return hostTrackId
        val rawWebUrl = parsed.getQueryParameter("url")?.let(::decodeParam)?.trim().orEmpty()
        return extractTrackIdFromWebUrl(service, rawWebUrl)
    }

    internal fun extractTrackIdFromWebUrl(service: WebMusicService, webUrl: String): String {
        val u = webUrl.trim()
        if (u.isEmpty()) return ""
        return when (service) {
            WebMusicService.SPOTIFY -> Regex("""/track/([A-Za-z0-9]+)""").find(u)?.groupValues?.getOrNull(1).orEmpty()
            WebMusicService.YOUTUBE_MUSIC -> Regex("""[?&]v=([A-Za-z0-9_-]{6,})""").find(u)?.groupValues?.getOrNull(1).orEmpty()
            WebMusicService.APPLE_MUSIC -> {
                Regex("""[?&]i=(\d+)""").find(u)?.groupValues?.getOrNull(1)
                    ?: Regex("""/song/(?:[^/]+/)?(\d+)""").find(u)?.groupValues?.getOrNull(1)
                    ?: ""
            }
            WebMusicService.NETEASE_MUSIC -> Regex("""[?&]id=(\d+)""").find(u)?.groupValues?.getOrNull(1).orEmpty()
            WebMusicService.QQ_MUSIC -> Regex("""songDetail/([A-Za-z0-9]+)""").find(u)?.groupValues?.getOrNull(1).orEmpty()
        }
    }

    internal fun appleRatingPathForTrack(trackId: String): String {
        val clean = trackId.trim()
        val kind = if (clean.startsWith("i.")) "library-songs" else "songs"
        return "/v1/me/ratings/$kind/${encodeParam(clean)}"
    }

    internal fun formatFavoriteSyncFeedback(
        liked: Boolean,
        result: FavoriteSyncResult,
        playlistName: String = com.aisub.player.media.LIKED_PLAYLIST,
    ): String {
        val base = if (liked) "已加入「$playlistName」" else "已从「$playlistName」移除"
        if (!result.attempted || result.sourceLabel.isBlank()) return base
        return if (result.synced) {
            if (liked) "$base，并同步到 ${result.sourceLabel}"
            else "$base，并同步取消 ${result.sourceLabel} 喜爱"
        } else {
            val reason = result.message?.trim().orEmpty()
            if (reason.isNotEmpty()) "$base（同步到 ${result.sourceLabel} 失败：$reason）"
            else "$base（未能同步到 ${result.sourceLabel}）"
        }
    }

    private fun invalidateServiceLibraryCache(service: WebMusicService) {
        val prefix = "${service.name}:"
        containerChildrenCache.keys.removeAll { it.startsWith(prefix) }
    }

    private suspend fun resolveTrackIdForSync(
        context: Context,
        service: WebMusicService,
        uriString: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): String {
        resolvedTrackByUri[uriString]?.takeIf { it.service == service && it.trackId.isNotBlank() }?.let {
            return it.trackId
        }
        val fromUri = if (WebMusicService.fromUri(uriString) == service) {
            extractTrackIdFromStreamingUri(service, uriString)
        } else {
            ""
        }
        if (fromUri.isNotEmpty()) {
            recordResolvedTrack(uriString, service, fromUri)
            return fromUri
        }
        if (title.isBlank()) return ""

        val queries = TrackMatchVerifier.buildSearchQueries(title, artist)
        val matchedId = when (service) {
            WebMusicService.YOUTUBE_MUSIC,
            WebMusicService.NETEASE_MUSIC,
            WebMusicService.QQ_MUSIC,
            -> {
                queries.firstNotNullOfOrNull { q ->
                    runCatching {
                        TrackMatchVerifier.selectBestServerTrack(
                            candidates = DirectMusicServiceApi.search(service, q),
                            wantTitle = title,
                            wantArtist = artist,
                            wantDurationMs = durationMs,
                        )?.ratingKey?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                }.orEmpty()
            }
            WebMusicService.SPOTIFY -> {
                queries.firstNotNullOfOrNull { q ->
                    runCatching {
                        TrackMatchVerifier.selectBestServerTrack(
                            candidates = SpotifyAppRemoteBridge.searchViaOAuth(context, q),
                            wantTitle = title,
                            wantArtist = artist,
                            wantDurationMs = durationMs,
                        )?.ratingKey?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                } ?: if (isWebSpotifyLoggedIn(context)) {
                    queries.firstNotNullOfOrNull { q ->
                        runCatching {
                            val eng = ensureEngine(context, WebMusicService.SPOTIFY)
                            val raw = eng.callRpc("search", JSONObject().put("query", q), timeoutMs = 9_000L)
                            TrackMatchVerifier.selectBestServerTrack(
                                candidates = parseServerItemsJson(WebMusicService.SPOTIFY, raw),
                                wantTitle = title,
                                wantArtist = artist,
                                wantDurationMs = durationMs,
                            )?.ratingKey?.takeIf { it.isNotBlank() }
                        }.getOrNull()
                    }.orEmpty()
                } else {
                    ""
                }
            }
            WebMusicService.APPLE_MUSIC -> {
                withContext(Dispatchers.IO) {
                    queries.firstNotNullOfOrNull { q ->
                        runCatching {
                            val hits = MusicDiscoverRepository.fetchItunesSearch(q, 8)
                            TrackMatchVerifier.selectBestDiscoverTrack(
                                candidates = hits,
                                wantTitle = title,
                                wantArtist = artist,
                                wantDurationMs = durationMs,
                            )?.let(::extractAppleSongId)?.takeIf { it.isNotBlank() }
                        }.getOrNull()
                    }.orEmpty()
                }
            }
        }
        if (matchedId.isNotEmpty()) {
            recordResolvedTrack(uriString, service, matchedId)
        }
        return matchedId
    }

    private suspend fun sendAppleRatingNative(
        path: String,
        devToken: String,
        userToken: String,
        liked: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (devToken.isBlank() || userToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Apple Music 认证令牌缺失，请重新登录"))
        }
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val hosts = listOf("https://amp-api.music.apple.com", "https://api.music.apple.com")
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        var lastError = "Apple Music 同步失败"
        for (host in hosts) {
            val reqBuilder = Request.Builder()
                .url("$host$cleanPath")
                .header("Authorization", "Bearer $devToken")
                .header("media-user-token", userToken)
                .header("Origin", "https://music.apple.com")
                .header("Referer", "https://music.apple.com/")
                .header("User-Agent", DESKTOP_CHROME_UA)
            if (liked) {
                val payload = JSONObject()
                    .put("type", "rating")
                    .put("attributes", JSONObject().put("value", 1))
                    .toString()
                reqBuilder.put(payload.toRequestBody(jsonMedia))
            } else {
                reqBuilder.delete()
            }
            val ok = runCatching {
                syncHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 204 || (!liked && resp.code == 404)) {
                        true
                    } else {
                        lastError = when (resp.code) {
                            401, 403 -> "Apple Music 登录已失效，请重新登录"
                            else -> "Apple Music 返回 HTTP ${resp.code}"
                        }
                        false
                    }
                }
            }.getOrElse { e ->
                lastError = e.message?.takeIf { it.isNotBlank() } ?: "网络异常"
                false
            }
            if (ok) return@withContext Result.success(Unit)
        }
        Result.failure(IllegalStateException(lastError))
    }

    /**
     * 统一同步单曲的「我喜欢的音乐」状态至所属音乐源：
     * - 在线流媒体（Apple Music / Spotify / YouTube Music / 网易云音乐 / QQ音乐）；
     * - 自建音乐服务器（Subsonic / Navidrome / Emby / Jellyfin / Plex）。
     * 本地音乐、网盘或普通文件返回 `attempted = false`。
     */
    suspend fun syncAnyTrackFavorite(
        context: Context,
        uriString: String,
        titleHint: String = "",
        artistHint: String = "",
        liked: Boolean,
    ): FavoriteSyncResult {
        if (isStreamingUri(uriString) || resolvedTrackByUri.containsKey(uriString)) {
            return syncTrackFavorite(context, uriString, titleHint, artistHint, liked)
        }
        return MusicSourceStore.syncServerTrackFavorite(uriString, liked)
    }

    /** 将红心「我喜欢的音乐」操作同步至在线流媒体音乐源。 */
    suspend fun syncTrackFavorite(
        context: Context,
        uriString: String,
        titleHint: String = "",
        artistHint: String = "",
        liked: Boolean,
    ): FavoriteSyncResult {
        val app = context.applicationContext
        val resolvedPrev = resolvedTrackByUri[uriString]
        val service = resolvedPrev?.service ?: WebMusicService.fromUri(uriString)
            ?: return FavoriteSyncResult(attempted = false)

        val loggedIn = refreshAuthState(app)
        if (service !in loggedIn) {
            return FavoriteSyncResult(
                attempted = true,
                synced = false,
                sourceLabel = service.label,
                message = "尚未登录 ${service.label}",
            )
        }

        val parsed = runCatching { Uri.parse(uriString) }.getOrNull()
        val meta = ServerProgress.find(uriString)
        val title = titleHint.trim()
            .ifEmpty { parsed?.getQueryParameter("title")?.let(::decodeParam)?.trim().orEmpty() }
            .ifEmpty { meta?.title?.trim().orEmpty() }
        val artist = artistHint.trim()
            .ifEmpty { parsed?.getQueryParameter("artist")?.let(::decodeParam)?.trim().orEmpty() }
            .ifEmpty { meta?.artist?.trim().orEmpty() }
        val webUrl = parsed?.getQueryParameter("url")?.let(::decodeParam)?.trim().orEmpty()
        val durationMs = meta?.durationMs ?: 0L

        val trackId = resolveTrackIdForSync(app, service, uriString, title, artist, durationMs)
        if (trackId.isEmpty()) {
            return FavoriteSyncResult(
                attempted = true,
                synced = false,
                sourceLabel = service.label,
                message = "未能匹配到 ${service.label} 曲目 ID",
            )
        }

        val outcome: Result<Unit> = when (service) {
            WebMusicService.YOUTUBE_MUSIC,
            WebMusicService.NETEASE_MUSIC,
            WebMusicService.QQ_MUSIC,
            -> DirectMusicServiceApi.setTrackLiked(service, trackId, liked)

            WebMusicService.SPOTIFY -> {
                val primary = SpotifyAppRemoteBridge.setTrackLiked(app, trackId, liked)
                if (primary.isSuccess) {
                    primary
                } else if (isWebSpotifyLoggedIn(app)) {
                    runCatching {
                        val eng = ensureEngine(app, WebMusicService.SPOTIFY)
                        val args = JSONObject()
                            .put("trackId", trackId)
                            .put("liked", liked)
                        val raw = eng.callRpc("setLiked", args, timeoutMs = 12_000L)
                            ?: throw IllegalStateException("Spotify 网页同步超时")
                        val obj = runCatching { JSONObject(raw) }.getOrNull()
                        if (obj?.optBoolean("ok", false) != true) {
                            throw IllegalStateException(obj?.optString("error").orEmpty().ifBlank { "Spotify 网页同步失败" })
                        }
                    }.recoverCatching { webErr ->
                        throw primary.exceptionOrNull() ?: webErr
                    }
                } else {
                    primary
                }
            }

            WebMusicService.APPLE_MUSIC -> runCatching {
                val eng = ensureEngine(app, WebMusicService.APPLE_MUSIC)
                val args = JSONObject()
                    .put("trackId", trackId)
                    .put("liked", liked)
                    .put("title", title)
                    .put("artist", artist)
                    .put("webUrl", webUrl)
                attachAppleAuthArgs(app, args)
                val raw = eng.callRpc("setLiked", args, timeoutMs = 14_000L)
                    ?: throw IllegalStateException("Apple Music 同步超时")
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                val resolvedAppleId = obj?.optString("trackId")?.trim().orEmpty()
                if (resolvedAppleId.isNotEmpty()) {
                    recordResolvedTrack(uriString, WebMusicService.APPLE_MUSIC, resolvedAppleId)
                }
                if (obj?.optBoolean("ok", false) == true) {
                    Unit
                } else if (obj?.optBoolean("needNativeFallback", false) == true) {
                    val path = obj.optString("path").trim().ifEmpty { appleRatingPathForTrack(resolvedAppleId.ifEmpty { trackId }) }
                    val devTok = obj.optString("devToken").trim()
                    val userTok = obj.optString("userToken").trim()
                    sendAppleRatingNative(path, devTok, userTok, liked).getOrThrow()
                } else {
                    throw IllegalStateException(
                        obj?.optString("error").orEmpty().ifBlank { "Apple Music 同步失败" },
                    )
                }
            }
        }

        return outcome.fold(
            onSuccess = {
                invalidateServiceLibraryCache(service)
                FavoriteSyncResult(
                    attempted = true,
                    synced = true,
                    sourceLabel = service.label,
                )
            },
            onFailure = { err ->
                FavoriteSyncResult(
                    attempted = true,
                    synced = false,
                    sourceLabel = service.label,
                    message = err.message?.takeIf { it.isNotBlank() } ?: "请检查网络或重新登录",
                )
            },
        )
    }

    fun setPlaying(service: WebMusicService, play: Boolean) {
        if (NativeDirectAudioPlayer.setPlaying(service, play)) return
        if (service == WebMusicService.SPOTIFY && SpotifyAppRemoteBridge.setPlaying(play)) return
        engines[service]?.evalFireAndForget("window.__voxBridge && window.__voxBridge.${if (play) "resume" else "pause"}()")
    }

    fun seekTo(service: WebMusicService, positionMs: Long) {
        if (NativeDirectAudioPlayer.seekTo(service, positionMs)) return
        if (service == WebMusicService.SPOTIFY && SpotifyAppRemoteBridge.seekTo(positionMs)) return
        engines[service]?.evalFireAndForget("window.__voxBridge && window.__voxBridge.seek(${positionMs.coerceAtLeast(0L)})")
    }

    @Volatile
    private var desiredVolume: Float = 1f

    fun currentDesiredVolume(): Float = desiredVolume

    fun setVolume(service: WebMusicService, volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        desiredVolume = v
        NativeDirectAudioPlayer.setVolume(service, v)
        if (service == WebMusicService.SPOTIFY) SpotifyAppRemoteBridge.setVolume(v)
        engines.values.forEach { engine ->
            engine.evalFireAndForget("window.__voxBridge && window.__voxBridge.setVolume($v)")
        }
    }

    fun setSpeed(service: WebMusicService, speed: Float) {
        if (NativeDirectAudioPlayer.setSpeed(service, speed)) return
        val s = speed.coerceIn(0.5f, 2f)
        engines[service]?.evalFireAndForget("window.__voxBridge && window.__voxBridge.setSpeed($s)")
    }

    fun stopAll() {
        activePlaySeq++
        NativeDirectAudioPlayer.pauseIfActive()
        SpotifyAppRemoteBridge.pauseIfActive()
        engines.values.forEach { it.pauseOnly() }
    }

    fun prewarmService(context: Context, service: WebMusicService) {
        val app = context.applicationContext
        val logged = _loggedIn.value.ifEmpty { refreshAuthState(app) }
        if (service !in logged) return
        when (service) {
            WebMusicService.SPOTIFY -> {
                SpotifyAppRemoteBridge.prewarmAsync(app)
            }
            WebMusicService.APPLE_MUSIC -> {
                prewarmScope.launch {
                    runCatching {
                        val engine = ensureEngine(app, WebMusicService.APPLE_MUSIC)
                        val args = JSONObject()
                        attachAppleAuthArgs(app, args)
                        engine.evalFireAndForget(
                            "window.__voxBridge && window.__voxBridge.prewarmApple && window.__voxBridge.prewarmApple($args);",
                        )
                    }
                }
            }
            WebMusicService.YOUTUBE_MUSIC -> {
                if (DirectMusicServiceApi.shouldSkipYouTubeDirectProbe()) {
                    prewarmScope.launch {
                        runCatching { ensureEngine(app, WebMusicService.YOUTUBE_MUSIC) }
                    }
                }
            }
            else -> {}
        }
    }

    fun prewarmActiveSources(context: Context, preferredService: WebMusicService? = null) {
        val app = context.applicationContext
        val logged = _loggedIn.value.ifEmpty { refreshAuthState(app) }
        if (WebMusicService.SPOTIFY in logged) {
            SpotifyAppRemoteBridge.prewarmAsync(app)
        }
        if (preferredService != null && preferredService in logged && preferredService != WebMusicService.SPOTIFY) {
            prewarmService(app, preferredService)
        }
    }

    private fun attachAppleAuthArgs(appContext: Context, args: JSONObject) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        val cookieMut = listOf(
            "https://music.apple.com",
            "https://amp-api.music.apple.com",
            "https://authorize.music.apple.com",
        ).firstNotNullOfOrNull { domain ->
            val raw = runCatching { cm?.getCookie(domain).orEmpty() }.getOrDefault("")
            extractCookieValue(raw, "media-user-token")
                ?: extractCookieValue(raw, "music-user-token")
        }
        if (!cookieMut.isNullOrBlank()) {
            args.put("_cookieMut", cookieMut)
        }
        savedAppleStorefront(appContext)?.let { sf ->
            args.put("_savedSf", sf)
        }
    }

    internal fun shouldBlockHeadlessResource(service: WebMusicService, rawUrl: String): Boolean {
        val u = rawUrl.lowercase()
        if (u.isEmpty() || !u.startsWith("http")) return false
        val host = runCatching { java.net.URI(u).host.orEmpty() }
            .getOrElse { "" }
            .ifEmpty {
                u.substringAfter("://", "")
                    .substringBefore('/')
                    .substringBefore('?')
                    .substringBefore(':')
            }
        if (host.isEmpty()) return false
        if (host.contains("doubleclick.net") ||
            host.contains("googlesyndication.com") ||
            host.contains("googletagmanager.com") ||
            host.contains("google-analytics.com") ||
            host.contains("googleadservices.com") ||
            host.contains("adservice.google.com") ||
            host == "fonts.googleapis.com" ||
            host == "fonts.gstatic.com"
        ) {
            return true
        }
        if (service == WebMusicService.YOUTUBE_MUSIC &&
            (host == "i.ytimg.com" ||
                host == "yt3.googleusercontent.com" ||
                host == "yt3.ggpht.com" ||
                host == "lh3.googleusercontent.com")
        ) {
            return true
        }
        return false
    }

    private suspend fun ensureEngine(context: Context, service: WebMusicService): ServiceWebEngine {
        engines[service]?.let { existing ->
            existing.awaitReady()
            return existing
        }
        val created = withContext(Dispatchers.Main.immediate) {
            engines.getOrPut(service) {
                ServiceWebEngine(context.applicationContext, service)
            }
        }
        created.awaitReady()
        return created
    }

    internal fun completeRpc(reqId: String, payload: String) {
        pendingRpc.remove(reqId)?.complete(payload)
    }

    internal fun dispatchSnapshotObj(snap: PlaybackSnapshot) {
        val wantSeq = activePlaySeq
        if (wantSeq > 0L && snap.playSeq != wantSeq) return
        snapshotListener?.invoke(snap)
    }

    internal fun dispatchSnapshot(service: WebMusicService, rawJson: String) {
        if (NativeDirectAudioPlayer.isActiveFor(service)) return
        if (service == WebMusicService.SPOTIFY && SpotifyAppRemoteBridge.status.value.activeForCurrentTrack) {
            return
        }
        val o = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val jsSeq = o.optLong("playSeq", 0L)
        val wantSeq = activePlaySeq
        // 丢弃尚未收到最新切歌代次的网页旧定时器快照
        if (wantSeq <= 0L || jsSeq != wantSeq) return
        val snap = PlaybackSnapshot(
            service = service,
            playSeq = jsSeq,
            switching = o.optBoolean("switching", false),
            playing = o.optBoolean("playing", false),
            buffering = o.optBoolean("buffering", false),
            positionMs = o.optLong("posMs", 0L).coerceAtLeast(0L),
            durationMs = o.optLong("durMs", 0L).coerceAtLeast(0L),
            title = o.optString("title").trim(),
            artist = o.optString("artist").trim(),
            album = o.optString("album").trim(),
            coverUrl = o.optString("coverUrl").trim().takeIf { it.startsWith("http") },
            ended = o.optBoolean("ended", false),
            error = o.optString("error").trim().takeIf { it.isNotEmpty() },
        )
        dispatchSnapshotObj(snap)
    }

    // ---------------- 原生 Media3 ExoPlayer 直连音频播放引擎 ----------------

    @androidx.annotation.OptIn(UnstableApi::class)
    private object NativeDirectAudioPlayer {
        private var exo: ExoPlayer? = null

        @Volatile
        private var activeService: WebMusicService? = null

        @Volatile
        private var activeSeq: Long = 0L

        @Volatile
        private var fallbackDurationMs: Long = 0L

        @Volatile
        private var currentTitle: String = ""

        @Volatile
        private var currentArtist: String = ""

        @Volatile
        private var currentAlbum: String = ""

        @Volatile
        private var currentCoverUrl: String? = null

        @Volatile
        private var tickerRunning: Boolean = false

        @Volatile
        private var pendingInitResult: CompletableDeferred<Result<Unit>>? = null

        private val ticker = object : Runnable {
            override fun run() {
                if (!tickerRunning) return
                emitCurrentSnapshot()
                if (tickerRunning) {
                    mainHandler.postDelayed(this, 250L)
                }
            }
        }

        fun isActiveFor(service: WebMusicService): Boolean = activeService == service && exo != null

        private fun ensureExo(context: Context): ExoPlayer {
            exo?.let { return it }
            val player = ExoPlayer.Builder(context.applicationContext)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .build()
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        pendingInitResult?.complete(Result.success(Unit))
                        pendingInitResult = null
                    }
                    emitCurrentSnapshot(ended = playbackState == Player.STATE_ENDED)
                    if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                        stopTicker()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) {
                        pendingInitResult?.complete(Result.success(Unit))
                        pendingInitResult = null
                        startTicker()
                    }
                    emitCurrentSnapshot()
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    emitCurrentSnapshot()
                }

                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                    emitCurrentSnapshot()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val msg = error.message ?: "直连音频流播放失败"
                    val pending = pendingInitResult
                    if (pending != null && !pending.isCompleted) {
                        pendingInitResult = null
                        pending.complete(Result.failure(error))
                    } else {
                        emitCurrentSnapshot(errorMsg = msg)
                    }
                    stopTicker()
                }
            })
            exo = player
            return player
        }

        private fun startTicker() {
            if (tickerRunning) return
            tickerRunning = true
            mainHandler.removeCallbacks(ticker)
            mainHandler.postDelayed(ticker, 250L)
        }

        private fun stopTicker() {
            tickerRunning = false
            mainHandler.removeCallbacks(ticker)
        }

        private fun emitCurrentSnapshot(ended: Boolean = false, errorMsg: String? = null) {
            val svc = activeService ?: return
            val seq = activeSeq
            val p = exo ?: return
            val state = p.playbackState
            val rawDur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: fallbackDurationMs
            val pos = p.currentPosition.coerceAtLeast(0L)
            val isEnded = ended || state == Player.STATE_ENDED
            val isBuffering = state == Player.STATE_BUFFERING
            val isPlaying = p.isPlaying && !isEnded && !isBuffering
            dispatchSnapshotObj(
                PlaybackSnapshot(
                    service = svc,
                    playSeq = seq,
                    switching = false,
                    playing = isPlaying,
                    buffering = isBuffering,
                    positionMs = pos,
                    durationMs = rawDur,
                    title = currentTitle,
                    artist = currentArtist,
                    album = currentAlbum,
                    coverUrl = currentCoverUrl,
                    ended = isEnded,
                    error = errorMsg,
                    trackIdentityVerified = true,
                ),
            )
        }

        suspend fun play(
            context: Context,
            service: WebMusicService,
            seq: Long,
            stream: DirectMusicServiceApi.ResolvedAudioStream,
            startPositionMs: Long,
            title: String,
            artist: String,
            album: String,
            coverUrl: String?,
        ): Result<Unit> {
            val readyDeferred = CompletableDeferred<Result<Unit>>()
            withContext(Dispatchers.Main.immediate) {
                pendingInitResult?.cancel()
                pendingInitResult = readyDeferred
                activeService = service
                activeSeq = seq
                fallbackDurationMs = stream.durationMs.coerceAtLeast(0L)
                currentTitle = title
                currentArtist = artist
                currentAlbum = album
                currentCoverUrl = coverUrl

                val player = ensureExo(context)
                val dsFactory = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(12_000)
                    .setReadTimeoutMs(20_000)
                if (stream.headers.isNotEmpty()) {
                    dsFactory.setDefaultRequestProperties(stream.headers)
                    stream.headers["User-Agent"]?.let { dsFactory.setUserAgent(it) }
                }
                val mediaSource = DefaultMediaSourceFactory(context.applicationContext)
                    .setDataSourceFactory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(stream.url))

                player.stop()
                player.volume = desiredVolume
                player.setMediaSource(mediaSource)
                if (startPositionMs > 0L) {
                    player.seekTo(startPositionMs)
                }
                player.playWhenReady = true
                player.prepare()
                startTicker()
                emitCurrentSnapshot()
            }

            // 等待首帧就绪或快速失败（若直链 403/失效，则立即自动回退内置网页播放）
            val res = withTimeoutOrNull(6_500L) { readyDeferred.await() }
            if (res != null && res.isFailure) {
                if (activeSeq == seq) pauseIfActive()
                return res
            }
            return Result.success(Unit)
        }

        fun setPlaying(service: WebMusicService, play: Boolean): Boolean {
            if (!isActiveFor(service)) return false
            mainHandler.post {
                val p = exo ?: return@post
                if (activeService != service) return@post
                p.playWhenReady = play
                if (play) startTicker() else stopTicker()
                emitCurrentSnapshot()
            }
            return true
        }

        fun seekTo(service: WebMusicService, posMs: Long): Boolean {
            if (!isActiveFor(service)) return false
            mainHandler.post {
                val p = exo ?: return@post
                if (activeService != service) return@post
                p.seekTo(posMs.coerceAtLeast(0L))
                emitCurrentSnapshot()
            }
            return true
        }

        fun setVolume(service: WebMusicService, volume: Float): Boolean {
            if (!isActiveFor(service)) return false
            mainHandler.post {
                val p = exo ?: return@post
                if (activeService != service) return@post
                p.volume = volume.coerceIn(0f, 1f)
            }
            return true
        }

        fun setSpeed(service: WebMusicService, speed: Float): Boolean {
            if (!isActiveFor(service)) return false
            mainHandler.post {
                val p = exo ?: return@post
                if (activeService != service) return@post
                p.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2f))
            }
            return true
        }

        fun pauseIfActive(onlyService: WebMusicService? = null) {
            if (onlyService != null && activeService != onlyService) return
            activeService = null
            pendingInitResult?.cancel()
            pendingInitResult = null
            mainHandler.post {
                stopTicker()
                runCatching {
                    exo?.playWhenReady = false
                    exo?.stop()
                }
            }
        }
    }

    // ---------------- 隐形保活 DRM WebView 宿主 ----------------

    @SuppressLint("SetJavaScriptEnabled")
    private class ServiceWebEngine(
        private val appContext: Context,
        val service: WebMusicService,
    ) {
        private val readySignal = CompletableDeferred<Unit>()

        @Volatile
        var keepAwakeForAudio: Boolean = false

        val webView: WebView = object : WebView(appContext) {
            // 锁屏或切到后台时保持 Chromium 音频与定时器不被挂起
            override fun onWindowVisibilityChanged(visibility: Int) {
                if (keepAwakeForAudio) {
                    super.onWindowVisibilityChanged(View.VISIBLE)
                } else {
                    super.onWindowVisibilityChanged(visibility)
                }
            }
        }.apply {
            configureDrmWebView(this, allowPopups = false)
            addJavascriptInterface(JsHostBridge(appContext, service), "VoxMusicHost")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(this, DOCUMENT_START_SCRIPT, setOf("*"))
            }
            webViewClient = object : WebViewClient() {
                override fun onReceivedHttpAuthRequest(
                    view: WebView,
                    handler: android.webkit.HttpAuthHandler,
                    host: String?,
                    realm: String?,
                ) {
                    if (!com.aisub.player.net.AppProxy.handleWebViewHttpAuth(handler, host)) {
                        super.onReceivedHttpAuthRequest(view, handler, host, realm)
                    }
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url?.toString().orEmpty()
                    if (shouldBlockHeadlessResource(service, url)) {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view.evaluateJavascript(DOCUMENT_START_SCRIPT, null)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    view.evaluateJavascript(DOCUMENT_START_SCRIPT, null)
                    view.evaluateJavascript(ENGINE_RUNTIME_SCRIPT, null)
                    if (!readySignal.isCompleted) {
                        mainHandler.postDelayed({
                            if (!readySignal.isCompleted) readySignal.complete(Unit)
                        }, 300L)
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    val allowed = request.resources.filter {
                        it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                    }.toTypedArray()
                    if (allowed.isNotEmpty()) request.grant(allowed) else request.deny()
                }
            }
            loadUrl(initialEngineUrl(appContext, service))
        }

        fun notifyBridgeReady() {
            if (!readySignal.isCompleted) readySignal.complete(Unit)
        }

        suspend fun awaitReady() {
            withTimeoutOrNull(14_000L) { readySignal.await() }
            withContext(Dispatchers.Main.immediate) {
                webView.evaluateJavascript(ENGINE_RUNTIME_SCRIPT, null)
            }
        }

        suspend fun callRpc(method: String, args: JSONObject, timeoutMs: Long): String? {
            if (method == "playTrack") keepAwakeForAudio = true
            if (service == WebMusicService.APPLE_MUSIC) {
                attachAppleAuthArgs(appContext, args)
            }
            val reqId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<String>()
            pendingRpc[reqId] = deferred
            val quotedReq = JSONObject.quote(reqId)
            val quotedMethod = JSONObject.quote(method)
            val argsJson = args.toString()
            withContext(Dispatchers.Main.immediate) {
                webView.onResume()
                webView.resumeTimers()
                webView.evaluateJavascript(
                    "window.__voxBridge && window.__voxBridge.invoke($quotedReq, $quotedMethod, $argsJson);",
                    null,
                )
            }
            val res = withTimeoutOrNull(timeoutMs) { deferred.await() }
            pendingRpc.remove(reqId)
            return res
        }

        fun evalFireAndForget(js: String) {
            mainHandler.post {
                if (js.contains(".pause()") || js.contains(".cancelAndPause()")) keepAwakeForAudio = false
                if (js.contains(".resume()")) keepAwakeForAudio = true
                webView.evaluateJavascript(js, null)
            }
        }

        fun pauseOnly() {
            keepAwakeForAudio = false
            evalFireAndForget("window.__voxBridge && (window.__voxBridge.cancelAndPause ? window.__voxBridge.cancelAndPause() : window.__voxBridge.pause())")
        }

        fun destroy() {
            keepAwakeForAudio = false
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.destroy()
            }
        }
    }

    private class JsHostBridge(
        private val appContext: Context,
        private val service: WebMusicService,
    ) {
        @JavascriptInterface
        fun getActivePlaySeq(): Long = activePlaySeq

        @JavascriptInterface
        fun onRpcResult(reqId: String, jsonPayload: String) {
            completeRpc(reqId, jsonPayload)
        }

        @JavascriptInterface
        fun onSnapshot(jsonPayload: String) {
            dispatchSnapshot(service, jsonPayload)
        }

        @JavascriptInterface
        fun onAuthDetected(loggedIn: Boolean) {
            if (loggedIn) {
                markLoggedIn(appContext, service, true)
            }
        }

        @JavascriptInterface
        fun onAppleStorefront(sf: String) {
            if (service == WebMusicService.APPLE_MUSIC) {
                saveAppleStorefront(appContext, sf)
            }
        }

        @JavascriptInterface
        fun onBridgeReady() {
            engines[service]?.notifyBridgeReady()
        }
    }

    internal fun normalizeAppleStorefront(raw: String?): String? {
        val clean = raw?.trim()?.lowercase().orEmpty()
        return clean.takeIf { it.length == 2 && it.all { ch -> ch in 'a'..'z' } }
    }

    internal fun initialEngineUrl(context: Context, service: WebMusicService): String {
        if (service == WebMusicService.APPLE_MUSIC) {
            val sf = savedAppleStorefront(context)
            if (sf != null) return "https://music.apple.com/$sf/home"
        }
        return service.homeUrl
    }

    private fun savedAppleStorefront(context: Context): String? =
        normalizeAppleStorefront(
            context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
                .getString("apple_storefront", null),
        )

    private fun saveAppleStorefront(context: Context, raw: String?) {
        val sf = normalizeAppleStorefront(raw) ?: return
        context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("apple_storefront", sf)
            .apply()
    }

    @SuppressLint("SetJavaScriptEnabled")
    internal fun configureDrmWebView(webView: WebView, allowPopups: Boolean) {
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = allowPopups
            setSupportMultipleWindows(allowPopups)
            userAgentString = DESKTOP_CHROME_UA
        }
        runCatching {
            if (WebViewFeature.isFeatureSupported("REQUESTED_WITH_HEADER_ALLOW_LIST")) {
                val cls = Class.forName("androidx.webkit.WebSettingsCompat")
                val m = cls.getMethod("setRequestedWithHeaderOriginAllowList", WebSettings::class.java, Set::class.java)
                m.invoke(null, webView.settings, emptySet<String>())
            }
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
    }

    /**
     * 登录弹窗专用 WebView 配置：
     * - YouTube Music (Google 账号登录) 严禁篡改 UA 伪装桌面 Windows 或注入 navigator/fetch 钩子，
     *   必须保持原生 Android System WebView 指纹以与 HTTP Sec-CH-UA 客户端提示一致，避免触发 Google「此浏览器或应用可能不安全」拦截；
     * - 其余服务继续使用桌面 Chrome 视图与完整 Cookie 支持。
     */
    @SuppressLint("SetJavaScriptEnabled")
    internal fun configureLoginWebView(webView: WebView, service: WebMusicService) {
        if (service == WebMusicService.YOUTUBE_MUSIC) {
            with(webView.settings) {
                javaScriptEnabled = true
                domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
        } else {
            configureDrmWebView(webView, allowPopups = true)
        }
    }

    internal fun needsLoginHookScript(service: WebMusicService): Boolean =
        service == WebMusicService.APPLE_MUSIC || service == WebMusicService.SPOTIFY

    /**
     * 页面最早时机注入：
     * 1. 伪装桌面 Windows Chrome 的 `navigator.userAgentData` 与 `navigator.platform`，防止 Spotify/Apple Music 识别为手机端而禁用网页播放器；
     * 2. 拦截离屏创建的 `<audio>`/`<video>` EME 元素与 `navigator.mediaSession`，拿到毫秒级进度和播放控制权；
     * 3. 同时拦截 `fetch`（兼容 `URL` / `Request` 对象）与 `XMLHttpRequest`，捕获 Spotify 新版 TOTP `/api/token`、
     *    `client-token`、`spotify-app-version`、Device ID 以及 `pathfinder/v2/query` 持久化查询哈希与响应缓存。
     */
    internal const val DOCUMENT_START_SCRIPT = """
(function() {
  if (window.__voxDocHooked) return;
  window.__voxDocHooked = true;
  try {
    Object.defineProperty(navigator, 'platform', { get: function() { return 'Win32'; }, configurable: true });
    Object.defineProperty(navigator, 'maxTouchPoints', { get: function() { return 0; }, configurable: true });
    Object.defineProperty(navigator, 'userAgentData', {
      get: function() {
        return {
          brands: [
            { brand: 'Google Chrome', version: '131' },
            { brand: 'Chromium', version: '131' },
            { brand: 'Not_A Brand', version: '24' }
          ],
          mobile: false,
          platform: 'Windows',
          getHighEntropyValues: function() {
            return Promise.resolve({
              architecture: 'x86',
              bitness: '64',
              brands: this.brands,
              mobile: false,
              model: '',
              platform: 'Windows',
              platformVersion: '15.0.0',
              uaFullVersion: '131.0.0.0'
            });
          }
        };
      },
      configurable: true
    });
  } catch (e) {}

  window.__voxMediaPool = window.__voxMediaPool || [];
  window.__voxActionHandlers = window.__voxActionHandlers || {};
  window.__voxSpotifyHashes = window.__voxSpotifyHashes || {};
  window.__voxPathfinderCache = window.__voxPathfinderCache || {};

  function trackMediaEl(el) {
    if (!el || el.__voxTracked) return;
    el.__voxTracked = true;
    window.__voxMediaPool.push(el);
    el.addEventListener('play', function() { window.__voxActiveMedia = el; });
    el.addEventListener('playing', function() { window.__voxActiveMedia = el; });
    el.addEventListener('timeupdate', function() {
      if (!el.paused || !window.__voxActiveMedia) window.__voxActiveMedia = el;
    });
  }

  try {
    var origCreate = document.createElement.bind(document);
    document.createElement = function(tag) {
      var el = origCreate.apply(document, arguments);
      var t = String(tag || '').toLowerCase();
      if (t === 'audio' || t === 'video') trackMediaEl(el);
      return el;
    };
    var origPlay = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function() {
      trackMediaEl(this);
      window.__voxActiveMedia = this;
      return origPlay.apply(this, arguments);
    };
  } catch (e) {}

  try {
    if (navigator.mediaSession && navigator.mediaSession.setActionHandler) {
      var origSetHandler = navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
      navigator.mediaSession.setActionHandler = function(action, handler) {
        if (handler) window.__voxActionHandlers[action] = handler;
        return origSetHandler(action, handler);
      };
    }
  } catch (e) {}

  try {
    if (navigator.requestMediaKeySystemAccess) {
      var origRmksa = navigator.requestMediaKeySystemAccess.bind(navigator);
      navigator.requestMediaKeySystemAccess = function(keySystem, configs) {
        return origRmksa(keySystem, configs).catch(function(err) {
          if (Array.isArray(configs)) {
            var relaxed = configs.map(function(c) {
              if (!c || c.persistentState !== 'required') return c;
              var copy = {};
              Object.keys(c).forEach(function(k) { copy[k] = c[k]; });
              copy.persistentState = 'optional';
              return copy;
            });
            return origRmksa(keySystem, relaxed);
          }
          throw err;
        });
      };
    }
  } catch (e) {}

  function inspectHeaderPair(k, v) {
    if (!k || !v) return;
    var kl = String(k).toLowerCase();
    var vs = String(v).trim();
    var onApple = location.hostname.indexOf('apple.com') >= 0;
    if (kl === 'authorization' && vs.indexOf('Bearer ') === 0 && vs.length > 40) {
      var tok = vs.substring(7).trim();
      if (onApple) window.__voxAppleDevToken = tok;
      else window.__voxSpotifyToken = tok;
    } else if ((kl === 'media-user-token' || kl === 'music-user-token') && vs.length > 20) {
      window.__voxAppleUserToken = vs;
    } else if (kl === 'x-apple-client-version' && vs.length > 2) {
      window.__voxAppleClientVer = vs;
    } else if (kl === 'client-token' && vs.length > 20) {
      window.__voxSpotifyClientToken = vs;
    } else if (kl === 'spotify-app-version' && vs.length > 2) {
      window.__voxSpotifyAppVer = vs;
    }
  }

  function scanHeadersObj(hdrs) {
    if (!hdrs) return;
    try {
      if (typeof hdrs.forEach === 'function') {
        hdrs.forEach(function(val, key) { inspectHeaderPair(key, val); });
      } else if (Array.isArray(hdrs)) {
        for (var i = 0; i < hdrs.length; i++) {
          if (hdrs[i] && hdrs[i].length >= 2) inspectHeaderPair(hdrs[i][0], hdrs[i][1]);
        }
      } else if (typeof hdrs === 'object') {
        var keys = Object.keys(hdrs);
        for (var j = 0; j < keys.length; j++) inspectHeaderPair(keys[j], hdrs[keys[j]]);
      }
    } catch (e) {}
  }

  function inspectSpotifyUrlAndBody(url, bodyStr) {
    if (!url) return;
    try {
      var spHost = url.match(/^(https:\/\/[a-z0-9-]*spclient\.spotify\.com)/i);
      if (spHost) window.__voxSpotifySpClientOrigin = spHost[1];
      if (/track-playback\/v1\/devices|connect-state\/v1\/devices\/|player\/command\/from\//i.test(url)) {
        var m = url.match(/hobs_[A-Za-z0-9_-]+/);
        if (m) window.__voxSpotifyDeviceId = m[0];
        else {
          var mDev = url.match(/connect-state\/v1\/devices\/([A-Za-z0-9_-]{12,})/);
          if (mDev) window.__voxSpotifyDeviceId = mDev[1];
        }
      }
      if (/\/pathfinder\/v/i.test(url) && typeof bodyStr === 'string' && bodyStr.charAt(0) === '{') {
        var jb = JSON.parse(bodyStr);
        var op = jb && jb.operationName;
        var hash = jb && jb.extensions && jb.extensions.persistedQuery && jb.extensions.persistedQuery.sha256Hash;
        if (op && hash) window.__voxSpotifyHashes[op] = hash;
      }
    } catch (e) {}
  }

  function inspectSpotifyResponseJson(rUrl, j) {
    if (!j || typeof j !== 'object') return;
    try {
      if (/\/api\/token|get_access_token/i.test(rUrl)) {
        if (j.accessToken) {
          window.__voxSpotifyToken = j.accessToken;
          window.__voxSpotifyAnon = !!j.isAnonymous;
          if (j.accessTokenExpirationTimestampMs) {
            window.__voxSpotifyTokenExp = Number(j.accessTokenExpirationTimestampMs) || 0;
          }
        }
      } else if (/clienttoken\.spotify\.com\/v1\/clienttoken/i.test(rUrl)) {
        var gt = j.granted_token && j.granted_token.token;
        if (gt) window.__voxSpotifyClientToken = gt;
      } else if (/track-playback\/v1\/devices/i.test(rUrl)) {
        if (j.device_id) window.__voxSpotifyDeviceId = j.device_id;
      } else if (/\/pathfinder\/v/i.test(rUrl) && j.data) {
        if (j.data.me && j.data.me.libraryV3) window.__voxPathfinderCache.libraryV3 = j;
        if (j.data.home) window.__voxPathfinderCache.home = j;
        if (j.data.me && j.data.me.library && j.data.me.library.tracks) window.__voxPathfinderCache.fetchLibraryTracks = j;
      }
    } catch (e) {}
  }

  try {
    var origFetch = window.fetch;
    if (origFetch) {
      window.fetch = function(input, init) {
        var url = '';
        try {
          if (typeof input === 'string') url = input;
          else if (input && typeof input.href === 'string') url = input.href;
          else if (input && typeof input.url === 'string') url = input.url;
          else if (input) url = String(input);
          if (input && input.headers) scanHeadersObj(input.headers);
          if (init && init.headers) scanHeadersObj(init.headers);
          inspectSpotifyUrlAndBody(url, init && init.body);
        } catch (e) {}
        function retryOnAmpApi() {
          var altUrl = url.replace(/^https:\/\/api\.music\.apple\.com\//i, 'https://amp-api.music.apple.com/');
          var altHeaders = new Headers();
          var srcHeaders = (init && init.headers) || (input && input.headers) || null;
          if (srcHeaders) {
            new Headers(srcHeaders).forEach(function(v, k) {
              var kl = String(k).toLowerCase();
              if (kl === 'music-user-token' || kl === 'media-user-token') altHeaders.set('media-user-token', v);
              else if (kl === 'authorization' || kl === 'x-apple-client-version') altHeaders.set(kl, v);
            });
          }
          if (!altHeaders.get('media-user-token') && window.__voxAppleUserToken) {
            altHeaders.set('media-user-token', window.__voxAppleUserToken);
          }
          if (!altHeaders.get('authorization') && window.__voxAppleDevToken) {
            altHeaders.set('authorization', 'Bearer ' + window.__voxAppleDevToken);
          }
          var altInit = {};
          if (init) {
            Object.keys(init).forEach(function(k) { if (k !== 'headers') altInit[k] = init[k]; });
          }
          altInit.headers = altHeaders;
          return origFetch.call(window, altUrl, altInit);
        }
        return origFetch.apply(this, arguments).then(function(resp) {
          try {
            var rUrl = (resp && resp.url) || url || '';
            if (/\/api\/token|get_access_token|clienttoken\.spotify\.com|track-playback\/v1\/devices|\/pathfinder\/v/i.test(rUrl)) {
              resp.clone().json().then(function(j) {
                inspectSpotifyResponseJson(rUrl, j);
              }).catch(function(){});
            }
            if (resp && (resp.status === 401 || resp.status === 403 || resp.status >= 500) &&
                /^https:\/\/api\.music\.apple\.com\//i.test(url) && window.__voxAppleUserToken) {
              return retryOnAmpApi().catch(function() { return resp; });
            }
          } catch (e) {}
          return resp;
        }).catch(function(err) {
          if (/^https:\/\/api\.music\.apple\.com\//i.test(url)) {
            try { return retryOnAmpApi(); } catch (e2) {}
          }
          throw err;
        });
      };
    }
  } catch (e) {}

  try {
    var origXhrOpen = XMLHttpRequest.prototype.open;
    var origXhrSetHeader = XMLHttpRequest.prototype.setRequestHeader;
    var origXhrSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, url) {
      this.__voxUrl = typeof url === 'string' ? url : (url && url.href ? url.href : String(url || ''));
      return origXhrOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
      inspectHeaderPair(name, value);
      return origXhrSetHeader.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function(body) {
      var u = this.__voxUrl || '';
      inspectSpotifyUrlAndBody(u, body);
      if (/\/api\/token|get_access_token|clienttoken\.spotify\.com|track-playback\/v1\/devices|\/pathfinder\/v/i.test(u)) {
        this.addEventListener('load', function() {
          try {
            if (typeof this.responseText === 'string' && this.responseText.charAt(0) === '{') {
              inspectSpotifyResponseJson(u, JSON.parse(this.responseText));
            }
          } catch (e) {}
        });
      }
      return origXhrSend.apply(this, arguments);
    };
  } catch (e) {}
})();
"""

    /**
     * 运行时控制与曲库读取桥接脚本（同时适配 Apple Music `amp-api` + `MusicKit v3` 与 Spotify `pathfinder/v2/query` + Web API）。
     */
    private val ENGINE_RUNTIME_SCRIPT: String by lazy {
        ENGINE_RUNTIME_SCRIPT_PART_1 + ENGINE_RUNTIME_SCRIPT_PART_2
    }

    private const val ENGINE_RUNTIME_SCRIPT_PART_1 = """
(function() {
  if (window.__voxBridge) return;
  var isApple = location.hostname.indexOf('apple.com') >= 0;
  var isSpotify = location.hostname.indexOf('spotify.com') >= 0;

  var APPLE_WEBPLAY_FALLBACK_JWT = 'eyJ0eXAiOiJKV1QiLCJhbGciOiJFUzI1NiIsImtpZCI6IldlYlBsYXlLaWQifQ.eyJpc3MiOiJBTVBXZWJQbGF5IiwiaWF0IjoxNzkzOTAwNzA4LCJleHAiOjE3OTk5NDg3MDgsInJvb3RfaHR0cHNfb3JpZ2luIjpbImFwcGxlLmNvbSJdfQ.7L-PYJHjO8PpFdhKS-OSkf_snyFvg5cq-JDERUs_N_UcUX9Vk0kf1WLatgDeEvhB_Arg1b5Tl-99G1v6hUwH0A';

  function sleep(ms) { return new Promise(function(r) { setTimeout(r, ms); }); }
  function runSafe(fn) { try { return fn(); } catch (e) { return null; } }

  function bestMedia() {
    var dom = document.querySelectorAll('audio,video');
    for (var a = 0; a < dom.length; a++) {
      if (!dom[a].paused && !dom[a].ended && dom[a].readyState >= 2) return dom[a];
    }
    var pool = window.__voxMediaPool || [];
    for (var b = pool.length - 1; b >= 0; b--) {
      if (!pool[b].paused && !pool[b].ended && pool[b].readyState >= 2) return pool[b];
    }
    if (window.__voxActiveMedia && !isNaN(window.__voxActiveMedia.duration)) return window.__voxActiveMedia;
    for (var i = 0; i < dom.length; i++) {
      if (!dom[i].paused || dom[i].currentTime > 0 || dom[i].duration > 0) return dom[i];
    }
    for (var j = pool.length - 1; j >= 0; j--) {
      if (!pool[j].paused || pool[j].duration > 0) return pool[j];
    }
    return pool[pool.length - 1] || dom[0] || null;
  }

  function readDocCookie(name) {
    try {
      var prefix = name + '=';
      var parts = (document.cookie || '').split(';');
      for (var i = 0; i < parts.length; i++) {
        var c = parts[i].trim();
        if (c.indexOf(prefix) === 0) {
          var raw = c.substring(prefix.length).trim().replace(/^"|"$/g, '');
          if (!raw) continue;
          return raw.indexOf('%') >= 0 ? decodeURIComponent(raw) : raw;
        }
      }
    } catch (e) {}
    return '';
  }

  function getAppleDevToken(mk) {
    if (window.__voxAppleDevToken) return window.__voxAppleDevToken;
    if (mk && mk.developerToken) return mk.developerToken;
    return APPLE_WEBPLAY_FALLBACK_JWT;
  }

  function getAppleUserToken(mk, args) {
    if (window.__voxAppleUserToken) return window.__voxAppleUserToken;
    var fromCookie = readDocCookie('media-user-token') || readDocCookie('music-user-token');
    if (fromCookie) {
      window.__voxAppleUserToken = fromCookie;
      return fromCookie;
    }
    if (args && args._cookieMut) {
      window.__voxAppleUserToken = String(args._cookieMut);
      return window.__voxAppleUserToken;
    }
    if (mk && mk.musicUserToken) return mk.musicUserToken;
    try {
      for (var i = 0; i < localStorage.length; i++) {
        var k = localStorage.key(i) || '';
        var v = localStorage.getItem(k) || '';
        if ((/media-user-token|music-user-token/i.test(k) || (k.indexOf('music.') === 0 && /\.u$/.test(k))) && v.length > 25) {
          return v.replace(/^"|"$/g, '');
        }
      }
    } catch (e) {}
    return '';
  }

  function reportAppleStorefront(sf) {
    var clean = String(sf || '').trim().toLowerCase();
    if (!/^[a-z]{2}$/.test(clean)) return '';
    window.__voxAppleAccountStorefront = clean;
    window.__voxAppleStorefront = clean;
    try {
      if (window.VoxMusicHost && typeof window.VoxMusicHost.onAppleStorefront === 'function') {
        window.VoxMusicHost.onAppleStorefront(clean);
      }
    } catch (e) {}
    return clean;
  }

  function unlockAppleFullPlayback(inst, wantSf) {
    if (!inst) return;
    try { inst.restrictedEnabled = false; } catch (e) {}
    try { inst.playbackMode = 1; } catch (e) {}
    try { inst.previewOnly = false; } catch (e) {}
    try {
      if (inst._services && inst._services.mediaItemPlayback) {
        inst._services.mediaItemPlayback.previewOnly = false;
      }
      if (wantSf && inst._services && inst._services.apiManager && inst._services.apiManager.store && inst._services.apiManager.store.storekit) {
        inst._services.apiManager.store.storekit.storefrontCountryCode = wantSf;
      }
    } catch (e) {}
    if (!inst.__voxPreviewUnlocked) {
      inst.__voxPreviewUnlocked = true;
      try {
        Object.defineProperty(inst, 'previewOnly', {
          get: function() { return false; },
          set: function() {
            try {
              if (this._services && this._services.mediaItemPlayback) {
                this._services.mediaItemPlayback.previewOnly = false;
              }
            } catch (e2) {}
          },
          configurable: true
        });
      } catch (e) {}
    }
  }

  async function syncAppleMusicKitAuth(inst, sf, args, awaitMe) {
    if (!inst) return inst;
    var mut = getAppleUserToken(inst, args);
    if (mut && (!inst.musicUserToken || inst.musicUserToken !== mut || !inst.isAuthorized)) {
      try { inst.musicUserToken = mut; } catch (e) {}
    }
    var wantSf = window.__voxAppleAccountStorefront || sf || '';
    if (mut) {
      unlockAppleFullPlayback(inst, wantSf);
    }
    if (wantSf && inst.storefrontId !== wantSf) {
      try { inst.storefrontId = wantSf; } catch (e) {}
      try {
        if (typeof inst.changeUserStorefront === 'function') {
          if (awaitMe) await inst.changeUserStorefront(wantSf);
          else inst.changeUserStorefront(wantSf).catch(function(){});
        }
      } catch (e) {}
    }
    if (mut && (!window.__voxAppleMeSynced || !window.__voxAppleAccountStorefront)) {
      var runMeSync = async function() {
        try {
          if (typeof inst.me === 'function') {
            var meRes = await inst.me();
            var subSf = meRes && meRes.subscription && meRes.subscription.storefront;
            if (subSf) {
              var realSf = reportAppleStorefront(subSf);
              if (realSf && inst.storefrontId !== realSf) {
                try { inst.storefrontId = realSf; } catch (e) {}
                try {
                  if (typeof inst.changeUserStorefront === 'function') await inst.changeUserStorefront(realSf);
                } catch (e) {}
              }
              unlockAppleFullPlayback(inst, realSf || wantSf);
            }
            if (meRes && meRes.subscription && meRes.subscription.active) {
              window.__voxAppleMeSynced = true;
            }
          }
        } catch (e) {}
      };
      if (awaitMe) {
        await runMeSync();
      } else if (!window.__voxAppleMeInflight) {
        window.__voxAppleMeInflight = true;
        runMeSync().finally(function() { window.__voxAppleMeInflight = false; });
      }
    }
    if (mut) {
      unlockAppleFullPlayback(inst, window.__voxAppleAccountStorefront || wantSf);
    }
    return inst;
  }

  async function ensureAppleMusicKit(sf, args, awaitMe) {
    var existing = window.MusicKit && window.MusicKit.getInstance ? runSafe(function(){ return window.MusicKit.getInstance(); }) : null;
    if (existing && (existing.developerToken || existing.api)) {
      return await syncAppleMusicKitAuth(existing, sf, args, !!awaitMe);
    }

    // music.apple.com 默认按需懒加载 MusicKit；预热或播放时若尚未加载则主动从同源路径挂载
    if (!window.MusicKit) {
      if (!window.__voxMkLoadPromise) {
        window.__voxMkLoadPromise = new Promise(function(resolve) {
          var s = document.createElement('script');
          s.src = '/includes/js-cdn/musickit/v3/musickit.js';
          s.async = true;
          s.onload = function() { resolve(true); };
          s.onerror = function() { resolve(false); };
          (document.head || document.documentElement).appendChild(s);
          setTimeout(function() { resolve(false); }, 6500);
        });
      }
      await window.__voxMkLoadPromise;
    }
    var deadline = Date.now() + 4500;
    while (Date.now() < deadline && !window.MusicKit) {
      await sleep(100);
    }
    if (window.MusicKit) {
      var inst = window.MusicKit.getInstance ? runSafe(function(){ return window.MusicKit.getInstance(); }) : null;
      if (!inst && typeof window.MusicKit.configure === 'function') {
        try {
          var cfgRes = await window.MusicKit.configure({
            developerToken: getAppleDevToken(null),
            app: { name: 'Apple Music', build: '2646.4.0' },
            bitrate: 256,
            persist: 'cookie',
            storefrontId: sf || (args && args._savedSf) || 'us'
          });
          inst = cfgRes || (window.MusicKit.getInstance ? runSafe(function(){ return window.MusicKit.getInstance(); }) : null);
        } catch (e) {
          inst = window.MusicKit.getInstance ? runSafe(function(){ return window.MusicKit.getInstance(); }) : null;
        }
      }
      return await syncAppleMusicKitAuth(inst, sf, args, !!awaitMe);
    }
    return null;
  }

  function formatAppleArtwork(art, size) {
    if (!art || !art.url) return '';
    return String(art.url)
      .replace('{w}', String(size || 500))
      .replace('{h}', String(size || 500))
      .replace('{c}', 'bb')
      .replace('{f}', 'jpg');
  }

  /**
   * 直接请求 `https://amp-api.music.apple.com`：
   * 注意 Apple CORS `Access-Control-Allow-Headers` 仅允许小写 `authorization, media-user-token, x-apple-client-version`。
   */
  async function appleApi(mk, path, queryObj, args) {
    var devTok = getAppleDevToken(mk);
    var mut = getAppleUserToken(mk, args);
    var qs = '';
    if (queryObj) {
      var parts = [];
      Object.keys(queryObj).forEach(function(k) {
        if (queryObj[k] !== undefined && queryObj[k] !== null) {
          parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(queryObj[k])));
        }
      });
      if (parts.length) qs = '?' + parts.join('&');
    }
    var headers = { 'authorization': 'Bearer ' + devTok };
    if (mut) headers['media-user-token'] = mut;
    if (window.__voxAppleClientVer) headers['x-apple-client-version'] = window.__voxAppleClientVer;
    try {
      var r = await fetch('https://amp-api.music.apple.com' + path + qs, { headers: headers });
      if (!r.ok) return null;
      return await r.json();
    } catch (e) {
      return null;
    }
  }

  async function detectAppleStorefront(mk, args, forceNetwork) {
    if (!forceNetwork && window.__voxAppleAccountStorefront) return window.__voxAppleAccountStorefront;
    var mut = getAppleUserToken(mk, args);
    if (!forceNetwork && args && args._savedSf && /^[a-z]{2}$/i.test(String(args._savedSf))) {
      var savedFast = String(args._savedSf).toLowerCase();
      window.__voxAppleStorefront = savedFast;
      if (mut && !window.__voxAppleSfBgChecked) {
        window.__voxAppleSfBgChecked = true;
        appleApi(mk, '/v1/me/account', { meta: 'subscription', platform: 'web' }, args).then(function(acctData) {
          var subSf = acctData && acctData.meta && acctData.meta.subscription && acctData.meta.subscription.storefront;
          if (subSf) reportAppleStorefront(subSf);
        }).catch(function(){});
      }
      return savedFast;
    }
    if (mut) {
      var acctData = await appleApi(mk, '/v1/me/account', { meta: 'subscription', platform: 'web' }, args);
      var subSf = acctData && acctData.meta && acctData.meta.subscription && acctData.meta.subscription.storefront;
      if (subSf) {
        var normalizedSub = reportAppleStorefront(subSf);
        if (normalizedSub) return normalizedSub;
      }
      var sfData = await appleApi(mk, '/v1/me/storefront', { platform: 'web' }, args);
      var sfId = sfData && sfData.data && sfData.data[0] && sfData.data[0].id;
      if (sfId) {
        var normalizedSf = reportAppleStorefront(sfId);
        if (normalizedSf) return normalizedSf;
      }
    }
    if (args && args._savedSf && /^[a-z]{2}$/i.test(String(args._savedSf))) {
      var saved = String(args._savedSf).toLowerCase();
      window.__voxAppleStorefront = saved;
      return saved;
    }
    if (mk && mk.isAuthorized && mk.storefrontCountryCode && /^[a-z]{2}$/i.test(String(mk.storefrontCountryCode))) {
      return reportAppleStorefront(mk.storefrontCountryCode);
    }
    if (window.__voxAppleStorefront) return window.__voxAppleStorefront;
    if (mk && mk.storefrontId && /^[a-z]{2}$/i.test(String(mk.storefrontId))) {
      window.__voxAppleStorefront = String(mk.storefrontId).toLowerCase();
      return window.__voxAppleStorefront;
    }
    var seg = (location.pathname || '').split('/').filter(Boolean)[0] || '';
    if (/^[a-z]{2}$/i.test(seg) && seg.toLowerCase() !== 'library') {
      window.__voxAppleStorefront = seg.toLowerCase();
      return window.__voxAppleStorefront;
    }
    var itua = readDocCookie('itua');
    if (itua && /^[a-z]{2,3}$/i.test(itua)) {
      window.__voxAppleStorefront = itua.toLowerCase();
      return window.__voxAppleStorefront;
    }
    return 'us';
  }

  function mapAppleResource(r) {
    if (!r || !r.attributes) return null;
    var a = r.attributes;
    var catRel = r.relationships && r.relationships.catalog && r.relationships.catalog.data && r.relationships.catalog.data[0];
    var ca = (catRel && catRel.attributes) || {};
    var t = r.type || '';
    var itemType = 'track';
    if (t.indexOf('playlist') >= 0) itemType = 'playlist';
    else if (t.indexOf('album') >= 0) itemType = 'album';
    else if (t.indexOf('artist') >= 0) itemType = 'artist';
    var playId = (a.playParams && (a.playParams.catalogId || a.playParams.id)) || (catRel && catRel.id) || r.id;
    var descObj = a.description || a.editorialNotes || ca.description || ca.editorialNotes || null;
    var desc = descObj ? (descObj.standard || descObj.short || '') : '';
    var rawDate = a.releaseDate || ca.releaseDate || '';
    var yr = rawDate ? parseInt(String(rawDate).substring(0, 4), 10) : 0;
    var art = a.artwork || ca.artwork || null;
    var title = a.name || ca.name || '';
    if (!title) return null;
    return {
      id: itemType === 'track' ? String(playId) : (t + '|' + r.id),
      type: itemType,
      title: title,
      artist: a.artistName || a.curatorName || ca.artistName || ca.curatorName || '',
      album: a.albumName || ca.albumName || '',
      summary: String(desc || '').replace(/<[^>]+>/g, ''),
      cover: formatAppleArtwork(art, 500),
      durationMs: a.durationInMillis || ca.durationInMillis || 0,
      count: a.trackCount || ca.trackCount || 0,
      year: yr > 1900 ? yr : 0,
      webUrl: a.url || ca.url || ''
    };
  }

  function dedupeAppleItems(list) {
    var seen = {};
    var out = [];
    for (var i = 0; i < list.length; i++) {
      var it = list[i];
      if (!it || !it.id || seen[it.id]) continue;
      seen[it.id] = true;
      out.push(it);
    }
    return out;
  }

  function extractAppleRecommendations(recJson, wantType) {
    var list = [];
    var groups = (recJson && recJson.data) || [];
    for (var i = 0; i < groups.length; i++) {
      var contents = groups[i] && groups[i].relationships && groups[i].relationships.contents && groups[i].relationships.contents.data;
      if (!Array.isArray(contents)) continue;
      for (var j = 0; j < contents.length; j++) {
        var mapped = mapAppleResource(contents[j]);
        if (mapped && mapped.type === wantType) list.push(mapped);
      }
    }
    return dedupeAppleItems(list);
  }

  // ---------------- Spotify 新版 TOTP 会话令牌与 Pathfinder v2 GraphQL 引擎 ----------------

  var SPOTIFY_HASHES = {
    fetchLibraryTracks: '087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240',
    libraryV3: '390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455',
    fetchPlaylist: '21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf',
    getAlbum: '0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f',
    searchSuggestions: 'f244254b94c0e824d458ac216e0f8406a73f2f69a9ff52831a2f78fa774ff6ce',
    assistedCurationSearch: 'f78953bf9207d73493c27284103f5aeb6e728876d5793851bf79bc706127ff70',
    home: '5fb7da7a03ee2776c0670856609cb85a189a3cecc36cc160b91cde79063b9cf1'
  };

  async function ensureSpotifyToken(maxWaitMs) {
    var exp = Number(window.__voxSpotifyTokenExp || 0);
    if (window.__voxSpotifyToken && (!exp || Date.now() < exp - 30000)) {
      return window.__voxSpotifyToken;
    }
    var limit = maxWaitMs || 5500;
    var deadline = Date.now() + limit;
    var triedActiveFetch = false;
    while (Date.now() < deadline) {
      exp = Number(window.__voxSpotifyTokenExp || 0);
      if (window.__voxSpotifyToken && (!exp || Date.now() < exp - 30000)) {
        return window.__voxSpotifyToken;
      }
      if (!triedActiveFetch && (deadline - Date.now()) < (limit - 1200)) {
        triedActiveFetch = true;
        try {
          var tr = await fetch('https://open.spotify.com/get_access_token?reason=transport&productType=web_player', { credentials: 'include' });
          if (tr && tr.ok) {
            var tj = await tr.json();
            if (tj && tj.accessToken) {
              window.__voxSpotifyToken = tj.accessToken;
              window.__voxSpotifyAnon = !!tj.isAnonymous;
              if (tj.accessTokenExpirationTimestampMs) window.__voxSpotifyTokenExp = Number(tj.accessTokenExpirationTimestampMs) || 0;
              return tj.accessToken;
            }
          }
        } catch (e) {}
      }
      await sleep(180);
    }
    return window.__voxSpotifyToken || '';
  }

  function spotifyAuthHeaders(tok) {
    var h = {
      'Authorization': 'Bearer ' + tok,
      'app-platform': 'WebPlayer',
      'spotify-app-version': window.__voxSpotifyAppVer || '896000000'
    };
    if (window.__voxSpotifyClientToken) h['client-token'] = window.__voxSpotifyClientToken;
    return h;
  }

  async function spotifyApi(path) {
    var tok = await ensureSpotifyToken(10000);
    if (!tok) return null;
    try {
      var r = await fetch('https://api.spotify.com/v1' + path, {
        headers: spotifyAuthHeaders(tok)
      });
      if (!r.ok) return null;
      return await r.json();
    } catch (e) {
      return null;
    }
  }

  async function spotifyPathfinder(opName, variables) {
    var tok = await ensureSpotifyToken(11000);
    if (!tok) return null;
    var hash = (window.__voxSpotifyHashes && window.__voxSpotifyHashes[opName]) || SPOTIFY_HASHES[opName];
    if (!hash) return null;
    try {
      var hdrs = spotifyAuthHeaders(tok);
      hdrs['Content-Type'] = 'application/json;charset=UTF-8';
      var r = await fetch('https://api-partner.spotify.com/pathfinder/v2/query', {
        method: 'POST',
        headers: hdrs,
        body: JSON.stringify({
          variables: variables || {},
          operationName: opName,
          extensions: { persistedQuery: { version: 1, sha256Hash: hash } }
        })
      });
      if (!r.ok) return null;
      return await r.json();
    } catch (e) {
      return null;
    }
  }

  function bestSpotifyCover(sources) {
    if (!Array.isArray(sources) || !sources.length) return '';
    var best = sources[0];
    for (var i = 1; i < sources.length; i++) {
      var w = sources[i].width || sources[i].maxWidth || 0;
      var bw = best.width || best.maxWidth || 0;
      if (w > bw && w <= 640) best = sources[i];
    }
    return (best && best.url) || '';
  }

  function spotifyUriId(uri) {
    if (!uri || typeof uri !== 'string') return '';
    var parts = uri.split(':');
    return parts[parts.length - 1] || '';
  }

  function mapSpotifyTrack(t, albumFallback) {
    if (!t || !t.id || !t.name) return null;
    var artists = (t.artists || []).map(function(x){ return x.name; }).filter(Boolean).join(' / ');
    var alb = t.album || albumFallback || {};
    var imgs = alb.images || [];
    var cover = imgs.length ? imgs[0].url : '';
    var yr = alb.release_date ? parseInt(String(alb.release_date).substring(0, 4), 10) : 0;
    return {
      id: t.id,
      type: 'track',
      title: t.name,
      artist: artists,
      album: alb.name || '',
      cover: cover,
      durationMs: t.duration_ms || 0,
      year: yr > 1900 ? yr : 0,
      webUrl: 'https://open.spotify.com/track/' + t.id
    };
  }

  function mapPathfinderTrackNode(node, albumFallback) {
    if (!node || typeof node !== 'object') return null;
    var t = node;
    if (t.itemV2 && t.itemV2.data) t = t.itemV2.data;
    else if (t.track && t.track.data) t = t.track.data;
    else if (t.track && t.track.uri) t = t.track;
    else if (t.item && t.item.data) t = t.item.data;
    else if (t.data && (t.data.__typename === 'Track' || t.data.uri)) t = t.data;

    var uri = t.uri || t._uri || (node.track && node.track._uri) || '';
    if (uri.indexOf('spotify:track:') !== 0 && t.__typename !== 'Track') return null;
    var id = spotifyUriId(uri) || t.id || '';
    var name = t.name || '';
    if (!id || !name) return null;

    var artistNames = [];
    var aItems = (t.artists && t.artists.items) || (Array.isArray(t.artists) ? t.artists : []);
    for (var i = 0; i < aItems.length; i++) {
      var an = (aItems[i] && aItems[i].profile && aItems[i].profile.name) || (aItems[i] && aItems[i].name) || '';
      if (an) artistNames.push(an);
    }

    var alb = t.albumOfTrack || albumFallback || {};
    var albName = alb.name || '';
    var cover = '';
    if (alb.coverArt && alb.coverArt.sources) cover = bestSpotifyCover(alb.coverArt.sources);
    else if (alb.images && alb.images.length) cover = alb.images[0].url || '';

    var dur = (t.duration && t.duration.totalMilliseconds) ||
              (t.trackDuration && t.trackDuration.totalMilliseconds) ||
              t.duration_ms || 0;
    var yr = (alb.date && alb.date.year) || 0;
    return {
      id: id,
      type: 'track',
      title: name,
      artist: artistNames.join(' / '),
      album: albName,
      cover: cover,
      durationMs: dur,
      year: yr > 1900 ? yr : 0,
      webUrl: 'https://open.spotify.com/track/' + id
    };
  }

  function mapPathfinderContainerNode(rawWrapper) {
    if (!rawWrapper || typeof rawWrapper !== 'object') return null;
    var d = rawWrapper;
    if (d.item && d.item.data) d = d.item.data;
    else if (d.data) d = d.data;

    var uri = d.uri || d._uri || (rawWrapper.item && rawWrapper.item._uri) || '';
    var tn = d.__typename || '';
    if (tn === 'LibraryPseudoPlaylist' || uri === 'spotify:collection:tracks') {
      var imgP = (d.image && d.image.sources && bestSpotifyCover(d.image.sources)) || '';
      return {
        id: 'playlist|liked',
        type: 'playlist',
        title: d.name || '我喜欢的音乐',
        summary: 'Spotify 已点赞收藏的歌曲',
        cover: imgP,
        count: d.count || 0
      };
    }
    if (tn === 'Playlist' || uri.indexOf('spotify:playlist:') === 0) {
      var pid = spotifyUriId(uri);
      if (!pid || !d.name) return null;
      var pSources = (d.images && d.images.items && d.images.items[0] && d.images.items[0].sources) ||
                     (d.coverArt && d.coverArt.sources) || [];
      return {
        id: 'playlist|' + pid,
        type: 'playlist',
        title: d.name,
        artist: (d.ownerV2 && d.ownerV2.data && d.ownerV2.data.name) || '',
        summary: String(d.description || '').replace(/<[^>]+>/g, ''),
        cover: bestSpotifyCover(pSources),
        count: (d.attributes && d.attributes.length) || 0
      };
    }
    if (tn === 'Album' || uri.indexOf('spotify:album:') === 0) {
      var aid = spotifyUriId(uri);
      if (!aid || !d.name) return null;
      var aArtists = ((d.artists && d.artists.items) || []).map(function(a) {
        return (a && a.profile && a.profile.name) || (a && a.name) || '';
      }).filter(Boolean).join(' / ');
      var aSources = (d.coverArt && d.coverArt.sources) || [];
      var yr = (d.date && d.date.year) || 0;
      return {
        id: 'album|' + aid,
        type: 'album',
        title: d.name,
        artist: aArtists,
        cover: bestSpotifyCover(aSources),
        year: yr > 1900 ? yr : 0,
        count: 0
      };
    }
    return null;
  }

  function collectDeepEntities(root, wantType, limit) {
    var results = [];
    var seen = {};
    function walk(obj, depth) {
      if (!obj || typeof obj !== 'object' || depth > 14 || results.length >= limit) return;
      if (wantType === 'track') {
        var tr = mapPathfinderTrackNode(obj);
        if (tr && !seen[tr.id]) {
          seen[tr.id] = true;
          results.push(tr);
          return;
        }
      } else {
        var ct = mapPathfinderContainerNode(obj);
        if (ct && ct.type === wantType && !seen[ct.id]) {
          seen[ct.id] = true;
          results.push(ct);
          return;
        }
      }
      if (Array.isArray(obj)) {
        for (var i = 0; i < obj.length && results.length < limit; i++) walk(obj[i], depth + 1);
      } else {
        var keys = Object.keys(obj);
        for (var j = 0; j < keys.length && results.length < limit; j++) {
          var k = keys[j];
          if (k === 'extensions') continue;
          walk(obj[k], depth + 1);
        }
      }
    }
    walk(root, 0);
    return results;
  }

  async function getSpotifyLibraryV3(filterName) {
    if (!filterName && window.__voxPathfinderCache && window.__voxPathfinderCache.libraryV3) {
      return window.__voxPathfinderCache.libraryV3;
    }
    var vars = {
      filters: filterName ? [filterName] : [],
      order: null,
      textFilter: null,
      features: ['LIKED_SONGS', 'YOUR_EPISODES_V2', 'PRERELEASES', 'EVENTS'],
      limit: 50,
      offset: 0,
      flatten: false,
      expandedFolders: [],
      folderUri: null,
      includeFoldersWhenFlattening: true
    };
    var res = await spotifyPathfinder('libraryV3', vars);
    if (res && res.data && res.data.me && res.data.me.libraryV3) return res;
    return (window.__voxPathfinderCache && window.__voxPathfinderCache.libraryV3) || null;
  }

  async function loadSpotifyPlaylistTracks(playlistId) {
    if (playlistId === 'liked') {
      var fl = await spotifyPathfinder('fetchLibraryTracks', { offset: 0, limit: 80 });
      var flItems = fl && fl.data && fl.data.me && fl.data.me.library && fl.data.me.library.tracks && fl.data.me.library.tracks.items;
      if (Array.isArray(flItems) && flItems.length) {
        return flItems.map(function(x) { return mapPathfinderTrackNode(x); }).filter(Boolean);
      }
      var st = await spotifyApi('/me/tracks?limit=50');
      return (((st && st.items) || []).map(function(x) { return mapSpotifyTrack(x && x.track); })).filter(Boolean);
    }
    var pf = await spotifyPathfinder('fetchPlaylist', {
      uri: 'spotify:playlist:' + playlistId,
      offset: 0,
      limit: 100,
      enableWatchFeedEntrypoint: false,
      includeEpisodeContentRatingsV2: false
    });
    var pItems = pf && pf.data && pf.data.playlistV2 && pf.data.playlistV2.content && pf.data.playlistV2.content.items;
    if (Array.isArray(pItems) && pItems.length) {
      var mapped = pItems.map(function(x) { return mapPathfinderTrackNode(x); }).filter(Boolean);
      if (mapped.length) return mapped;
    }
    var ptr = await spotifyApi('/playlists/' + playlistId + '/tracks?limit=100');
    return (((ptr && ptr.items) || []).map(function(x) { return mapSpotifyTrack(x && x.track); })).filter(Boolean);
  }

  async function loadSpotifyAlbumTracks(albumId) {
    var pf = await spotifyPathfinder('getAlbum', {
      uri: 'spotify:album:' + albumId,
      locale: '',
      offset: 0,
      limit: 50
    });
    var au = pf && pf.data && pf.data.albumUnion;
    if (au && au.tracksV2 && Array.isArray(au.tracksV2.items)) {
      var mapped = au.tracksV2.items.map(function(x) { return mapPathfinderTrackNode(x, au); }).filter(Boolean);
      if (mapped.length) return mapped;
    }
    var albInfo = await spotifyApi('/albums/' + albumId);
    return ((((albInfo && albInfo.tracks) || {}).items || []).map(function(t) { return mapSpotifyTrack(t, albInfo); })).filter(Boolean);
  }

  async function loadSpotifyTracksSmart() {
    // 1. Pathfinder v2: 已点赞收藏歌曲 (Liked Songs)
    var fl = (window.__voxPathfinderCache && window.__voxPathfinderCache.fetchLibraryTracks) ||
             await spotifyPathfinder('fetchLibraryTracks', { offset: 0, limit: 60 });
    var flItems = fl && fl.data && fl.data.me && fl.data.me.library && fl.data.me.library.tracks && fl.data.me.library.tracks.items;
    if (Array.isArray(flItems) && flItems.length) {
      var list1 = flItems.map(function(x) { return mapPathfinderTrackNode(x); }).filter(Boolean);
      if (list1.length) return list1;
    }

    // 2. Web API: /me/tracks 或最近播放
    var st = await spotifyApi('/me/tracks?limit=50');
    if (st && Array.isArray(st.items) && st.items.length) {
      var list2 = st.items.map(function(x) { return mapSpotifyTrack(x && x.track); }).filter(Boolean);
      if (list2.length) return list2;
    }
    var recent = await spotifyApi('/me/player/recently-played?limit=40');
    if (recent && Array.isArray(recent.items) && recent.items.length) {
      var seenR = {};
      var listR = [];
      for (var r = 0; r < recent.items.length; r++) {
        var tr = mapSpotifyTrack(recent.items[r] && recent.items[r].track);
        if (tr && !seenR[tr.id]) { seenR[tr.id] = true; listR.push(tr); }
      }
      if (listR.length) return listR;
    }

    // 3. 若账号未单独点赞歌曲，自动展开用户首个歌单中的歌曲
    var lib = await getSpotifyLibraryV3('Playlists');
    var playlists = collectDeepEntities(lib, 'playlist', 10);
    for (var p = 0; p < playlists.length; p++) {
      var pid = String(playlists[p].id || '').split('|')[1] || '';
      if (pid && pid !== 'liked') {
        var pTracks = await loadSpotifyPlaylistTracks(pid);
        if (pTracks.length) return pTracks;
      }
    }

    // 4. 从首页个性化推荐缓存或首个推荐歌单中提取可播放曲目
    var homeData = (window.__voxPathfinderCache && window.__voxPathfinderCache.home) ||
                   await spotifyPathfinder('home', { timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone || 'Asia/Shanghai', sp_t: '', country: '' });
    if (homeData) {
      var hTracks = collectDeepEntities(homeData, 'track', 40);
      if (hTracks.length) return hTracks;
      var hPlaylists = collectDeepEntities(homeData, 'playlist', 5);
      for (var hp = 0; hp < hPlaylists.length; hp++) {
        var hpid = String(hPlaylists[hp].id || '').split('|')[1] || '';
        if (hpid) {
          var hpTracks = await loadSpotifyPlaylistTracks(hpid);
          if (hpTracks.length) return hpTracks;
        }
      }
    }
    return [];
  }

  async function searchSpotifySmart(query) {
    var pf = await spotifyPathfinder('searchSuggestions', {
      query: query,
      limit: 30,
      numberOfTopResults: 30,
      offset: 0,
      includeAuthors: false,
      includeAlbumPreReleases: true,
      includeEpisodeContentRatingsV2: false
    });
    if (pf && pf.data && pf.data.searchV2) {
      var sv = pf.data.searchV2;
      var tracks = collectDeepEntities(sv.tracksV2 || sv.topResultsV2 || sv, 'track', 25);
      var albums = collectDeepEntities(sv.albumsV2 || sv.topResultsV2 || sv, 'album', 10);
      var playlists = collectDeepEntities(sv.playlists || sv.topResultsV2 || sv, 'playlist', 10);
      var combined = tracks.concat(albums).concat(playlists);
      if (combined.length) return combined;
    }
    var ac = await spotifyPathfinder('assistedCurationSearch', { searchTerm: query, limit: 25, offset: 0 });
    if (ac && ac.data) {
      var acTracks = collectDeepEntities(ac.data, 'track', 25);
      if (acTracks.length) return acTracks;
    }
    var sq = encodeURIComponent(query || '');
    var ss = await spotifyApi('/search?type=track,album,playlist&limit=20&q=' + sq);
    var sOut = [];
    if (ss && ss.tracks && ss.tracks.items) {
      sOut = sOut.concat(ss.tracks.items.map(function(t){ return mapSpotifyTrack(t); }));
    }
    if (ss && ss.albums && ss.albums.items) {
      sOut = sOut.concat(ss.albums.items.map(function(al){
        return {
          id: 'album|' + al.id,
          type: 'album',
          title: al.name || '',
          artist: (al.artists || []).map(function(a){ return a.name; }).join(' / '),
          cover: (al.images && al.images[0] && al.images[0].url) || '',
          count: al.total_tracks || 0
        };
      }));
    }
    if (ss && ss.playlists && ss.playlists.items) {
      sOut = sOut.concat(ss.playlists.items.map(function(pl){
        if (!pl || !pl.id) return null;
        return {
          id: 'playlist|' + pl.id,
          type: 'playlist',
          title: pl.name || '',
          summary: String(pl.description || '').replace(/<[^>]+>/g, ''),
          cover: (pl.images && pl.images[0] && pl.images[0].url) || '',
          count: (pl.tracks && pl.tracks.total) || 0
        };
      }));
    }
    return sOut.filter(Boolean);
  }
"""

    private const val ENGINE_RUNTIME_SCRIPT_PART_2 = """
  window.__voxAppleTrackIdCache = window.__voxAppleTrackIdCache || {};

  function extractAppleUrlStorefront(webUrl) {
    if (!webUrl) return '';
    var m = String(webUrl).match(/music\.apple\.com\/([a-z]{2})\//i);
    return m && m[1] ? m[1].toLowerCase() : '';
  }

  async function resolveAppleTrackIdForStorefront(mk, sf, rawTrackId, args) {
    var tid = String(rawTrackId || '').trim();
    if (tid && tid.indexOf('i.') === 0) return tid;
    var cacheKey = (sf || '') + '|' + tid;
    if (tid && sf && window.__voxAppleTrackIdCache[cacheKey]) {
      return window.__voxAppleTrackIdCache[cacheKey];
    }
    if (tid && sf) {
      var eqCheck = await appleApi(mk, '/v1/catalog/' + sf + '/songs', { 'filter[equivalents]': tid, platform: 'web' }, args);
      var eqSong = eqCheck && eqCheck.data && eqCheck.data[0];
      if (eqSong && eqSong.attributes && eqSong.attributes.playParams && eqSong.id) {
        var eqId = String(eqSong.id);
        window.__voxAppleTrackIdCache[cacheKey] = eqId;
        return eqId;
      }
      var songCheck = await appleApi(mk, '/v1/catalog/' + sf + '/songs/' + encodeURIComponent(tid), { platform: 'web' }, args);
      var songObj = songCheck && songCheck.data && songCheck.data[0];
      if (songObj && songObj.attributes && songObj.attributes.playParams) {
        var directId = String(songObj.id || tid);
        window.__voxAppleTrackIdCache[cacheKey] = directId;
        return directId;
      }
      var twLookup = await appleApi(mk, '/v1/catalog/tw/songs/' + encodeURIComponent(tid), { platform: 'web' }, args);
      var isrc = twLookup && twLookup.data && twLookup.data[0] && twLookup.data[0].attributes && twLookup.data[0].attributes.isrc;
      if (isrc) {
        var isrcCheck = await appleApi(mk, '/v1/catalog/' + sf + '/songs', { 'filter[isrc]': isrc, platform: 'web' }, args);
        var isrcSong = isrcCheck && isrcCheck.data && isrcCheck.data[0];
        if (isrcSong && isrcSong.attributes && isrcSong.attributes.playParams && isrcSong.id) {
          var isrcId = String(isrcSong.id);
          window.__voxAppleTrackIdCache[cacheKey] = isrcId;
          return isrcId;
        }
      }
    }
    if (args && args.title) {
      var queries = [];
      var fullQ = (args.title + ' ' + (args.artist || '')).trim();
      if (fullQ) queries.push(fullQ);
      if (args.artist && String(args.title).trim()) queries.push(String(args.title).trim());
      var wantT = normTrackTitle(args.title);
      for (var qi = 0; qi < queries.length; qi++) {
        var sData = await appleApi(mk, '/v1/catalog/' + sf + '/search', { term: queries[qi], types: 'songs', limit: 8 }, args);
        var songs = (((sData || {}).results || {}).songs || {}).data || [];
        if (songs.length) {
          var playable = songs.filter(function(s) { return s && s.attributes && s.attributes.playParams && s.id; });
          var matched = pickBestWebTrackHit(
            playable.map(function(s) {
              return { id: String(s.id), title: s.attributes.name || '', artist: s.attributes.artistName || '', raw: s };
            }),
            args.title,
            args.artist || ''
          );
          if (matched && matched.id) {
            var mId = String(matched.id);
            if (tid && sf) window.__voxAppleTrackIdCache[cacheKey] = mId;
            return mId;
          }
        }
      }
    }
    return tid;
  }

  function isApplePreviewActive(mk) {
    if (!mk) return false;
    var curItem = runSafe(function() { return mk.nowPlayingItem; });
    if (curItem && curItem.playbackType === 1) return true;
    var mediaEl = bestMedia();
    var src = String((mediaEl && (mediaEl.currentSrc || mediaEl.src)) || '');
    if (/AudioPreview|\.ep\.m4a|plus\.aac\.p\.m4a/i.test(src)) return true;
    var catDurMs = Number((curItem && curItem.attributes && curItem.attributes.durationInMillis) || 0);
    var playDurSec = Number(mk.currentPlaybackDuration || (mediaEl && mediaEl.duration) || 0);
    if (catDurMs > 110000 && playDurSec > 5 && playDurSec <= 95) return true;
    return false;
  }

  async function playOnApple(args) {
    var reqSeq = Number(args && args.playSeq) || voxPlaySeq;
    var sf = await detectAppleStorefront(null, args, false);
    if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
    var mk = await ensureAppleMusicKit(sf, args, false);
    if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
    var mut = getAppleUserToken(mk, args);
    if (!mut && (!mk || !mk.isAuthorized)) {
      return { ok: false, error: 'Apple Music 登录状态已失效，请在音源设置中重新登录' };
    }
    sf = window.__voxAppleAccountStorefront || sf || (mk && mk.storefrontId) || 'us';
    if (mk && mut) {
      unlockAppleFullPlayback(mk, sf);
      try { mk.storefrontId = sf; } catch (e) {}
    }
    var rawTid = String((args && args.trackId) || '').trim();
    var urlSf = extractAppleUrlStorefront(args && args.webUrl);
    var cacheKey = (sf || '') + '|' + rawTid;
    var trackId = '';
    if (rawTid && (rawTid.indexOf('i.') === 0 || window.__voxAppleTrackIdCache[cacheKey] || !urlSf || urlSf === sf)) {
      trackId = window.__voxAppleTrackIdCache[cacheKey] || rawTid;
    } else {
      trackId = await resolveAppleTrackIdForStorefront(mk, sf, rawTid, args);
    }
    if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
    if (!trackId) return { ok: false, error: '未在 Apple Music 曲库中找到该歌曲' };

    if (mk && typeof mk.setQueue === 'function') {
      var playOnce = async function(idToPlay) {
        if (isPlayCancelled(reqSeq)) return false;
        if (mut) unlockAppleFullPlayback(mk, sf);
        var queueArg = idToPlay.indexOf('i.') === 0 ? { librarySong: idToPlay, startPlaying: true } : { song: idToPlay, startPlaying: true };
        await mk.setQueue(queueArg);
        if (isPlayCancelled(reqSeq)) {
          runSafe(function() { mk.pause(); });
          pauseAllWebMedia();
          return false;
        }
        if (mut) unlockAppleFullPlayback(mk, sf);
        if (!mk.isPlaying) {
          await mk.play();
        }
        if (isPlayCancelled(reqSeq)) {
          runSafe(function() { mk.pause(); });
          pauseAllWebMedia();
          return false;
        }
        return true;
      };
      try {
        var started = await playOnce(trackId);
        if (!started || isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        if (rawTid && sf && !window.__voxAppleTrackIdCache[cacheKey]) {
          window.__voxAppleTrackIdCache[cacheKey] = trackId;
        }
      } catch (playErr) {
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        window.__voxAppleMeSynced = false;
        sf = await detectAppleStorefront(mk, args, true);
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        await syncAppleMusicKitAuth(mk, sf, args, true);
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        sf = window.__voxAppleAccountStorefront || sf || (mk && mk.storefrontId);
        trackId = await resolveAppleTrackIdForStorefront(mk, sf, rawTid, args);
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        var retried = await playOnce(trackId);
        if (!retried || isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      }
      if (isPlayCancelled(reqSeq)) {
        runSafe(function() { mk.pause(); });
        pauseAllWebMedia();
        return { ok: false, cancelled: true };
      }
      if (args.startPositionMs > 1000 && typeof mk.seekToTime === 'function') {
        var targetSec = args.startPositionMs / 1000.0;
        try { await mk.seekToTime(targetSec); } catch(e) {}
        setTimeout(function() {
          try {
            if (!isPlayCancelled(reqSeq) && mk.currentPlaybackTime < Math.max(0, targetSec - 3)) {
              mk.seekToTime(targetSec);
            }
          } catch(e) {}
        }, 650);
      }
      if (mut) {
        setTimeout(async function() {
          try {
            if (isPlayCancelled(reqSeq) || !isApplePreviewActive(mk)) return;
            window.__voxAppleMeSynced = false;
            var retrySf = await detectAppleStorefront(mk, args, true);
            await syncAppleMusicKitAuth(mk, retrySf, args, true);
            retrySf = window.__voxAppleAccountStorefront || retrySf || (mk && mk.storefrontId);
            unlockAppleFullPlayback(mk, retrySf);
            var resolvedRetryId = await resolveAppleTrackIdForStorefront(mk, retrySf, trackId, args) || trackId;
            if (!isPlayCancelled(reqSeq)) {
              await playOnce(resolvedRetryId);
            }
          } catch (eRetry) {}
        }, 700);
      }
      return { ok: true, trackId: trackId };
    }

    // 回退路径：通过 Apple Music SPA 跳转单曲页触发官方页面播放器加载并起播
    if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
    var targetPath = '/' + sf + '/song/' + trackId;
    window.history.pushState({}, '', targetPath);
    window.dispatchEvent(new PopStateEvent('popstate'));
    var deadline = Date.now() + 8000;
    while (Date.now() < deadline) {
      if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      await sleep(350);
      if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      var btn = document.querySelector('button[data-testid="click-action"]') ||
                document.querySelector('.headings__subtitles button') ||
                document.querySelector('main button[aria-label*="播放"], main button[aria-label*="Play"]');
      if (btn) {
        btn.click();
        await sleep(300);
        if (isPlayCancelled(reqSeq)) {
          pauseAllWebMedia();
          return { ok: false, cancelled: true };
        }
        return { ok: true, trackId: trackId };
      }
    }
    return { ok: false, error: 'Apple Music 播放器尚未就绪，请重试' };
  }

  function normTrackTitle(s) {
    return String(s || '').toLowerCase().replace(/[\s\-_()（）\[\]【】·.,，。!?！？'"]/g, '');
  }

  function stripWebTrackDecor(s) {
    return String(s || '')
      .replace(/^[【\[](?:歌詞|歌词|動態歌詞|动态歌词|mv|live|official)[】\]]\s*/i, '')
      .replace(/\s*[\(（\[【]\s*(?:feat\.?|ft\.?|live|remix|ver\.?|version|remaster(?:ed)?|acoustic|explicit|clean|deluxe|radio\s*edit|dj[^\)\）\]】]*|伴奏|纯音乐|完整版|现场版).*?[\)）\]】]/gi, '')
      .replace(/\s*[-–—]\s*(?:live|remix|remaster(?:ed)?|acoustic|single|ep|instrumental|dj.*|.*版|伴奏)$/i, '')
      .trim();
  }

  function webArtistTokens(s) {
    return String(s || '').split(/\s*(?:&|\/|、|,|，|\bfeat\.?\b|\bft\.?\b|\bwith\b|\s+[x×]\s+)\s*/i)
      .map(function(x) { return normTrackTitle(x); })
      .filter(Boolean);
  }

  function webHasCjk(s) {
    return /[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]/.test(String(s || ''));
  }

  function webArtistMatches(wantArtist, candArtist, candTitleNorm) {
    var wt = webArtistTokens(wantArtist);
    if (!wt.length) return 1;
    var ct = webArtistTokens(candArtist);
    for (var i = 0; i < wt.length; i++) {
      for (var j = 0; j < ct.length; j++) {
        if (wt[i] === ct[j]) return 2;
        var sh = wt[i].length <= ct[j].length ? wt[i] : ct[j];
        var lo = wt[i].length <= ct[j].length ? ct[j] : wt[i];
        var minL = webHasCjk(sh) ? 2 : 4;
        if (sh.length >= minL && lo.indexOf(sh) >= 0) return 2;
      }
      var minT = webHasCjk(wt[i]) ? 2 : 4;
      if (candTitleNorm && wt[i].length >= minT && candTitleNorm.indexOf(wt[i]) >= 0) return 2;
    }
    return ct.length ? 0 : 1;
  }

  function pickBestWebTrackHit(hits, wantTitle, wantArtist) {
    var wantFull = normTrackTitle(wantTitle);
    var wantCore = normTrackTitle(stripWebTrackDecor(wantTitle)) || wantFull;
    if (!wantCore) return hits[0] || null;
    var wantCjk = webHasCjk(wantCore);
    var best = null;
    var bestScore = 0;
    for (var i = 0; i < hits.length; i++) {
      var h = hits[i];
      if (!h || !h.id || !h.title) continue;
      var cf = normTrackTitle(h.title);
      var cc = normTrackTitle(stripWebTrackDecor(h.title)) || cf;
      if (!cc) continue;
      var am = webArtistMatches(wantArtist, h.artist || '', cf);
      var tl = 0;
      if (wantFull === cf || wantCore === cc) {
        tl = 3;
      } else {
        var sh = wantCore.length <= cc.length ? wantCore : cc;
        var lo = wantCore.length <= cc.length ? cc : wantCore;
        var minS = webHasCjk(sh) ? 2 : 4;
        if (sh.length >= minS && lo.indexOf(sh) >= 0) {
          tl = (sh.length * 2 >= lo.length || cf.indexOf(wantCore) >= 0) ? 2 : 1;
        }
      }
      var candCjk = webHasCjk(cc);
      var ok = (tl === 3 && (am >= 1 || wantCore.length >= 3)) ||
               (tl === 2 && am >= 1) ||
               (tl === 1 && am === 2) ||
               (tl === 0 && am === 2 && wantCjk !== candCjk);
      if (!ok) continue;
      var sc = (tl === 3 ? 120 : tl === 2 ? 85 : tl === 1 ? 55 : 35) + (am === 2 ? 60 : am === 1 ? 15 : 0);
      if (sc > bestScore) {
        bestScore = sc;
        best = h;
      }
    }
    return best;
  }

  function isPlayCancelled(reqSeq) {
    if (reqSeq && reqSeq > 0) {
      if (reqSeq !== voxPlaySeq) return true;
      try {
        if (window.VoxMusicHost && typeof window.VoxMusicHost.getActivePlaySeq === 'function') {
          var hostSeq = Number(window.VoxMusicHost.getActivePlaySeq()) || 0;
          if (hostSeq > 0 && reqSeq !== hostSeq) return true;
        }
      } catch (e) {}
    }
    return false;
  }

  async function waitForSpotifyWebDevice(tok, reqSeq, maxWaitMs) {
    var deadline = Date.now() + (maxWaitMs || 2200);
    var queriedApi = false;
    while (Date.now() < deadline) {
      if (isPlayCancelled(reqSeq)) return '';
      if (window.__voxSpotifyDeviceId) return window.__voxSpotifyDeviceId;
      if (!queriedApi && tok && (deadline - Date.now()) < ((maxWaitMs || 2200) - 700)) {
        queriedApi = true;
        var devs = await spotifyApi('/me/player/devices');
        if (isPlayCancelled(reqSeq)) return '';
        var list = (devs && devs.devices) || [];
        // 严格只匹配本机隐形 WebView 的 Web Player，绝不误选同一账号下的其他手机或电脑设备
        var webDev = list.find(function(d){ return d && d.id && /web player/i.test(d.name || ''); });
        if (webDev && webDev.id) {
          window.__voxSpotifyDeviceId = webDev.id;
          return webDev.id;
        }
      }
      await sleep(150);
    }
    return window.__voxSpotifyDeviceId || '';
  }

  async function trySpotifySpClientPlay(tok, devId, trackId, startPosMs, reqSeq) {
    if (!tok || !devId || !window.__voxSpotifySpClientOrigin) return false;
    if (isPlayCancelled(reqSeq)) return false;
    try {
      var spUrl = window.__voxSpotifySpClientOrigin +
        '/connect-state/v1/player/command/from/' + encodeURIComponent(devId) +
        '/to/' + encodeURIComponent(devId);
      var hdrs = spotifyAuthHeaders(tok);
      hdrs['Content-Type'] = 'application/json';
      var cmd = {
        context: {
          uri: 'spotify:track:' + trackId,
          url: 'context://spotify:track:' + trackId,
          metadata: {}
        },
        play_origin: {
          feature_identifier: 'track',
          feature_version: 'web-player'
        },
        options: {
          license: 'on-demand',
          skip_to: { track_uri: 'spotify:track:' + trackId },
          player_options_override: {
            shuffling_context: false,
            repeating_context: false,
            repeating_track: false
          }
        },
        endpoint: 'play'
      };
      if (startPosMs > 1000) cmd.options.seek_to = Math.round(startPosMs);
      var res = await fetch(spUrl, {
        method: 'POST',
        headers: hdrs,
        body: JSON.stringify({ command: cmd })
      });
      if (isPlayCancelled(reqSeq)) return false;
      return !!(res && (res.ok || res.status === 204));
    } catch (e) {
      return false;
    }
  }

  async function trySpotifyWebApiPlay(tok, devId, trackId, startPosMs, reqSeq) {
    if (!tok || !devId) return false;
    if (isPlayCancelled(reqSeq)) return false;
    try {
      var hdrs = spotifyAuthHeaders(tok);
      hdrs['Content-Type'] = 'application/json';
      var playUrl = 'https://api.spotify.com/v1/me/player/play?device_id=' + encodeURIComponent(devId);
      var playBody = JSON.stringify({ uris: ['spotify:track:' + trackId], position_ms: startPosMs || 0 });
      var playRes = await fetch(playUrl, { method: 'PUT', headers: hdrs, body: playBody });
      if (isPlayCancelled(reqSeq)) return false;
      if (playRes.status === 404) {
        await fetch('https://api.spotify.com/v1/me/player', {
          method: 'PUT',
          headers: hdrs,
          body: JSON.stringify({ device_ids: [devId], play: false })
        }).catch(function(){});
        await sleep(220);
        if (isPlayCancelled(reqSeq)) return false;
        playRes = await fetch(playUrl, { method: 'PUT', headers: hdrs, body: playBody });
      }
      if (isPlayCancelled(reqSeq)) return false;
      return !!(playRes && (playRes.ok || playRes.status === 204));
    } catch (e) {
      return false;
    }
  }

  async function clickVerifiedSpotifyTrackPlayBtn(expectedTrackId, expectedTitle, reqSeq, timeoutMs) {
    var deadline = Date.now() + (timeoutMs || 5000);
    var wantNorm = normTrackTitle(expectedTitle);
    while (Date.now() < deadline) {
      if (isPlayCancelled(reqSeq)) return false;
      if (location.pathname.indexOf('/track/' + expectedTrackId) === 0) {
        var h1 = document.querySelector('main h1');
        var h1Norm = normTrackTitle(h1 && h1.textContent);
        var titleOk = !voxStalePrevTitle || !h1Norm || h1Norm !== voxStalePrevTitle || (wantNorm && h1Norm.indexOf(wantNorm) >= 0);
        // 严格只定位目标单曲页顶部的 action-bar-row 主播放键，严禁误点首页/推荐卡片或上一首歌残留的按钮
        var bar = document.querySelector('[data-testid="action-bar-row"]') ||
                  document.querySelector('main section [data-testid="action-bar-row"]');
        var btn = bar && bar.querySelector('button[data-testid="play-button"]');
        if (btn && titleOk) {
          btn.click();
          await sleep(220);
          return true;
        }
      }
      await sleep(200);
    }
    return false;
  }

  async function playOnSpotify(args) {
    var reqSeq = Number(args && args.playSeq) || voxPlaySeq;
    var trackId = String((args && args.trackId) || '').trim();
    var startPosMs = Math.max(0, Number(args && args.startPositionMs) || 0);
    var tok = await ensureSpotifyToken(4500);
    if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };

    if (!trackId && args && args.webUrl) {
      var m = String(args.webUrl).match(/track\/([A-Za-z0-9]+)/);
      if (m) trackId = m[1];
    }
    if (!trackId && args && args.title) {
      var q = (args.title + ' ' + (args.artist || '')).trim();
      var hits = await searchSpotifySmart(q);
      if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      var trackHits = hits.filter(function(h) { return h && h.type === 'track' && h.id; });
      var bestHit = pickBestWebTrackHit(trackHits, args.title, args.artist || '');
      if (bestHit) trackId = bestHit.id;
    }
    if (!trackId) return { ok: false, error: '未在 Spotify 曲库中找到该歌曲' };
    voxTargetTrackId = trackId;

    // 1. 极速通道 A：直接走 Spotify Web Player 原生 spclient Connect 指令（~250ms 起播且严格锁定指定 trackId）
    // 2. 极速通道 B：回退官方 Web API PUT /v1/me/player/play（自动 404 激活当前 Web Player 设备）
    if (tok) {
      var devId = await waitForSpotifyWebDevice(tok, reqSeq, 2200);
      if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      if (devId) {
        if (await trySpotifySpClientPlay(tok, devId, trackId, startPosMs, reqSeq)) {
          return { ok: true, trackId: trackId };
        }
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
        if (await trySpotifyWebApiPlay(tok, devId, trackId, startPosMs, reqSeq)) {
          return { ok: true, trackId: trackId };
        }
        if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      }
    }

    // 3. 页面直达兜底：严禁使用 React Router 无效的 pushState + 盲点旧 play-button，改用精确单曲页跳转并在新页核验主播放键
    var targetPath = '/track/' + trackId;
    if (location.pathname.indexOf(targetPath) === 0) {
      var clicked = await clickVerifiedSpotifyTrackPlayBtn(trackId, args && args.title, reqSeq, 4200);
      if (isPlayCancelled(reqSeq)) return { ok: false, cancelled: true };
      if (clicked) return { ok: true, trackId: trackId };
    }

    try {
      sessionStorage.setItem('__voxPendingSpotifyPlay', JSON.stringify({
        trackId: trackId,
        playSeq: reqSeq || voxPlaySeq,
        title: String((args && args.title) || ''),
        startPosMs: startPosMs,
        ts: Date.now()
      }));
    } catch (e) {}
    setTimeout(function() {
      if (!isPlayCancelled(reqSeq)) {
        location.assign('https://open.spotify.com/track/' + trackId);
      }
    }, 20);
    return { ok: true, trackId: trackId };
  }

  var isYouTubeMusic = location.hostname.indexOf('youtube.com') >= 0;
  var isNetEase = location.hostname.indexOf('163.com') >= 0;
  var isQqMusic = location.hostname.indexOf('qq.com') >= 0;

  var voxPlaySeq = 0;
  var voxSwitching = false;
  var voxSwitchStartedAt = 0;
  var voxTargetTrackId = '';
  var voxTargetTitle = '';
  var voxActiveTrackId = '';
  var voxActiveMediaTitle = '';
  var voxStalePrevId = '';
  var voxStalePrevTitle = '';
  var voxStartPosMs = 0;
  var voxMaxPosMs = 0;
  var voxLastDurMs = 0;
  var voxLastSeekAt = 0;
  var voxEndedDispatched = false;
  var voxSawTargetProgress = false;

  function getYoutubePlayerApi() {
    if (!isYouTubeMusic) return null;
    try {
      var mp = document.getElementById('movie_player');
      if (mp && typeof mp.loadVideoById === 'function') return mp;
      var ytpEl = document.querySelector('ytmusic-player');
      if (ytpEl && ytpEl.playerApi && typeof ytpEl.playerApi.loadVideoById === 'function') return ytpEl.playerApi;
    } catch (e) {}
    return null;
  }

  function currentYoutubeVideoId() {
    if (!isYouTubeMusic) return '';
    try {
      var ytp = getYoutubePlayerApi();
      if (ytp && typeof ytp.getVideoData === 'function') {
        var vd = ytp.getVideoData();
        if (vd && vd.video_id) return String(vd.video_id).trim();
      }
      var m = String(location.search || location.href || '').match(/[?&]v=([^&#]+)/);
      return m && m[1] ? decodeURIComponent(m[1]).trim() : '';
    } catch (e) {
      return '';
    }
  }

  function isYoutubeAdShowing() {
    return isYouTubeMusic && !!document.querySelector('.ad-showing, .ad-interrupting');
  }

  function pauseAllWebMedia() {
    try {
      var bm = bestMedia();
      if (bm && !bm.paused) bm.pause();
    } catch (e) {}
    var dom = document.querySelectorAll('audio,video');
    for (var i = 0; i < dom.length; i++) {
      try { if (!dom[i].paused) dom[i].pause(); } catch (e) {}
    }
    var pool = window.__voxMediaPool || [];
    for (var j = 0; j < pool.length; j++) {
      try { if (!pool[j].paused) pool[j].pause(); } catch (e) {}
    }
  }

  function currentAppleNowPlayingId() {
    if (!isApple || !window.MusicKit || !window.MusicKit.getInstance) return '';
    var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
    var np = mk && mk.nowPlayingItem;
    if (!np) return '';
    return String(
      (np.attributes && np.attributes.playParams && (np.attributes.playParams.catalogId || np.attributes.playParams.id)) ||
      np.songId || np.id || ''
    ).trim();
  }

  function emitHostSnapshot(payload) {
    if (window.VoxMusicHost && window.VoxMusicHost.onSnapshot) {
      window.VoxMusicHost.onSnapshot(JSON.stringify(payload));
    }
  }

  function markTrackSwitching(seq, trackId, startPosMs, targetTitle) {
    var incomingSeq = Number(seq) || 0;
    var isNewSeq = incomingSeq > 0 && incomingSeq !== voxPlaySeq;
    if (incomingSeq > 0) voxPlaySeq = incomingSeq;
    var nextTarget = String(trackId || '').trim();
    var nextTitleNorm = normTrackTitle(targetTitle);
    if (isNewSeq) {
      var prevId = currentAppleNowPlayingId();
      voxStalePrevId = (prevId && prevId !== nextTarget) ? prevId : '';
      var msPrev = normTrackTitle(navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title);
      voxStalePrevTitle = (msPrev && (!nextTitleNorm || msPrev !== nextTitleNorm)) ? msPrev : '';
    } else {
      if (nextTarget && voxStalePrevId === nextTarget) voxStalePrevId = '';
      if (nextTitleNorm && voxStalePrevTitle === nextTitleNorm) voxStalePrevTitle = '';
    }
    if (nextTarget) voxTargetTrackId = nextTarget;
    if (nextTitleNorm) voxTargetTitle = nextTitleNorm;
    voxActiveTrackId = '';
    voxActiveMediaTitle = '';
    voxMaxPosMs = 0;
    voxLastDurMs = 0;
    voxLastSeekAt = 0;
    voxEndedDispatched = false;
    voxSwitching = true;
    voxSwitchStartedAt = Date.now();
    voxStartPosMs = Math.max(0, Number(startPosMs) || 0);
    voxSawTargetProgress = false;
    window.__voxActiveMedia = null;
    var dom = document.querySelectorAll('audio,video');
    for (var i = 0; i < dom.length; i++) {
      try {
        dom[i].__voxStaleSrc = dom[i].currentSrc || dom[i].src || '__old';
        dom[i].__voxStaleTime = dom[i].currentTime || 0;
        if (!dom[i].paused) dom[i].pause();
      } catch (e) {}
    }
    var pool = window.__voxMediaPool || [];
    for (var j = 0; j < pool.length; j++) {
      try {
        pool[j].__voxStaleSrc = pool[j].currentSrc || pool[j].src || '__old';
        pool[j].__voxStaleTime = pool[j].currentTime || 0;
        if (!pool[j].paused) pool[j].pause();
      } catch (e) {}
    }
  }

  function pushSnapshot(endedFlag) {
    try {
      if (voxPlaySeq <= 0) return;
      if (voxSwitching) {
        emitHostSnapshot({
          playSeq: voxPlaySeq,
          switching: true,
          playing: false,
          buffering: true,
          posMs: voxStartPosMs,
          durMs: 0,
          title: '',
          artist: '',
          album: '',
          coverUrl: '',
          ended: false
        });
        return;
      }
      if (voxEndedDispatched) {
        if (isApple && window.MusicKit && window.MusicKit.getInstance) {
          var mkDone = runSafe(function(){ return window.MusicKit.getInstance(); });
          if (mkDone && mkDone.isPlaying) runSafe(function(){ mkDone.pause(); });
        } else {
          pauseAllWebMedia();
        }
        return;
      }

      var playing = false, buffering = false, posMs = 0, durMs = 0;
      var title = '', artist = '', album = '', coverUrl = '';
      var ended = !!endedFlag;
      var usedMusicKit = false;
      var mk = null;
      if (window.__voxVolumeExplicit) {
        var desiredV = Math.max(0, Math.min(1, Number(window.__voxDesiredVolume)));
        if (!isNaN(desiredV)) {
          var bmVol = bestMedia();
          if (bmVol && Math.abs((Number(bmVol.volume) || 0) - desiredV) > 0.015) {
            try { bmVol.volume = desiredV; } catch(e) {}
          }
          if (isApple && window.MusicKit && window.MusicKit.getInstance) {
            var mkVol = runSafe(function(){ return window.MusicKit.getInstance(); });
            if (mkVol && typeof mkVol.volume === 'number' && Math.abs(mkVol.volume - desiredV) > 0.015) {
              runSafe(function(){ mkVol.volume = desiredV; });
            }
          }
        }
      }

      if (isApple && window.MusicKit && window.MusicKit.getInstance) {
        mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk && (mk.nowPlayingItem || typeof mk.playbackState === 'number')) {
          usedMusicKit = true;
          var np = mk.nowPlayingItem;
          var npId = currentAppleNowPlayingId();
          // 切歌初期若 MusicKit 仍停留在切歌前的旧曲目 ID，持续冻结在起点缓冲态（同时兼容跨区自动重链的新曲目 ID）
          if (!voxSawTargetProgress && voxStalePrevId && npId === voxStalePrevId && (Date.now() - voxSwitchStartedAt) < 8500) {
            emitHostSnapshot({
              playSeq: voxPlaySeq,
              switching: true,
              playing: false,
              buffering: true,
              posMs: voxStartPosMs,
              durMs: 0,
              ended: false
            });
            return;
          }

          // MusicKit v3 PlaybackStates: 1=LOADING, 2=PLAYING, 3=PAUSED, 5=ENDED, 6=SEEKING, 8=WAITING, 9=STALLED, 10=COMPLETED
          var mkState = (typeof mk.playbackState === 'number') ? mk.playbackState : -1;
          var mkBuffering = (mkState === 1 || mkState === 6 || mkState === 8 || mkState === 9);
          var mkPlaying = (mkState === 2) || (mkState < 0 && !!mk.isPlaying && !mkBuffering);
          var rawPos = Math.max(0, Math.round((mk.currentPlaybackTime || 0) * 1000));
          var rawDur = Math.max(0, Math.round((mk.currentPlaybackDuration || 0) * 1000));

          if (!voxSawTargetProgress) {
            if (mkPlaying && !mkBuffering && (voxStartPosMs > 0 || rawPos < 2500 || (Date.now() - voxSwitchStartedAt) > 5000)) {
              voxSawTargetProgress = true;
              voxActiveTrackId = npId || voxTargetTrackId;
            } else {
              emitHostSnapshot({
                playSeq: voxPlaySeq,
                switching: false,
                playing: false,
                buffering: true,
                posMs: voxStartPosMs,
                durMs: 0,
                ended: false
              });
              return;
            }
          } else {
            if (mkState === 5 || mkState === 10) {
              ended = true;
            } else if (voxActiveTrackId && npId && npId !== voxActiveTrackId && voxMaxPosMs > 5000) {
              ended = true;
            }
          }
          if (!ended) {
            if (rawPos > voxMaxPosMs) voxMaxPosMs = rawPos;
            if (rawDur > 0) voxLastDurMs = rawDur;
          }

          playing = mkPlaying && !ended;
          buffering = mkBuffering;
          // 严禁在 posMs===0 时回退读取页面残留的旧 <audio> 节点，彻底消除起播瞬间跳到上一首秒数
          posMs = rawPos;
          durMs = rawDur;
          if (np && np.attributes && !ended) {
            title = np.attributes.name || '';
            artist = np.attributes.artistName || '';
            album = np.attributes.albumName || '';
            coverUrl = formatAppleArtwork(np.attributes.artwork, 600);
          }
        }
      }

      if (!usedMusicKit) {
        var msNowTitle = normTrackTitle(navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title);
        var adShowing = isYoutubeAdShowing();
        var curYtId = isYouTubeMusic ? currentYoutubeVideoId() : '';
        // 切歌初期若 MediaSession 仍指向切歌前的旧歌名，继续冻结在缓冲态，避免旧歌进度串扰到新歌
        if (!voxSawTargetProgress && voxStalePrevTitle && msNowTitle && msNowTitle === voxStalePrevTitle && (Date.now() - voxSwitchStartedAt) < 7000) {
          emitHostSnapshot({
            playSeq: voxPlaySeq,
            switching: true,
            playing: false,
            buffering: true,
            posMs: voxStartPosMs,
            durMs: 0,
            ended: false
          });
          return;
        }
        var m = bestMedia();
        if (m) {
          if (!m.__voxEndedHooked) {
            m.__voxEndedHooked = true;
            m.addEventListener('ended', function() {
              if (voxSawTargetProgress && !isYoutubeAdShowing()) pushSnapshot(true);
            });
          }
          var mReady = m.readyState >= 3 && !m.seeking;
          var mPlaying = !m.paused && !m.ended && mReady;
          var mBuffering = (!m.paused && !mReady) || !!m.seeking;
          var mPos = !isNaN(m.currentTime) ? Math.max(0, Math.round(m.currentTime * 1000)) : 0;
          var mDur = (!isNaN(m.duration) && isFinite(m.duration)) ? Math.max(0, Math.round(m.duration * 1000)) : 0;
          var curSrc = m.currentSrc || m.src || '';
          var sameStale = !!(m.__voxStaleSrc && curSrc === m.__voxStaleSrc &&
                             Math.abs((m.currentTime || 0) - (m.__voxStaleTime || 0)) < 0.08);
          if (!voxSawTargetProgress) {
            if (mPlaying && !sameStale && (voxStartPosMs > 0 || mPos < 2500 || (Date.now() - voxSwitchStartedAt) > 5000)) {
              voxSawTargetProgress = true;
              if (!adShowing) {
                voxActiveTrackId = curYtId || voxTargetTrackId;
                if (msNowTitle && (!voxStalePrevTitle || msNowTitle !== voxStalePrevTitle)) {
                  voxActiveMediaTitle = msNowTitle;
                }
              }
            } else {
              emitHostSnapshot({
                playSeq: voxPlaySeq,
                switching: false,
                playing: false,
                buffering: true,
                posMs: voxStartPosMs,
                durMs: 0,
                ended: false
              });
              return;
            }
          } else if (!adShowing) {
            if (!voxActiveTrackId && (curYtId || voxTargetTrackId)) {
              voxActiveTrackId = curYtId || voxTargetTrackId;
            }
            if (!voxActiveMediaTitle && msNowTitle && (!voxStalePrevTitle || msNowTitle !== voxStalePrevTitle)) {
              voxActiveMediaTitle = msNowTitle;
            }
            if (m.ended) {
              ended = true;
            } else if (isYouTubeMusic && voxActiveTrackId && curYtId && curYtId !== voxActiveTrackId && voxMaxPosMs > 2000) {
              // YouTube Music 网页端自动连播切到下一支视频（URL ?v= 已变）：立刻上报播完交回应用队列切歌
              ended = true;
            } else if (voxMaxPosMs > 5000 && voxActiveMediaTitle && msNowTitle && msNowTitle !== voxActiveMediaTitle &&
                       (!voxTargetTitle || (msNowTitle.indexOf(voxTargetTitle) < 0 && voxTargetTitle.indexOf(msNowTitle) < 0))) {
              // Spotify / 网页播放器在单曲结束后自动切到推荐曲目（MediaSession 歌名变化）：交回应用队列切歌
              ended = true;
            } else if ((Date.now() - voxLastSeekAt) > 3500 && voxLastDurMs > 15000 &&
                       voxMaxPosMs >= voxLastDurMs - 4000 &&
                       (mPos < 2500 || (mDur > 0 && Math.abs(mDur - voxLastDurMs) > 4000))) {
              // 曲末未抛出 ended 即被网页端切流/重播：交回应用队列切歌
              ended = true;
            }
            if (!ended) {
              if (mPos > voxMaxPosMs) voxMaxPosMs = mPos;
              if (mDur > 0) voxLastDurMs = mDur;
            }
          }
          playing = mPlaying && !ended;
          buffering = mBuffering && !ended;
          posMs = mPos;
          durMs = mDur;
        } else if (!voxSawTargetProgress) {
          emitHostSnapshot({
            playSeq: voxPlaySeq,
            switching: false,
            playing: false,
            buffering: true,
            posMs: voxStartPosMs,
            durMs: 0,
            ended: false
          });
          return;
        }
      }

      if (ended) {
        voxEndedDispatched = true;
        if (usedMusicKit && mk) {
          runSafe(function(){ mk.pause(); });
        } else {
          pauseAllWebMedia();
        }
        emitHostSnapshot({
          playSeq: voxPlaySeq,
          switching: false,
          playing: false,
          buffering: false,
          posMs: voxLastDurMs || posMs,
          durMs: voxLastDurMs || durMs,
          title: '',
          artist: '',
          album: '',
          coverUrl: '',
          ended: true
        });
        return;
      }

      var ms = navigator.mediaSession && navigator.mediaSession.metadata;
      if (ms && voxSawTargetProgress) {
        if (!title) title = ms.title || '';
        if (!artist) artist = ms.artist || '';
        if (!album) album = ms.album || '';
        if (!coverUrl && ms.artwork && ms.artwork.length) {
          coverUrl = ms.artwork[ms.artwork.length - 1].src || '';
        }
      }
      emitHostSnapshot({
        playSeq: voxPlaySeq,
        switching: false,
        playing: playing,
        buffering: buffering,
        posMs: posMs,
        durMs: durMs,
        title: title,
        artist: artist,
        album: album,
        coverUrl: coverUrl,
        ended: ended
      });
    } catch (e) {}
  }

  setInterval(function() { pushSnapshot(false); }, 250);

  async function tryStartGenericWebMedia(reqSeq, startPosMs, maxWaitMs) {
    var deadline = Date.now() + (maxWaitMs || 8000);
    while (Date.now() < deadline && !isPlayCancelled(reqSeq)) {
      var m = bestMedia();
      if (m) {
        try {
          m.muted = false;
          if (startPosMs > 0 && m.readyState >= 1) m.currentTime = startPosMs / 1000.0;
          await m.play();
          return true;
        } catch (e) {}
      }
      if (isNetEase) {
        try {
          var iframe = document.getElementById('g_iframe');
          var idoc = iframe && iframe.contentDocument;
          var playBtn = (idoc && (idoc.querySelector('a[data-res-action="play"]') || idoc.querySelector('.u-btni-play'))) ||
                        document.querySelector('a[data-res-action="play"]');
          if (playBtn) playBtn.click();
        } catch (e) {}
      } else if (isQqMusic) {
        try {
          var qBtn = document.querySelector('a.mod_btn_green, button.mod_btn_green, .mod_btn_green');
          if (qBtn) qBtn.click();
        } catch (e) {}
      }
      await sleep(120);
    }
    return false;
  }

  async function playOnGenericWeb(args) {
    var reqSeq = Number(args && args.playSeq) || voxPlaySeq;
    var trackId = String((args && args.trackId) || '').trim();
    var startPosMs = Number(args && args.startPositionMs) || 0;
    var targetUrl = String((args && args.webUrl) || '').trim();
    if (!targetUrl) {
      if (isYouTubeMusic && trackId) targetUrl = 'https://music.youtube.com/watch?v=' + encodeURIComponent(trackId);
      else if (isNetEase && trackId) targetUrl = 'https://music.163.com/#/song?id=' + encodeURIComponent(trackId);
      else if (isQqMusic && trackId) targetUrl = 'https://y.qq.com/n/ryqq/songDetail/' + encodeURIComponent(trackId);
    }
    if (!targetUrl) {
      return { ok: false, error: '未找到可播放曲目链接，请重试或重新登录' };
    }
    if (isYouTubeMusic && trackId && currentYoutubeVideoId() === trackId) {
      var okSame = await tryStartGenericWebMedia(reqSeq, startPosMs, 6500);
      return okSame ? { ok: true } : { ok: false, error: 'YouTube Music 网页播放启动超时' };
    }
    if (isYouTubeMusic && trackId) {
      var ytp = getYoutubePlayerApi();
      if (ytp) {
        try {
          var startSec = startPosMs > 1000 ? (startPosMs / 1000.0) : 0;
          ytp.loadVideoById({ videoId: trackId, startSeconds: startSec });
          if (typeof ytp.playVideo === 'function') ytp.playVideo();
          try { history.replaceState({}, '', '/watch?v=' + encodeURIComponent(trackId)); } catch (eHist) {}
          return { ok: true };
        } catch (eSpa) {}
      }
    }
    try {
      sessionStorage.setItem('__voxPendingWebPlay', JSON.stringify({
        playSeq: reqSeq,
        trackId: trackId,
        startPosMs: startPosMs,
        title: String((args && args.title) || ''),
        ts: Date.now()
      }));
    } catch (e) {}
    if (isNetEase && targetUrl.indexOf('#/song') >= 0) {
      location.href = targetUrl;
      await sleep(700);
      await tryStartGenericWebMedia(reqSeq, startPosMs, 7500);
      return { ok: true };
    }
    location.href = targetUrl;
    return { ok: true, navigating: true };
  }

  function isHostSeqSuperseded(reqSeq) {
    try {
      if (reqSeq && reqSeq > 0 && window.VoxMusicHost && typeof window.VoxMusicHost.getActivePlaySeq === 'function') {
        var hostSeq = Number(window.VoxMusicHost.getActivePlaySeq()) || 0;
        if (hostSeq > 0 && reqSeq !== hostSeq) return true;
      }
    } catch (e) {}
    return false;
  }

  // 若上一步是通过整页跳转直达 /track/<id>，新页面加载完毕后自动接续执行精确点播
  if (isSpotify) {
    (async function resumePendingSpotifyNavPlay() {
      try {
        var raw = sessionStorage.getItem('__voxPendingSpotifyPlay');
        if (!raw) return;
        sessionStorage.removeItem('__voxPendingSpotifyPlay');
        var p = JSON.parse(raw);
        if (!p || !p.trackId || (Date.now() - (p.ts || 0)) > 20000) return;
        if (isHostSeqSuperseded(p.playSeq)) return;
        if (location.pathname.indexOf('/track/' + p.trackId) !== 0) return;
        if (p.playSeq && p.playSeq > voxPlaySeq) {
          markTrackSwitching(p.playSeq, p.trackId, p.startPosMs || 0, p.title || '');
        }
        voxSwitching = false;
        voxSwitchStartedAt = Date.now();
        var reqSeq = p.playSeq || voxPlaySeq;
        var tok = await ensureSpotifyToken(3000);
        if (isPlayCancelled(reqSeq)) return;
        if (tok) {
          var devId = await waitForSpotifyWebDevice(tok, reqSeq, 1800);
          if (isPlayCancelled(reqSeq)) return;
          if (devId) {
            if (await trySpotifySpClientPlay(tok, devId, p.trackId, p.startPosMs || 0, reqSeq)) return;
            if (await trySpotifyWebApiPlay(tok, devId, p.trackId, p.startPosMs || 0, reqSeq)) return;
          }
        }
        await clickVerifiedSpotifyTrackPlayBtn(p.trackId, p.title || '', reqSeq, 6000);
      } catch (e) {}
    })();
  } else if (isYouTubeMusic || isNetEase || isQqMusic) {
    (async function resumePendingGenericWebPlay() {
      try {
        var raw = sessionStorage.getItem('__voxPendingWebPlay');
        if (!raw) return;
        var p = JSON.parse(raw);
        if (!p || (Date.now() - (p.ts || 0)) > 35000 || isHostSeqSuperseded(p.playSeq)) {
          sessionStorage.removeItem('__voxPendingWebPlay');
          return;
        }
        if (isYouTubeMusic && p.trackId) {
          var curYt = currentYoutubeVideoId();
          if (curYt && curYt !== p.trackId) return;
          if (!curYt && location.pathname.indexOf('/watch') < 0) return;
        }
        sessionStorage.removeItem('__voxPendingWebPlay');
        if (p.playSeq && p.playSeq > voxPlaySeq) {
          markTrackSwitching(p.playSeq, p.trackId || '', p.startPosMs || 0, p.title || '');
        }
        voxSwitching = false;
        voxSwitchStartedAt = Date.now();
        await tryStartGenericWebMedia(p.playSeq || voxPlaySeq, p.startPosMs || 0, 9000);
      } catch (e) {}
    })();
  }

  window.__voxBridge = {
    prewarmApple: async function(args) {
      if (!isApple || window.__voxApplePrewarming) return;
      window.__voxApplePrewarming = true;
      try {
        var sf = await detectAppleStorefront(null, args, false);
        await ensureAppleMusicKit(sf, args, true);
      } catch (e) {} finally {
        window.__voxApplePrewarming = false;
      }
    },
    beginSwitch: function(seq, trackId, startPosMs, title) {
      markTrackSwitching(seq, trackId, startPosMs, title);
      pushSnapshot(false);
    },
    cancelAndPause: function() {
      voxPlaySeq = 0;
      voxSwitching = false;
      voxSawTargetProgress = false;
      voxEndedDispatched = true;
      try { sessionStorage.removeItem('__voxPendingWebPlay'); } catch (e) {}
      try { sessionStorage.removeItem('__voxPendingSpotifyPlay'); } catch (e) {}
      if (isApple && window.MusicKit) {
        var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk) runSafe(function(){ mk.pause(); });
      }
      if (window.__voxActionHandlers && window.__voxActionHandlers.pause) {
        runSafe(function(){ window.__voxActionHandlers.pause(); });
      }
      pauseAllWebMedia();
    },
    resume: function() {
      if (isApple && window.MusicKit) {
        var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk) { mk.play(); return; }
      }
      if (window.__voxActionHandlers && window.__voxActionHandlers.play) {
        window.__voxActionHandlers.play();
        return;
      }
      var m = bestMedia();
      if (m) m.play();
    },
    pause: function() {
      if (isApple && window.MusicKit) {
        var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk) { mk.pause(); return; }
      }
      if (window.__voxActionHandlers && window.__voxActionHandlers.pause) {
        window.__voxActionHandlers.pause();
        return;
      }
      var m = bestMedia();
      if (m) m.pause();
    },
    seek: function(ms) {
      var targetMs = Math.max(0, Number(ms) || 0);
      voxLastSeekAt = Date.now();
      voxMaxPosMs = Math.min(voxMaxPosMs, targetMs);
      var sec = targetMs / 1000.0;
      if (isApple && window.MusicKit) {
        var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk && typeof mk.seekToTime === 'function') { mk.seekToTime(sec); return; }
      }
      if (window.__voxActionHandlers && window.__voxActionHandlers.seekto) {
        try { window.__voxActionHandlers.seekto({ seekTime: sec }); } catch(e) {}
      }
      var m = bestMedia();
      if (m) m.currentTime = sec;
    },
    setVolume: function(v) {
      var clamped = Math.max(0, Math.min(1, Number(v)));
      if (isNaN(clamped)) return;
      window.__voxDesiredVolume = clamped;
      window.__voxVolumeExplicit = true;
      var m = bestMedia();
      if (m) m.volume = clamped;
      if (isApple && window.MusicKit && window.MusicKit.getInstance) {
        var mk = runSafe(function(){ return window.MusicKit.getInstance(); });
        if (mk && typeof mk.volume === 'number') runSafe(function(){ mk.volume = clamped; });
      }
    },
    setSpeed: function(s) {
      var m = bestMedia();
      if (m) m.playbackRate = s;
    },
    invoke: async function(reqId, method, args) {
      var out = { ok: false, items: [] };
      try {
        if (method === 'playTrack') {
          var reqSeq = Number(args && args.playSeq) || (voxPlaySeq + 1);
          markTrackSwitching(reqSeq, args && args.trackId, args && args.startPositionMs, args && args.title);
          pushSnapshot(false);
          try {
            if (isApple) out = await playOnApple(args);
            else if (isSpotify) out = await playOnSpotify(args);
            else out = await playOnGenericWeb(args);
          } finally {
            if (!isPlayCancelled(reqSeq) && !(out && out.navigating)) {
              voxSwitching = false;
              voxSwitchStartedAt = Date.now();
            }
          }
          if (!(out && out.navigating)) {
            pushSnapshot(false);
            setTimeout(function(){ pushSnapshot(false); }, 100);
          }
        } else if (isApple) {
          var mk = window.MusicKit && window.MusicKit.getInstance ? runSafe(function(){ return window.MusicKit.getInstance(); }) : null;
          var sf = await detectAppleStorefront(mk, args, false);
          if (method === 'loadTracks') {
            if (window.__voxBridge && window.__voxBridge.prewarmApple) {
              setTimeout(function(){ window.__voxBridge.prewarmApple(args); }, 50);
            }
            var d = await appleApi(mk, '/v1/me/library/songs', { platform: 'web', 'include[library-songs]': 'catalog', limit: 100 }, args);
            var tList = ((d && d.data) || []).map(mapAppleResource).filter(Boolean);
            if (!tList.length) {
              var rp = await appleApi(mk, '/v1/me/recent/played/tracks', { platform: 'web', limit: 40 }, args);
              tList = ((rp && rp.data) || []).map(mapAppleResource).filter(Boolean);
            }
            if (!tList.length) {
              var cs = await appleApi(mk, '/v1/catalog/' + sf + '/charts', { types: 'songs', limit: 40 }, args);
              var sChart = cs && cs.results && cs.results.songs && cs.results.songs[0] && cs.results.songs[0].data;
              tList = (sChart || []).map(mapAppleResource).filter(Boolean);
            }
            out = { ok: true, items: dedupeAppleItems(tList) };
          } else if (method === 'loadAlbums') {
            var da = await appleApi(mk, '/v1/me/library/albums', { platform: 'web', include: 'catalog', limit: 100 }, args);
            var aList = ((da && da.data) || []).map(mapAppleResource).filter(Boolean);
            if (!aList.length) {
              var hr = await appleApi(mk, '/v1/me/history/heavy-rotation', { platform: 'web', limit: 25 }, args);
              aList = ((hr && hr.data) || []).map(mapAppleResource).filter(function(x) { return x && x.type === 'album'; });
            }
            if (!aList.length) {
              var recA = await appleApi(mk, '/v1/me/recommendations', { platform: 'web', limit: 15 }, args);
              aList = extractAppleRecommendations(recA, 'album');
            }
            if (!aList.length) {
              var caChart = await appleApi(mk, '/v1/catalog/' + sf + '/charts', { types: 'albums', limit: 30 }, args);
              var cAlbums = caChart && caChart.results && caChart.results.albums && caChart.results.albums[0] && caChart.results.albums[0].data;
              aList = (cAlbums || []).map(mapAppleResource).filter(Boolean);
            }
            out = { ok: true, items: dedupeAppleItems(aList) };
          } else if (method === 'loadPlaylists') {
            var dp = await appleApi(mk, '/v1/me/library/playlists', { platform: 'web', include: 'catalog', limit: 100 }, args);
            var df = await appleApi(mk, '/v1/me/library/playlist-folders/p.playlistsroot/children', { platform: 'web', include: 'catalog', limit: 100 }, args);
            var dm = await appleApi(mk, '/v1/me/library/playlists', { platform: 'web', 'filter[featured]': 'made-for-you', include: 'catalog', limit: 25 }, args);
            var pList = []
              .concat(((dp && dp.data) || []).map(mapAppleResource))
              .concat(((df && df.data) || []).map(mapAppleResource))
              .concat(((dm && dm.data) || []).map(mapAppleResource))
              .filter(Boolean);
            pList = dedupeAppleItems(pList);
            if (!pList.length) {
              var recP = await appleApi(mk, '/v1/me/recommendations', { platform: 'web', limit: 15 }, args);
              pList = extractAppleRecommendations(recP, 'playlist');
            }
            if (!pList.length) {
              var cpChart = await appleApi(mk, '/v1/catalog/' + sf + '/charts', { types: 'playlists', limit: 30 }, args);
              var cPlaylists = cpChart && cpChart.results && cpChart.results.playlists && cpChart.results.playlists[0] && cpChart.results.playlists[0].data;
              pList = (cPlaylists || []).map(mapAppleResource).filter(Boolean);
            }
            out = { ok: true, items: dedupeAppleItems(pList) };
          } else if (method === 'loadChildren') {
            var parts = String(args.ratingKey || '').split('|');
            var rType = parts[0] || '';
            var rId = parts[1] || parts[0] || '';
            var cItems = [];
            if (rType.indexOf('library-playlist-folders') >= 0) {
              var fch = await appleApi(mk, '/v1/me/library/playlist-folders/' + rId + '/children', { platform: 'web', include: 'catalog', limit: 100 }, args);
              cItems = ((fch && fch.data) || []).map(mapAppleResource).filter(Boolean);
            } else if (rType.indexOf('library-playlists') >= 0) {
              var lpt = await appleApi(mk, '/v1/me/library/playlists/' + rId + '/tracks', { platform: 'web', 'include[library-songs]': 'catalog', limit: 100 }, args);
              cItems = ((lpt && lpt.data) || []).map(mapAppleResource).filter(Boolean);
            } else if (rType.indexOf('library-albums') >= 0) {
              var lat = await appleApi(mk, '/v1/me/library/albums/' + rId + '/tracks', { platform: 'web', 'include[library-songs]': 'catalog', limit: 100 }, args);
              cItems = ((lat && lat.data) || []).map(mapAppleResource).filter(Boolean);
            } else if (rType.indexOf('playlist') >= 0) {
              var cpt = await appleApi(mk, '/v1/catalog/' + sf + '/playlists/' + rId + '/tracks', { limit: 100 }, args);
              cItems = ((cpt && cpt.data) || []).map(mapAppleResource).filter(Boolean);
              if (!cItems.length) {
                var cpFull = await appleApi(mk, '/v1/catalog/' + sf + '/playlists/' + rId, { include: 'tracks' }, args);
                var relT = cpFull && cpFull.data && cpFull.data[0] && cpFull.data[0].relationships && cpFull.data[0].relationships.tracks && cpFull.data[0].relationships.tracks.data;
                cItems = (relT || []).map(mapAppleResource).filter(Boolean);
              }
            } else {
              var cat = await appleApi(mk, '/v1/catalog/' + sf + '/albums/' + rId + '/tracks', { limit: 100 }, args);
              cItems = ((cat && cat.data) || []).map(mapAppleResource).filter(Boolean);
              if (!cItems.length) {
                var caFull = await appleApi(mk, '/v1/catalog/' + sf + '/albums/' + rId, { include: 'tracks' }, args);
                var relAT = caFull && caFull.data && caFull.data[0] && caFull.data[0].relationships && caFull.data[0].relationships.tracks && caFull.data[0].relationships.tracks.data;
                cItems = (relAT || []).map(mapAppleResource).filter(Boolean);
              }
            }
            out = { ok: true, items: cItems };
          } else if (method === 'search') {
            var ds = await appleApi(mk, '/v1/catalog/' + sf + '/search', { term: args.query, types: 'songs,albums,playlists', limit: 25 }, args);
            var res = (ds && ds.results) || {};
            var merged = []
              .concat(((res.songs && res.songs.data) || []).map(mapAppleResource))
              .concat(((res.albums && res.albums.data) || []).map(mapAppleResource))
              .concat(((res.playlists && res.playlists.data) || []).map(mapAppleResource))
              .filter(Boolean);
            out = { ok: true, items: merged };
          } else if (method === 'setLiked') {
            var likeFlag = !!(args && args.liked);
            var rawTid = String((args && args.trackId) || '').trim();
            var devTok = getAppleDevToken(mk);
            var mut = getAppleUserToken(mk, args);
            if (!devTok || !mut) {
              out = { ok: false, error: 'Apple Music 登录状态已失效，请重新登录' };
            } else {
              var resolvedTid = rawTid;
              var urlSf = extractAppleUrlStorefront(args && args.webUrl);
              if (!resolvedTid || (resolvedTid.indexOf('i.') !== 0 && urlSf && urlSf !== sf)) {
                resolvedTid = await resolveAppleTrackIdForStorefront(mk, sf, resolvedTid, args);
              }
              if (!resolvedTid) {
                out = { ok: false, error: '未在 Apple Music 中找到对应曲目' };
              } else {
                var ratingKind = resolvedTid.indexOf('i.') === 0 ? 'library-songs' : 'songs';
                var ratingPath = '/v1/me/ratings/' + ratingKind + '/' + encodeURIComponent(resolvedTid);
                var reqHeaders = {
                  'authorization': 'Bearer ' + devTok,
                  'media-user-token': mut
                };
                if (window.__voxAppleClientVer) reqHeaders['x-apple-client-version'] = window.__voxAppleClientVer;
                var fetchInit = likeFlag
                  ? {
                      method: 'PUT',
                      headers: Object.assign({}, reqHeaders, { 'content-type': 'application/json' }),
                      body: JSON.stringify({ type: 'rating', attributes: { value: 1 } })
                    }
                  : {
                      method: 'DELETE',
                      headers: reqHeaders
                    };
                var done = false;
                var lastStatus = 0;
                var hadFetchErr = false;
                var bases = ['https://amp-api.music.apple.com', 'https://api.music.apple.com'];
                for (var bi = 0; bi < bases.length && !done; bi++) {
                  try {
                    var rr = await fetch(bases[bi] + ratingPath, fetchInit);
                    lastStatus = rr.status || 0;
                    if (rr.ok || rr.status === 204 || (!likeFlag && rr.status === 404)) {
                      done = true;
                    }
                  } catch (eFetch) {
                    hadFetchErr = true;
                  }
                }
                if (!done && resolvedTid.indexOf('i.') !== 0 && lastStatus === 404) {
                  var eqTid = await resolveAppleTrackIdForStorefront(mk, sf, resolvedTid, args);
                  if (eqTid && eqTid !== resolvedTid) {
                    resolvedTid = eqTid;
                    ratingPath = '/v1/me/ratings/songs/' + encodeURIComponent(resolvedTid);
                    for (var bi2 = 0; bi2 < bases.length && !done; bi2++) {
                      try {
                        var rr2 = await fetch(bases[bi2] + ratingPath, fetchInit);
                        lastStatus = rr2.status || 0;
                        if (rr2.ok || rr2.status === 204 || (!likeFlag && rr2.status === 404)) {
                          done = true;
                        }
                      } catch (eFetch2) {
                        hadFetchErr = true;
                      }
                    }
                  }
                }
                if (done) {
                  out = { ok: true, trackId: resolvedTid };
                } else if (hadFetchErr || lastStatus === 0) {
                  out = {
                    ok: false,
                    needNativeFallback: true,
                    path: ratingPath,
                    trackId: resolvedTid,
                    devToken: devTok,
                    userToken: mut
                  };
                } else if (lastStatus === 401 || lastStatus === 403) {
                  out = { ok: false, error: 'Apple Music 登录已失效，请重新登录', trackId: resolvedTid };
                } else {
                  out = {
                    ok: false,
                    needNativeFallback: true,
                    path: ratingPath,
                    trackId: resolvedTid,
                    devToken: devTok,
                    userToken: mut,
                    error: 'Apple Music 返回 HTTP ' + lastStatus
                  };
                }
              }
            }
          }
        } else if (isSpotify) {
          if (method === 'loadTracks') {
            var sTracks = await loadSpotifyTracksSmart();
            out = { ok: true, items: sTracks };
          } else if (method === 'loadAlbums') {
            var libA = await getSpotifyLibraryV3('Albums');
            var aItems = collectDeepEntities(libA, 'album', 60);
            if (!aItems.length) {
              var sa = await spotifyApi('/me/albums?limit=50');
              aItems = (((sa && sa.items) || []).map(function(x) {
                var al = x && x.album;
                if (!al) return null;
                var artists = (al.artists || []).map(function(a){ return a.name; }).join(' / ');
                return {
                  id: 'album|' + al.id,
                  type: 'album',
                  title: al.name || '',
                  artist: artists,
                  cover: (al.images && al.images[0] && al.images[0].url) || '',
                  count: al.total_tracks || 0,
                  year: al.release_date ? parseInt(String(al.release_date).substring(0, 4), 10) : 0
                };
              })).filter(Boolean);
            }
            if (!aItems.length && window.__voxPathfinderCache && window.__voxPathfinderCache.home) {
              aItems = collectDeepEntities(window.__voxPathfinderCache.home, 'album', 30);
            }
            out = { ok: true, items: aItems };
          } else if (method === 'loadPlaylists') {
            var libP = await getSpotifyLibraryV3('Playlists');
            var pItems = collectDeepEntities(libP, 'playlist', 60);
            if (!pItems.length) {
              var sp = await spotifyApi('/me/playlists?limit=50');
              pItems = (((sp && sp.items) || []).map(function(pl) {
                if (!pl || !pl.id) return null;
                return {
                  id: 'playlist|' + pl.id,
                  type: 'playlist',
                  title: pl.name || '歌单',
                  summary: String(pl.description || '').replace(/<[^>]+>/g, ''),
                  cover: (pl.images && pl.images[0] && pl.images[0].url) || '',
                  count: (pl.tracks && pl.tracks.total) || 0
                };
              })).filter(Boolean);
            }
            if (!pItems.length && window.__voxPathfinderCache && window.__voxPathfinderCache.home) {
              pItems = collectDeepEntities(window.__voxPathfinderCache.home, 'playlist', 30);
            }
            out = { ok: true, items: pItems };
          } else if (method === 'loadChildren') {
            var spParts = String(args.ratingKey || '').split('|');
            var kind = spParts[0];
            var cid = spParts[1] || spParts[0];
            if (kind === 'playlist') {
              out = { ok: true, items: await loadSpotifyPlaylistTracks(cid) };
            } else {
              out = { ok: true, items: await loadSpotifyAlbumTracks(cid) };
            }
          } else if (method === 'search') {
            out = { ok: true, items: await searchSpotifySmart(args.query || '') };
          } else if (method === 'setLiked') {
            var spLike = !!(args && args.liked);
            var spTid = String((args && args.trackId) || '').replace(/^spotify:track:/i, '').trim();
            var spTok = await ensureSpotifyToken(10000);
            if (!spTid) {
              out = { ok: false, error: '缺少 Spotify 曲目 ID' };
            } else if (!spTok) {
              out = { ok: false, error: 'Spotify 网页会话已失效，请重新登录' };
            } else {
              var spHdrs = spotifyAuthHeaders(spTok);
              spHdrs['Content-Type'] = 'application/json';
              var spOk = false;
              var spErr = '';
              try {
                var spRes = await fetch('https://api.spotify.com/v1/me/tracks?ids=' + encodeURIComponent(spTid), {
                  method: spLike ? 'PUT' : 'DELETE',
                  headers: spHdrs,
                  body: JSON.stringify({ ids: [spTid] })
                });
                if (spRes.ok || spRes.status === 204) {
                  spOk = true;
                } else {
                  spErr = spRes.status === 401 || spRes.status === 403
                    ? 'Spotify 网页权限不足或登录已失效'
                    : ('Spotify 网页返回 HTTP ' + spRes.status);
                }
              } catch (eSp) {
                spErr = String(eSp && eSp.message ? eSp.message : eSp);
              }
              out = spOk ? { ok: true, trackId: spTid } : { ok: false, error: spErr || 'Spotify 同步失败' };
            }
          }
        }
      } catch (err) {
        out = { ok: false, error: String(err && err.message ? err.message : err) };
      }
      if (window.VoxMusicHost && window.VoxMusicHost.onRpcResult) {
        window.VoxMusicHost.onRpcResult(reqId, JSON.stringify(out));
      }
    }
  };
  if (window.VoxMusicHost && typeof window.VoxMusicHost.onBridgeReady === 'function') {
    window.VoxMusicHost.onBridgeReady();
  }
})();
"""
}

/**
 * Apple Music / Spotify 应用内账号登录与高音质配置全屏弹窗：
 * - Spotify 同时提供「方案 3 高音质联动（Client ID + PKCE + 官方客户端发声）」与「网页直连（免配置 / 自动兜底）」双通道；
 * - 支持多窗口 `window.open` 认证子窗口（保留 `window.opener` 以支持 Apple ID 双重认证回调）；
 * - 实时自动检测登录与 PKCE 授权回调状态，完成后自动同步会话并回调 [onLoggedIn]。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebMusicLoginDialog(
    service: WebMusicService,
    onDismiss: () -> Unit,
    onLoggedIn: () -> Unit,
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val remoteStatus by SpotifyAppRemoteBridge.status.collectAsState()
    val initialRemoteStatus = remember(service) {
        if (service == WebMusicService.SPOTIFY) SpotifyAppRemoteBridge.refreshStatus(context) else SpotifyAppRemoteBridge.Status()
    }
    val wasWebLoggedOnOpen = remember(service) {
        service == WebMusicService.SPOTIFY && WebStreamingMusic.isWebSpotifyLoggedIn(context)
    }

    // Spotify：0 = 方案3高音质联动 (Client ID)，1 = 网页直连 (免配置 / 自动兜底)
    var spotifyTab by remember(service) {
        mutableIntStateOf(
            if (service == WebMusicService.SPOTIFY && (initialRemoteStatus.isConfigured || initialRemoteStatus.spotifyAppInstalled)) 0 else 1,
        )
    }
    var pkceWebFlowActive by remember { mutableStateOf(false) }
    var pendingWebUrl by remember { mutableStateOf<String?>(null) }
    var clientIdInput by remember(service) { mutableStateOf(initialRemoteStatus.clientId) }
    var busyConnecting by remember { mutableStateOf(false) }
    var configFeedback by remember { mutableStateOf<String?>(null) }
    var configFeedbackIsError by remember { mutableStateOf(false) }
    val appPackageName = remember { context.packageName }
    val appSha1 = remember {
        if (service == WebMusicService.SPOTIFY) SpotifyAppRemoteBridge.getAppSigningSha1(context) else ""
    }

    var progress by remember { mutableIntStateOf(0) }
    var pageTitle by remember { mutableStateOf("正在加载 ${service.label} 登录页…") }
    var mainWebView by remember { mutableStateOf<WebView?>(null) }
    var popupContainer by remember { mutableStateOf<FrameLayout?>(null) }
    var hasPopup by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }

    val finishLogin = {
        if (!completed) {
            completed = true
            runCatching { CookieManager.getInstance().flush() }
            WebStreamingMusic.markLoggedIn(context, service, true)
            onLoggedIn()
        }
    }

    val handlePkceCallbackUri: (Uri) -> Unit = { cbUri ->
        uiScope.launch {
            busyConnecting = true
            configFeedback = "正在验证 PKCE 授权令牌…"
            configFeedbackIsError = false
            val res = SpotifyAppRemoteBridge.completeOAuthCallbackSuspend(context, cbUri)
            res.onSuccess {
                if (SpotifyAppRemoteBridge.isSpotifyAppInstalled(context)) {
                    SpotifyAppRemoteBridge.testConnectInteractive(context, clientIdInput)
                }
                busyConnecting = false
                pkceWebFlowActive = false
                Toast.makeText(context, "Spotify 高音质联动已授权启用", Toast.LENGTH_SHORT).show()
                finishLogin()
            }.onFailure { err ->
                busyConnecting = false
                pkceWebFlowActive = false
                spotifyTab = 0
                configFeedback = err.message ?: "PKCE 授权失败"
                configFeedbackIsError = true
            }
        }
    }

    val copyToClipboard: (String, String) -> Unit = { label, value ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "已复制 $label", Toast.LENGTH_SHORT).show()
    }

    // 当切换到 WebView 或触发 PKCE 授权链接时，加载目标地址
    LaunchedEffect(pendingWebUrl, mainWebView) {
        val url = pendingWebUrl
        val wv = mainWebView
        if (!url.isNullOrBlank() && wv != null) {
            pendingWebUrl = null
            wv.loadUrl(url)
        }
    }

    // 轮询检测网页 Cookie / MusicKit 授权状态，登录成功后完成会话落盘并回调
    LaunchedEffect(service, mainWebView, spotifyTab, pkceWebFlowActive) {
        if (service == WebMusicService.SPOTIFY && (spotifyTab == 0 || pkceWebFlowActive)) {
            return@LaunchedEffect
        }
        var redirectedSpotifyHome = false
        while (!completed) {
            delay(900L)
            val cm = runCatching { CookieManager.getInstance() }.getOrNull()
            when (service) {
                WebMusicService.SPOTIFY -> {
                    if (wasWebLoggedOnOpen) continue
                    val openCookies = cm?.getCookie("https://open.spotify.com").orEmpty()
                    val acctCookies = cm?.getCookie("https://accounts.spotify.com").orEmpty()
                    val hasSpDc = openCookies.contains("sp_dc=") || acctCookies.contains("sp_dc=")
                    if (hasSpDc) {
                        val wv = mainWebView
                        val curUrl = wv?.url.orEmpty()
                        if (wv != null && !curUrl.contains("open.spotify.com") && !redirectedSpotifyHome) {
                            redirectedSpotifyHome = true
                            wv.loadUrl("https://open.spotify.com/")
                            delay(1_400L)
                        } else {
                            delay(600L)
                        }
                        runCatching { cm?.flush() }
                        finishLogin()
                        break
                    }
                }
                WebMusicService.APPLE_MUSIC -> {
                    val cookies = cm?.getCookie("https://music.apple.com").orEmpty()
                    if (cookies.contains("media-user-token=") || cookies.contains("music-user-token=")) {
                        finishLogin()
                        break
                    }
                    val wv = mainWebView
                    if (wv != null) {
                        val jsAuthorized = suspendCancellableCoroutine<Boolean> { cont ->
                            wv.evaluateJavascript(
                                """
                                (function() {
                                  try {
                                    var mk = window.MusicKit && window.MusicKit.getInstance ? window.MusicKit.getInstance() : null;
                                    if (mk && (mk.isAuthorized || (mk.musicUserToken && mk.musicUserToken.length > 20))) return true;
                                    for (var i = 0; i < localStorage.length; i++) {
                                      var k = localStorage.key(i) || '';
                                      var v = localStorage.getItem(k) || '';
                                      if ((/user.?token/i.test(k) && v.length > 25) || (k.indexOf('music.') === 0 && k.indexOf('userToken') >= 0 && v.length > 25)) return true;
                                    }
                                    return false;
                                  } catch (e) { return false; }
                                })()
                                """.trimIndent(),
                            ) { res ->
                                if (cont.isActive) cont.resume(res?.trim() == "true")
                            }
                        }
                        if (jsAuthorized) {
                            finishLogin()
                            break
                        }
                    }
                }
                WebMusicService.YOUTUBE_MUSIC -> {
                    val curUrl = mainWebView?.url.orEmpty()
                    val ytCookies = listOf("https://music.youtube.com", "https://youtube.com")
                        .joinToString("; ") { u -> runCatching { cm?.getCookie(u).orEmpty() }.getOrDefault("") }
                    val hasAuth = ytCookies.contains("SAPISID=") || ytCookies.contains("__Secure-3PAPISID=")
                    if (hasAuth && curUrl.startsWith("https://music.youtube.com")) {
                        delay(500L)
                        runCatching { cm?.flush() }
                        finishLogin()
                        break
                    }
                }
                WebMusicService.NETEASE_MUSIC -> {
                    val cookies = runCatching { cm?.getCookie("https://music.163.com").orEmpty() }.getOrDefault("")
                    if (cookies.contains("MUSIC_U=")) {
                        delay(500L)
                        runCatching { cm?.flush() }
                        finishLogin()
                        break
                    }
                }
                WebMusicService.QQ_MUSIC -> {
                    val cookies = listOf("https://y.qq.com", "https://qq.com")
                        .joinToString("; ") { u -> runCatching { cm?.getCookie(u).orEmpty() }.getOrDefault("") }
                    if (cookies.contains("qqmusic_key=") || cookies.contains("qm_keyst=")) {
                        delay(500L)
                        runCatching { cm?.flush() }
                        finishLogin()
                        break
                    }
                }
            }
        }
    }

    val showingWebView = service != WebMusicService.SPOTIFY || spotifyTab == 1 || pkceWebFlowActive

    // 电视遥控器虚拟光标：支持方向键移动光标、滚动页面、确认键点击输入框并自动呼出系统软键盘、顶边按上返回顶栏
    val tv = LocalTv.current
    var tvCursorActive by remember(tv) { mutableStateOf(tv) }
    var cursor by remember { mutableStateOf<Offset?>(null) }
    var webFocused by remember { mutableStateOf(false) }
    val toolbarFocus = remember { FocusRequester() }
    val webFocus = remember { FocusRequester() }
    val touchDown = remember { LongArray(1) }
    val lastKeySig = remember { LongArray(4) { Long.MIN_VALUE } }

    fun activeWebView(): WebView? {
        val c = popupContainer
        if (c != null && c.childCount > 0) {
            (c.getChildAt(c.childCount - 1) as? WebView)?.let { return it }
        }
        return mainWebView
    }

    fun isImeVisible(v: View): Boolean =
        ViewCompat.getRootWindowInsets(v)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    fun focusWebCursor() {
        runCatching { webFocus.requestFocus() }
        activeWebView()?.let { w ->
            w.isFocusable = true
            w.isFocusableInTouchMode = true
            w.requestFocus()
        }
        webFocused = true
    }

    fun dispatchWebTouch(w: WebView, at: Offset, action: Int) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDown[0] = now
        val ev = MotionEvent.obtain(touchDown[0], now, action, at.x, at.y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        w.dispatchTouchEvent(ev)
        ev.recycle()
    }

    fun focusEditableAndShowIme(w: WebView, fx: Float, fy: Float) {
        w.postDelayed(
            {
                runCatching {
                    val js = """
                        (function(fx,fy){
                          function isEdit(n){
                            if(!n) return false;
                            var t=(n.tagName||'').toLowerCase();
                            if(t==='textarea'||n.isContentEditable) return true;
                            if(t==='input'){
                              var tp=(n.type||'text').toLowerCase();
                              return tp!=='button'&&tp!=='submit'&&tp!=='checkbox'&&tp!=='radio'&&tp!=='hidden';
                            }
                            return false;
                          }
                          var el=document.activeElement;
                          if(!isEdit(el)){
                            var hit=document.elementFromPoint(fx*innerWidth,fy*innerHeight);
                            if(hit){
                              if(isEdit(hit)){ hit.focus(); el=hit; }
                              else {
                                var lbl=hit.closest?hit.closest('label'):null;
                                if(lbl&&lbl.control&&isEdit(lbl.control)){ lbl.control.focus(); el=lbl.control; }
                                else {
                                  var inner=hit.querySelector?hit.querySelector('input:not([type=hidden]):not([type=button]):not([type=submit]),textarea,[contenteditable=true]'):null;
                                  if(inner&&isEdit(inner)){ inner.focus(); el=inner; }
                                }
                              }
                            }
                          }
                          return isEdit(el);
                        })($fx,$fy)
                    """.trimIndent()
                    w.evaluateJavascript(js) { res ->
                        if (res?.trim() == "true") {
                            w.isFocusable = true
                            w.isFocusableInTouchMode = true
                            w.requestFocus()
                            val imm = w.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            imm?.showSoftInput(w, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                }
            },
            70L,
        )
    }

    fun tvCursorKey(w: WebView, keyCode: Int, e: KeyEvent): Boolean {
        val dx = when (keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val dy = when (keyCode) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        val click = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (dx == 0 && dy == 0 && !click) return false
        if (isImeVisible(w)) return false
        if (lastKeySig[0] == e.downTime && lastKeySig[1] == e.eventTime &&
            lastKeySig[2] == e.action.toLong() && lastKeySig[3] == keyCode.toLong()
        ) {
            return true
        }
        lastKeySig[0] = e.downTime
        lastKeySig[1] = e.eventTime
        lastKeySig[2] = e.action.toLong()
        lastKeySig[3] = keyCode.toLong()

        tvCursorActive = true
        webFocused = true
        if (w.width <= 1 || w.height <= 1) return false
        val widthPx = w.width
        val heightPx = w.height
        val c = cursor ?: Offset(widthPx / 2f, heightPx * 0.48f)
        cursor = c
        if (click) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                w.isFocusable = true
                w.isFocusableInTouchMode = true
                w.requestFocus()
                dispatchWebTouch(w, c, MotionEvent.ACTION_DOWN)
            } else if (e.action == KeyEvent.ACTION_UP) {
                dispatchWebTouch(w, c, MotionEvent.ACTION_UP)
                focusEditableAndShowIme(w, c.x / widthPx, c.y / heightPx)
            }
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return true
        val density = w.resources.displayMetrics.density
        val step = density * 10f * (1 + minOf(e.repeatCount, 24) / 4f)
        val maxX = (widthPx - 1).toFloat()
        val maxY = (heightPx - 1).toFloat()
        val nx = (c.x + dx * step).coerceIn(0f, maxX)
        val ny = (c.y + dy * step).coerceIn(0f, maxY)
        val overX = dx != 0 && nx == c.x
        val overY = dy != 0 && ny == c.y
        if (overY && dy < 0 && e.repeatCount == 0 && !w.canScrollVertically(-1)) {
            webFocused = false
            runCatching { toolbarFocus.requestFocus() }
            return true
        }
        if (overX || overY) {
            w.evaluateJavascript(
                "(function(fx,fy,ux,uy){var dx=ux*innerWidth*0.25,dy=uy*innerHeight*0.25;" +
                    "function can(e){var s=getComputedStyle(e);if(dy){if(!/(auto|scroll|overlay)/.test(s.overflowY))return false;" +
                    "return dy>0?e.scrollTop+e.clientHeight<e.scrollHeight-1:e.scrollTop>0}" +
                    "if(!/(auto|scroll|overlay)/.test(s.overflowX))return false;return dx>0?e.scrollLeft+e.clientWidth<e.scrollWidth-1:e.scrollLeft>0}" +
                    "function up(e){while(e&&e!==document.body&&e!==document.documentElement){if(can(e))return e;e=e.parentElement}return null}" +
                    "var t=up(document.elementFromPoint(fx*innerWidth,fy*innerHeight))||up(document.elementFromPoint(innerWidth/2,innerHeight/2));" +
                    "try{(t||window).scrollBy({left:dx,top:dy,behavior:'smooth'})}catch(e){if(t){t.scrollLeft+=dx;t.scrollTop+=dy}else window.scrollBy(dx,dy)}})" +
                    "(${c.x / widthPx},${c.y / heightPx},${if (overX) dx else 0},${if (overY) dy else 0})",
                null,
            )
        }
        cursor = Offset(nx, ny)
        return true
    }

    fun createLoginWebView(ctx: Context): WebView = object : WebView(ctx) {
        override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
            if (!isImeVisible(this) && tvCursorKey(this, event.keyCode, event)) {
                return true
            }
            return super.dispatchKeyEventPreIme(event)
        }
    }.apply {
        isFocusable = true
        isFocusableInTouchMode = true
        setOnKeyListener { v, keyCode, e -> !isImeVisible(v) && tvCursorKey(v as WebView, keyCode, e) }
    }

    // 电视进入网页登录态时自动聚焦网页并显示虚拟光标，遥控器直接操作输入框与按钮
    LaunchedEffect(showingWebView, mainWebView, hasPopup, tv) {
        if (showingWebView && mainWebView != null && (tv || tvCursorActive)) {
            delay(160L)
            focusWebCursor()
        }
    }

    val handleBack: () -> Unit = {
        val container = popupContainer
        if (showingWebView && container != null && container.childCount > 1) {
            val topChild = container.getChildAt(container.childCount - 1) as? WebView
            if (topChild?.canGoBack() == true) {
                topChild.goBack()
            } else {
                container.removeViewAt(container.childCount - 1)
                topChild?.destroy()
                hasPopup = container.childCount > 1
                if (tv || tvCursorActive) focusWebCursor()
            }
        } else if (showingWebView && mainWebView?.canGoBack() == true) {
            mainWebView?.goBack()
        } else if (pkceWebFlowActive) {
            pkceWebFlowActive = false
            spotifyTab = 0
        } else {
            onDismiss()
        }
    }

    BackHandler { handleBack() }

    DisposableEffect(service) {
        if (service == WebMusicService.SPOTIFY) {
            SpotifyAppRemoteBridge.onOAuthCompleted = { finishLogin() }
        }
        onDispose {
            if (service == WebMusicService.SPOTIFY) {
                SpotifyAppRemoteBridge.onOAuthCompleted = null
            }
            runCatching { CookieManager.getInstance().flush() }
            popupContainer?.let { root ->
                for (i in root.childCount - 1 downTo 0) {
                    (root.getChildAt(i) as? WebView)?.destroy()
                }
                root.removeAllViews()
            }
        }
    }

    Dialog(
        onDismissRequest = handleBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                val showSpotifyTabs = service == WebMusicService.SPOTIFY && !pkceWebFlowActive
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .onPreviewKeyEvent { e ->
                            if (showingWebView && !showSpotifyTabs &&
                                e.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                                e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                            ) {
                                focusWebCursor()
                                true
                            } else {
                                false
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            if (pkceWebFlowActive) {
                                pkceWebFlowActive = false
                                spotifyTab = 0
                            } else {
                                onDismiss()
                            }
                        },
                        modifier = Modifier
                            .focusRequester(toolbarFocus)
                            .tvFocusRing(CircleShape),
                    ) {
                        Icon(AppIcons.Close, contentDescription = "关闭")
                    }
                    WebMusicServiceIcon(service = service, size = 24.dp)
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (service == WebMusicService.SPOTIFY) "Spotify 登录与高音质设置" else "登录 ${service.label}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                showingWebView && (tv || tvCursorActive) ->
                                    "遥控器方向键移动光标，确认键点击输入框/按钮，顶边按上返回顶栏"
                                pkceWebFlowActive -> "请在下方点击同意授权以启用官方客户端高音质联动"
                                !showingWebView -> "优先通过本机官方 Spotify 发声，不可用时自动回退网页播放"
                                hasPopup -> "请在安全认证窗口完成验证"
                                else -> pageTitle
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (showingWebView) {
                        IconButton(
                            onClick = { mainWebView?.reload() },
                            modifier = Modifier.tvFocusRing(CircleShape),
                        ) {
                            Icon(AppIcons.Refresh, contentDescription = "刷新")
                        }
                        if (!pkceWebFlowActive) {
                            Button(
                                onClick = { finishLogin() },
                                colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.White),
                                shape = RoundedCornerShape(50),
                                modifier = Modifier
                                    .height(34.dp)
                                    .tvFocusRing(RoundedCornerShape(50)),
                            ) {
                                Text("我已登录", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                if (showSpotifyTabs) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .padding(3.dp)
                            .onPreviewKeyEvent { e ->
                                if (showingWebView &&
                                    e.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                                    e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                ) {
                                    focusWebCursor()
                                    true
                                } else {
                                    false
                                }
                            },
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val spotifyGreen = Color(0xFF1ED760)
                        listOf(
                            "客户端联动 (高音质)",
                            "网页直连 (免配置)",
                        ).forEachIndexed { idx, label ->
                            val selected = spotifyTab == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .tvFocusRing(RoundedCornerShape(8.dp))
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) spotifyGreen.copy(alpha = 0.22f) else Color.Transparent)
                                    .clickable {
                                        spotifyTab = idx
                                        if (idx == 1 && mainWebView?.url.isNullOrBlank()) {
                                            pendingWebUrl = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
                                        }
                                    }
                                    .padding(vertical = 8.dp, horizontal = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) spotifyGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                if (showingWebView && progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = Color(service.accentHex),
                    )
                }

                if (!showingWebView) {
                    val webFallbackReady = remember(spotifyTab, completed) {
                        WebStreamingMusic.isWebSpotifyLoggedIn(context)
                    }
                    val spotifyGreen = Color(0xFF1ED760)
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 1. 当前状态与自动回退说明
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(13.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "官方客户端联动（极高 / 无损音质）",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "通过你自己的 Spotify Client ID 遥控手机已安装的官方 Spotify 客户端在后台解码发声，完整享受 320 kbps 极高音质或 24-bit/44.1kHz FLAC 无损音质，同时保留本应用黑胶唱机与双语滚动歌词。当官方客户端未安装、未登录或不可用时，会自动回退至右侧网页直连播放。",
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(2.dp))
                            SpotifyStatusLine(
                                label = "本机官方客户端",
                                value = if (remoteStatus.spotifyAppInstalled) "已安装 (com.spotify.music)" else "未检测到安装（将自动回退网页播放）",
                                ok = remoteStatus.spotifyAppInstalled,
                            )
                            SpotifyStatusLine(
                                label = "PKCE 曲库授权",
                                value = if (remoteStatus.hasOAuthToken) "已授权（原生 API 秒级读取曲库）" else "待授权",
                                ok = remoteStatus.hasOAuthToken,
                            )
                            SpotifyStatusLine(
                                label = "网页自动兜底",
                                value = if (webFallbackReady) "已就绪（客户端联动不可用时自动接管）" else "未登录（可切至右侧「网页直连」登录备用）",
                                ok = webFallbackReady,
                            )
                            remoteStatus.lastFallbackReason?.takeIf { it.isNotBlank() }?.let { reason ->
                                Text(
                                    text = "上次自动回退原因：$reason",
                                    fontSize = 11.sp,
                                    color = Orange,
                                )
                            }
                        }

                        // 2. Client ID 输入框
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Spotify Client ID",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(28.dp),
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                        if (pasted.isNotEmpty()) {
                                            clientIdInput = pasted
                                            configFeedback = null
                                        } else {
                                            Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                ) {
                                    Text("粘贴", fontSize = 12.sp, color = Orange)
                                }
                                if (clientIdInput.isNotEmpty()) {
                                    TextButton(
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        modifier = Modifier.height(28.dp),
                                        onClick = {
                                            clientIdInput = ""
                                            SpotifyAppRemoteBridge.saveClientId(context, "")
                                            configFeedback = "已清空 Client ID，当前使用网页播放方案"
                                            configFeedbackIsError = false
                                        },
                                    ) {
                                        Text("清空", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = clientIdInput,
                                onValueChange = {
                                    clientIdInput = it.trim()
                                    configFeedback = null
                                },
                                placeholder = { Text("粘贴 32 位 Spotify Client ID", fontSize = 13.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            )
                        }

                        if (!configFeedback.isNullOrBlank()) {
                            Text(
                                text = configFeedback.orEmpty(),
                                fontSize = 12.sp,
                                color = if (configFeedbackIsError) MaterialTheme.colorScheme.error else spotifyGreen,
                            )
                        }

                        // 3. 操作按钮
                        Button(
                            enabled = !busyConnecting,
                            onClick = {
                                val cid = clientIdInput.trim()
                                if (cid.length < 16) {
                                    configFeedback = "请先填入有效的 Spotify Client ID"
                                    configFeedbackIsError = true
                                    return@Button
                                }
                                SpotifyAppRemoteBridge.saveClientId(context, cid)
                                val authUrl = SpotifyAppRemoteBridge.buildPkceAuthorizeUrl(context, cid)
                                if (authUrl != null) {
                                    configFeedback = null
                                    pkceWebFlowActive = true
                                    pendingWebUrl = authUrl
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = spotifyGreen, contentColor = Color.Black),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                        ) {
                            Text(
                                text = if (busyConnecting) "正在连接授权…" else "保存并授权高音质模式（推荐）",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }

                        if (remoteStatus.spotifyAppInstalled) {
                            OutlinedButton(
                                enabled = !busyConnecting,
                                onClick = {
                                    val cid = clientIdInput.trim()
                                    if (cid.length < 16) {
                                        configFeedback = "请先填入有效的 Spotify Client ID"
                                        configFeedbackIsError = true
                                        return@OutlinedButton
                                    }
                                    uiScope.launch {
                                        busyConnecting = true
                                        configFeedback = "正在唤醒并连接本机官方 Spotify 客户端…"
                                        configFeedbackIsError = false
                                        val res = SpotifyAppRemoteBridge.testConnectInteractive(context, cid)
                                        busyConnecting = false
                                        res.onSuccess {
                                            Toast.makeText(context, "已成功连接本机 Spotify 客户端", Toast.LENGTH_SHORT).show()
                                            finishLogin()
                                        }.onFailure {
                                            val why = SpotifyAppRemoteBridge.status.value.lastFallbackReason ?: it.message ?: "连接失败"
                                            configFeedback = "连接未通过：$why（请核对下方包名与 SHA-1 指纹，并确保手机 Spotify 已登录账号）"
                                            configFeedbackIsError = true
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().height(40.dp),
                            ) {
                                Text("仅保存并测试直连本机 Spotify 客户端", fontSize = 13.sp)
                            }
                        }

                        // 4. Spotify Developer 后台必填参数一键复制卡片
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                                .padding(13.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Spotify 开发者后台必填参数",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "打开开发者后台 ↗",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Orange,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://developer.spotify.com/dashboard"))
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                )
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = "在 developer.spotify.com/dashboard 创建应用 → 进入 Settings：填入下方 Redirect URI，并在 Android Packages 中填入包名与 SHA-1 指纹后点击 Save。",
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SpotifyCopyParamRow(
                                title = "Redirect URI",
                                value = SpotifyAppRemoteBridge.REDIRECT_URI,
                                onCopy = { copyToClipboard("Redirect URI", SpotifyAppRemoteBridge.REDIRECT_URI) },
                            )
                            SpotifyCopyParamRow(
                                title = "Package Name (Android 包名)",
                                value = appPackageName,
                                onCopy = { copyToClipboard("Android 包名", appPackageName) },
                            )
                            SpotifyCopyParamRow(
                                title = "SHA-1 签名指纹",
                                value = appSha1.ifBlank { "未读取到签名指纹" },
                                onCopy = {
                                    if (appSha1.isNotBlank()) copyToClipboard("SHA-1 指纹", appSha1)
                                },
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                    }
                } else {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val viewWidth = maxWidth
                        val viewHeight = maxHeight
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .focusRequester(webFocus)
                                .onFocusChanged { webFocused = it.hasFocus }
                                .onPreviewKeyEvent { e ->
                                    val w = activeWebView()
                                    w != null && !isImeVisible(w) && tvCursorKey(w, e.nativeKeyEvent.keyCode, e.nativeKeyEvent)
                                },
                            factory = { ctx ->
                                val container = FrameLayout(ctx).apply {
                                    isFocusable = false
                                    isFocusableInTouchMode = false
                                }
                                val wv = createLoginWebView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    WebStreamingMusic.configureLoginWebView(this, service)
                                    val injectHook = WebStreamingMusic.needsLoginHookScript(service)
                                    if (injectHook && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                        WebViewCompat.addDocumentStartJavaScript(this, WebStreamingMusic.DOCUMENT_START_SCRIPT, setOf("*"))
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun onReceivedHttpAuthRequest(
                                            view: WebView,
                                            handler: android.webkit.HttpAuthHandler,
                                            host: String?,
                                            realm: String?,
                                        ) {
                                            if (!com.aisub.player.net.AppProxy.handleWebViewHttpAuth(handler, host)) {
                                                super.onReceivedHttpAuthRequest(view, handler, host, realm)
                                            }
                                        }

                                        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                            super.onPageStarted(view, url, favicon)
                                            if (url != null && SpotifyAppRemoteBridge.isCallbackUri(Uri.parse(url))) {
                                                handlePkceCallbackUri(Uri.parse(url))
                                                return
                                            }
                                            if (injectHook) {
                                                view.evaluateJavascript(WebStreamingMusic.DOCUMENT_START_SCRIPT, null)
                                            }
                                        }

                                        override fun onPageFinished(view: WebView, url: String?) {
                                            super.onPageFinished(view, url)
                                            CookieManager.getInstance().flush()
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            if (SpotifyAppRemoteBridge.isCallbackUri(request.url)) {
                                                handlePkceCallbackUri(request.url)
                                                return true
                                            }
                                            val scheme = request.url.scheme?.lowercase().orEmpty()
                                            // 阻止跳出到外部官方客户端，强制留在内置页面完成网页登录或 PKCE 回调
                                            return scheme != "http" && scheme != "https"
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                                            progress = newProgress
                                        }

                                        override fun onReceivedTitle(view: WebView, title: String?) {
                                            if (!title.isNullOrBlank()) pageTitle = title
                                        }

                                        override fun onPermissionRequest(request: PermissionRequest) {
                                            val allowed = request.resources.filter {
                                                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                                            }.toTypedArray()
                                            if (allowed.isNotEmpty()) request.grant(allowed) else request.deny()
                                        }

                                        override fun onCreateWindow(
                                            view: WebView,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: Message,
                                        ): Boolean {
                                            val child = createLoginWebView(ctx).apply {
                                                layoutParams = FrameLayout.LayoutParams(
                                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                                )
                                                WebStreamingMusic.configureLoginWebView(this, service)
                                                if (injectHook && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                                    WebViewCompat.addDocumentStartJavaScript(this, WebStreamingMusic.DOCUMENT_START_SCRIPT, setOf("*"))
                                                }
                                                webViewClient = object : WebViewClient() {
                                                    override fun onReceivedHttpAuthRequest(
                                                        v: WebView,
                                                        handler: android.webkit.HttpAuthHandler,
                                                        host: String?,
                                                        realm: String?,
                                                    ) {
                                                        if (!com.aisub.player.net.AppProxy.handleWebViewHttpAuth(handler, host)) {
                                                            super.onReceivedHttpAuthRequest(v, handler, host, realm)
                                                        }
                                                    }

                                                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                                                        if (SpotifyAppRemoteBridge.isCallbackUri(req.url)) {
                                                            handlePkceCallbackUri(req.url)
                                                            return true
                                                        }
                                                        val s = req.url.scheme?.lowercase().orEmpty()
                                                        return s != "http" && s != "https"
                                                    }

                                                    override fun onPageFinished(v: WebView, url: String?) {
                                                        CookieManager.getInstance().flush()
                                                    }
                                                }
                                                webChromeClient = object : WebChromeClient() {
                                                    override fun onCloseWindow(window: WebView) {
                                                        container.removeView(window)
                                                        window.destroy()
                                                        hasPopup = container.childCount > 1
                                                        CookieManager.getInstance().flush()
                                                        if (tv || tvCursorActive) focusWebCursor()
                                                    }
                                                }
                                            }
                                            container.addView(child)
                                            hasPopup = true
                                            val transport = resultMsg.obj as? WebView.WebViewTransport
                                            transport?.webView = child
                                            resultMsg.sendToTarget()
                                            if (tv || tvCursorActive) child.requestFocus()
                                            return true
                                        }
                                    }
                                    val entryUrl = pendingWebUrl ?: when (service) {
                                        WebMusicService.SPOTIFY -> "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
                                        WebMusicService.APPLE_MUSIC -> "https://music.apple.com/"
                                        WebMusicService.YOUTUBE_MUSIC -> "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
                                        WebMusicService.NETEASE_MUSIC -> "https://music.163.com/"
                                        WebMusicService.QQ_MUSIC -> "https://y.qq.com/"
                                    }
                                    pendingWebUrl = null
                                    loadUrl(entryUrl)
                                }
                                container.addView(wv)
                                mainWebView = wv
                                popupContainer = container
                                container
                            },
                        )
                        if (tvCursorActive && webFocused) {
                            val density = LocalDensity.current
                            val c = cursor ?: with(density) { Offset(viewWidth.toPx() / 2f, viewHeight.toPx() * 0.48f) }
                            LoginTvCursor(Modifier.offset { IntOffset(c.x.toInt(), c.y.toInt()) })
                        }
                    }
                }
            }
        }
    }
}

/** 电视网页登录弹窗里的遥控器虚拟指针（尖端在左上角） */
@Composable
private fun LoginTvCursor(modifier: Modifier) {
    Canvas(modifier.size(26.dp)) {
        val w = size.width
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, w * 0.85f)
            lineTo(w * 0.24f, w * 0.64f)
            lineTo(w * 0.40f, w)
            lineTo(w * 0.54f, w * 0.94f)
            lineTo(w * 0.38f, w * 0.58f)
            lineTo(w * 0.66f, w * 0.58f)
            close()
        }
        drawPath(path, Color.White)
        drawPath(path, Color.Black, style = Stroke(width = 1.6.dp.toPx()))
    }
}

@Composable
private fun SpotifyStatusLine(
    label: String,
    value: String,
    ok: Boolean,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(if (ok) Color(0xFF1ED760) else Orange),
        )
        Text(
            text = "$label：",
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            fontSize = 11.sp,
            color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SpotifyCopyParamRow(
    title: String,
    value: String,
    onCopy: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .clickable(onClick = onCopy)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "复制",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = Orange,
        )
    }
}
