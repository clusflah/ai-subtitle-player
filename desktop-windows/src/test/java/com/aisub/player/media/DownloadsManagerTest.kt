package com.aisub.player.media

import android.content.Context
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
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DownloadsManagerTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private var httpServer: HttpServer? = null

    @Before
    fun setUp() {
        Downloads.resetForTest()
        tempDir = Files.createTempDirectory("voxtitle-desktop-dl-test").toFile()
        context = object : Context() {
            override fun getExternalFilesDir(type: String?): File = File(tempDir, "ext/$type").apply { mkdirs() }
        }
        Downloads.storageDirOverride = File(tempDir, "saved").apply { mkdirs() }
        Downloads.prefsOverride = context.getSharedPreferences("downloads-test-${System.nanoTime()}", Context.MODE_PRIVATE)
        Downloads.httpClientOverride = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
        Downloads.urlResolverOverride = { url -> url to emptyMap() }
        Downloads.init(context)
    }

    @After
    fun tearDown() {
        Downloads.resetForTest()
        runCatching { httpServer?.stop(0) }
        httpServer = null
        runCatching { tempDir.deleteRecursively() }
    }

    private fun startServer(handler: (headers: Map<String, String>, ex: HttpExchange) -> Unit): String {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 16)
        srv.executor = Executors.newCachedThreadPool()
        srv.createContext("/") { ex ->
            val headers = LinkedHashMap<String, String>()
            ex.requestHeaders.forEach { (k, v) ->
                if (v.isNotEmpty()) headers[k.lowercase()] = v.first()
            }
            try {
                handler(headers, ex)
            } finally {
                runCatching { ex.close() }
            }
        }
        srv.start()
        httpServer = srv
        return "http://127.0.0.1:${srv.address.port}"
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
        val base = startServer { _, ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { out ->
                out.write(payload)
                out.flush()
            }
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
        val saved = File(task.localPath!!)
        assertTrue(saved.exists())
        assertTrue(saved.parentFile.absolutePath.endsWith("Voxtitle${File.separator}剧集"))
        assertArrayEquals(payload, saved.readBytes())
    }

    @Test
    fun pauseAndResumeUsesHttpRange206() = runBlocking {
        val payload = ByteArray(256 * 1024) { ((it * 11 + 5) % 256).toByte() }
        val firstChunkSent = CountDownLatch(1)
        val allowFinishFirst = CountDownLatch(1)
        val observedRange = AtomicReference<String?>(null)
        val reqCount = AtomicInteger(0)

        val base = startServer { headers, ex ->
            val n = reqCount.incrementAndGet()
            val range = headers["range"]
            if (n == 1) {
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { out ->
                    out.write(payload, 0, 64 * 1024)
                    out.flush()
                    firstChunkSent.countDown()
                    allowFinishFirst.await(5, TimeUnit.SECONDS)
                    runCatching {
                        out.write(payload, 64 * 1024, payload.size - 64 * 1024)
                        out.flush()
                    }
                }
            } else {
                observedRange.set(range)
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                val rem = payload.size - start
                ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                ex.sendResponseHeaders(206, rem.toLong())
                ex.responseBody.use { out ->
                    out.write(payload, start, rem)
                    out.flush()
                }
            }
        }

        Downloads.enqueue(
            context,
            listOf(Downloads.Job(RemoteItem("desktop.mkv", "/desktop.mkv", false, payload.size.toLong(), "$base/desktop.mkv"), "动画")),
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

        Downloads.resume(id)
        waitFor { Downloads.tasks.value.single().status == DownloadStatus.COMPLETED }

        val done = Downloads.tasks.value.single()
        assertNotNull(observedRange.get())
        assertTrue(observedRange.get()!!.startsWith("bytes="))
        val saved = File(done.localPath!!)
        assertTrue(saved.exists())
        assertArrayEquals(payload, saved.readBytes())
    }

    @Test
    fun failedTaskCanRetryAndSucceed() = runBlocking {
        val payload = "hello-voxtitle-retry-test".repeat(200).toByteArray()
        val attempts = AtomicInteger(0)
        val base = startServer { _, ex ->
            if (attempts.incrementAndGet() == 1) {
                ex.sendResponseHeaders(500, -1)
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { out ->
                    out.write(payload)
                    out.flush()
                }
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
        val base = startServer { _, ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { out ->
                out.write(payload)
                out.flush()
            }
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

        Downloads.delete(context, keepTask.id, deleteFile = false)
        assertEquals(1, Downloads.tasks.value.size)
        Thread.sleep(100)
        assertTrue(keepFile.exists())

        Downloads.delete(context, removeTask.id, deleteFile = true)
        assertTrue(Downloads.tasks.value.isEmpty())
        waitFor { !removeFile.exists() }
    }

    @Test
    fun recordExternalLinkAndClearCompletedAndHelpers() {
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
        assertTrue(Downloads.fileExists(context, rec))

        Downloads.clearCompleted(context, deleteFiles = false)
        assertTrue(Downloads.tasks.value.isEmpty())
        assertTrue(f.exists())

        assertEquals(1024L, Downloads.parseContentRangeTotal("bytes 100-1023/1024"))
        assertEquals("1.50 MB/s", Downloads.formatSpeed(1572864))
    }
}
