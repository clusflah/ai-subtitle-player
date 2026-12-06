package com.aisub.player.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.aisub.player.AppSettings
import com.aisub.player.LibraryViewModel
import com.aisub.player.MusicDiscoverSource
import com.aisub.player.media.MediaEntry
import com.aisub.player.meta.DiscoverItem
import com.aisub.player.meta.DiscoverRepository
import com.aisub.player.meta.MusicDiscoverCharts
import com.aisub.player.meta.MusicDiscoverRepository
import com.aisub.player.remote.ItemMeta
import com.aisub.player.remote.RemoteItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TvScrollStabilityTest {

    private val frameBitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
    private val frameCanvas = Canvas(frameBitmap)

    private fun findAndroidComposeView(v: View): View? {
        if (v.javaClass.name.contains("AndroidComposeView")) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findAndroidComposeView(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun pumpFrame(activity: ComponentActivity, ms: Long = 16) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        activity.window.decorView.draw(frameCanvas)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun focusComposeForTv(
        controller: ActivityController<ComponentActivity>,
        activity: ComponentActivity,
        imm: InputModeManager,
    ) {
        controller.windowFocusChanged(true)
        repeat(4) { pumpFrame(activity, 16) }
        val acv = findAndroidComposeView(activity.window.decorView)
        assertNotNull("AndroidComposeView should exist", acv)
        imm.requestInputMode(InputMode.Keyboard)
        acv!!.requestFocus()
        repeat(3) { pumpFrame(activity, 16) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun tvAllScreens_rapidDpadScrollMenuAndModeSwitch_neverCrashes() {
        DiscoverRepository.resetSessionForTest(clearInMemoryData = true)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        File(activity.filesDir, "force_tv").writeText("1")

        // 1. 预置含重复 ID 条目的影视推荐页多行榜单数据
        val settings = AppSettings(doubanEnabled = false, musicDiscoverSource = MusicDiscoverSource.NETEASE)
        DiscoverRepository.loadHomeSectionsInternal(
            settings = settings,
            forceRefresh = true,
            storageDir = activity.filesDir,
            chartFetcher = { chart, _ ->
                (1..16).map { idx ->
                    DiscoverItem(
                        id = "douban:${chart.id}_${if (idx == 4) 3 else idx}",
                        kind = chart.kind,
                        title = "${chart.title} 影片 $idx",
                        year = 2024,
                        rating = 8.5,
                        ratingLabel = "豆瓣",
                        ongoing = idx % 2 == 0,
                    )
                }
            },
        )

        // 2. 预置音乐推荐页多行榜单数据
        val chartsJson = JSONObject()
        for (chart in MusicDiscoverCharts.homeCharts) {
            val arr = JSONArray()
            for (idx in 1..14) {
                arr.put(
                    DiscoverRepository.encodeItemJson(
                        DiscoverItem(
                            id = "music:${chart.id}:$idx",
                            kind = "music",
                            title = "${chart.title} 单曲 $idx",
                            artist = "歌手 $idx",
                            album = "专辑 $idx",
                            durationMs = 210_000L,
                        ),
                    ),
                )
            }
            chartsJson.put("NETEASE:${chart.id}", arr)
        }
        File(activity.filesDir, "discover_music_cache_v3.json").writeText(
            JSONObject().put("version", 1).put("charts", chartsJson).toString(),
            Charsets.UTF_8,
        )
        MusicDiscoverRepository.consumeFirstVisitAutoRefresh(MusicDiscoverSource.NETEASE)

        // 3. 构造网盘目录混合列表数据（含故意注入的重复目录与文件 path）
        val rawCloudItems = buildList {
            for (i in 1..25) {
                add(RemoteItem("剧集目录 $i", "/dir_$i", isDir = true, meta = ItemMeta(title = "剧集 $i", year = 2024, rating = 8.8, badge = "12")))
            }
            add(RemoteItem("剧集目录 3 重复", "/dir_3", isDir = true))
            for (i in 1..45) {
                add(
                    RemoteItem(
                        name = "Episode.S01E%02d.1080p.mkv".format(i),
                        path = "/vid_$i.mkv",
                        isDir = false,
                        size = 1_200_000_000L,
                        playUrl = "http://127.0.0.1:9/vid_$i.mkv",
                        meta = ItemMeta(title = "第 $i 集", year = 2024, rating = 8.6),
                    ),
                )
            }
            add(RemoteItem("Episode.S01E05.dup.mkv", "/vid_5.mkv", isDir = false, size = 100L, playUrl = "http://127.0.0.1:9/vid_5.mkv"))
            for (i in 1..15) {
                add(RemoteItem("Sub_$i.srt", "/sub_$i.srt", isDir = false, size = 32_000L, playUrl = "http://127.0.0.1:9/sub_$i.srt"))
            }
        }

        val lib = ViewModelProvider(activity)[LibraryViewModel::class.java]
        val discoverListState = LazyListState()
        val musicListState = LazyListState()
        val cloudListState = LazyListState()
        // 0 = 影视推荐页, 1 = 音乐推荐页, 2 = 网盘内容列表, 3 = 网盘海报墙网格
        var screenMode by mutableIntStateOf(0)
        var secondaryTriggered = 0
        var fm: FocusManager? = null
        var imm: InputModeManager? = null
        var tvDetected = false

        activity.setContent {
            fm = LocalFocusManager.current
            imm = LocalInputModeManager.current
            ProvideScreenClass {
                tvDetected = LocalTv.current
                AppTheme(liquidGlass = true) {
                    Box(Modifier.fillMaxSize()) {
                        when (screenMode) {
                            0 -> DiscoverTab(
                                settings = settings,
                                lib = lib,
                                listState = discoverListState,
                                searchExpanded = false,
                                onSearchExpandedChange = {},
                                onOpenDetail = {},
                                onOpenChart = {},
                                onOpenTelegramSearch = {},
                                onOpenWeb = {},
                                onOpenMagnet = {},
                                onOpenAiRecommend = {},
                            )
                            1 -> MusicDiscoverTab(
                                settings = settings,
                                lib = lib,
                                listState = musicListState,
                                searchExpanded = false,
                                onSearchExpandedChange = {},
                                play = { _, _ -> },
                                onOpenDetail = {},
                                onOpenDetailWithQueue = { _, _, _ -> },
                                onOpenChart = {},
                                onOpenPlayWeb = {},
                                onOpenMusicLibrary = {},
                                onOpenAiRecommend = {},
                                onOpenSongRecognize = {},
                            )
                            2 -> DetailScaffold("网盘目录", onBack = {}) {
                                val shown = (rawCloudItems.filter { it.isDir } + rawCloudItems.filter { !it.isDir && it.playUrl != null })
                                    .distinctBy { (if (it.isDir) "d:" else "f:") + it.path }
                                LazyColumn(state = cloudListState, contentPadding = PaddingValues(vertical = 8.dp)) {
                                    items(shown, key = { (if (it.isDir) "d:" else "f:") + it.path }) { item ->
                                        val menu = listOf(MenuAction("重命名") {}, MenuAction("删除") {})
                                        when {
                                            item.isDir -> FolderRow(item.name, menu = menu) {}
                                            MediaEntry.isMediaName(item.name) -> MediaRow(item.toMediaEntry(), menu, onLongClick = { secondaryTriggered++ }) {}
                                            else -> ListRow(title = item.name, onSecondaryClick = { secondaryTriggered++ }, onClick = {})
                                        }
                                    }
                                }
                            }
                            else -> DetailScaffold("网盘海报墙", onBack = {}) {
                                PosterWall(
                                    items = rawCloudItems,
                                    settings = settings,
                                    menu = { listOf(MenuAction("详情") {}, MenuAction("删除") {}) },
                                    onClick = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        // 阶段一：影视推荐页高速方向键滚动（含横向海报行切换与纵向回滚）
        focusComposeForTv(controller, activity, imm!!)
        assertTrue("TV mode should be active", tvDetected)
        repeat(18) { step ->
            fm!!.moveFocus(FocusDirection.Down)
            pumpFrame(activity, 24)
            if (step % 3 == 0) {
                repeat(4) { fm!!.moveFocus(FocusDirection.Right); pumpFrame(activity, 16) }
                repeat(2) { fm!!.moveFocus(FocusDirection.Left); pumpFrame(activity, 16) }
            }
        }
        repeat(15) { pumpFrame(activity, 16) }
        assertTrue(
            "DiscoverTab should scroll down via TV D-pad, got ${discoverListState.firstVisibleItemIndex}",
            discoverListState.firstVisibleItemIndex > 0,
        )
        repeat(15) { fm!!.moveFocus(FocusDirection.Up); pumpFrame(activity, 20) }

        // 阶段二：切换至音乐推荐页高速方向键滚动（验证首卡一键连播按钮不造成嵌套焦点死锁）
        screenMode = 1
        focusComposeForTv(controller, activity, imm!!)
        repeat(20) { step ->
            fm!!.moveFocus(FocusDirection.Down)
            pumpFrame(activity, 24)
            if (step % 2 == 0) {
                repeat(3) { fm!!.moveFocus(FocusDirection.Right); pumpFrame(activity, 16) }
            }
        }
        repeat(15) { pumpFrame(activity, 16) }
        assertTrue(
            "MusicDiscoverTab should scroll down via TV D-pad, got ${musicListState.firstVisibleItemIndex}",
            musicListState.firstVisibleItemIndex > 0,
        )

        // 阶段三：切换至网盘内容列表连续按 80 次下方向键滚动到底部（验证内嵌 OverflowMenu 不抢焦且不闪退）
        screenMode = 2
        focusComposeForTv(controller, activity, imm!!)
        repeat(80) {
            fm!!.moveFocus(FocusDirection.Down)
            pumpFrame(activity, 24)
        }
        repeat(25) { pumpFrame(activity, 16) }
        assertTrue(
            "RemoteFolder list should scroll deep into items, got ${cloudListState.firstVisibleItemIndex}",
            cloudListState.firstVisibleItemIndex >= 40,
        )

        // 验证遥控器右键可触发列表项次级操作（菜单呼出回调）
        val now = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
        activity.dispatchKeyEvent(KeyEvent(now, now + 8, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
        repeat(4) { pumpFrame(activity, 16) }
        assertEquals("DPAD_RIGHT on list row should trigger secondary action", 1, secondaryTriggered)

        // 阶段四：切换至网盘海报墙网格连续滚动
        screenMode = 3
        focusComposeForTv(controller, activity, imm!!)
        repeat(30) { step ->
            fm!!.moveFocus(FocusDirection.Down)
            pumpFrame(activity, 24)
            if (step % 4 == 0) {
                fm!!.moveFocus(FocusDirection.Right)
                pumpFrame(activity, 16)
            }
        }
        repeat(15) { pumpFrame(activity, 16) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        controller.pause().stop().destroy()
    }

    @Test
    fun parsersAndDiskImageDecode_deduplicateAndDownsampleSafely() {
        val doubanJson = """
            {
              "subject_collection_items": [
                {"id": "1001", "title": "测试剧集A", "type": "tv"},
                {"id": "1001", "title": "测试剧集A 重复条目", "type": "tv"},
                {"id": "1002", "title": "测试剧集B", "type": "tv"}
              ]
            }
        """.trimIndent()
        val parsedDouban = DiscoverRepository.parseDoubanCollectionJson(doubanJson, "tv")
        assertEquals(listOf("douban:1001", "douban:1002"), parsedDouban.map { it.id })

        val tmdbJson = """
            {
              "results": [
                {"id": 42, "media_type": "movie", "title": "测试电影X"},
                {"id": 42, "media_type": "movie", "title": "测试电影X 重复"},
                {"id": 43, "media_type": "movie", "title": "测试电影Y"}
              ]
            }
        """.trimIndent()
        val parsedTmdb = DiscoverRepository.parseTmdbListJson(tmdbJson, "movie", "https://image.tmdb.org/t/p")
        assertEquals(listOf("tmdb:movie:42", "tmdb:movie:43"), parsedTmdb.map { it.id })

        val tmpFile = File.createTempFile("large_poster_test_", ".jpg")
        try {
            val largeBmp = Bitmap.createBitmap(1200, 1800, Bitmap.Config.ARGB_8888)
            largeBmp.eraseColor(AndroidColor.rgb(40, 90, 160))
            tmpFile.outputStream().use { out -> largeBmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            largeBmp.recycle()

            val decoded = ImageLoader.decodeFile(tmpFile, maxSize = 380)
            assertNotNull("Decoded bitmap from disk file should not be null", decoded)
            assertTrue(
                "Decoded bitmap longest edge (${maxOf(decoded!!.width, decoded.height)}) should be downsampled",
                maxOf(decoded.width, decoded.height) <= 900,
            )
        } finally {
            tmpFile.delete()
        }
    }
}
