package com.aisub.player.media

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aisub.player.MainActivity
import com.aisub.player.remote.AuthRegistry
import com.aisub.player.remote.Endpoints
import com.aisub.player.remote.RemoteClient
import com.aisub.player.remote.RemoteItem
import com.aisub.player.remote.cloud.CloudRegistry
import com.aisub.player.remote.cloud.cloudHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class DownloadStatus(val label: String) {
    QUEUED("等待中"),
    DOWNLOADING("下载中"),
    PAUSED("已暂停"),
    COMPLETED("已完成"),
    FAILED("下载失败"),
}

enum class DownloadSource {
    REMOTE,
    LINK,
}

data class DownloadTask(
    val id: String,
    val name: String,
    val sourceUrl: String,
    val relativeDir: String = "",
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val error: String? = null,
    val partPath: String = "",
    val localPath: String? = null,
    val savedUri: String? = null,
    val source: DownloadSource = DownloadSource.REMOTE,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val progress: Float?
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> null
        }

    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED || status == DownloadStatus.DOWNLOADING

    val canPause: Boolean
        get() = status == DownloadStatus.QUEUED || status == DownloadStatus.DOWNLOADING

    val canResume: Boolean
        get() = status == DownloadStatus.PAUSED || status == DownloadStatus.FAILED

    val canPlayOrOpen: Boolean
        get() = status == DownloadStatus.COMPLETED && !savedUri.isNullOrBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("sourceUrl", sourceUrl)
        .put("relativeDir", relativeDir)
        .put("totalBytes", totalBytes)
        .put("downloadedBytes", downloadedBytes)
        .put("status", status.name)
        .put("error", error.orEmpty())
        .put("partPath", partPath)
        .put("localPath", localPath.orEmpty())
        .put("savedUri", savedUri.orEmpty())
        .put("source", source.name)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): DownloadTask = DownloadTask(
            id = o.getString("id"),
            name = o.optString("name", "未命名"),
            sourceUrl = o.optString("sourceUrl"),
            relativeDir = o.optString("relativeDir"),
            totalBytes = o.optLong("totalBytes", 0L),
            downloadedBytes = o.optLong("downloadedBytes", 0L),
            speedBytesPerSec = 0L,
            status = runCatching { DownloadStatus.valueOf(o.optString("status")) }.getOrDefault(DownloadStatus.PAUSED),
            error = o.optString("error").ifEmpty { null },
            partPath = o.optString("partPath"),
            localPath = o.optString("localPath").ifEmpty { null },
            savedUri = o.optString("savedUri").ifEmpty { null },
            source = runCatching { DownloadSource.valueOf(o.optString("source")) }.getOrDefault(DownloadSource.REMOTE),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
        )
    }
}

/**
 * 应用内下载管理器：支持断点续传（HTTP Range）、暂停/继续、重试、并发队列、通知栏进度与本地文件管理。
 * 把网络位置、网盘里的文件或整个文件夹下载到 Download/Voxtitle 目录，同时记录链接下载的成品。
 */
object Downloads {

    const val ROOT = "Voxtitle"
    const val MAX_FILES = 500
    const val MAX_CONCURRENT = 3

    private const val PREFS_NAME = "downloads"
    private const val KEY_TASKS = "tasks"
    private const val NOTIF_CHANNEL = "downloads"
    private const val NOTIF_ID = 2002

    /** 一个待下载的文件：relativeDir 是下载目录下的子目录。 */
    data class Job(val item: RemoteItem, val relativeDir: String)

    /** 文件夹下载前的统计，用于确认对话框。 */
    data class Plan(val jobs: List<Job>, val totalBytes: Long, val truncated: Boolean)

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, CoroutineJob>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val activeRunTokens = ConcurrentHashMap<String, Long>()
    private val runTokenSeq = AtomicLong(0L)

    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    @Volatile private var lastNotifAt = 0L
    @Volatile private var notifRunning = false
    @Volatile private var sessionCompletedCount = 0

