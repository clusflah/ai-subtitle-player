package com.voxmusic.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.voxmusic.app.muse.MuseConfig
import com.voxmusic.app.muse.MusePlaybackLauncher
import com.voxmusic.app.muse.MusePlaybackRequest
import com.voxmusic.app.muse.MuseSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 后台播放媒体会话服务：播放时自动转到前台显示通知栏控制，支持锁屏与耳机按键控制。
 * - 应用未在前台时从桌面小组件点播放，或由 Meta Muse 定时/远程拉起播放时，由 [WidgetPlayback] 在此处托管后台播放器；
 * - 服务运行期间若已配置 Muse 自动同步，会轻量轮询以快速响应 Muse 远程切歌/暂停/点播指令。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var musePollJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        session?.let(::addSession)
        startMusePollingIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WIDGET_PLAY -> {
                showBriefForeground("VoxMusic", "正在恢复播放…")
                if (!WidgetPlayback.start(this)) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_MUSE_PLAY -> {
                val reqId = intent.getStringExtra(EXTRA_MUSE_REQUEST_ID)
                val req = MusePlaybackLauncher.popPendingRequest(this, reqId)
                showBriefForeground(req?.label ?: "VoxMusic · Muse", "Muse 正在后台拉起播放…")
                acquireBriefWakeLock()
                val ok = if (req != null) {
                    val liveHandled = runCatching { onMuseCommand?.invoke(req) == true }.getOrDefault(false)
                    if (liveHandled) true else WidgetPlayback.handleMuseRequest(this, req)
                } else {
                    WidgetPlayback.start(this)
                }
                if (!ok && session == null) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        startMusePollingIfNeeded()
        session?.takeIf { !isSessionAdded(it) }?.let(::addSession)
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching { onBeforeTaskRemoved?.invoke() }
        session?.player?.pause()
        stopSelf()
    }

    override fun onDestroy() {
        musePollJob?.cancel()
        serviceScope.cancel()
        WidgetPlayback.release()
        super.onDestroy()
    }

    private fun startMusePollingIfNeeded() {
        if (musePollJob?.isActive == true) return
        if (!MuseConfig.configured(this) || !MuseConfig.autoSync(this)) return
        musePollJob = serviceScope.launch {
            while (isActive) {
                delay(25_000L)
                if (!MuseConfig.configured(applicationContext) || !MuseConfig.autoSync(applicationContext)) {
                    break
                }
                runCatching { MuseSync.syncNow(applicationContext, forceFullReplace = false) }
            }
        }
    }

    private fun acquireBriefWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoxMusic:MuseWakePlay")
            wl.setReferenceCounted(false)
            wl.acquire(25_000L)
        }
    }

    private fun showBriefForeground(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "播放", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type) }
    }

    companion object {
        const val ACTION_WIDGET_PLAY = "com.voxmusic.app.WIDGET_PLAY"
        const val ACTION_MUSE_PLAY = "com.voxmusic.app.MUSE_PLAY"
        const val EXTRA_MUSE_REQUEST_ID = "muse_request_id"
        private const val CHANNEL = "voxmusic_playback_start"
        private const val NOTIFICATION_ID = 3

        @Volatile
        var session: MediaSession? = null

        @Volatile
        var onBeforeTaskRemoved: (() -> Unit)? = null

        @Volatile
        var onMuseCommand: ((MusePlaybackRequest) -> Boolean)? = null

        @Volatile
        var nowPlayingSnapshot: (() -> JSONObject?)? = null
    }
}
