package com.aisub.player.desktop

import android.content.Context
import android.content.GlobalDesktopApp
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import com.aisub.player.media.AppStore
import com.aisub.player.media.MediaEntry
import com.aisub.player.media.VideoQueueResolver
import com.aisub.player.remote.RemoteClient
import com.aisub.player.remote.RemoteItem
import com.aisub.player.remote.Server
import com.aisub.player.remote.ServerType
import com.aisub.player.remote.cloud.LibrarySort
import com.aisub.player.remote.cloud.MediaBrowser
import com.aisub.player.remote.cloud.ServerHub
import com.aisub.player.remote.cloud.ServerItem
import com.aisub.player.remote.cloud.ServerSection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DesktopSeekAndEpisodeQueueTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("voxtitle-seek-queue-test").toFile()
        Context.customAppDataRoot = tempDir
    }

    @After
    fun tearDown() {
        Context.customAppDataRoot = null
        runCatching { tempDir.deleteRecursively() }
    }

    private fun decodedCount(): Int {
        val f = DesktopPlayerEngine::class.java.getDeclaredField("decodedFramesWindow").apply { isAccessible = true }
        return (f.get(DesktopPlayerEngine) as AtomicInteger).get()
    }

    private fun resetDecodedCount() {
        val f = DesktopPlayerEngine::class.java.getDeclaredField("decodedFramesWindow").apply { isAccessible = true }
        (f.get(DesktopPlayerEngine) as AtomicInteger).set(0)
        val ts = DesktopPlayerEngine::class.java.getDeclaredField("statsWindowStartMs").apply { isAccessible = true }
        ts.setLong(DesktopPlayerEngine, System.currentTimeMillis() + 60_000L)
    }

    private fun makeGop240Mkv(): File {
        val ffmpeg = DesktopBinaryFinder.ensureFfmpeg()
        assumeTrue(ffmpeg != null)
        val out = File(tempDir, "gop240_1080p.mkv")
        val proc = ProcessBuilder(
            ffmpeg!!, "-y", "-v", "error",
            "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=24",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
            "-t", "14",
            "-c:v", "libx265", "-preset", "ultrafast",
            "-x265-params", "keyint=240:min-keyint=240:scenecut=0",
            "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "128k",
            out.absolutePath,
        ).redirectErrorStream(true).start()
        val msg = proc.inputStream.bufferedReader().readText()
        assertEquals(msg, 0, proc.waitFor())
        return out
    }

    @Test
    fun seekInFfmpegPipelineDoesNotBurstStaleFramesOrFastForward() {
        val mkv = makeGop240Mkv()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mkv") { ex ->
            val len = mkv.length()
            val range = ex.requestHeaders.getFirst("Range")
            var start = 0L
            var end = len - 1L
            if (range != null && range.startsWith("bytes=")) {
                val p = range.removePrefix("bytes=").split('-')
                start = p[0].toLongOrNull() ?: 0L
                end = p.getOrNull(1)?.takeIf { it.isNotBlank() }?.toLongOrNull() ?: (len - 1L)
            }
            val toSend = (end - start + 1L).coerceAtLeast(0L)
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (range != null) {
                ex.responseHeaders.add("Content-Range", "bytes $start-$end/$len")
                ex.sendResponseHeaders(206, toSend)
            } else {
                ex.sendResponseHeaders(200, len)
            }
            java.io.RandomAccessFile(mkv, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(32_768)
                var rem = toSend
                while (rem > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    try {
                        ex.responseBody.write(buf, 0, n)
                    } catch (_: Exception) {
                        break
                    }
                    rem -= n
                    Thread.sleep(2)
                }
            }
            runCatching { ex.close() }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        val player = DesktopExoPlayer(GlobalDesktopApp, DefaultDataSource.Factory(GlobalDesktopApp), DesktopBackendMode.MPV_LIBPLACEBO)
        DesktopPlayerEngine.activePlayer = player
        try {
            val httpUrl = "http://127.0.0.1:${server.address.port}/video.mkv"
            player.setMediaItems(listOf(MediaItem.fromUri(Uri.parse(httpUrl))), 0, 0L)
            player.prepare()
            player.play()
            val deadline = System.currentTimeMillis() + 12_000L
            while (System.currentTimeMillis() < deadline && (player.playbackState != Player.STATE_READY || player.currentPosition < 1_000L)) {
                Thread.sleep(30)
            }
            assertEquals(Player.STATE_READY, player.playbackState)

            resetDecodedCount()
            player.seekTo(7_500L)
            var prevFrames = 0
            var maxDeltaPer100ms = 0
            var firstFrameStep = -1
            var firstFramePos = -1L
            var lastPos = -1L
            var totalFrames = 0
            for (step in 1..30) {
                Thread.sleep(100)
                val curFrames = decodedCount()
                val delta = curFrames - prevFrames
                prevFrames = curFrames
                totalFrames = curFrames
                if (delta > maxDeltaPer100ms) maxDeltaPer100ms = delta
                if (firstFrameStep < 0 && curFrames > 0) {
                    firstFrameStep = step
                    firstFramePos = player.currentPosition
                }
                lastPos = player.currentPosition
            }

            assertTrue("Expected post-seek frames to render", firstFrameStep in 1..22 && totalFrames >= 15)
            // 24fps 视频每 100ms 正常 2~3 帧，绝不应出现旧环形缓冲倾泻或音画脱节追帧导致的 >6 帧/100ms（>60fps）倍速突发
            assertTrue("Detected fast-forward burst after seek: maxDeltaPer100ms=$maxDeltaPer100ms", maxDeltaPer100ms <= 6)
            val playbackWindowSec = ((30 - firstFrameStep).coerceAtLeast(1)) * 0.1
            val avgFps = totalFrames / playbackWindowSec
            assertTrue("Unexpected post-seek average fps=$avgFps (expected ~24fps)", avgFps in 16.0..33.0)
            assertTrue("Expected first post-seek position near 7500ms, got $firstFramePos", firstFramePos in 7_400L..7_900L)
            assertTrue("Expected position to advance smoothly, got $lastPos", lastPos > firstFramePos + 500L)
        } finally {
            player.release()
            server.stop(0)
        }
    }

    @Test
    fun desktopExoPlayerAddMediaItemsPreservesCurrentIndexAndEnablesNext() {
        val player = DesktopExoPlayer(GlobalDesktopApp, DefaultDataSource.Factory(GlobalDesktopApp), DesktopBackendMode.AUTO)
        try {
            val ep1 = MediaItem.Builder().setMediaId("ep1").setUri("http://nas/ep1.mkv").build()
            val ep2 = MediaItem.Builder().setMediaId("ep2").setUri("http://nas/ep2.mkv").build()
            val ep3 = MediaItem.Builder().setMediaId("ep3").setUri("http://nas/ep3.mkv").build()
            val ep4 = MediaItem.Builder().setMediaId("ep4").setUri("http://nas/ep4.mkv").build()
            val ep5 = MediaItem.Builder().setMediaId("ep5").setUri("http://nas/ep5.mkv").build()

            player.setMediaItems(listOf(ep3), 0, 12_000L)
            assertEquals(1, player.mediaItemCount)
            assertEquals(0, player.currentMediaItemIndex)

            player.addMediaItems(0, listOf(ep1, ep2))
            player.addMediaItems(listOf(ep4, ep5))

            assertEquals(5, player.mediaItemCount)
            assertEquals(2, player.currentMediaItemIndex)
            assertEquals("ep3", player.currentMediaItem?.mediaId)
            assertTrue(player.hasPreviousMediaItem())
            assertTrue(player.hasNextMediaItem())
        } finally {
            player.release()
        }
    }

    @Test
    fun appStorePersistsVideoQueueAndResolvesNasSiblings() = runBlocking {
        val store = AppStore(GlobalDesktopApp)
        val eps = (1..3).map { n ->
            MediaEntry("http://192.168.1.2:5005/dav/TV/Show.S01E0$n.mkv", "Show.S01E0$n.mkv", isVideo = true)
        }
        store.saveVideoQueue(eps, 1)
        val restored = store.videoQueueFor(eps[1].uri)
        assertNotNull(restored)
        assertEquals(eps.map { it.uri }, restored!!.map { it.uri })

        val webdav = Server(
            id = "nas-1",
            type = ServerType.WEBDAV,
            name = "Home NAS",
            baseUrl = "https://nas.example.com:5006/dav",
            lanUrl = "http://192.168.1.2:5005/dav",
        )
        val start = MediaEntry("http://192.168.1.2:5005/dav/%E7%94%B5%E8%A7%86%E5%89%A7/%E7%AC%AC2%E9%9B%86.mkv", "第2集.mkv", isVideo = true)
        val resolvedWebdav = VideoQueueResolver.resolveFromNas(
            servers = listOf(webdav),
            start = start,
            clientProvider = {
                object : RemoteClient {
                    override suspend fun list(path: String): List<RemoteItem> {
                        assertEquals("/电视剧", path)
                        return listOf(
                            RemoteItem("第10集.mkv", "/电视剧/第10集.mkv", false, 100L, "https://nas.example.com:5006/dav/%E7%94%B5%E8%A7%86%E5%89%A7/%E7%AC%AC10%E9%9B%86.mkv"),
                            RemoteItem("第2集.mkv", "/电视剧/第2集.mkv", false, 100L, "https://nas.example.com:5006/dav/%E7%94%B5%E8%A7%86%E5%89%A7/%E7%AC%AC2%E9%9B%86.mkv"),
                            RemoteItem("第1集.mkv", "/电视剧/第1集.mkv", false, 100L, "https://nas.example.com:5006/dav/%E7%94%B5%E8%A7%86%E5%89%A7/%E7%AC%AC1%E9%9B%86.mkv"),
                            RemoteItem("poster.jpg", "/电视剧/poster.jpg", false, 10L, "https://nas.example.com:5006/dav/%E7%94%B5%E8%A7%86%E5%89%A7/poster.jpg"),
                        )
                    }
                }
            },
        )
        assertNotNull(resolvedWebdav)
        assertEquals(listOf("第1集.mkv", "第2集.mkv", "第10集.mkv"), resolvedWebdav!!.entries.map { it.title })
        assertEquals(1, resolvedWebdav.index)
        assertEquals(start.uri, resolvedWebdav.entries[1].uri)

        val openlist = Server(
            id = "ol-1",
            type = ServerType.OPENLIST,
            name = "NAS OpenList",
            baseUrl = "http://192.168.1.2:5244",
        )
        val olStart = MediaEntry("http://192.168.1.2:5244/d/TV/S01/E02.mkv?sign=oldsig", "E02.mkv", isVideo = true)
        val resolvedOl = VideoQueueResolver.resolveFromNas(
            servers = listOf(openlist),
            start = olStart,
            clientProvider = {
                object : RemoteClient {
                    override suspend fun list(path: String): List<RemoteItem> {
                        assertEquals("/TV/S01", path)
                        return listOf(
                            RemoteItem("E01.mkv", "/TV/S01/E01.mkv", false, 100L, "http://192.168.1.2:5244/d/TV/S01/E01.mkv?sign=new1"),
                            RemoteItem("E02.mkv", "/TV/S01/E02.mkv", false, 100L, "http://192.168.1.2:5244/d/TV/S01/E02.mkv?sign=new2"),
                            RemoteItem("E03.mkv", "/TV/S01/E03.mkv", false, 100L, "http://192.168.1.2:5244/d/TV/S01/E03.mkv?sign=new3"),
                        )
                    }
                }
            },
        )
        assertNotNull(resolvedOl)
        assertEquals(3, resolvedOl!!.entries.size)
        assertEquals(1, resolvedOl.index)
        assertEquals(olStart.uri, resolvedOl.entries[1].uri)

        // Emby / Jellyfin 虚拟季兜底：parentRatingKey 返回空时从 grandparentRatingKey 恢复本季全集
        val fakeBrowser = object : MediaBrowser {
            override suspend fun sections(): List<ServerSection> = emptyList()
            override suspend fun hubs(): List<ServerHub> = emptyList()
            override suspend fun library(sectionKey: String, sort: LibrarySort, unwatchedOnly: Boolean): List<ServerItem> = emptyList()
            override suspend fun item(ratingKey: String): ServerItem? = null
            override suspend fun children(ratingKey: String): List<ServerItem> = when (ratingKey) {
                "season-empty" -> emptyList()
                "show-1" -> listOf(
                    ServerItem("ep1", "episode", "E1", fileName = "E1.mkv", playUrl = "cloud://emby/ep1|Videos"),
                    ServerItem("ep2", "episode", "E2", fileName = "E2.mkv", playUrl = "cloud://emby/ep2|Videos"),
                )
                else -> emptyList()
            }
            override suspend fun setWatched(ratingKey: String, watched: Boolean) = Unit
            override fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long) = Unit
            override fun folderPath(section: ServerSection): String = section.key
            override fun transcodeUrl(ratingKey: String): String = ""
        }
        val ep = ServerItem(
            ratingKey = "ep2",
            type = "episode",
            title = "E2",
            parentRatingKey = "season-empty",
            grandparentRatingKey = "show-1",
            fileName = "E2.mkv",
            playUrl = "cloud://emby/ep2|Videos",
        )
        val seasonEps = VideoQueueResolver.fetchSeasonEpisodes(fakeBrowser, ep)
        assertEquals(listOf("ep1", "ep2"), seasonEps.map { it.ratingKey })

        // Plex 冷启动历史记录兜底：既不在 ServerProgress 也不在 hubs()，按剧名搜索恢复整季队列
        val plexServer = Server(id = "plex-1", type = ServerType.PLEX, name = "Home Plex", baseUrl = "http://192.168.1.9:32400")
        store.saveServer(plexServer)
        val plexStart = MediaEntry(
            uri = "cloud://plex-1/%2Flibrary%2Fparts%2F9916%2Ffile.mkv?n=ep16.mkv",
            title = "风吹半夏 - S01E16 - 第 16 集.mkv",
            isVideo = true,
        )
        val plexBrowser = object : MediaBrowser {
            override suspend fun sections(): List<ServerSection> = emptyList()
            override suspend fun hubs(): List<ServerHub> = emptyList()
            override suspend fun library(sectionKey: String, sort: LibrarySort, unwatchedOnly: Boolean): List<ServerItem> = emptyList()
            override suspend fun item(ratingKey: String): ServerItem? = null
            override suspend fun search(query: String): List<ServerItem> = listOf(
                ServerItem("show-fcbx", "show", "风吹半夏"),
            )
            override suspend fun children(ratingKey: String): List<ServerItem> = when (ratingKey) {
                "show-fcbx" -> listOf(ServerItem("season-1", "season", "Season 1", index = 1))
                "season-1" -> listOf(
                    ServerItem("ep-15", "episode", "第 15 集", index = 15, parentIndex = 1, fileName = "风吹半夏 - S01E15.mkv", playUrl = "cloud://plex-1/%2Flibrary%2Fparts%2F9915%2Ffile.mkv?n=ep15.mkv"),
                    ServerItem("ep-16", "episode", "第 16 集", index = 16, parentIndex = 1, fileName = "风吹半夏 - S01E16.mkv", playUrl = plexStart.uri),
                    ServerItem("ep-17", "episode", "第 17 集", index = 17, parentIndex = 1, fileName = "风吹半夏 - S01E17.mkv", playUrl = "cloud://plex-1/%2Flibrary%2Fparts%2F9917%2Ffile.mkv?n=ep17.mkv"),
                )
                else -> emptyList()
            }
            override suspend fun setWatched(ratingKey: String, watched: Boolean) = Unit
            override fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long) = Unit
            override fun folderPath(section: ServerSection): String = section.key
            override fun transcodeUrl(ratingKey: String): String = ""
        }
        val resolvedPlex = VideoQueueResolver.resolveFromMediaServer(store, plexStart, browserProvider = { plexBrowser })
        assertNotNull(resolvedPlex)
        assertEquals(3, resolvedPlex!!.entries.size)
        assertEquals(1, resolvedPlex.index)
        assertEquals(plexStart.uri, resolvedPlex.entries[1].uri)
    }

    @Test
    fun desktopExoPlayerAutoAdvancesToAppendedNextEpisode() {
        val ffmpeg = DesktopBinaryFinder.ensureFfmpeg()
        assumeTrue(ffmpeg != null)
        val ep1 = File(tempDir, "Show.S01E01.mp4")
        val ep2 = File(tempDir, "Show.S01E02.mp4")
        for ((f, freq) in listOf(ep1 to 440, ep2 to 660)) {
            val proc = ProcessBuilder(
                ffmpeg!!, "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc=size=320x180:rate=24",
                "-f", "lavfi", "-i", "sine=frequency=$freq:sample_rate=48000",
                "-t", "1.5",
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "96k",
                f.absolutePath,
            ).redirectErrorStream(true).start()
            assertEquals(0, proc.waitFor())
        }

        val player = DesktopExoPlayer(GlobalDesktopApp, DefaultDataSource.Factory(GlobalDesktopApp), DesktopBackendMode.MPV_LIBPLACEBO)
        DesktopPlayerEngine.activePlayer = player
        val transitionedToEp2 = CountDownLatch(1)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem?.mediaId == "ep2" && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    transitionedToEp2.countDown()
                }
            }
        })
        try {
            val item1 = MediaItem.Builder().setMediaId("ep1").setUri(Uri.fromFile(ep1)).build()
            val item2 = MediaItem.Builder().setMediaId("ep2").setUri(Uri.fromFile(ep2)).build()
            player.setMediaItems(listOf(item1), 0, 0L)
            player.prepare()
            player.play()
            // 模拟异步补全下一集
            player.addMediaItems(listOf(item2))
            assertTrue("Expected auto-transition to appended Episode 2", transitionedToEp2.await(15, TimeUnit.SECONDS))
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals("ep2", player.currentMediaItem?.mediaId)
            assertFalse(player.hasNextMediaItem())
        } finally {
            player.release()
        }
    }
}
