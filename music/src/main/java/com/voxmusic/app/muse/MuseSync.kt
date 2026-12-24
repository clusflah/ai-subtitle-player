package com.voxmusic.app.muse

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.util.UnstableApi
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.voxmusic.app.PlaybackService
import com.voxmusic.app.media.LIKED_PLAYLIST
import com.voxmusic.app.media.MediaEntry
import com.voxmusic.app.media.MusicAppStore
import com.voxmusic.app.media.TrackMetadataRegistry
import com.voxmusic.app.music.MusicSourceStore
import com.voxmusic.app.music.WebMusicService
import com.voxmusic.app.music.WebStreamingMusic
import com.voxmusic.app.net.musicHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * VoxMusic <-> Cloudflare Workers (Meta Muse 桥接服务) 双向同步引擎：
 * - 打开或回到 App 时自动增量同步（节流 20 秒），前台/播放期间每 25 秒轻量轮询以秒级响应 Muse 荐歌与播控指令；
 * - 开启自动同步时，WorkManager + 系统 JobScheduler 双路每 15 分钟后台同步，拉取 Muse 新建的定时播歌并排好精确闹钟；
 * - 上传红心歌曲、自建歌单、最近播放、常听统计与已登录音源摘要（绝不上传 Cookie / 账号密钥）。
 */
@UnstableApi
object MuseSync {
    private const val PERIODIC_WORK = "voxmusic_muse_periodic_sync"
    private const val BASELINE_FILE = "voxmusic_muse_baseline.json"
    private const val FOREGROUND_THROTTLE_MS = 20_000L
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val mutex = Mutex()
    @Volatile
    private var lastForegroundTryAt = 0L

    /** 状态变化计数器，供设置页实时刷新摘要与时间 */
    val version = mutableIntStateOf(0)
    val syncing = mutableStateOf(false)

    private fun baselineFile(ctx: Context) = File(ctx.applicationContext.filesDir, BASELINE_FILE)

    fun clearBaseline(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { baselineFile(app).delete() }
        MuseConfig.resetCursor(app)
        version.intValue++
    }

    /** 按开关排好或取消后台 15 分钟定时同步（WorkManager + JobScheduler 双保险） */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        val wm = WorkManager.getInstance(app)
        if (!MuseConfig.configured(app) || !MuseConfig.autoSync(app)) {
            wm.cancelUniqueWork(PERIODIC_WORK)
            MuseUpkeepJob.cancel(app)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<MuseSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        MuseUpkeepJob.ensure(app)
    }

