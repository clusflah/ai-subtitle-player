package com.aisub.player.media

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.aisub.player.remote.RemoteItem
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DownloadsManagerTest {

    private lateinit var tempDir: File
    private lateinit var prefs: InMemoryPrefs
    private lateinit var context: Context
    private var serverSocket: ServerSocket? = null
    private var serverPool: ExecutorService? = null

    @Before
    fun setUp() {
        Downloads.resetForTest()
        tempDir = Files.createTempDirectory("voxtitle-dl-test").toFile()
        prefs = InMemoryPrefs()
        context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getExternalFilesDir(type: String?): File = File(tempDir, "ext/$type").apply { mkdirs() }
            override fun getFilesDir(): File = File(tempDir, "files").apply { mkdirs() }
        }
        Downloads.storageDirOverride = File(tempDir, "saved").apply { mkdirs() }
        Downloads.prefsOverride = prefs
        Downloads.disableNotificationsForTest = true
        Downloads.httpClientOverride = OkHttpClient.Builder().build()
        Downloads.urlResolverOverride = { url -> url to emptyMap() }
        Downloads.init(context)
    }

    @After
    fun tearDown() {
        Downloads.resetForTest()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { serverPool?.shutdownNow() }
        serverPool = null
        runCatching { tempDir.deleteRecursively() }
    }

    private fun startServer(handler: (headers: Map<String, String>, out: OutputStream) -> Unit): String {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newCachedThreadPool()
        serverSocket = ss
        serverPool = pool
        pool.submit {
            while (!ss.isClosed) {
                val sock = runCatching { ss.accept() }.getOrNull() ?: break
                pool.submit {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        reader.readLine() ?: return@use
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        runCatching { handler(headers, s.getOutputStream()) }
                    }
                }
            }
        }
        return "http://127.0.0.1:${ss.localPort}"
    }

    private fun waitFor(timeoutMs: Long = 8_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        assertTrue("Condition timed out. Current tasks: ${Downloads.tasks.value}", predicate())
    }

    @Test
    fun enqueueCompletesAndSavesFile() = runBlocking {
        val payload = ByteArray(128 * 1024) { (it % 251).toByte() }
        val base = startServer { _, out ->
            val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray())
            out.write(payload)
            out.flush()
        }

        val added = Downloads.enqueue(
            context,
            listOf(Downloads.Job(RemoteItem("movie.mp4", "/movie.mp4", false, payload.size.toLong(), "$base/movie.mp4"), "剧集")),
        )
        assertEquals(1, added)

        waitFor { Downloads.tasks.value.firstOrNull()?.status == DownloadStatus.COMPLETED }
        val task = Downloads.tasks.value.single()
        assertEquals(payload.size.toLong(), task.downloadedBytes)
        assertEquals(payload.size.toLong(), task.totalBytes)
        assertNotNull(task.localPath)
        val saved = File(task.localPath!!)
        assertTrue(saved.exists())
        assertTrue(saved.parentFile.absolutePath.endsWith("Voxtitle${File.separator}剧集"))
        assertArrayEquals(payload, saved.readBytes())
    }

    @Test
    fun pauseAndResumeUsesHttpRange206() = runBlocking {
        val payload = ByteArray(256 * 1024) { ((it * 7 + 3) % 256).toByte() }
        val firstChunkSent = CountDownLatch(1)
        val allowFinishFirst = CountDownLatch(1)
        val observedRange = AtomicReference<String?>(null)
        val reqCount = AtomicInteger(0)

        val base = startServer { headers, out ->
            val n = reqCount.incrementAndGet()
            val range = headers["range"]
            if (n == 1) {
                val hdr = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray())
                out.write(payload, 0, 64 * 1024)
                out.flush()
                firstChunkSent.countDown()
                allowFinishFirst.await(5, TimeUnit.SECONDS)
                runCatching {
                    out.write(payload, 64 * 1024, payload.size - 64 * 1024)
                    out.flush()
                }
            } else {
                observedRange.set(range)
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                val rem = payload.size - start
                val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                    "Content-Length: $rem\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray())
                out.write(payload, start, rem)
                out.flush()
            }
        }

        Downloads.enqueue(
            context,
            listOf(Downloads.Job(RemoteItem("clip.mkv", "/clip.mkv", false, payload.size.toLong(), "$base/clip.mkv"), "")),
        )
        assertTrue(firstChunkSent.await(5, TimeUnit.SECONDS))
        waitFor {
            val t = Downloads.tasks.value.firstOrNull() ?: return@waitFor false
            t.partPath.isNotEmpty() && File(t.partPath).length() >= 32 * 1024L
        }

        val id = Downloads.tasks.value.single().id
        Downloads.pause(id)
        allowFinishFirst.countDown()

        waitFor { Downloads.tasks.value.single().status == DownloadStatus.PAUSED }
        val paused = Downloads.tasks.value.single()
        assertTrue("Expected partial bytes > 0, got ${paused.downloadedBytes}", paused.downloadedBytes > 0L)
        assertTrue(File(paused.partPath).exists())

        Downloads.resume(id)
        waitFor { Downloads.tasks.value.single().status == DownloadStatus.COMPLETED }

        val completed = Downloads.tasks.value.single()
        assertNotNull("Resume should have sent Range header", observedRange.get())
        assertTrue(observedRange.get()!!.startsWith("bytes="))
        val saved = File(completed.localPath!!)
        assertArrayEquals(payload, saved.readBytes())
    }

    @Test
    fun failedTaskCanRetryAndSucceed() = runBlocking {
        val payload = "hello-voxtitle-retry-test".repeat(200).toByteArray()
        val attempts = AtomicInteger(0)
        val base = startServer { _, out ->
            if (attempts.incrementAndGet() == 1) {
                out.write("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
            } else {
                val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray())
                out.write(payload)
                out.flush()
            }
        }

        Downloads.enqueue(
            context,
            listOf(Downloads.Job(RemoteItem("doc.txt", "/doc.txt", false, payload.size.toLong(), "$base/doc.txt"), "")),
        )
        waitFor { Downloads.tasks.value.single().status == DownloadStatus.FAILED }
        val failed = Downloads.tasks.value.single()
        assertNotNull(failed.error)

        Downloads.resume(failed.id)
        waitFor { Downloads.tasks.value.single().status == DownloadStatus.COMPLETED }
        assertArrayEquals(payload, File(Downloads.tasks.value.single().localPath!!).readBytes())
    }

    @Test
    fun deleteRecordWithAndWithoutLocalFile() = runBlocking {
        val payload = "delete-test-payload".toByteArray()
        val base = startServer { _, out ->
            val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray())
            out.write(payload)
            out.flush()
        }

        Downloads.enqueue(
            context,
            listOf(
                Downloads.Job(RemoteItem("keep.mp3", "/keep.mp3", false, payload.size.toLong(), "$base/keep.mp3"), ""),
                Downloads.Job(RemoteItem("remove.mp3", "/remove.mp3", false, payload.size.toLong(), "$base/remove.mp3"), ""),
            ),
        )
        waitFor { Downloads.tasks.value.size == 2 && Downloads.tasks.value.all { it.status == DownloadStatus.COMPLETED } }

        val keepTask = Downloads.tasks.value.first { it.name == "keep.mp3" }
        val removeTask = Downloads.tasks.value.first { it.name == "remove.mp3" }
        val keepFile = File(keepTask.localPath!!)
        val removeFile = File(removeTask.localPath!!)
        assertTrue(keepFile.exists())
        assertTrue(removeFile.exists())

        // 只删除记录：文件保留
        Downloads.delete(context, keepTask.id, deleteFile = false)
        assertEquals(1, Downloads.tasks.value.size)
        Thread.sleep(100)
        assertTrue(keepFile.exists())

        // 同时删除本地文件：文件也消失
        Downloads.delete(context, removeTask.id, deleteFile = true)
        assertTrue(Downloads.tasks.value.isEmpty())
        waitFor { !removeFile.exists() }
    }

    @Test
    fun recordExternalLinkAndClearCompleted() {
        val f = File(tempDir, "yt.mp4").apply { writeText("video-bytes") }
        val rec = Downloads.recordExternalCompleted(
            context = context,
            name = "Sample.mp4",
            sourceUrl = "https://youtu.be/xyz",
            savedUri = f.toURI().toString(),
            localPath = f.absolutePath,
            sizeBytes = f.length(),
            source = DownloadSource.LINK,
        )
        assertEquals(DownloadStatus.COMPLETED, rec.status)
        assertEquals(DownloadSource.LINK, rec.source)
        assertEquals(1, Downloads.tasks.value.size)

        Downloads.clearCompleted(context, deleteFiles = false)
        assertTrue(Downloads.tasks.value.isEmpty())
        assertTrue(f.exists())
    }

    @Test
    fun helpersAndJsonRoundTrip() {
        assertEquals(1024L, Downloads.parseContentRangeTotal("bytes 100-1023/1024"))
        assertEquals(null, Downloads.parseContentRangeTotal("bytes 0-10/*"))
        assertEquals("", Downloads.formatSpeed(0))
        assertEquals("512 B/s", Downloads.formatSpeed(512))
        assertEquals("2.0 KB/s", Downloads.formatSpeed(2048))
        assertEquals("1.50 MB/s", Downloads.formatSpeed(1572864))

        val original = DownloadTask(
            id = "id-1",
            name = "demo.mkv",
            sourceUrl = "cloud://srv/file1",
            relativeDir = "Movies",
            totalBytes = 10_000L,
            downloadedBytes = 4_000L,
            status = DownloadStatus.PAUSED,
            partPath = "/tmp/id-1.part",
        )
        val decoded = DownloadTask.fromJson(original.toJson())
        assertEquals(original.id, decoded.id)
        assertEquals(original.name, decoded.name)
        assertEquals(original.sourceUrl, decoded.sourceUrl)
        assertEquals(original.relativeDir, decoded.relativeDir)
        assertEquals(original.totalBytes, decoded.totalBytes)
        assertEquals(original.downloadedBytes, decoded.downloadedBytes)
        assertEquals(original.status, decoded.status)
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = HashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                updates.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
