package com.aisub.player.music

import com.aisub.player.remote.Server
import com.aisub.player.remote.ServerType
import com.aisub.player.remote.cloud.CloudRegistry
import com.aisub.player.remote.cloud.ServerProgress
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class FavoriteSyncTest {

    private var prevLookup: (String) -> Server? = { null }
    private var prevSaver: (Server) -> Unit = {}

    @Before
    fun setUp() {
        prevLookup = CloudRegistry.serverLookup
        prevSaver = CloudRegistry.serverSaver
    }

    @After
    fun tearDown() {
        CloudRegistry.serverLookup = prevLookup
        CloudRegistry.serverSaver = prevSaver
        CloudRegistry.forget("srv-sub")
        CloudRegistry.forget("srv-emby")
        CloudRegistry.forget("srv-plex")
        CloudRegistry.forget("srv-webdav")
    }

    /** 基于标准库 ServerSocket 的轻量本地 HTTP 测试桩（无 jdk.httpserver 依赖）。 */
    private class MiniHttpServer(
        private val responseBody: String,
    ) : Closeable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val requests = CopyOnWriteArrayList<String>()

        @Volatile
        private var running = true

        private val worker = thread(isDaemon = true, name = "FavoriteSyncTestHttp") {
            while (running) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { s ->
                        s.soTimeout = 3_000
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine().orEmpty()
                        val parts = requestLine.split(' ')
                        if (parts.size >= 2) {
                            requests += "${parts[0]} ${parts[1]}"
                        }
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = reader.read(buf, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                        }
                        val payload = responseBody.toByteArray(Charsets.UTF_8)
                        val head = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/json; charset=utf-8\r\n")
                            append("Content-Length: ").append(payload.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(Charsets.US_ASCII)
                        val out = s.getOutputStream()
                        out.write(head)
                        out.write(payload)
                        out.flush()
                    }
                }
            }
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
            runCatching { worker.join(1_000) }
        }
    }

    @Test
    fun onlineSourcePayloadsAndParsersWorkForAllFiveServices() {
        assertEquals("like/like", DirectMusicServiceApi.youtubeLikeEndpoint(true))
        assertEquals("like/removelike", DirectMusicServiceApi.youtubeLikeEndpoint(false))
        val ytBody = DirectMusicServiceApi.buildYouTubeLikePayload("abc123xyz")
        assertEquals("abc123xyz", ytBody.getJSONObject("target").getString("videoId"))

        assertTrue(DirectMusicServiceApi.isNetEaseLikeSuccess(JSONObject("""{"code":200}"""), true))
        assertTrue(DirectMusicServiceApi.isNetEaseLikeSuccess(JSONObject("""{"code":502}"""), true))
        assertFalse(DirectMusicServiceApi.isNetEaseLikeSuccess(JSONObject("""{"code":502}"""), false))
        assertFalse(DirectMusicServiceApi.isNetEaseLikeSuccess(JSONObject("""{"code":301}"""), true))

        val qqAdd = DirectMusicServiceApi.buildQqFavoriteWritePayload(
            123456L,
            liked = true,
            cookies = "uin=o10001; qqmusic_key=Q_H_L_abc",
        )
        assertEquals("AddSongToPlaylist", qqAdd.getJSONObject("req_0").getString("method"))
        assertEquals(201, qqAdd.getJSONObject("req_0").getJSONObject("param").getInt("dirId"))
        assertEquals(
            123456L,
            qqAdd.getJSONObject("req_0").getJSONObject("param").getJSONArray("v_songInfo").getJSONObject(0).getLong("songId"),
        )
        assertTrue(DirectMusicServiceApi.isQqWriteSuccess(JSONObject("""{"code":0,"req_0":{"code":0,"data":{"code":0}}}""")))
        assertFalse(DirectMusicServiceApi.isQqWriteSuccess(JSONObject("""{"code":0,"req_0":{"code":1000}}""")))

        assertEquals("""{"ids":["spTrack99"]}""", SpotifyAppRemoteBridge.buildLibraryTracksBody("spTrack99"))
        assertEquals("/v1/me/ratings/songs/1001", WebStreamingMusic.appleRatingPathForTrack("1001"))
        assertEquals("/v1/me/ratings/library-songs/i.xyz", WebStreamingMusic.appleRatingPathForTrack("i.xyz"))

        assertEquals(
            "186016",
            WebStreamingMusic.extractTrackIdFromWebUrl(WebMusicService.NETEASE_MUSIC, "https://music.163.com/#/song?id=186016"),
        )
        assertEquals(
            "0039MnYb0qxYhV",
            WebStreamingMusic.extractTrackIdFromWebUrl(WebMusicService.QQ_MUSIC, "https://y.qq.com/n/ryqq/songDetail/0039MnYb0qxYhV"),
        )
    }

    @Test
    fun subsonicFavoriteSyncCallsStarAndUnstarEndpoints() = runBlocking {
        MiniHttpServer("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val subSrv = Server(
                id = "srv-sub",
                type = ServerType.SUBSONIC,
                name = "我的 Navidrome",
                baseUrl = base,
                extra = JSONObject().put("user", "alice").put("pass", "secret").toString(),
            )
            CloudRegistry.serverLookup = { id -> if (id == subSrv.id) subSrv else null }

            // 即使没有 ServerProgress 内存记录，也能直接从 cloud://<serverId>/<songId> 同步
            val uri = "cloud://srv-sub/song42?n=demo.flac"
            val addRes = MusicSourceStore.syncServerTrackFavorite(uri, favorite = true)
            assertTrue(addRes.attempted)
            assertTrue(addRes.synced)
            assertEquals("我的 Navidrome", addRes.sourceLabel)

            val rmRes = MusicSourceStore.syncServerTrackFavorite(uri, favorite = false)
            assertTrue(rmRes.attempted)
            assertTrue(rmRes.synced)

            assertEquals(2, srv.requests.size)
            assertTrue(srv.requests[0].startsWith("GET /rest/star.view?"))
            assertTrue(srv.requests[0].contains("id=song42"))
            assertTrue(srv.requests[1].startsWith("GET /rest/unstar.view?"))
            assertTrue(srv.requests[1].contains("id=song42"))
        }
    }

    @Test
    fun embyFavoriteSyncCallsPostAndDeleteFavoriteItems() = runBlocking {
        MiniHttpServer("""{"IsFavorite":true}""").use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val embySrv = Server(
                id = "srv-emby",
                type = ServerType.JELLYFIN,
                name = "家庭 Jellyfin",
                baseUrl = base,
                extra = JSONObject().put("token", "tok-1").put("user_id", "u1").put("device_id", "dev1").toString(),
            )
            CloudRegistry.serverLookup = { id -> if (id == embySrv.id) embySrv else null }

            val uri = "cloud://srv-emby/item99%7CAudio?n=song.mp3"
            val addRes = MusicSourceStore.syncServerTrackFavorite(uri, favorite = true)
            assertTrue(addRes.attempted)
            assertTrue(addRes.synced)
            assertEquals("家庭 Jellyfin", addRes.sourceLabel)

            val rmRes = MusicSourceStore.syncServerTrackFavorite(uri, favorite = false)
            assertTrue(rmRes.attempted)
            assertTrue(rmRes.synced)

            assertEquals(listOf("POST /Users/u1/FavoriteItems/item99", "DELETE /Users/u1/FavoriteItems/item99"), srv.requests)
        }
    }

    @Test
    fun plexFavoriteSyncCallsPutRateEndpointAndSkipsNonMusicServers() = runBlocking {
        MiniHttpServer("""{"MediaContainer":{}}""").use { srv ->
            val base = "http://127.0.0.1:${srv.port}"
            val plexSrv = Server(
                id = "srv-plex",
                type = ServerType.PLEX,
                name = "客厅 Plex",
                baseUrl = base,
                extra = JSONObject()
                    .put("token", "plex-tok")
                    .put("client_id", "cid-1")
                    .put("base", base)
                    .put("connections", JSONArray().put(base))
                    .toString(),
            )
            val webdavSrv = Server(
                id = "srv-webdav",
                type = ServerType.WEBDAV,
                name = "普通 WebDAV",
                baseUrl = base,
            )
            CloudRegistry.serverLookup = { id ->
                when (id) {
                    plexSrv.id -> plexSrv
                    webdavSrv.id -> webdavSrv
                    else -> null
                }
            }

            val plexUri = "cloud://srv-plex/%2Flibrary%2Fparts%2F777%2Ffile.flac?n=track.flac"
            ServerProgress.register(
                plexUri,
                ServerProgress.Entry(serverId = "srv-plex", ratingKey = "777", durationMs = 200_000L, viewOffsetMs = 0L),
            )
            val addRes = MusicSourceStore.syncServerTrackFavorite(plexUri, favorite = true)
            assertTrue(addRes.attempted)
            assertTrue(addRes.synced)
            assertEquals("客厅 Plex", addRes.sourceLabel)

            val rmRes = MusicSourceStore.syncServerTrackFavorite(plexUri, favorite = false)
            assertTrue(rmRes.attempted)
            assertTrue(rmRes.synced)

            assertEquals(2, srv.requests.size)
            assertTrue(srv.requests[0].startsWith("PUT /:/rate?"))
            assertTrue(srv.requests[0].contains("key=777"))
            assertTrue(srv.requests[0].contains("rating=10"))
            assertTrue(srv.requests[1].startsWith("PUT /:/rate?"))
            assertTrue(srv.requests[1].contains("key=777"))
            assertTrue(srv.requests[1].contains("rating=-1"))

            // WebDAV 等非结构化音乐库不尝试远端同步
            val webdavRes = MusicSourceStore.syncServerTrackFavorite("cloud://srv-webdav/a.mp3", favorite = true)
            assertFalse(webdavRes.attempted)
        }
    }
}