    // 测试钩子（仅用于单元测试注入）
    internal var httpClientOverride: OkHttpClient? = null
    internal var urlResolverOverride: (suspend (String) -> Pair<String, Map<String, String>>)? = null
    internal var storageDirOverride: File? = null
    internal var prefsOverride: SharedPreferences? = null
    internal var disableNotificationsForTest: Boolean = false

    fun init(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val loaded = loadTasks(ctx).map { t ->
                // 上次退出时还在进行中的任务改为已暂停，保留 .part 进度供用户一键继续
                if (t.status == DownloadStatus.DOWNLOADING || t.status == DownloadStatus.QUEUED) {
                    val partLen = t.partPath.takeIf { it.isNotEmpty() }?.let { File(it) }
                        ?.takeIf { it.exists() }?.length() ?: t.downloadedBytes
                    t.copy(
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = partLen,
                        speedBytesPerSec = 0L,
                    )
                } else {
                    t.copy(speedBytesPerSec = 0L)
                }
            }
            _tasks.value = loaded
            persistLocked(ctx, loaded)
        }
    }

    private fun ensureInit(context: Context) {
        if (!initialized || appContext == null) init(context)
    }

    /** 递归列出文件夹里的所有文件（最多 [MAX_FILES] 个，避免误点下载整个网盘）。 */
    suspend fun planFolder(client: RemoteClient, folder: RemoteItem): Plan {
        val jobs = ArrayList<Job>()
        var truncated = false
        suspend fun walk(path: String, dir: String) {
            for (item in client.list(path)) {
                if (jobs.size >= MAX_FILES) { truncated = true; return }
                if (item.isDir) walk(item.path, "$dir/${safe(item.name)}")
                else if (item.playUrl != null) jobs += Job(item, dir)
            }
        }
        walk(folder.path, safe(folder.name))
        return Plan(jobs, jobs.sumOf { it.item.size }, truncated)
    }

    /** 加入应用内下载队列，返回新加入或重新唤起的任务数量。 */
    suspend fun enqueue(context: Context, jobs: List<Job>): Int = withContext(Dispatchers.IO) {
        ensureInit(context)
        val ctx = appContext ?: context.applicationContext ?: context
        var count = 0
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val current = _tasks.value.toMutableList()
            for (job in jobs) {
                val url = job.item.playUrl ?: continue
                val existingIdx = current.indexOfFirst { it.sourceUrl == url && it.status != DownloadStatus.COMPLETED }
                if (existingIdx >= 0) {
                    val existing = current[existingIdx]
                    if (existing.status == DownloadStatus.PAUSED || existing.status == DownloadStatus.FAILED) {
                        current[existingIdx] = existing.copy(
                            status = DownloadStatus.QUEUED,
                            error = null,
                            updatedAt = now,
                        )
                        count++
                    }
                    continue
                }
                val id = UUID.randomUUID().toString()
                val partFile = File(partDir(ctx), "$id.part")
                val task = DownloadTask(
                    id = id,
                    name = job.item.name.ifBlank { "未命名" },
                    sourceUrl = url,
                    relativeDir = job.relativeDir.trim('/'),
                    totalBytes = job.item.size.coerceAtLeast(0L),
                    downloadedBytes = 0L,
                    status = DownloadStatus.QUEUED,
                    partPath = partFile.absolutePath,
                    source = DownloadSource.REMOTE,
                    createdAt = now,
                    updatedAt = now,
                )
                current.add(0, task)
                count++
            }
            if (count > 0) {
                _tasks.value = current
                persistLocked(ctx, current)
            }
        }
        if (count > 0) {
            pumpQueue(ctx)
        }
        count
    }

    /** 记录一个外部完成的下载（例如 yt-dlp 链接下载），让用户在下载管理里统一查看、播放或删除。 */
    fun recordExternalCompleted(
        context: Context,
        name: String,
        sourceUrl: String,
        savedUri: String,
        localPath: String? = null,
        sizeBytes: Long = 0L,
        relativeDir: String = "",
        source: DownloadSource = DownloadSource.LINK,
    ): DownloadTask {
        ensureInit(context)
        val ctx = appContext ?: context.applicationContext ?: context
        val now = System.currentTimeMillis()
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            name = name.ifBlank { "未命名" },
            sourceUrl = sourceUrl,
            relativeDir = relativeDir,
            totalBytes = sizeBytes.coerceAtLeast(0L),
            downloadedBytes = sizeBytes.coerceAtLeast(0L),
            status = DownloadStatus.COMPLETED,
            localPath = localPath,
            savedUri = savedUri,
            source = source,
            createdAt = now,
            updatedAt = now,
        )
        synchronized(lock) {
            val updated = listOf(task) + _tasks.value
            _tasks.value = updated
            persistLocked(ctx, updated)
        }
        return task
    }

    /** 暂停单个下载任务（保留已下载分片，支持断点续传）。 */
    fun pause(taskId: String) {
        val ctx = appContext ?: return
        var changed = false
        synchronized(lock) {
            val list = _tasks.value.map { t ->
                if (t.id == taskId && t.canPause) {
                    changed = true
                    val partLen = t.partPath.takeIf { it.isNotEmpty() }?.let { File(it) }
                        ?.takeIf { it.exists() }?.length() ?: t.downloadedBytes
                    t.copy(
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = maxOf(t.downloadedBytes, partLen),
                        speedBytesPerSec = 0L,
                        updatedAt = System.currentTimeMillis(),
                    )
                } else t
            }
            if (changed) {
                _tasks.value = list
                persistLocked(ctx, list)
            }
        }
        if (changed) {
            cancelRunning(taskId)
            pumpQueue(ctx)
        }
    }

    /** 继续或重试单个任务。若已完成但本地文件丢失，也可重新下载。 */
    fun resume(taskId: String) {
        val ctx = appContext ?: return
        var changed = false
        synchronized(lock) {
            val list = _tasks.value.map { t ->
                if (t.id == taskId && t.source == DownloadSource.REMOTE) {
                    when (t.status) {
                        DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                            changed = true
                            val partPath = t.partPath.ifEmpty { File(partDir(ctx), "${t.id}.part").absolutePath }
                            val partLen = File(partPath).takeIf { it.exists() }?.length() ?: 0L
                            t.copy(
                                status = DownloadStatus.QUEUED,
                                error = null,
                                partPath = partPath,
                                downloadedBytes = partLen,
                                speedBytesPerSec = 0L,
                                updatedAt = System.currentTimeMillis(),
                            )
                        }
                        DownloadStatus.COMPLETED -> {
                            changed = true
                            val partPath = File(partDir(ctx), "${t.id}.part").absolutePath
                            t.copy(
                                status = DownloadStatus.QUEUED,
                                error = null,
                                partPath = partPath,
                                downloadedBytes = 0L,
                                savedUri = null,
                                localPath = null,
                                speedBytesPerSec = 0L,
                                updatedAt = System.currentTimeMillis(),
                            )
                        }
                        else -> t
                    }
                } else t
            }
            if (changed) {
                _tasks.value = list
                persistLocked(ctx, list)
            }
        }
        if (changed) pumpQueue(ctx)
    }

    /** 全部暂停（所有下载中与等待中的任务）。 */
    fun pauseAll() {
        val ctx = appContext ?: return
        val idsToCancel = ArrayList<String>()
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val list = _tasks.value.map { t ->
                if (t.canPause) {
                    idsToCancel += t.id
                    val partLen = t.partPath.takeIf { it.isNotEmpty() }?.let { File(it) }
                        ?.takeIf { it.exists() }?.length() ?: t.downloadedBytes
                    t.copy(
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = maxOf(t.downloadedBytes, partLen),
                        speedBytesPerSec = 0L,
                        updatedAt = now,
                    )
                } else t
            }
            if (idsToCancel.isNotEmpty()) {
                _tasks.value = list
                persistLocked(ctx, list)
            }
        }
        idsToCancel.forEach(::cancelRunning)
        if (idsToCancel.isNotEmpty()) updateNotification(ctx, force = true)
    }

    /** 全部继续（所有已暂停与失败的远程下载任务）。 */
    fun resumeAll() {
        val ctx = appContext ?: return
        var changed = false
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val list = _tasks.value.map { t ->
                if (t.canResume && t.source == DownloadSource.REMOTE) {
                    changed = true
                    val partPath = t.partPath.ifEmpty { File(partDir(ctx), "${t.id}.part").absolutePath }
                    val partLen = File(partPath).takeIf { it.exists() }?.length() ?: 0L
                    t.copy(
                        status = DownloadStatus.QUEUED,
                        error = null,
                        partPath = partPath,
                        downloadedBytes = partLen,
                        speedBytesPerSec = 0L,
                        updatedAt = now,
                    )
                } else t
            }
            if (changed) {
                _tasks.value = list
                persistLocked(ctx, list)
            }
        }
        if (changed) pumpQueue(ctx)
    }

    /** 删除任务；未完成的任务会清理临时分片，deleteFile 为 true 时同时删除已保存的本地文件。 */
    fun delete(context: Context, taskId: String, deleteFile: Boolean = false) {
        ensureInit(context)
        val ctx = appContext ?: context.applicationContext ?: context
        var removed: DownloadTask? = null
        synchronized(lock) {
            val current = _tasks.value
            removed = current.firstOrNull { it.id == taskId } ?: return
            val next = current.filterNot { it.id == taskId }
            _tasks.value = next
            persistLocked(ctx, next)
        }
        cancelRunning(taskId)
        val task = removed ?: return
        scope.launch {
            if (task.partPath.isNotEmpty()) {
                runCatching { File(task.partPath).delete() }
            }
            if (deleteFile) {
                deleteSavedFile(ctx, task)
            }
        }
        pumpQueue(ctx)
    }

    /** 清空所有已完成的记录；deleteFiles 为 true 时同时删除对应的本地文件。 */
    fun clearCompleted(context: Context, deleteFiles: Boolean = false) {
        ensureInit(context)
        val ctx = appContext ?: context.applicationContext ?: context
        val completed: List<DownloadTask>
        synchronized(lock) {
            val current = _tasks.value
            completed = current.filter { it.status == DownloadStatus.COMPLETED }
            if (completed.isEmpty()) return
            val next = current.filterNot { it.status == DownloadStatus.COMPLETED }
            _tasks.value = next
            persistLocked(ctx, next)
        }
        if (deleteFiles) {
            scope.launch {
                completed.forEach { deleteSavedFile(ctx, it) }
            }
        }
    }

    /** 检查已完成任务的本地文件是否仍存在。 */
    fun fileExists(context: Context, task: DownloadTask): Boolean {
        if (task.status != DownloadStatus.COMPLETED) return false
        task.localPath?.let { path ->
            if (File(path).exists()) return true
        }
        val uriStr = task.savedUri ?: return false
        return runCatching {
            val uri = Uri.parse(uriStr)
            when (uri.scheme) {
                "file" -> uri.path?.let { File(it).exists() } == true
                "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
                else -> false
            }
        }.getOrDefault(false)
    }

    private fun deleteSavedFile(context: Context, task: DownloadTask) {
        task.localPath?.let { p ->
            runCatching { File(p).delete() }
        }
        task.savedUri?.let { uriStr ->
            runCatching {
                val uri = Uri.parse(uriStr)
                when (uri.scheme) {
                    "file" -> uri.path?.let { File(it).delete() }
                    "content" -> context.contentResolver.delete(uri, null, null)
                }
            }
        }
    }

    private fun cancelRunning(taskId: String) {
        activeRunTokens.remove(taskId)
        activeCalls.remove(taskId)?.cancel()
        activeJobs.remove(taskId)?.cancel()
    }

    private fun pumpQueue(ctx: Context) {
        val toStart = ArrayList<DownloadTask>()
        synchronized(lock) {
            val list = _tasks.value.toMutableList()
            val runningCount = list.count { it.status == DownloadStatus.DOWNLOADING }
            var slots = (MAX_CONCURRENT - runningCount).coerceAtLeast(0)
            if (slots > 0) {
                // 按加入顺序优先开始最早排队的任务（列表头部是最新的，故从尾部扫描）
                for (i in list.indices.reversed()) {
                    if (slots <= 0) break
                    val t = list[i]
                    if (t.status == DownloadStatus.QUEUED && !activeRunTokens.containsKey(t.id)) {
                        val started = t.copy(
                            status = DownloadStatus.DOWNLOADING,
                            error = null,
                            speedBytesPerSec = 0L,
                            updatedAt = System.currentTimeMillis(),
                        )
                        list[i] = started
                        toStart += started
                        slots--
                    }
                }
            }
            if (toStart.isNotEmpty()) {
                _tasks.value = list
                persistLocked(ctx, list)
            }
        }
        for (task in toStart) {
            val runToken = runTokenSeq.incrementAndGet()
            activeRunTokens[task.id] = runToken
            val job = scope.launch {
                runTask(ctx, task.id, runToken)
            }
            activeJobs[task.id] = job
        }
        updateNotification(ctx, force = true)
    }

    private suspend fun runTask(ctx: Context, taskId: String, runToken: Long) {
        val isCurrentRun = { activeRunTokens[taskId] == runToken }
        try {
            val snapshot = synchronized(lock) { _tasks.value.firstOrNull { it.id == taskId } } ?: return
            if (snapshot.status != DownloadStatus.DOWNLOADING || !isCurrentRun()) return

            val partFile = File(snapshot.partPath.ifEmpty { File(partDir(ctx), "$taskId.part").absolutePath })
            partFile.parentFile?.mkdirs()

            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            if (snapshot.totalBytes > 0L && existingBytes > snapshot.totalBytes) {
                partFile.delete()
                existingBytes = 0L
            }

            val (realUrl, headers) = resolveUrl(snapshot.sourceUrl)
            val client = httpClientOverride ?: cloudHttp

            // 第一次请求（如有本地分片则携带 Range 请求断点续传）
            var response = executeDownloadRequest(client, taskId, runToken, realUrl, headers, existingBytes)
            try {
                // 处理 416 Range Not Satisfiable
                if (response.code == 416) {
                    val contentRange = response.header("Content-Range")
                    val rangeTotal = parseContentRangeTotal(contentRange)
                    response.close()
                    if (rangeTotal != null && rangeTotal > 0L && existingBytes >= rangeTotal) {
                        if (!isCurrentRun()) throw CancellationException("已被新任务取代")
                        // 分片已经完整下载完毕，直接落盘完成
                        finalizeTask(ctx, taskId, snapshot, partFile, existingBytes)
                        return
                    }
                    // 否则删除旧分片从头下载
                    partFile.delete()
                    existingBytes = 0L
                    response = executeDownloadRequest(client, taskId, runToken, realUrl, headers, 0L)
                }

                if (!response.isSuccessful) {
                    val code = response.code
                    response.close()
                    throw IOException(friendlyHttpError(code))
                }

                val isPartial = response.code == 206 && existingBytes > 0L
                val body = response.body ?: throw IOException("服务器返回空内容")
                val bodyLen = body.contentLength()
                val totalBytes = when {
                    isPartial -> parseContentRangeTotal(response.header("Content-Range"))
                        ?: if (bodyLen > 0L) existingBytes + bodyLen else snapshot.totalBytes
                    bodyLen > 0L -> bodyLen
                    else -> snapshot.totalBytes
                }

                var downloaded = if (isPartial) existingBytes else 0L
                updateTask(ctx, taskId, persist = true) {
                    it.copy(
                        totalBytes = totalBytes,
                        downloadedBytes = downloaded,
                        partPath = partFile.absolutePath,
                    )
                }

                var lastUiAt = System.currentTimeMillis()
                var lastPersistAt = lastUiAt
                var speedWindowStart = lastUiAt
                var speedWindowBytes = 0L
                var currentSpeed = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile, isPartial).use { output ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            if (!coroutineContextActive() || !isCurrentRun() || !isTaskDownloading(taskId)) {
                                throw CancellationException("已暂停或取消")
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            speedWindowBytes += n

                            val now = System.currentTimeMillis()
                            val speedElapsed = now - speedWindowStart
                            if (speedElapsed >= 500L) {
                                currentSpeed = (speedWindowBytes * 1000L) / speedElapsed.coerceAtLeast(1L)
                                speedWindowStart = now
                                speedWindowBytes = 0L
                            }
                            if (now - lastUiAt >= 250L) {
                                lastUiAt = now
                                val shouldPersist = now - lastPersistAt >= 2000L
                                if (shouldPersist) lastPersistAt = now
                                updateTask(ctx, taskId, persist = shouldPersist) {
                                    it.copy(
                                        totalBytes = totalBytes,
                                        downloadedBytes = downloaded,
                                        speedBytesPerSec = currentSpeed,
                                    )
                                }
                                updateNotification(ctx, force = false)
                            }
                        }
                        output.flush()
                    }
                }

                if (!isCurrentRun() || !isTaskDownloading(taskId)) {
                    throw CancellationException("已暂停或取消")
                }

                if (totalBytes > 0L && downloaded < totalBytes) {
                    throw IOException("连接中断（已下载 ${formatSize(downloaded)} / ${formatSize(totalBytes)}），可点击重试继续")
                }

                finalizeTask(ctx, taskId, snapshot, partFile, downloaded)
            } finally {
                runCatching { response.close() }
            }
        } catch (e: CancellationException) {
            // 暂停或删除已经改好了状态，这里不要覆盖成失败
            throw e
        } catch (e: Exception) {
            // 暂停/删除时主动 cancel OkHttp 也会抛 IOException("Canceled")，先检查是否仍为当前执行代次与下载态
            if (isCurrentRun() && coroutineContextActive()) {
                val latest = synchronized(lock) { _tasks.value.firstOrNull { it.id == taskId } }
                if (latest != null && latest.status == DownloadStatus.DOWNLOADING) {
                    val partLen = latest.partPath.takeIf { it.isNotEmpty() }?.let { File(it) }
                        ?.takeIf { it.exists() }?.length() ?: latest.downloadedBytes
                    updateTask(ctx, taskId, persist = true) {
                        it.copy(
                            status = DownloadStatus.FAILED,
                            downloadedBytes = maxOf(it.downloadedBytes, partLen),
                            speedBytesPerSec = 0L,
                            error = e.message?.take(200) ?: e.toString(),
                        )
                    }
                }
            }
        } finally {
            if (activeRunTokens.remove(taskId, runToken)) {
                activeCalls.remove(taskId)
                activeJobs.remove(taskId)
                pumpQueue(ctx)
            }
        }
    }

    private suspend fun coroutineContextActive(): Boolean = kotlin.coroutines.coroutineContext.isActive

    private fun isTaskDownloading(taskId: String): Boolean = synchronized(lock) {
        _tasks.value.firstOrNull { it.id == taskId }?.status == DownloadStatus.DOWNLOADING
    }

    private fun executeDownloadRequest(
        client: OkHttpClient,
        taskId: String,
        runToken: Long,
        realUrl: String,
        headers: Map<String, String>,
        rangeStart: Long,
    ): okhttp3.Response {
        if (activeRunTokens[taskId] != runToken) {
            throw CancellationException("已暂停或取消")
        }
        val builder = Request.Builder().url(realUrl)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (rangeStart > 0L) {
            builder.header("Range", "bytes=$rangeStart-")
        }
        val call = client.newCall(builder.build())
        if (activeRunTokens[taskId] != runToken) {
            throw CancellationException("已暂停或取消")
        }
        activeCalls[taskId] = call
        return call.execute()
    }

    private suspend fun resolveUrl(sourceUrl: String): Pair<String, Map<String, String>> {
        urlResolverOverride?.let { return it(sourceUrl) }
        return if (CloudRegistry.isCloud(sourceUrl)) {
            val link = CloudRegistry.resolve(sourceUrl)
            link.url to link.headers
        } else {
            Endpoints.rewrite(sourceUrl).let { it to AuthRegistry.headersFor(it) }
        }
    }

    private fun finalizeTask(
        ctx: Context,
        taskId: String,
        snapshot: DownloadTask,
        partFile: File,
        downloadedBytes: Long,
    ) {
        val saved = saveCompletedFile(ctx, partFile, snapshot.name, snapshot.relativeDir)
        val finalSize = downloadedBytes.coerceAtLeast(saved.sizeBytes)
        sessionCompletedCount++
        updateTask(ctx, taskId, persist = true) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                totalBytes = finalSize,
                downloadedBytes = finalSize,
                speedBytesPerSec = 0L,
                error = null,
                partPath = "",
                localPath = saved.localPath,
                savedUri = saved.uri,
            )
        }
    }

    private data class SavedFile(val uri: String, val localPath: String?, val sizeBytes: Long)

    private fun saveCompletedFile(
        context: Context,
        partFile: File,
        rawName: String,
        relativeDir: String,
    ): SavedFile {
        val safeName = safe(rawName)
        val sub = listOf(ROOT, relativeDir.trim('/')).filter { it.isNotEmpty() }.joinToString("/")
        val fileSize = partFile.length()

        // 单元测试覆盖目录
        storageDirOverride?.let { rootDir ->
            val dir = File(rootDir, sub).apply { mkdirs() }
            val target = uniqueFile(dir, safeName)
            moveOrCopy(partFile, target)
            return SavedFile(target.toURI().toString(), target.absolutePath, target.length())
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mime = mimeTypeFor(safeName)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$sub")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法写入下载目录")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    partFile.inputStream().use { ins -> ins.copyTo(out, 1 shl 18) }
                } ?: throw IOException("无法打开目标文件输出流")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw IOException("保存文件失败：${e.message}", e)
            }
            partFile.delete()
            return SavedFile(uri.toString(), null, fileSize)
        }

        val canWritePublic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED

        val baseDir = if (canWritePublic) {
            @Suppress("DEPRECATION")
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        } else {
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "downloads")
        }
        val dir = File(baseDir, sub).apply { mkdirs() }
        val target = uniqueFile(dir, safeName)
        moveOrCopy(partFile, target)
        if (canWritePublic) {
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
            }
        }
        return SavedFile(Uri.fromFile(target).toString(), target.absolutePath, target.length())
    }

    private fun moveOrCopy(src: File, dst: File) {
        if (src.renameTo(dst)) return
        src.inputStream().use { ins ->
            dst.outputStream().use { out -> ins.copyTo(out, 1 shl 18) }
        }
        src.delete()
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (f.exists()) {
            f = File(dir, "$base ($i)$ext")
            i++
        }
        return f
    }

    private fun updateTask(
        ctx: Context,
        taskId: String,
        persist: Boolean,
        transform: (DownloadTask) -> DownloadTask,
    ) {
        synchronized(lock) {
            var changed = false
            val next = _tasks.value.map { t ->
                if (t.id == taskId) {
                    changed = true
                    transform(t).copy(updatedAt = System.currentTimeMillis())
                } else t
            }
            if (changed) {
                _tasks.value = next
                if (persist) persistLocked(ctx, next)
            }
        }
    }

    private fun partDir(context: Context): File {
        storageDirOverride?.let { return File(it, ".part").apply { mkdirs() } }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        return File(base, "active").apply { mkdirs() }
    }

    private fun prefs(context: Context): SharedPreferences =
        prefsOverride ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadTasks(context: Context): List<DownloadTask> = runCatching {
        val raw = prefs(context).getString(KEY_TASKS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        List(arr.length()) { i -> DownloadTask.fromJson(arr.getJSONObject(i)) }
    }.getOrDefault(emptyList())

    private fun persistLocked(context: Context, list: List<DownloadTask>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            prefs(context).edit().putString(KEY_TASKS, arr.toString()).apply()
        }
    }

    private fun updateNotification(context: Context, force: Boolean) {
        if (disableNotificationsForTest) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifAt < 1000L) return
        lastNotifAt = now

        val list = _tasks.value
        val active = list.filter { it.isActive }
        val manager = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull() ?: return
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!allowed) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                manager.createNotificationChannel(
                    NotificationChannel(NOTIF_CHANNEL, "下载管理", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }

        val openDownloads = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_DOWNLOADS)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        if (active.isNotEmpty()) {
            notifRunning = true
            val downloading = active.filter { it.status == DownloadStatus.DOWNLOADING }
            val primary = downloading.firstOrNull() ?: active.first()
            val totalSpeed = downloading.sumOf { it.speedBytesPerSec }
            val knownTotal = active.sumOf { it.totalBytes.coerceAtLeast(0L) }
            val knownDone = active.sumOf { if (it.totalBytes > 0L) it.downloadedBytes.coerceAtMost(it.totalBytes) else 0L }
            val pct = if (knownTotal > 0L) ((knownDone * 100L) / knownTotal).toInt().coerceIn(0, 100) else -1

            val title = if (active.size == 1) primary.name else "正在下载 ${active.size} 个文件"
            val statusText = buildString {
                if (pct >= 0) append("$pct%")
                else append(formatSize(primary.downloadedBytes))
                if (totalSpeed > 0L) append(" · ${formatSpeed(totalSpeed)}")
                if (active.size > 1) append(" · ${primary.name}")
            }

            val n = NotificationCompat.Builder(context, NOTIF_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(statusText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(openDownloads)
                .apply {
                    if (pct < 0) setProgress(0, 0, true) else setProgress(100, pct, false)
                }
                .build()
            runCatching { manager.notify(NOTIF_ID, n) }
        } else if (notifRunning) {
            notifRunning = false
            runCatching { manager.cancel(NOTIF_ID) }
            val doneCount = sessionCompletedCount
            sessionCompletedCount = 0
            if (doneCount > 0) {
                val n = NotificationCompat.Builder(context, NOTIF_CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("下载完成")
                    .setContentText(if (doneCount == 1) "已完成 1 个文件，点击查看" else "已完成 $doneCount 个文件，点击查看")
                    .setAutoCancel(true)
                    .setContentIntent(openDownloads)
                    .build()
                runCatching { manager.notify(NOTIF_ID, n) }
            }
        }
    }

    internal fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }

    private fun friendlyHttpError(code: Int): String = when (code) {
        401, 403 -> "链接已失效或没有权限（HTTP $code），请重试或重新登录网盘"
        404 -> "远程文件不存在（HTTP 404）"
        429 -> "请求过于频繁（HTTP 429），请稍后重试"
        else -> "下载失败（HTTP $code）"
    }

    private fun mimeTypeFor(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "ts", "m2ts", "mts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "zip", "cbz" -> "application/zip"
            "txt", "srt", "ass", "vtt", "lrc" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String = when {
        bytesPerSec <= 0L -> ""
        bytesPerSec < 1024L -> "${bytesPerSec} B/s"
        bytesPerSec < 1024L * 1024L -> "%.1f KB/s".format(bytesPerSec / 1024.0)
        else -> "%.2f MB/s".format(bytesPerSec / (1024.0 * 1024.0))
    }

    /** 文件名里不能有路径分隔符等特殊字符。 */
    internal fun safe(name: String) = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifEmpty { "未命名" }

    /** 仅供单元测试重置状态。 */
    internal fun resetForTest() {
        activeRunTokens.clear()
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        synchronized(lock) {
            _tasks.value = emptyList()
            initialized = false
            appContext = null
            notifRunning = false
            sessionCompletedCount = 0
            lastNotifAt = 0L
        }
        httpClientOverride = null
        urlResolverOverride = null
        storageDirOverride = null
        prefsOverride = null
        disableNotificationsForTest = false
    }
}
