package com.voxmusic.app.muse

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.voxmusic.app.MainActivity
import com.voxmusic.app.PlaybackService
import com.voxmusic.app.media.LIKED_PLAYLIST
import com.voxmusic.app.media.MediaEntry
import com.voxmusic.app.media.MusicAppStore
import com.voxmusic.app.music.MusicSourceStore
import com.voxmusic.app.music.SmartMusicSourceResolver
import com.voxmusic.app.music.SpotifyAppRemoteBridge
import com.voxmusic.app.music.WebMusicService
import com.voxmusic.app.music.WebStreamingMusic
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 已经解析为具体可播放队列或控制动作的后台拉起请求。 */
data class MusePlaybackRequest(
    val id: String = UUID.randomUUID().toString(),
    val action: String, // play | resume | pause | next | previous | stop
    val label: String = "Muse 播歌",
    val entries: List<MediaEntry> = emptyList(),
    val startIndex: Int = 0,
    val shuffle: Boolean = false,
    val sleepMinutes: Int? = null,
    val volumePercent: Int? = null,
    val recommendationId: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("action", action)
        .put("label", label)
        .put("entries", JSONArray(entries.map { it.toJson() }))
        .put("startIndex", startIndex)
        .put("shuffle", shuffle)
        .put("sleepMinutes", sleepMinutes ?: JSONObject.NULL)
        .put("volumePercent", volumePercent ?: JSONObject.NULL)
        .put("recommendationId", recommendationId)

    companion object {
        fun fromJson(o: JSONObject): MusePlaybackRequest? {
            val action = o.optString("action").trim()
            if (action.isEmpty()) return null
            val arr = o.optJSONArray("entries")
            val entries = if (arr != null) {
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { runCatching { MediaEntry.fromJson(it) }.getOrNull() }
                }
            } else emptyList()
            return MusePlaybackRequest(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                action = action,
                label = o.optString("label").ifBlank { "Muse 播歌" },
                entries = entries,
                startIndex = o.optInt("startIndex", 0).coerceAtLeast(0),
                shuffle = o.optBoolean("shuffle", false),
                sleepMinutes = if (o.isNull("sleepMinutes")) null else o.optInt("sleepMinutes", 0).takeIf { it > 0 },
                volumePercent = if (o.isNull("volumePercent")) null else o.optInt("volumePercent", -1).takeIf { it in 5..100 },
                recommendationId = o.optString("recommendationId").trim(),
            )
        }
    }
}

/**
 * Muse 后台拉起播放器调度器：
 * 1. 将定时任务（[MuseSchedule]）或远程点播指令（[MusePlaybackCommand]）解析成可直连播放的 [MediaEntry] 队列；
 * 2. 若主界面 ViewModel 正在运行，直接无缝接管播放并刷新 UI；
 * 3. 若 App 已退到后台或被系统回收，通过 Foreground Service 拉起 [PlaybackService] 在后台静默播放；
 * 4. 若遇极端国产 ROM 拦截后台启动前台服务，自动降级发出高优先级“点此立即播放”通知兜底。
 */
@UnstableApi
object MusePlaybackLauncher {
    private const val PENDING_PREFS = "voxmusic_muse_pending_launch"
    private const val FALLBACK_CHANNEL = "voxmusic_muse_schedule_alert"
    private const val FALLBACK_NOTIFY_ID = 7301
    private val mainHandler = Handler(Looper.getMainLooper())

