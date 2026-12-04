package com.voxmusic.app.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteSyncTest {

    @Test
    fun youtubeLikeEndpointPayloadAndErrorParsing() {
        assertEquals("like/like", YouTubeMusicApi.likeEndpoint(true))
        assertEquals("like/removelike", YouTubeMusicApi.likeEndpoint(false))

        val payload = YouTubeMusicApi.buildLikePayload("dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", payload.getJSONObject("target").getString("videoId"))
        assertEquals("WEB_REMIX", payload.getJSONObject("context").getJSONObject("client").getString("clientName"))

        assertNull(YouTubeMusicApi.parseLikeError("""{"actions":[]}"""))
        assertEquals(
            "Request had invalid authentication credentials.",
            YouTubeMusicApi.parseLikeError("""{"error":{"code":401,"message":"Request had invalid authentication credentials."}}"""),
        )
    }

    @Test
    fun spotifyLibraryBodyFormatsTrackIdsArray() {
        val body = SpotifyAppRemoteBridge.buildLibraryTracksBody("4cOdK2wGLETKBW3PvgPWqT")
        assertEquals("""{"ids":["4cOdK2wGLETKBW3PvgPWqT"]}""", body)
    }

    @Test
    fun webStreamingMusicExtractsTrackIdsAndAppleRatingPaths() {
        assertEquals(
            "4cOdK2wGLETKBW3PvgPWqT",
            WebStreamingMusic.extractTrackIdFromWebUrl(
                WebMusicService.SPOTIFY,
                "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=1234",
            ),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            WebStreamingMusic.extractTrackIdFromWebUrl(
                WebMusicService.YOUTUBE_MUSIC,
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM",
            ),
        )
        assertEquals(
            "1440857781",
            WebStreamingMusic.extractTrackIdFromWebUrl(
                WebMusicService.APPLE_MUSIC,
                "https://music.apple.com/us/album/something/1440857780?i=1440857781",
            ),
        )
        assertEquals(
            "1440857781",
            WebStreamingMusic.extractTrackIdFromWebUrl(
                WebMusicService.APPLE_MUSIC,
                "https://music.apple.com/cn/song/hello/1440857781",
            ),
        )

        assertEquals("/v1/me/ratings/songs/1440857781", WebStreamingMusic.appleRatingPathForTrack("1440857781"))
        assertEquals("/v1/me/ratings/library-songs/i.abc123", WebStreamingMusic.appleRatingPathForTrack("i.abc123"))
    }

    @Test
    fun resolvedTrackCacheAndFeedbackFormatting() {
        WebStreamingMusic.clearResolvedTracksForTest()
        val searchUri = "applemusic://search?title=Hello&artist=Adele"
        assertNull(WebStreamingMusic.resolvedTrackFor(searchUri))
        WebStreamingMusic.recordResolvedTrack(searchUri, WebMusicService.SPOTIFY, "sp12345")
        val resolved = WebStreamingMusic.resolvedTrackFor(searchUri)
        assertEquals(WebMusicService.SPOTIFY, resolved?.service)
        assertEquals("sp12345", resolved?.trackId)
        WebStreamingMusic.clearResolvedTracksForTest()

        val localMsg = WebStreamingMusic.formatFavoriteSyncFeedback(
            liked = true,
            result = WebStreamingMusic.FavoriteSyncResult(attempted = false),
        )
        assertEquals("已加入「我喜欢的音乐」", localMsg)

        val syncedAddMsg = WebStreamingMusic.formatFavoriteSyncFeedback(
            liked = true,
            result = WebStreamingMusic.FavoriteSyncResult(
                attempted = true,
                synced = true,
                sourceLabel = "Apple Music",
            ),
        )
        assertEquals("已加入「我喜欢的音乐」，并同步到 Apple Music", syncedAddMsg)

        val syncedRemoveMsg = WebStreamingMusic.formatFavoriteSyncFeedback(
            liked = false,
            result = WebStreamingMusic.FavoriteSyncResult(
                attempted = true,
                synced = true,
                sourceLabel = "YouTube Music",
            ),
        )
        assertEquals("已从「我喜欢的音乐」移除，并同步取消 YouTube Music 喜爱", syncedRemoveMsg)

        val failedMsg = WebStreamingMusic.formatFavoriteSyncFeedback(
            liked = true,
            result = WebStreamingMusic.FavoriteSyncResult(
                attempted = true,
                synced = false,
                sourceLabel = "Spotify",
                message = "缺少写入权限",
            ),
        )
        assertTrue(failedMsg.contains("Spotify"))
        assertTrue(failedMsg.contains("缺少写入权限"))
        assertFalse(failedMsg.contains("并同步到"))
    }
}