    /** 回到前台时在后台静默同步一次 */
    fun onForeground(ctx: Context) {
        val app = ctx.applicationContext
        if (!MuseConfig.configured(app) || !MuseConfig.autoSync(app)) return
        val now = System.currentTimeMillis()
        if (now - lastForegroundTryAt < FOREGROUND_THROTTLE_MS) return
        lastForegroundTryAt = now
        schedule(app)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { syncNow(app, forceFullReplace = false) }
        }
    }

    /** 测试连接：访问 /api/ping 验证 Worker 地址和密钥 */
    suspend fun testConnection(rawUrl: String, rawToken: String): Result<MuseSyncCodec.PingInfo> =
        withContext(Dispatchers.IO) {
            val base = MuseSyncCodec.normalizeBaseUrl(rawUrl)
            val token = rawToken.trim()
            if (base.isEmpty() || (!base.startsWith("https://") && !base.startsWith("http://"))) {
                return@withContext Result.failure(IllegalArgumentException("请填写以 https:// 开头的 Worker 服务地址"))
            }
            if (token.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("请填写访问密钥（Bearer Token）"))
            }
            try {
                val (status, body) = httpRequest("GET", "$base/api/ping", token, null)
                if (status !in 200..299) {
                    return@withContext Result.failure(IllegalStateException(extractError(status, body)))
                }
                Result.success(MuseSyncCodec.parsePingResponse(body))
            } catch (e: Exception) {
                Result.failure(IllegalStateException("连接失败：${e.message ?: "请检查网络和地址"}"))
            }
        }

    /**
     * 执行一次双向同步。
     * @param forceFullReplace 为 true 时以本机推荐/定时列表整表覆盖云端 D1 并同步最新音乐画像。
     * @return 成功返回 null，失败返回中文错误原因。
     */
    suspend fun syncNow(ctx: Context, forceFullReplace: Boolean = false): String? =
        withContext(Dispatchers.IO) {
            val app = ctx.applicationContext
            val base = MuseConfig.url(app)
            val token = MuseConfig.token(app)
            if (base.isBlank() || token.isBlank()) return@withContext "请先填写桥接服务地址和访问密钥"

            mutex.withLock {
                syncing.value = true
                try {
                    MuseStore.ensureInit(app)
                    val bf = baselineFile(app)
                    val savedBaseline = if (forceFullReplace) null else MuseSyncCodec.decodeBaseline(
                        if (bf.exists()) runCatching { bf.readText(Charsets.UTF_8) }.getOrNull() else null,
                    )
                    val sinceSeq = if (forceFullReplace || savedBaseline == null) 0L else MuseConfig.lastSeq(app)
                    val tz = ZoneId.systemDefault().id

                    var pulledCount = 0
                    var currentSeq = sinceSeq
                    val commandsToRun = ArrayList<MusePlaybackCommand>()
                    var schedulesTouched = false

                    // 首次连接（尚无基线且非强制覆盖）时，先拉取云端 Muse 已建好的推荐与定时，避免误删
                    if (savedBaseline == null && !forceFullReplace) {
                        val pullJson = MuseSyncCodec.buildSyncRequestJson(
                            sinceSeq = 0L,
                            fullReplace = false,
                            timezone = tz,
                            profile = null,
                            diff = MuseSyncCodec.DiffResult(emptyList(), emptyList(), emptyList(), emptyList()),
                            consumedCommandIds = MuseStore.pendingAckCommandIds(app),
                        )
                        val (st0, body0) = httpRequest("POST", "$base/api/sync", token, pullJson)
                        if (st0 !in 200..299) {
                            val err = extractError(st0, body0)
                            MuseConfig.recordError(app, err)
                            return@withLock err
                        }
                        val resp0 = MuseSyncCodec.parseSyncResponse(body0)
                        if (resp0.remoteChanges.isNotEmpty()) {
                            if (applyRemoteChanges(app, resp0.remoteChanges)) schedulesTouched = true
                            pulledCount += resp0.remoteChanges.size
                        }
                        commandsToRun += resp0.pendingCommands
                        currentSeq = resp0.newSeq
                    }

                    val localRecs = MuseStore.recommendations(app)
                    val localScheds = MuseStore.schedules(app)
                    val diff = MuseSyncCodec.computeDiff(localRecs, localScheds, savedBaseline ?: emptyMap())
                    val pendingAcks = MuseStore.pendingAckCommandIds(app)
                    val profileJson = buildMusicProfileJson(app)

                    val reqJson = MuseSyncCodec.buildSyncRequestJson(
                        sinceSeq = currentSeq,
                        fullReplace = forceFullReplace,
                        timezone = tz,
                        profile = profileJson,
                        diff = diff,
                        consumedCommandIds = pendingAcks,
                    )
                    val (status, body) = httpRequest("POST", "$base/api/sync", token, reqJson)
                    if (status !in 200..299) {
                        val err = extractError(status, body)
                        MuseConfig.recordError(app, err)
                        return@withLock err
                    }
                    MuseStore.clearAckedCommandIds(app, pendingAcks)

                    val resp = MuseSyncCodec.parseSyncResponse(body)
                    if (resp.remoteChanges.isNotEmpty()) {
                        if (applyRemoteChanges(app, resp.remoteChanges)) schedulesTouched = true
                        pulledCount += resp.remoteChanges.size
                    }
                    commandsToRun += resp.pendingCommands

                    // 写入最新合并后的基线
                    val finalRecs = MuseStore.recommendations(app)
                    val finalScheds = MuseStore.schedules(app)
                    val finalBaseline = MuseSyncCodec.toBaseline(finalRecs, finalScheds)
                    runCatching { bf.writeText(MuseSyncCodec.encodeBaseline(finalBaseline), Charsets.UTF_8) }

                    // 重排定时播歌精确闹钟
                    if (schedulesTouched || diff.scheduleUpserts.isNotEmpty() || diff.scheduleDeletes.isNotEmpty()) {
                        MuseScheduleEngine.reschedule(app)
                    }

                    // 执行未消费且在有效期内的远程播控指令（去重，若同时有多条则按时间顺序并确保只拉起最新的播放队列）
                    val executedCmds = executePendingCommands(app, commandsToRun)

                    val pushedCount = diff.totalChanges
                    val summary = when {
                        forceFullReplace -> "已全量推送（推荐 ${resp.recommendationsCount} · 定时 ${resp.schedulesCount}）"
                        executedCmds > 0 -> "已执行 $executedCmds 条 Muse 播控 · 推荐 ${resp.recommendationsCount} · 定时 ${resp.schedulesCount}"
                        pulledCount == 0 && pushedCount == 0 -> "已是最新（推荐 ${resp.recommendationsCount} · 定时 ${resp.schedulesCount}）"
                        else -> "拉取 $pulledCount 项 · 上传 $pushedCount 项"
                    }
                    MuseConfig.recordSuccess(app, resp.newSeq, summary)
                    null
                } catch (e: Exception) {
                    val err = "同步失败：${e.message ?: "网络异常"}"
                    MuseConfig.recordError(app, err)
                    err
                } finally {
                    syncing.value = false
                    version.intValue++
                }
            }
        }

    private fun applyRemoteChanges(app: Context, changes: List<MuseSyncCodec.RemoteChange>): Boolean {
        var schedulesAffected = false
        for (c in changes) {
            when (c.entity) {
                "recommendations" -> {
                    if (c.op == "delete") {
                        MuseStore.deleteRecommendation(app, c.itemId)
                    } else if (c.payload != null) {
                        MuseRecommendation.fromJson(c.payload)?.let { MuseStore.upsertRecommendation(app, it) }
                    }
                }
                "schedules" -> {
                    if (c.op == "delete") {
                        MuseStore.deleteSchedule(app, c.itemId)
                        schedulesAffected = true
                    } else if (c.payload != null) {
                        MuseSchedule.fromJson(c.payload)?.let {
                            MuseStore.upsertSchedule(app, it)
                            schedulesAffected = true
                        }
                    }
                }
            }
        }
        return schedulesAffected
    }

    private fun executePendingCommands(app: Context, rawCommands: List<MusePlaybackCommand>): Int {
        if (rawCommands.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val fresh = rawCommands
            .distinctBy { it.id }
            .filter { !it.isExpired(now) && !MuseStore.isCommandConsumed(app, it.id) }
            .sortedBy { it.createdAt }
        if (fresh.isEmpty()) return 0

        // 先把所有过期或即将处理的指令标为已消费，避免并发同步二次触发
        for (c in fresh) {
            MuseStore.markCommandConsumed(app, c.id)
        }
        // 只执行最新一条指令，避免短时间内连发多条播控相互打架
        val latest = fresh.last()
        MusePlaybackLauncher.launchCommand(app, latest)
        return 1
    }

    private fun buildMusicProfileJson(app: Context): JSONObject {
        val store = MusicAppStore(app)
        val playlists = store.playlists()
        val liked = playlists.firstOrNull { it.name == LIKED_PLAYLIST }?.items.orEmpty()
        val history = store.history()
        val stats = store.playbackStats()
        val logged = WebStreamingMusic.refreshAuthState(app)
        val active = MusicSourceStore.active(app)

        fun entryToProfileTrack(e: MediaEntry, playedAt: Long? = null): JSONObject {
            val meta = TrackMetadataRegistry.find(e.uri)
            val svc = WebMusicService.fromUri(e.uri)?.label.orEmpty()
            val folderParts = e.folder.split(" - ", limit = 2).map { it.trim() }
            val title = meta?.title?.takeIf { it.isNotBlank() } ?: e.displayTitle
            val artist = meta?.artist?.takeIf { it.isNotBlank() } ?: folderParts.getOrNull(0).orEmpty()
            val album = meta?.album?.takeIf { it.isNotBlank() } ?: folderParts.getOrNull(1).orEmpty()
            return JSONObject()
                .put("title", title)
                .put("artist", artist)
                .put("album", album)
                .put("service", svc)
                .put("durationMs", e.durationMs)
                .apply { if (playedAt != null && playedAt > 0L) put("playedAt", playedAt) }
        }

        val likedArr = JSONArray(liked.take(100).map { entryToProfileTrack(it) })
        val historyArr = JSONArray(history.take(60).map { entryToProfileTrack(it.entry, it.playedAt) })
        val playlistsArr = JSONArray(
            playlists.take(30).map { pl ->
                JSONObject()
                    .put("id", pl.id)
                    .put("name", pl.name)
                    .put("count", pl.items.size)
                    .put("sampleTracks", JSONArray(pl.items.take(12).map { entryToProfileTrack(it) }))
            },
        )
        val nowPlaying = runCatching { PlaybackService.nowPlayingSnapshot?.invoke() }.getOrNull()

        return JSONObject()
            .put("likedSongs", likedArr)
            .put("playlists", playlistsArr)
            .put("recentHistory", historyArr)
            .put(
                "stats",
                JSONObject().put("musicMs", stats.musicMs).put("starts", stats.starts),
            )
            .put("loggedInServices", JSONArray(logged.map { it.name }))
            .put("activeService", active.name)
            .put("nowPlaying", nowPlaying ?: JSONObject.NULL)
            .put("updatedAt", System.currentTimeMillis())
    }

    private fun httpRequest(
        method: String,
        url: String,
        token: String,
        jsonBody: String?,
    ): Pair<Int, String> {
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        if (method == "POST") {
            builder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA))
        } else {
            builder.get()
        }
        musicHttp.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            return resp.code to text
        }
    }

    private fun extractError(status: Int, body: String): String {
        val msg = runCatching { JSONObject(body).optString("error") }.getOrNull()
        return when {
            status == 401 -> msg?.takeIf { it.isNotBlank() } ?: "访问密钥（Bearer Token）不正确"
            status == 503 -> msg?.takeIf { it.isNotBlank() } ?: "服务端尚未设置 BRIDGE_TOKEN"
            !msg.isNullOrBlank() -> msg
            else -> "HTTP $status"
        }
    }
}

