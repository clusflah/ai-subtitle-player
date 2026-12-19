package com.voxmusic.app

import com.voxmusic.app.media.MediaEntry
import com.voxmusic.app.media.MusicAppStore
import com.voxmusic.app.media.SavedPlaybackSession
import com.voxmusic.app.media.TrackMetadataRegistry
import com.voxmusic.app.media.WebStreamingMusicPlayer
import com.voxmusic.app.meta.DiscoverItem
import com.voxmusic.app.meta.MusicDiscoverCharts
import com.voxmusic.app.meta.MusicDiscoverRepository
import com.voxmusic.app.meta.MusicPlatformCatalog
import com.voxmusic.app.meta.PlatformSource
import com.voxmusic.app.music.Lyrics
import com.voxmusic.app.music.SmartMusicSourceResolver
import com.voxmusic.app.music.WebMusicService
import com.voxmusic.app.music.WebStreamingMusic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxMusicCoreTest {

    @Test
    fun supportedSourcesIncludeAppleSpotifyAndYouTubeMusic() {
        assertEquals(
            listOf(
                WebMusicService.APPLE_MUSIC,
                WebMusicService.SPOTIFY,
                WebMusicService.YOUTUBE_MUSIC,
            ),
            WebMusicService.entries,
        )
    }

    @Test
    fun smartSourceResolverSelectsLoggedInServiceWithoutPrompt() {
        // 均未登录 -> null
        assertNull(
            SmartMusicSourceResolver.resolve(
                loggedIn = emptySet(),
                activeService = WebMusicService.APPLE_MUSIC,
            ),
        )
        // 仅登录 Spotify（即便默认偏好是 Apple Music）-> 自动选 Spotify
        assertEquals(
            WebMusicService.SPOTIFY,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.SPOTIFY),
                activeService = WebMusicService.APPLE_MUSIC,
            ),
        )
        // 仅登录 Apple Music（即便默认偏好是 Spotify）-> 自动选 Apple Music
        assertEquals(
            WebMusicService.APPLE_MUSIC,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.APPLE_MUSIC),
                activeService = WebMusicService.SPOTIFY,
            ),
        )
        // 两个都已登录 -> 遵循当前活跃源
        assertEquals(
            WebMusicService.SPOTIFY,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.APPLE_MUSIC, WebMusicService.SPOTIFY),
                activeService = WebMusicService.SPOTIFY,
            ),
        )
        assertEquals(
            WebMusicService.APPLE_MUSIC,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.APPLE_MUSIC, WebMusicService.SPOTIFY),
                activeService = WebMusicService.APPLE_MUSIC,
            ),
        )
        // 仅登录 YouTube Music -> 自动选 YouTube Music
        assertEquals(
            WebMusicService.YOUTUBE_MUSIC,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.YOUTUBE_MUSIC),
                activeService = WebMusicService.APPLE_MUSIC,
            ),
        )
        // 三个均已登录且当前激活 YouTube Music -> 优先 YouTube Music
        assertEquals(
            WebMusicService.YOUTUBE_MUSIC,
            SmartMusicSourceResolver.resolve(
                loggedIn = setOf(WebMusicService.APPLE_MUSIC, WebMusicService.SPOTIFY, WebMusicService.YOUTUBE_MUSIC),
                activeService = WebMusicService.YOUTUBE_MUSIC,
            ),
        )
    }

    @Test
    fun buildQueueFromDiscoverItemsPreservesIndexAndMetadata() {
        val items = listOf(
            DiscoverItem(
                id = "apple:10001",
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                durationMs = 269_000L,
                posterUrl = "https://example.com/1.jpg",
                appleUrl = "https://music.apple.com/cn/song/10001",
            ),
            DiscoverItem(
                id = "spotify:abc123XYZ",
                title = "Blinding Lights",
                artist = "The Weeknd",
                album = "After Hours",
                durationMs = 200_000L,
                posterUrl = "https://example.com/2.jpg",
                platforms = listOf(PlatformSource("Spotify", "https://open.spotify.com/track/abc123XYZ")),
            ),
        )

        val (amQueue, amIdx) = WebStreamingMusic.buildQueueFromDiscoverItems(
            service = WebMusicService.APPLE_MUSIC,
            currentItem = items[0],
            queueItems = items,
            preferredIndex = 0,
        )
        assertEquals(2, amQueue.size)
        assertEquals(0, amIdx)
        assertTrue(amQueue[0].uri.startsWith("applemusic://track/10001"))
        assertEquals("周杰伦", TrackMetadataRegistry.find(amQueue[0].uri)?.artist)

        val (spQueue, spIdx) = WebStreamingMusic.buildQueueFromDiscoverItems(
            service = WebMusicService.SPOTIFY,
            currentItem = items[1],
            queueItems = items,
            preferredIndex = 1,
        )
        assertEquals(2, spQueue.size)
        assertEquals(1, spIdx)
        assertTrue(spQueue[1].uri.startsWith("spotify://track/abc123XYZ"))
        assertEquals("The Weeknd", TrackMetadataRegistry.find(spQueue[1].uri)?.artist)
    }

    @Test
    fun lyricsParsingAndSyncLookupWork() {
        val raw = """
            [00:01.00]First line
            [00:05.50]Second line
            [00:12.00]Third line
        """.trimIndent()
        val lrc = Lyrics.parse(raw, "test")
        assertNotNull(lrc)
        assertTrue(lrc!!.synced)
        assertEquals(3, lrc.lines.size)
        assertEquals(-1, lrc.indexAt(500L))
        assertEquals(0, lrc.indexAt(1_000L))
        assertEquals(1, lrc.indexAt(7_000L))
        assertEquals(2, lrc.indexAt(15_000L))
    }

    @Test
    fun appleMusicChartsDefaultToTaiwanRegion() {
        assertEquals("tw", MusicDiscoverRepository.APPLE_DEFAULT_COUNTRY)
        val generalChartIds = listOf(
            "music_hot",
            "music_new_express",
            "music_soar",
            "music_new_chart",
            "music_apple_tw",
            "music_original",
        )
        for (id in generalChartIds) {
            val chart = MusicDiscoverCharts.findChart(id)
            assertNotNull("Chart $id should exist", chart)
            assertEquals("Chart $id should use Taiwan Apple Music storefront", "tw", chart!!.fallbackAppleCountry)
        }
        assertEquals("tw", MusicDiscoverCharts.findChart("music_apple_tw")!!.remoteId)
        assertTrue(
            MusicPlatformCatalog.resolveSearchUrl("Apple Music", "晴天")
                .startsWith("https://music.apple.com/tw/search?term="),
        )
    }

    @Test
    fun savedPlaybackSessionRoundTripsQueueProgressAndMetadata() {
        val uri1 = "applemusic://track/tw_1001"
        val uri2 = "spotify://track/sp_2002"
        TrackMetadataRegistry.register(
            uri1,
            TrackMetadataRegistry.Entry(
                sourceId = "web:APPLE_MUSIC",
                ratingKey = "tw_1001",
                durationMs = 240_000L,
                title = "七里香",
                artist = "周杰伦",
                album = "七里香",
                coverUrl = "https://example.com/qilixiang.jpg",
            ),
        )
        val queue = listOf(
            MediaEntry(uri1, "七里香.mp3", 240_000L, "周杰伦 - 七里香", "https://example.com/qilixiang.jpg"),
            MediaEntry(uri2, "Blinding Lights.mp3", 200_000L, "The Weeknd - After Hours", "https://example.com/bl.jpg"),
        )
        val sessionJson = MusicAppStore.encodePlaybackSessionJson(
            SavedPlaybackSession(queue = queue, index = 0, positionMs = 45_000L, savedAt = 1_000L),
        )
        val newerProgressJson = MusicAppStore.encodePlaybackProgressJson(
            uri = uri2,
            index = 1,
            positionMs = 112_500L,
            durationMs = 200_000L,
            savedAt = 2_000L,
        )

        val restored = MusicAppStore.decodePlaybackSessionJson(sessionJson, newerProgressJson)
        assertNotNull(restored)
        assertEquals(2, restored!!.queue.size)
        assertEquals(1, restored.index)
        assertEquals(112_500L, restored.positionMs)
        assertEquals(uri2, restored.queue[restored.index].uri)
        assertEquals("周杰伦", TrackMetadataRegistry.find(uri1)?.artist)

        // 接近播完的进度自动归零，避免重开直接卡在结尾
        assertEquals(0L, MusicAppStore.sanitizeResumePosition(199_000L, 200_000L))
        assertEquals(95_000L, MusicAppStore.sanitizeResumePosition(95_000L, 200_000L))

        // 超长队列裁剪时以当前播放曲目为中心保留窗口
        val largeQueue = List(250) { i -> MediaEntry("applemusic://track/$i", "Song $i") }
        val (trimmed, trimmedIdx) = MusicAppStore.trimQueueAroundIndex(largeQueue, 210, maxItems = 200)
        assertEquals(200, trimmed.size)
        assertEquals("applemusic://track/210", trimmed[trimmedIdx].uri)

        // 播放器被清空/释放后 SimpleBasePlayer.currentMediaItemIndex 会回退为 0，resolveQueueIndex 必须仍命中真实曲目下标
        val sampleQueue = List(6) { i -> MediaEntry("spotify://search?title=Song$i", "Song$i.mp3") }
        assertEquals(
            4,
            MusicViewModel.resolveQueueIndex(
                queue = sampleQueue,
                currentUri = "spotify://search?title=Song4",
                playerMediaItemCount = 0,
                playerIndex = 0,
            ),
        )
        assertEquals(
            4,
            MusicViewModel.resolveQueueIndex(
                queue = sampleQueue,
                currentUri = "spotify://search?title=Song4",
                playerMediaItemCount = 6,
                playerIndex = 4,
            ),
        )
    }

    @Test
    fun normalizeAppleStorefrontValidatesTwoLetterCodes() {
        assertEquals("tr", WebStreamingMusic.normalizeAppleStorefront("TR"))
        assertEquals("tw", WebStreamingMusic.normalizeAppleStorefront(" tw "))
        assertNull(WebStreamingMusic.normalizeAppleStorefront("library"))
        assertNull(WebStreamingMusic.normalizeAppleStorefront(""))
        assertNull(WebStreamingMusic.normalizeAppleStorefront(null))
    }

    @Test
    fun externalPauseAndResumeSyncPlayWhenReadyCorrectly() {
        // 底层已暂停且超出起播保护期 -> 同步为暂停（false）
        assertEquals(
            false,
            WebStreamingMusicPlayer.resolveExternalPlayWhenReady(
                currentPlayWhenReady = true,
                hasStartedAudio = true,
                snapPlaying = false,
                snapBuffering = false,
                snapEnded = false,
                inSeekHold = false,
                sinceUserPlayMs = 2_000L,
                sinceUserPauseMs = 10_000L,
            ),
        )
        // 用户刚点播放的保护期内不误判为外部暂停
        assertEquals(
            true,
            WebStreamingMusicPlayer.resolveExternalPlayWhenReady(
                currentPlayWhenReady = true,
                hasStartedAudio = true,
                snapPlaying = false,
                snapBuffering = false,
                snapEnded = false,
                inSeekHold = false,
                sinceUserPlayMs = 300L,
                sinceUserPauseMs = 10_000L,
            ),
        )
        // 外部蓝牙/客户端恢复播放 -> 同步为播放（true）
        assertEquals(
            true,
            WebStreamingMusicPlayer.resolveExternalPlayWhenReady(
                currentPlayWhenReady = false,
                hasStartedAudio = true,
                snapPlaying = true,
                snapBuffering = false,
                snapEnded = false,
                inSeekHold = false,
                sinceUserPlayMs = 10_000L,
                sinceUserPauseMs = 2_000L,
            ),
        )
    }

    @Test
    fun youtubeMusicApiAuthHashItemParsingAndBestAudioFormatWork() {
        val hash = com.voxmusic.app.music.YouTubeMusicApi.buildSapisidHash(
            cookies = "SID=abc; SAPISID=test_sapisid_123; HSID=xyz",
            origin = "https://music.youtube.com",
            nowSec = 1_700_000_000L,
        )
        assertNotNull(hash)
        assertTrue(hash!!.startsWith("SAPISIDHASH 1700000000_"))

        val playerJson = org.json.JSONObject(
            """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "lengthSeconds": "215" },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 129000, "url": "https://rr1.googlevideo.com/140" },
                  { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://rr1.googlevideo.com/251" },
                  { "itag": 774, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 256000, "url": "https://rr1.googlevideo.com/774" }
                ]
              }
            }
            """.trimIndent(),
        )
        val best = com.voxmusic.app.music.YouTubeMusicApi.parseBestYouTubeAudioFormat(playerJson)
        assertNotNull(best)
        assertEquals("https://rr1.googlevideo.com/774", best!!.url)
        assertEquals("256k Opus", best.qualityLabel)
        assertEquals(215_000L, best.durationMs)

        val ytDiscover = DiscoverItem(
            id = "yt:dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            platforms = listOf(PlatformSource("YouTube Music", "https://music.youtube.com/watch?v=dQw4w9WgXcQ")),
        )
        val (ytQueue, ytIdx) = WebStreamingMusic.buildQueueFromDiscoverItems(
            service = WebMusicService.YOUTUBE_MUSIC,
            currentItem = ytDiscover,
            queueItems = listOf(ytDiscover),
            preferredIndex = 0,
        )
        assertEquals(0, ytIdx)
        assertTrue(ytQueue[0].uri.startsWith("ytmusic://track/dQw4w9WgXcQ"))
        assertEquals(WebMusicService.YOUTUBE_MUSIC, WebMusicService.fromUri(ytQueue[0].uri))
    }

    @Test
    fun crossSourceFallbackOrderCoversRemainingLoggedInServices() {
        val allThree = setOf(
            WebMusicService.APPLE_MUSIC,
            WebMusicService.SPOTIFY,
            WebMusicService.YOUTUBE_MUSIC,
        )
        // 首选 Spotify 失败 -> 先兜底 Apple Music，再兜底 YouTube Music
        assertEquals(
            listOf(WebMusicService.APPLE_MUSIC, WebMusicService.YOUTUBE_MUSIC),
            SmartMusicSourceResolver.fallbackOrder(WebMusicService.SPOTIFY, allThree),
        )
        // 首选 Apple Music 失败 -> 先兜底 Spotify，再兜底 YouTube Music
        assertEquals(
            listOf(WebMusicService.SPOTIFY, WebMusicService.YOUTUBE_MUSIC),
            SmartMusicSourceResolver.fallbackOrder(WebMusicService.APPLE_MUSIC, allThree),
        )
        // 首选 YouTube Music 失败 -> 未启用 Spotify Remote 时按 Apple Music > Spotify；启用时 Spotify 优先
        assertEquals(
            listOf(WebMusicService.APPLE_MUSIC, WebMusicService.SPOTIFY),
            SmartMusicSourceResolver.fallbackOrder(WebMusicService.YOUTUBE_MUSIC, allThree, spotifyRemoteReady = false),
        )
        assertEquals(
            listOf(WebMusicService.SPOTIFY, WebMusicService.APPLE_MUSIC),
            SmartMusicSourceResolver.fallbackOrder(WebMusicService.YOUTUBE_MUSIC, allThree, spotifyRemoteReady = true),
        )
        // 仅登录 1 个音源时无兜底候选
        assertEquals(
            emptyList<WebMusicService>(),
            SmartMusicSourceResolver.fallbackOrder(WebMusicService.SPOTIFY, setOf(WebMusicService.SPOTIFY)),
        )
    }

    @Test
    fun discoverSearchMergesLoggedInStreamingAndRoutesExclusiveItemsDirectly() {
        val appleLoose = listOf(
            DiscoverItem(
                id = "apple:1",
                title = "Completely Different Song",
                artist = "Other Artist",
                appleUrl = "https://music.apple.com/tw/song/1",
            ),
            DiscoverItem(
                id = "apple:2",
                title = "晴天",
                artist = "周杰伦",
                appleUrl = "https://music.apple.com/tw/song/2",
            ),
        )
        val spotifyHits = listOf(
            DiscoverItem(
                id = "spotify:spQingtian",
                title = "晴天",
                artist = "周杰伦",
                platforms = listOf(PlatformSource("Spotify", "https://open.spotify.com/track/spQingtian")),
            ),
        )
        val ytHits = listOf(
            DiscoverItem(
                id = "yt:ytExclusive99",
                title = "神秘翻唱Live",
                artist = "独立音乐人",
                platforms = listOf(PlatformSource("YouTube Music", "https://music.youtube.com/watch?v=ytExclusive99")),
            ),
        )

        // 搜索 YouTube Music 独占歌曲时：即使 Apple Music 排在前面，精准命中的 YT 曲目排到首位且保留完整直达 ID
        val mergedYt = WebStreamingMusic.mergeDiscoverSearchResults(
            query = "神秘翻唱Live",
            catalog = appleLoose,
            streamingGroups = listOf(spotifyHits, ytHits),
        )
        assertEquals("yt:ytExclusive99", mergedYt.first().id)

        // 苹果与 Spotify 均有的「晴天」自动去重合并并保留双平台链接
        val qingtian = mergedYt.first { it.title == "晴天" }
        assertEquals("https://music.apple.com/tw/song/2", qingtian.appleUrl)
        assertTrue(qingtian.platforms.any { it.name == "Spotify" })

        val allThree = setOf(
            WebMusicService.APPLE_MUSIC,
            WebMusicService.SPOTIFY,
            WebMusicService.YOUTUBE_MUSIC,
        )
        // 多源共有歌曲 -> 仍遵循当前激活的 Spotify
        assertEquals(
            WebMusicService.SPOTIFY,
            SmartMusicSourceResolver.resolveForItem(qingtian, allThree, activeService = WebMusicService.SPOTIFY),
        )
        // 仅在 YouTube Music 搜到的独占曲目 -> 直接由 YouTube Music 播放，避免在 Spotify 空搜
        assertEquals(
            WebMusicService.YOUTUBE_MUSIC,
            SmartMusicSourceResolver.resolveForItem(mergedYt.first(), allThree, activeService = WebMusicService.SPOTIFY),
        )
    }

    @Test
    fun appleDocumentStartScriptContainsWidevinePersistentStateFallback() {
        assertTrue(WebStreamingMusic.DOCUMENT_START_SCRIPT.contains("requestMediaKeySystemAccess"))
        assertTrue(WebStreamingMusic.DOCUMENT_START_SCRIPT.contains("persistentState"))
        assertTrue(WebStreamingMusic.DOCUMENT_START_SCRIPT.toByteArray(Charsets.UTF_8).size < 65_000)
    }

    @Test
    fun resolveDisplayCoverNeverLeaksFirstSongStandbyCoverDuringPlayback() {
        val standby = "first_song_in_list_cover"
        val clickedCover = "clicked_song_cover"
        // 纯待机未点播任何歌曲时：允许展示待机封面
        assertEquals(
            standby,
            com.voxmusic.app.ui.resolveDisplayCover(
                activeMusic = false,
                hasCurrentEntry = false,
                activeCover = null,
                standbyCover = standby,
            ),
        )
        // 点击任意歌曲刚开播、自身封面尚在加载（activeCover == null）时：绝不回退到列表第 1 首歌的待机封面
        assertEquals(
            null,
            com.voxmusic.app.ui.resolveDisplayCover(
                activeMusic = true,
                hasCurrentEntry = true,
                activeCover = null,
                standbyCover = standby,
            ),
        )
        assertEquals(
            null,
            com.voxmusic.app.ui.resolveDisplayCover(
                activeMusic = false,
                hasCurrentEntry = true,
                activeCover = null,
                standbyCover = standby,
            ),
        )
        // 当前歌曲封面加载完成后：正常展示当前歌曲封面
        assertEquals(
            clickedCover,
            com.voxmusic.app.ui.resolveDisplayCover(
                activeMusic = true,
                hasCurrentEntry = true,
                activeCover = clickedCover,
                standbyCover = standby,
            ),
        )
    }

    @Test
    fun detectNaturalTrackEndCatchesEofPauseAndWebAutoplayHijack() {
        val first = WebStreamingMusicPlayer.normalizeTrackTitle("因為你 所以我")
        val second = WebStreamingMusicPlayer.normalizeTrackTitle("突然好想你")
        val officialMv = WebStreamingMusicPlayer.normalizeTrackTitle("因為你 所以我 (Official MV)")

        // 曲末短暂 !playing 且未发 ended 时直接判定自然播完
        assertTrue(
            WebStreamingMusicPlayer.detectNaturalTrackEnd(
                snapEnded = false,
                snapPlaying = false,
                snapPositionMs = 285_600L,
                effectiveDurationMs = 286_000L,
                maxPosReachedMs = 285_600L,
                confirmedTitleNorm = first,
                expectedTitleNorm = first,
                incomingTitleNorm = first,
                inSeekHold = false,
                sinceUserSeekMs = 30_000L,
            ),
        )

        // YouTube Music / Spotify 网页端私自连播切到下一首：歌名变化触发交回应用队列切歌
        assertTrue(
            WebStreamingMusicPlayer.detectNaturalTrackEnd(
                snapEnded = false,
                snapPlaying = true,
                snapPositionMs = 12_000L,
                effectiveDurationMs = 858_000L,
                maxPosReachedMs = 285_000L,
                confirmedTitleNorm = first,
                expectedTitleNorm = first,
                incomingTitleNorm = second,
                inSeekHold = false,
                sinceUserSeekMs = 30_000L,
            ),
        )

        // 同一首歌仅带版本后缀时绝不误判
        assertEquals(
            false,
            WebStreamingMusicPlayer.detectNaturalTrackEnd(
                snapEnded = false,
                snapPlaying = true,
                snapPositionMs = 45_000L,
                effectiveDurationMs = 286_000L,
                maxPosReachedMs = 45_000L,
                confirmedTitleNorm = first,
                expectedTitleNorm = first,
                incomingTitleNorm = officialMv,
                inSeekHold = false,
                sinceUserSeekMs = 30_000L,
            ),
        )

        // 同曲目在 Spotify/网页端切换本地化版本后缀（如 Lament Collection Ver. -> Lament Collection English Ver.）不误切歌
        val jpVer = WebStreamingMusicPlayer.normalizeTrackTitle("Anemone - Lament Collection Ver.")
        val enVer = WebStreamingMusicPlayer.normalizeTrackTitle("Anemone - Lament Collection English Ver.")
        assertEquals(
            false,
            WebStreamingMusicPlayer.detectNaturalTrackEnd(
                snapEnded = false,
                snapPlaying = true,
                snapPositionMs = 5_200L,
                effectiveDurationMs = 200_813L,
                maxPosReachedMs = 5_200L,
                confirmedTitleNorm = jpVer,
                expectedTitleNorm = jpVer,
                incomingTitleNorm = enVer,
                inSeekHold = false,
                sinceUserSeekMs = 30_000L,
            ),
        )

        // 已由底层引擎按曲目 URI 精确核验（如 SpotifyAppRemote 同 track.uri）时，即便跨语种译名完全不同也绝不误切歌
        assertEquals(
            false,
            WebStreamingMusicPlayer.detectNaturalTrackEnd(
                snapEnded = false,
                snapPlaying = true,
                snapPositionMs = 5_200L,
                effectiveDurationMs = 200_813L,
                maxPosReachedMs = 5_200L,
                confirmedTitleNorm = WebStreamingMusicPlayer.normalizeTrackTitle("花の塔"),
                expectedTitleNorm = WebStreamingMusicPlayer.normalizeTrackTitle("花の塔"),
                incomingTitleNorm = WebStreamingMusicPlayer.normalizeTrackTitle("Tower of Flower"),
                inSeekHold = false,
                sinceUserSeekMs = 30_000L,
                trackIdentityVerified = true,
            ),
        )
    }

    @Test
    fun autoLyricsOnlySchedulesWhenPlayingWithSyncedLyricsAndNotSuppressed() {
        // 正常条件：歌曲页、手机/平板端、正在播放、有同步歌词、当前为黑胶、本首未锁定、无弹层/拖动 -> 允许自动切歌词
        assertTrue(
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        // 手动切回唱片后（本首锁定）-> 不再自动跳走
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = true,
                hasOverlayOrDragging = false,
            ),
        )
        // 暂停或纯音乐无同步歌词 -> 不自动切换
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = false,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = false,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        // 浏览发现/乐库、TV 遥控器、已在歌词态、弹层打开或拖动进度条 -> 不触发自动切换
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = true,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = true,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = true,
                suppressedForTrack = false,
                hasOverlayOrDragging = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldScheduleAutoLyrics(
                onBrowsePage = false,
                isTv = false,
                activeMusic = true,
                isPlaying = true,
                hasSyncedLyrics = true,
                showLyrics = false,
                suppressedForTrack = false,
                hasOverlayOrDragging = true,
            ),
        )
    }

    @Test
    fun ambientPaletteExtractsDarkAuroraWithinLuminanceBudget() {
        // 空像素数组按深/浅模式回退默认极光色板
        assertEquals(
            com.voxmusic.app.ui.AmbientPalettes.DefaultDark,
            com.voxmusic.app.ui.AmbientPalettes.extractFromPixels(IntArray(0), dark = true),
        )
        assertEquals(
            com.voxmusic.app.ui.AmbientPalettes.DefaultLight,
            com.voxmusic.app.ui.AmbientPalettes.extractFromPixels(IntArray(0), dark = false),
        )

        // 模拟高饱和暖红 + 深蓝 + 翡翠绿封面像素，验证深色与浅色模式下的极光明度与强调色对比度
        val pixels = IntArray(30) { i ->
            when {
                i < 12 -> 0xFFFF3B30.toInt()
                i < 22 -> 0xFF0A84FF.toInt()
                else -> 0xFF30D158.toInt()
            }
        }
        fun hslLightness(c: androidx.compose.ui.graphics.Color): Float {
            val mx = maxOf(c.red, c.green, c.blue)
            val mn = minOf(c.red, c.green, c.blue)
            return (mx + mn) / 2f
        }

        val darkPalette = com.voxmusic.app.ui.AmbientPalettes.extractFromPixels(pixels, dark = true)
        listOf(darkPalette.aurora1, darkPalette.aurora2, darkPalette.aurora3).forEach { c ->
            val l = hslLightness(c)
            assertTrue("Dark aurora lightness $l should stay in [0.14, 0.24]", l in 0.14f..0.24f)
        }
        val darkAccentL = hslLightness(darkPalette.accent)
        assertTrue("Dark accent lightness $darkAccentL should be clearly legible [0.60, 0.82]", darkAccentL in 0.60f..0.82f)

        val lightPalette = com.voxmusic.app.ui.AmbientPalettes.extractFromPixels(pixels, dark = false)
        listOf(lightPalette.aurora1, lightPalette.aurora2, lightPalette.aurora3).forEach { c ->
            val l = hslLightness(c)
            assertTrue("Light aurora lightness $l should stay in [0.80, 0.92]", l in 0.80f..0.92f)
        }
        val lightAccentL = hslLightness(lightPalette.accent)
        assertTrue("Light accent lightness $lightAccentL should be crisp on light canvas [0.34, 0.52]", lightAccentL in 0.34f..0.52f)
    }

    @Test
    fun stickyLyricsPreservesLyricsAcrossTrackChangeOnlyWhenPinnedByUser() {
        assertEquals(true, com.voxmusic.app.ui.resolveTrackChangeShowLyrics(lyricsPinnedByUser = true))
        assertEquals(false, com.voxmusic.app.ui.resolveTrackChangeShowLyrics(lyricsPinnedByUser = false))
    }

    @Test
    fun immersiveLyricsWeakensBottomControlsUnlessInteractingOrOnBrowseOrTv() {
        // 歌曲页展示歌词且无交互/唤醒时 -> 弱化下方播放控件
        assertEquals(
            true,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = false,
                isTv = false,
                showLyrics = true,
                hasActiveControlInteraction = false,
                temporarilyAwake = false,
            ),
        )
        // 黑胶唱片态不弱化下方播放控件
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = false,
                isTv = false,
                showLyrics = false,
                hasActiveControlInteraction = false,
                temporarilyAwake = false,
            ),
        )
        // 发现/乐库页、TV 模式、拖动进度条/打开菜单或点击控件短暂唤醒期内 -> 恢复完整清晰度
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = true,
                isTv = false,
                showLyrics = true,
                hasActiveControlInteraction = false,
                temporarilyAwake = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = false,
                isTv = true,
                showLyrics = true,
                hasActiveControlInteraction = false,
                temporarilyAwake = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = false,
                isTv = false,
                showLyrics = true,
                hasActiveControlInteraction = true,
                temporarilyAwake = false,
            ),
        )
        assertEquals(
            false,
            com.voxmusic.app.ui.shouldWeakenLyricsControls(
                onBrowsePage = false,
                isTv = false,
                showLyrics = true,
                hasActiveControlInteraction = false,
                temporarilyAwake = true,
            ),
        )
        assertEquals(1f, com.voxmusic.app.ui.resolveLyricsControlsAlpha(weakened = false, isDark = false), 1e-4f)
        assertEquals(1f, com.voxmusic.app.ui.resolveLyricsControlsAlpha(weakened = false, isDark = true), 1e-4f)
        assertTrue(com.voxmusic.app.ui.resolveLyricsControlsAlpha(weakened = true, isDark = false) in 0.30f..0.45f)
        assertTrue(com.voxmusic.app.ui.resolveLyricsControlsAlpha(weakened = true, isDark = true) in 0.30f..0.45f)
    }

    @Test
    fun sourceStatusDotUsesGreenForSpotifyRemoteAndBlueForWebLogin() {
        val remoteReady = com.voxmusic.app.music.SpotifyAppRemoteBridge.Status(
            clientId = "1234567890abcdef",
            remoteEnabled = true,
            spotifyAppInstalled = true,
        )
        val remoteFallbackToWeb = remoteReady.copy(
            activeForCurrentTrack = false,
            lastFallbackReason = "未连接官方客户端",
        )
        val webOnly = com.voxmusic.app.music.SpotifyAppRemoteBridge.Status()

        // 未登录不显示状态点
        assertNull(
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.SPOTIFY,
                loggedIn = false,
                spotifyRemoteStatus = remoteReady,
                isDark = false,
            ),
        )
        // Spotify 官方客户端联动 -> 绿色
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF16A34A),
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.SPOTIFY,
                loggedIn = true,
                spotifyRemoteStatus = remoteReady,
                isDark = false,
            ),
        )
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF22C55E),
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.SPOTIFY,
                loggedIn = true,
                spotifyRemoteStatus = remoteReady,
                isDark = true,
            ),
        )
        // Spotify 网页登录或联动回退网页 -> 蓝色
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF2563EB),
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.SPOTIFY,
                loggedIn = true,
                spotifyRemoteStatus = webOnly,
                isDark = false,
            ),
        )
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF38BDF8),
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.SPOTIFY,
                loggedIn = true,
                spotifyRemoteStatus = remoteFallbackToWeb,
                isDark = true,
            ),
        )
        // Apple Music / YouTube Music 网页登录 -> 蓝色
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF2563EB),
            com.voxmusic.app.ui.resolveSourceStatusDotColor(
                service = WebMusicService.APPLE_MUSIC,
                loggedIn = true,
                spotifyRemoteStatus = remoteReady,
                isDark = false,
            ),
        )
    }

    @Test
    fun lyricsLookupFallbackStripsRemixSuffixesAndMatchesPrimaryArtist() {
        assertEquals(
            "What's On Your Mind",
            com.voxmusic.app.music.MusicLookup.cleanTitleForFallback("What's On Your Mind (HF Remix 2)"),
        )
        assertEquals(
            "Thee Marloes",
            com.voxmusic.app.music.MusicLookup.primaryArtistForFallback("Thee Marloes & Hiroshi Fujiwara"),
        )
        val tags = com.voxmusic.app.music.TrackTags(
            title = "What's On Your Mind (HF Remix 2)",
            artist = "Thee Marloes & Hiroshi Fujiwara",
            durationMs = 217_000L,
        )
        val originalSynced = com.voxmusic.app.music.SongCandidate(
            source = com.voxmusic.app.music.MusicLookup.LRCLIB,
            id = "1",
            title = "What's On Your Mind",
            artist = "Thee Marloes",
            album = "Perak",
            durationMs = 157_000L,
            synced = true,
        )
        val wrongArtistSameTitle = com.voxmusic.app.music.SongCandidate(
            source = com.voxmusic.app.music.MusicLookup.NETEASE,
            id = "2",
            title = "What's On Your Mind",
            artist = "K Camp / Jacquees",
            album = "Kiss 5",
            durationMs = 217_000L,
            synced = true,
        )
        assertTrue(com.voxmusic.app.music.MusicLookup.score(originalSynced, tags) >= 3)
        assertTrue(com.voxmusic.app.music.MusicLookup.score(wrongArtistSameTitle, tags) < 3)

        // 歌手名被错拆成真实中文歌名（如「假贵族 - The Guilt」拆成 title="The Guilt", artist="假贵族"）时，二级容错可凭借真实歌名 + 时长精准命中
        val splitTags = com.voxmusic.app.music.TrackTags(
            title = "The Guilt",
            artist = "假贵族",
            durationMs = 220_000L,
        )
        val realNetease = com.voxmusic.app.music.SongCandidate(
            source = com.voxmusic.app.music.MusicLookup.NETEASE,
            id = "3365242576",
            title = "假贵族",
            artist = "门尼",
            album = "门尼Ⅲ：贵族",
            durationMs = 220_250L,
            synced = true,
        )
        assertTrue(com.voxmusic.app.music.MusicLookup.fallbackScore(realNetease, splitTags) >= 5)

        // 歌手名识别错误或中英文别名不一致时，精确歌名 + 4 秒内时长吻合可命中，时长差过大的同名异曲被拦截
        val aliasTags = com.voxmusic.app.music.TrackTags(title = "晴天", artist = "Jay Chou", durationMs = 269_000L)
        val aliasMatch = com.voxmusic.app.music.SongCandidate(
            source = com.voxmusic.app.music.MusicLookup.NETEASE,
            id = "186016",
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMs = 269_500L,
            synced = true,
        )
        val wrongDurationSameTitle = aliasMatch.copy(id = "999", artist = "其他歌手", durationMs = 240_000L)
        assertTrue(com.voxmusic.app.music.MusicLookup.fallbackScore(aliasMatch, aliasTags) >= 5)
        assertEquals(0, com.voxmusic.app.music.MusicLookup.fallbackScore(wrongDurationSameTitle, aliasTags))
    }

    @Test
    fun headlessResourceBlockerAndYoutubeDirectCircuitWork() {
        // 广告与字体域名应被后台隐形 WebView 拦截，音视频流域名必须放行
        assertTrue(WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.YOUTUBE_MUSIC, "https://googleads.g.doubleclick.net/pagead/id"))
        assertTrue(WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.YOUTUBE_MUSIC, "https://fonts.googleapis.com/css2?family=Roboto"))
        assertTrue(WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.YOUTUBE_MUSIC, "https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertEquals(false, WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.YOUTUBE_MUSIC, "https://rr4---sn-a5msen7s.googlevideo.com/videoplayback"))
        assertEquals(false, WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.APPLE_MUSIC, "https://play.music.apple.com/WebObjects/MZPlay.woa/wa/webPlayback"))
        assertEquals(false, WebStreamingMusic.shouldBlockHeadlessResource(WebMusicService.APPLE_MUSIC, "https://is1-ssl.mzstatic.com/image/thumb/cover.jpg"))

        // YouTube 直连熔断器：全部直连失败后 5 分钟内跳过探测，成功或重置后立即恢复
        com.voxmusic.app.music.YouTubeMusicApi.resetDirectStreamCircuit()
        assertEquals(false, com.voxmusic.app.music.YouTubeMusicApi.shouldSkipDirectStreamProbe(10_000L))
        com.voxmusic.app.music.YouTubeMusicApi.recordDirectStreamProbeOutcome(succeeded = false, nowMs = 10_000L)
        assertEquals(true, com.voxmusic.app.music.YouTubeMusicApi.shouldSkipDirectStreamProbe(60_000L))
        assertEquals(false, com.voxmusic.app.music.YouTubeMusicApi.shouldSkipDirectStreamProbe(320_000L))
        com.voxmusic.app.music.YouTubeMusicApi.recordDirectStreamProbeOutcome(succeeded = true, nowMs = 60_000L)
        assertEquals(false, com.voxmusic.app.music.YouTubeMusicApi.shouldSkipDirectStreamProbe(61_000L))
    }

    @Test
    fun trackMatchVerifierRejectsUnrelatedSpotifySearchFallbacksAndPreservesValidMatches() {
        fun track(id: String, title: String, artist: String, durationMs: Long = 0L) =
            com.voxmusic.app.media.CatalogItem(
                ratingKey = id,
                type = "track",
                title = title,
                grandparentTitle = artist,
                durationMs = durationMs,
            )

        // 1. 真机复现 3 例错播必须全部拒绝，避免短路跨音源兜底
        assertNull(
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_airen", "哀人", "門尼", 251_571L)),
                wantTitle = "可以刪了你的微信嗎",
                wantArtist = "王毅",
                wantDurationMs = 210_000L,
            ),
        )
        assertNull(
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_dj", "零度结冰（Dj阿豪 Electro Mix） - DJSrue版伴奏", "云音阁")),
                wantTitle = "次元破壁機 (feat. GZ_Beatz)",
                wantArtist = "吉丁Kiddin",
            ),
        )
        assertNull(
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_lil", "我很傻", "Lilmilk")),
                wantTitle = "關于我們",
                wantArtist = "1-SW吳迪 & Lil-JX",
            ),
        )
        // 同歌手但同语种不同歌名也必须拒绝
        assertNull(
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_other", "我想你", "王毅")),
                wantTitle = "可以刪了你的微信嗎",
                wantArtist = "王毅",
            ),
        )

        // 2. 真机实测正常曲目（含繁简、Live/feat 装饰、歌手别名包含、同歌手跨语种译名）必须准确命中
        assertEquals(
            "sp_party",
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_party", "Partyology", "短跑小说", 230_000L)),
                wantTitle = "派對學問",
                wantArtist = "短跑小說",
                wantDurationMs = 231_000L,
            )?.ratingKey,
        )
        assertEquals(
            "sp_daughters",
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_daughters", "老張的三个女儿", "梁文福")),
                wantTitle = "老張的三個女兒",
                wantArtist = "梁文福",
            )?.ratingKey,
        )
        assertEquals(
            "sp_lohan",
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_lohan", "狠角色", "羅漢Lohan")),
                wantTitle = "狠角色",
                wantArtist = "Lohan",
            )?.ratingKey,
        )
        assertEquals(
            "sp_zhuanghuo",
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("sp_zhuanghuo", "装货 - Live", "薛之謙 / 歐陽娜娜")),
                wantTitle = "裝貨 (Live)",
                wantArtist = "薛之謙 & 歐陽娜娜",
            )?.ratingKey,
        )
        // YouTube 歌词搬运视频（标题含歌手名与歌名、频道为搬运号）应可命中
        assertEquals(
            "yt_weixin",
            com.voxmusic.app.music.TrackMatchVerifier.selectBestCatalogTrack(
                candidates = listOf(track("yt_weixin", "王毅 - 可以刪了你的微信嗎 (動態歌詞)", "某歌词频道")),
                wantTitle = "可以刪了你的微信嗎",
                wantArtist = "王毅",
            )?.ratingKey,
        )

        // 3. SpotifyAppRemote 跨区 Track Relinking 核验：拦截冷启动残留错歌，放行同曲重链
        assertEquals(
            false,
            com.voxmusic.app.music.TrackMatchVerifier.isLikelyTrackRelink(
                expectedTitle = "可以刪了你的微信嗎",
                expectedArtist = "王毅",
                reportedTitle = "哀人",
                reportedArtist = "門尼",
            ),
        )
        assertEquals(
            true,
            com.voxmusic.app.music.TrackMatchVerifier.isLikelyTrackRelink(
                expectedTitle = "裝貨 (Live)",
                expectedArtist = "薛之謙 & 歐陽娜娜",
                reportedTitle = "装货 - Live",
                reportedArtist = "薛之謙 / 歐陽娜娜",
            ),
        )
        assertEquals(
            true,
            com.voxmusic.app.music.TrackMatchVerifier.isLikelyTrackRelink(
                expectedTitle = "派對學問",
                expectedArtist = "短跑小說",
                reportedTitle = "Partyology",
                reportedArtist = "短跑小说",
            ),
        )
    }

    @Test
    fun similarRadioInterleaveAndQueueTruncationAndAppleMusicBackdropWork() {
        // 1. 开启相似推荐时截断当前播放曲目之后的旧列表，保留已播与当前曲目不断流
        val oldQueue = List(6) { i -> MediaEntry("spotify://track/$i", "Song $i") }
        val truncated = MusicViewModel.truncateQueueAfterIndex(oldQueue, currentIndex = 2)
        assertEquals(listOf("spotify://track/0", "spotify://track/1", "spotify://track/2"), truncated.map { it.uri })
        assertEquals(oldQueue, MusicViewModel.truncateQueueAfterIndex(oldQueue, currentIndex = 5))

        // 2. 无限相似电台打散同歌手扎堆，避免连续播放同一位歌手的全部作品
        val rawCandidates = listOf(
            DiscoverItem(id = "1", title = "A1", artist = "于冬然"),
            DiscoverItem(id = "2", title = "A2", artist = "于冬然"),
            DiscoverItem(id = "3", title = "A3", artist = "于冬然"),
            DiscoverItem(id = "4", title = "B1", artist = "队长"),
            DiscoverItem(id = "5", title = "C1", artist = "颜人中"),
            DiscoverItem(id = "6", title = "D1", artist = "郑润泽"),
        )
        val interleaved = com.voxmusic.app.meta.MusicRecommendationEngine.interleaveArtistsForRadio(
            candidates = rawCandidates,
            seedArtist = "于冬然",
            limit = 5,
        )
        assertEquals(5, interleaved.size)
        // 第一首不应紧接同歌手，且相邻两首尽量不重歌手
        assertEquals("队长", interleaved[0].artist)
        for (i in 1 until interleaved.size) {
            if (interleaved[i].artist == interleaved[i - 1].artist) {
                throw AssertionError("Expected non-consecutive artists when alternatives exist: ${interleaved.map { it.artist }}")
            }
        }

        // 3. 流媒体缩略图自动升级高清封面供全出血沉浸封面展示
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music126/v4/ab/cd/300x300bb.jpg".replace("300x300bb", "1000x1000bb"),
            com.voxmusic.app.music.MusicFeatures.upgradeCoverUrlForHd(
                "https://is1-ssl.mzstatic.com/image/thumb/Music126/v4/ab/cd/300x300bb.jpg",
            ),
        )
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273abcdef123456",
            com.voxmusic.app.music.MusicFeatures.upgradeCoverUrlForHd(
                "https://i.scdn.co/image/ab67616d00001e02abcdef123456",
            ),
        )
        assertEquals(
            "https://p2.music.126.net/xyz/cover.jpg?param=800y800",
            com.voxmusic.app.music.MusicFeatures.upgradeCoverUrlForHd(
                "https://p2.music.126.net/xyz/cover.jpg?param=200y200",
            ),
        )

        // 4. Apple Music 流体模糊像素调优：纯白封面也会压回沉浸明度区间，保证白色歌词与控件清晰可读
        val brightPixels = IntArray(16 * 16) { idx -> if (idx % 2 == 0) 0xFFFFFFFF.toInt() else 0xFFFF3B30.toInt() }
        val blurred = com.voxmusic.app.ui.AmbientPalettes.blurAndTunePixels(brightPixels, 16, 16, radius = 3)
        assertEquals(256, blurred.size)
        val center = blurred[8 * 16 + 8]
        val cr = ((center ushr 16) and 0xFF) / 255f
        val cg = ((center ushr 8) and 0xFF) / 255f
        val cb = (center and 0xFF) / 255f
        val centerL = (maxOf(cr, cg, cb) + minOf(cr, cg, cb)) / 2f
        assertTrue("Expected fluid backdrop luminance in [0.12, 0.58], got $centerL", centerL in 0.12f..0.58f)

        // 5. 歌曲沉浸态与浅色浏览页的语义色板插值连续过渡
        val lightBrowse = com.voxmusic.app.ui.playerSurfaceTokens(isDark = false)
        val songTokens = com.voxmusic.app.ui.lerpPlayerSurfaceTokens(lightBrowse, com.voxmusic.app.ui.ImmersiveAppleMusicTokens, 1f)
        val browseOnly = com.voxmusic.app.ui.lerpPlayerSurfaceTokens(lightBrowse, com.voxmusic.app.ui.ImmersiveAppleMusicTokens, 0f)
        assertEquals(true, songTokens.isDark)
        assertEquals(androidx.compose.ui.graphics.Color.White, songTokens.inkPrimary)
        assertEquals(false, browseOnly.isDark)
    }
}