    fun applyVolumeIfRequested(ctx: Context, volumePercent: Int?) {
        val pct = volumePercent?.takeIf { it in 5..100 } ?: return
        runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return
            val target = ((max * pct) / 100f).toInt().coerceIn(1, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
    }

    fun resolveService(ctx: Context, preferredService: String): WebMusicService {
        val app = ctx.applicationContext
        val logged = WebStreamingMusic.refreshAuthState(app)
        val preferred = WebMusicService.fromName(preferredService)
        if (preferred != null && (preferred in logged || logged.isEmpty())) {
            return preferred
        }
        val active = MusicSourceStore.active(app)
        val spotifyRemote = runCatching { SpotifyAppRemoteBridge.refreshStatus(app).canAttemptRemotePlayback }.getOrDefault(false)
        return SmartMusicSourceResolver.resolve(logged, active, spotifyRemote) ?: active
    }

    fun buildEntriesFromSongs(
        ctx: Context,
        songs: List<MuseSong>,
        preferredService: String = "",
        seedPrefix: String = "muse",
    ): List<MediaEntry> {
        if (songs.isEmpty()) return emptyList()
        val service = resolveService(ctx, preferredService)
        val items = songs.mapIndexed { idx, s -> s.toDiscoverItem("${seedPrefix}_$idx") }
        val (entries, _) = WebStreamingMusic.buildQueueFromDiscoverItems(
            service = service,
            currentItem = items.first(),
            queueItems = items,
            preferredIndex = 0,
        )
        return entries
    }

    fun buildRequestForSchedule(ctx: Context, schedule: MuseSchedule): MusePlaybackRequest {
        val app = ctx.applicationContext
        val label = schedule.label.ifBlank { "定时播歌 ${schedule.time}" }
        val entries: List<MediaEntry> = when (schedule.sourceType) {
            "recommendation" -> {
                val rec = schedule.recommendationId.takeIf { it.isNotBlank() }
                    ?.let { MuseStore.findRecommendation(app, it) }
                val songs = rec?.songs?.takeIf { it.isNotEmpty() } ?: schedule.songs
                buildEntriesFromSongs(app, songs, schedule.preferredService, "muse_sched_rec")
            }
            "playlist" -> {
                resolvePlaylistEntries(app, schedule.playlistName)
            }
            "resume" -> emptyList()
            else -> {
                buildEntriesFromSongs(app, schedule.songs, schedule.preferredService, "muse_sched")
            }
        }
        val action = if (entries.isNotEmpty()) "play" else "resume"
        return MusePlaybackRequest(
            action = action,
            label = label,
            entries = entries,
            startIndex = 0,
            shuffle = schedule.shuffle,
            sleepMinutes = schedule.sleepMinutes,
            volumePercent = schedule.volumePercent,
            recommendationId = schedule.recommendationId,
        )
    }

    fun buildRequestForCommand(ctx: Context, cmd: MusePlaybackCommand): MusePlaybackRequest {
        val app = ctx.applicationContext
        return when (cmd.action) {
            "pause", "next", "previous", "stop", "resume" -> MusePlaybackRequest(
                action = cmd.action,
                label = cmd.label.ifBlank { "Muse 播控" },
                sleepMinutes = cmd.sleepMinutes,
                volumePercent = cmd.volumePercent,
                shuffle = cmd.shuffle,
            )
            "play_recommendation" -> {
                val rec = cmd.recommendationId.takeIf { it.isNotBlank() }
                    ?.let { MuseStore.findRecommendation(app, it) }
                val songs = rec?.songs?.takeIf { it.isNotEmpty() } ?: cmd.songs
                val entries = buildEntriesFromSongs(app, songs, cmd.preferredService, "muse_cmd_rec")
                MusePlaybackRequest(
                    action = if (entries.isNotEmpty()) "play" else "resume",
                    label = cmd.label.ifBlank { rec?.title ?: "Muse 推荐" },
                    entries = entries,
                    shuffle = cmd.shuffle,
                    sleepMinutes = cmd.sleepMinutes,
                    volumePercent = cmd.volumePercent,
                    recommendationId = cmd.recommendationId,
                )
            }
            "play_playlist" -> {
                val entries = resolvePlaylistEntries(app, cmd.playlistName)
                MusePlaybackRequest(
                    action = if (entries.isNotEmpty()) "play" else "resume",
                    label = cmd.label.ifBlank { cmd.playlistName.ifBlank { LIKED_PLAYLIST } },
                    entries = entries,
                    shuffle = cmd.shuffle,
                    sleepMinutes = cmd.sleepMinutes,
                    volumePercent = cmd.volumePercent,
                )
            }
            else -> {
                val entries = buildEntriesFromSongs(app, cmd.songs, cmd.preferredService, "muse_cmd")
                MusePlaybackRequest(
                    action = if (entries.isNotEmpty()) "play" else "resume",
                    label = cmd.label.ifBlank { "Muse 点播" },
                    entries = entries,
                    shuffle = cmd.shuffle,
                    sleepMinutes = cmd.sleepMinutes,
                    volumePercent = cmd.volumePercent,
                )
            }
        }
    }

    private fun resolvePlaylistEntries(ctx: Context, playlistName: String): List<MediaEntry> {
        val store = MusicAppStore(ctx)
        val playlists = store.playlists()
        val target = playlistName.trim()
        val matched = when {
            target.isEmpty() -> playlists.firstOrNull { it.name == LIKED_PLAYLIST } ?: playlists.firstOrNull()
            else -> playlists.firstOrNull { it.name.equals(target, ignoreCase = true) }
                ?: playlists.firstOrNull { it.name.contains(target, ignoreCase = true) }
                ?: playlists.firstOrNull { it.name == LIKED_PLAYLIST }
        }
        return matched?.items.orEmpty()
    }

    fun launchSchedule(ctx: Context, schedule: MuseSchedule): Boolean {
        val req = buildRequestForSchedule(ctx, schedule)
        return dispatch(ctx, req, allowFallbackNotification = true)
    }

    fun launchCommand(ctx: Context, cmd: MusePlaybackCommand): Boolean {
        val req = buildRequestForCommand(ctx, cmd)
        val allowFallback = req.action == "play" || req.action == "resume"
        return dispatch(ctx, req, allowFallbackNotification = allowFallback)
    }

    fun dispatch(
        ctx: Context,
        request: MusePlaybackRequest,
        allowFallbackNotification: Boolean = true,
    ): Boolean {
        val app = ctx.applicationContext
        if (request.recommendationId.isNotBlank() && request.action == "play") {
            MuseStore.markRecommendationPlayed(app, request.recommendationId)
        }

        // 若主界面 MusicViewModel 当前在线，直接主线程派发（无需二次拉起后台服务）
        val liveHandler = PlaybackService.onMuseCommand
        if (liveHandler != null) {
            mainHandler.post {
                val handled = runCatching { liveHandler(request) }.getOrDefault(false)
                if (!handled) {
                    startBackgroundService(app, request, allowFallbackNotification)
                }
            }
            return true
        }

        // 非播放类纯控制指令在未运行播放器时无需冷启动前台服务
        if (request.action in setOf("pause", "next", "previous", "stop") && PlaybackService.session == null) {
            return false
        }

        return startBackgroundService(app, request, allowFallbackNotification)
    }

    private fun startBackgroundService(
        app: Context,
        request: MusePlaybackRequest,
        allowFallbackNotification: Boolean,
    ): Boolean {
        savePendingRequest(app, request)
        val intent = Intent(app, PlaybackService::class.java)
            .setAction(PlaybackService.ACTION_MUSE_PLAY)
            .putExtra(PlaybackService.EXTRA_MUSE_REQUEST_ID, request.id)
        return try {
            ContextCompat.startForegroundService(app, intent)
            true
        } catch (e: RuntimeException) {
            if (allowFallbackNotification) {
                postFallbackNotification(app, request)
            }
            false
        }
    }

    fun savePendingRequest(ctx: Context, request: MusePlaybackRequest) {
        ctx.applicationContext.getSharedPreferences(PENDING_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(request.id, request.toJson().toString())
            .commit()
    }

    fun popPendingRequest(ctx: Context, id: String?): MusePlaybackRequest? {
        if (id.isNullOrBlank()) return null
        val sp = ctx.applicationContext.getSharedPreferences(PENDING_PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(id, null) ?: return null
        sp.edit().remove(id).apply()
        return runCatching { MusePlaybackRequest.fromJson(JSONObject(raw)) }.getOrNull()
    }

    private fun postFallbackNotification(ctx: Context, request: MusePlaybackRequest) {
        runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    FALLBACK_CHANNEL,
                    "Muse 定时播歌提醒",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "系统限制后台拉起播放器时，点击此通知立即播放 Muse 安排的音乐"
                }
                nm.createNotificationChannel(ch)
            }
            savePendingRequest(ctx, request)
            val openIntent = Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_MUSE_PLAY)
                .putExtra(PlaybackService.EXTRA_MUSE_REQUEST_ID, request.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pi = PendingIntent.getActivity(
                ctx,
                FALLBACK_NOTIFY_ID,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val songPreview = request.entries.firstOrNull()?.displayTitle?.let { " · $it" }.orEmpty()
            val n = NotificationCompat.Builder(ctx, FALLBACK_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("${request.label}$songPreview")
                .setContentText("已到点，点击立即播放（建议在系统设置允许 VoxMusic 后台自启）")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(FALLBACK_NOTIFY_ID, n)
        }
    }
}