/** 后台定时双向同步 Worker：未打开 VoxMusic 时定期拉取 Muse 推荐、定时播歌并排好系统精确闹钟。 */
@UnstableApi
class MuseSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (!MuseConfig.configured(applicationContext) || !MuseConfig.autoSync(applicationContext)) {
            return Result.success()
        }
        val err = MuseSync.syncNow(applicationContext, forceFullReplace = false)
        return if (err == null) Result.success() else if (runAttemptCount < 2) Result.retry() else Result.success()
    }
}

/** 兜底系统定时任务（JobScheduler 每 15 分钟唤醒同步，手机重启后自动恢复）。 */
@UnstableApi
class MuseUpkeepJob : JobService() {
    companion object {
        private const val JOB_ID = 7315

        fun ensure(ctx: Context) {
            runCatching {
                val js = ctx.getSystemService(JobScheduler::class.java) ?: return
                if (js.getPendingJob(JOB_ID) != null) return
                js.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(ctx, MuseUpkeepJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(15 * 60_000L)
                        .setPersisted(true)
                        .build(),
                )
            }
        }

        fun cancel(ctx: Context) {
            runCatching {
                ctx.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            }
        }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (MuseConfig.configured(app) && MuseConfig.autoSync(app)) {
                    MuseSync.syncNow(app, forceFullReplace = false)
                }
                MuseScheduleEngine.reschedule(app)
            } catch (_: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
