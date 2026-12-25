package com.aisub.player.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Build
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import com.aisub.player.asr.AsrLanguages
import com.aisub.player.asrLanguageWarning
import com.aisub.player.asrProblem
import com.aisub.player.AsrEngine
import com.aisub.player.PLAYBACK_ERROR_DETAIL
import com.aisub.player.media.Bookmark
import io.github.peerless2012.ass.media.kt.withAssSupport
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.focusable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.aisub.player.AppSettings
import com.aisub.player.MainViewModel
import com.aisub.player.Task
import com.aisub.player.UiState
import com.aisub.player.live.CatchupUrl
import com.aisub.player.live.EpgProgram
import com.aisub.player.live.EpgRepository
import com.aisub.player.live.EpgStatus
import com.aisub.player.live.LiveChannel
import com.aisub.player.media.MediaEntry
import com.aisub.player.media.formatDuration
import com.aisub.player.subtitle.Cue
import com.aisub.player.subtitle.EmbeddedTrackInfo
import com.aisub.player.subtitle.QuickSubtitle
import com.aisub.player.subtitle.QuickSubtitles
import com.aisub.player.subtitle.Pinyin
import com.aisub.player.subtitle.SrtMode
import com.aisub.player.subtitle.cueAt
import com.aisub.player.translate.ChineseScript
import com.aisub.player.translate.LanguageCheck
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val PlayerColors = darkColorScheme(
    primary = Orange,
    onPrimary = Color.Black,
    background = Color.Black,
    secondaryContainer = Color(0x66F28C00),
    onSecondaryContainer = Color.White,
    surface = Color(0xFF111111),
    surfaceContainerLow = Color(0xFF111111),
    surfaceContainer = Color(0xFF161616),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF222222),
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFB0B0B0),
    outlineVariant = Color(0xFF333333),
)

private enum class DragMode { NONE, SEEK, BRIGHTNESS, VOLUME }

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)
private val RESIZE_MODES = listOf(
    AspectRatioFrameLayout.RESIZE_MODE_FIT to "适应屏幕",
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "裁剪填满",
    AspectRatioFrameLayout.RESIZE_MODE_FILL to "拉伸",
)

/** 播放页里弹出的对话框。 */
private enum class PlayerDialog { SPEED, SLEEP, GOTO, DELAY, INFO, EXPORT, SAVE_PLAYLIST, ERROR, ASR_LANGUAGE, TRANSLATE_MODEL, EQUALIZER, KERNEL }

/** 画中画状态，由 MainActivity 更新。 */
object PipState {
    var inPip by mutableStateOf(false)
}

/**
 * 全屏黑底播放页（仿 VLC）：顶部标题，底部进度条与五个按钮
 * （字幕/音轨、AI 字幕、上一集、播放、下一集、旋转/倍速、更多），锁定按钮在画面右侧，画面比例在“更多”第一排。AI 字幕功能收在"字幕/音轨"面板里。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    lib: com.aisub.player.LibraryViewModel? = null,
) {
    MaterialTheme(colorScheme = PlayerColors, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        TvRipple { PlayerContent(vm, onBack, onOpenSettings, lib) }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerContent(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    lib: com.aisub.player.LibraryViewModel? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val libState = lib?.state?.collectAsStateWithLifecycle()?.value
    val currentServer = remember(state.current?.uri, libState?.servers) {
        val servers = libState?.servers.orEmpty()
        com.aisub.player.remote.ServerAuth.serverIdForMediaUri(state.current?.uri, servers)
            ?.let { id -> servers.firstOrNull { it.id == id } }
    }
    var reauthServer by remember { mutableStateOf<com.aisub.player.remote.Server?>(null) }
    // 播放内核可在默认、MPV 与 VLC 之间实时切换
    val player by vm.playerFlow.collectAsStateWithLifecycle()
    val activeKernel = remember(player) { vm.activeKernel }
    val context = LocalContext.current
    val activity = context as? Activity
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isDesktopFullscreen = com.aisub.player.desktop.DesktopWindowController.isFullscreen

    // ---- 播放状态轮询 ----
    var positionMs by remember { mutableLongStateOf(0L) }
    var seekHoldPosMs by remember(player) { mutableLongStateOf(-1L) }
    var seekHoldUntilMs by remember(player) { mutableLongStateOf(0L) }
    fun performSeek(targetMs: Long) {
        val dur = player.duration.takeIf { it > 0 }
        val clamped = targetMs.coerceIn(0L, dur ?: Long.MAX_VALUE)
        player.seekTo(clamped)
        positionMs = clamped
        seekHoldPosMs = clamped
        seekHoldUntilMs = System.currentTimeMillis() + 550L
    }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    // 按钮图标跟随"想要播放"，缓冲时也显示暂停，避免看起来像没反应
    var wantsPlay by remember { mutableStateOf(player.playWhenReady) }
    var buffering by remember { mutableStateOf(false) }
    var bufferSpeedText by remember { mutableStateOf("") }
    var lastSpeedSampleMs by remember { mutableLongStateOf(0L) }
    var bufferingStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            val rawPos = player.currentPosition
            val nowMs = System.currentTimeMillis()
            if (seekHoldPosMs >= 0L && nowMs < seekHoldUntilMs && kotlin.math.abs(rawPos - seekHoldPosMs) > 1_500L) {
                positionMs = seekHoldPosMs
            } else {
                if (seekHoldPosMs >= 0L) seekHoldPosMs = -1L
                positionMs = rawPos
            }
            isPlaying = player.isPlaying
            wantsPlay = player.playWhenReady && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
            val isBuf = player.playbackState == Player.STATE_BUFFERING
            buffering = isBuf
            if (isBuf) {
                val now = System.currentTimeMillis()
                if (bufferingStartedAtMs == 0L) bufferingStartedAtMs = now
                if (bufferSpeedText.isEmpty() || now - lastSpeedSampleMs >= 250L) {
                    lastSpeedSampleMs = now
                    val curUri = state.current?.uri.orEmpty()
                    val isLocal = curUri.isEmpty() ||
                        curUri.startsWith("file://", ignoreCase = true) ||
                        curUri.startsWith("content://", ignoreCase = true) ||
                        curUri.startsWith("\\") ||
                        (curUri.length >= 2 && curUri[1] == ':')
                    bufferSpeedText = if (isLocal) {
                        ""
                    } else {
                        val bps = com.aisub.player.desktop.DesktopPlayerEngine.currentDownloadSpeedBytesPerSec(now)
                        if (bps <= 0L && now - bufferingStartedAtMs < 650L) {
                            ""
                        } else {
                            com.aisub.player.desktop.DesktopPlayerEngine.formatNetworkSpeed(bps)
                        }
                    }
                }
            } else {
                bufferingStartedAtMs = 0L
                if (bufferSpeedText.isNotEmpty()) {
                    bufferSpeedText = ""
                    lastSpeedSampleMs = 0L
                }
            }
            vm.checkAbLoop(positionMs)
            vm.extras.checkSkip(positionMs)
            delay(50)
        }
    }
    // 字幕时间轴上的"现在"：普通视频就是播放位置；直播实时字幕换算到直播流自己的时间线上（见 LiveTimeline）
    val subtitleNow = vm.subtitleTime(positionMs)
    val effectiveDelayMs = state.effectiveSubtitleDelayMs
    val current = state.cues.cueAt(subtitleNow - effectiveDelayMs)
    val embeddedCue by com.aisub.player.desktop.DesktopPlayerEngine.currentEmbeddedSubtitleCue
    LaunchedEffect(player, effectiveDelayMs) {
        (player as? com.aisub.player.desktop.DesktopExoPlayer)?.setSubtitleDelayMs(effectiveDelayMs)
        (player as? com.aisub.player.media.MpvPlayer)?.setSubtitleDelayMs(effectiveDelayMs)
        (player as? com.aisub.player.media.VlcPlayer)?.setSubtitleDelayMs(effectiveDelayMs)
    }

    // 同步应用内字幕活跃状态，供桌面全局悬浮字幕感知并自动避让双重叠加
    val inAppSubActive = isPlaying && state.settings.showAiSubtitles &&
        (state.transcribing || state.cues.isNotEmpty() || state.liveCaptions)
    DisposableEffect(inAppSubActive) {
        com.aisub.player.desktop.DesktopPlayerEngine.inAppSubtitlesActive = inAppSubActive
        onDispose {
            com.aisub.player.desktop.DesktopPlayerEngine.inAppSubtitlesActive = false
        }
    }

    // ---- 播放视频时不自动锁屏；暂停、播完、听音乐时按系统设置熄屏 ----
    val view = androidx.compose.ui.platform.LocalView.current
    val keepScreenOn = wantsPlay && state.current?.isVideo == true
    DisposableEffect(view, keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // ---- 横屏隐藏系统栏；离开页面恢复方向、系统栏、亮度 ----
    DisposableEffect(landscape) {
        activity?.window?.let { w ->
            val insets = WindowCompat.getInsetsController(w, w.decorView)
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (landscape) insets.hide(WindowInsetsCompat.Type.systemBars()) else insets.show(WindowInsetsCompat.Type.systemBars())
            insets.isAppearanceLightStatusBars = false
        }
        onDispose {}
    }
    DisposableEffect(Unit) {
        onDispose {
            com.aisub.player.desktop.DesktopWindowController.setFullscreen(false)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { w ->
                val insets = WindowCompat.getInsetsController(w, w.decorView)
                insets.show(WindowInsetsCompat.Type.systemBars())
                insets.isAppearanceLightStatusBars = true
                w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }

    // ---- 界面状态 ----
    var controls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var interactions by remember { mutableIntStateOf(0) }
    var sliderAdjusting by remember { mutableStateOf(false) }
    var lastManualHideMs by remember { mutableLongStateOf(0L) }
    var resizeIndex by remember { mutableIntStateOf(0) }
    /** 画面在播放区域里的下沿和播放区域的高度（像素）；竖屏放横视频时下面有一大块黑边，字幕放到画面正下方 */
    var videoBottomPx by remember { mutableIntStateOf(0) }
    var viewHeightPx by remember { mutableIntStateOf(0) }
    var indicator by remember { mutableStateOf<Pair<ImageVector?, String>?>(null) }
    var speed by remember { mutableFloatStateOf(player.playbackParameters.speed) }
    var audioOnly by remember { mutableStateOf(false) }
    var showTracks by remember { mutableStateOf(false) }
    // 打开的是 AI 字幕面板还是字幕与音轨面板
    var tracksAi by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showCues by remember { mutableStateOf(false) }
    var subtitleTab by remember { mutableStateOf(SubtitleSheetTab.TRANSCRIPT) }
    var subtitleQuery by remember { mutableStateOf("") }
    var showOnline by remember { mutableStateOf(false) }
    var showRoles by remember { mutableStateOf(false) }
    var showNav by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showSkip by remember { mutableStateOf(false) }
    var showStyle by remember { mutableStateOf(false) }
    var showSyncDiag by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<PlayerDialog?>(null) }
    /** 正在标记的跳过区间起点 */
    var markStart by remember { mutableStateOf<Long?>(null) }
    /** 手势横滑拖动进度时的目标位置，用于显示预览图 */
    var gesturePreview by remember { mutableStateOf<Long?>(null) }
    var renaming by remember { mutableStateOf<Bookmark?>(null) }
    /** 字幕列表里正在编辑的一句 */
    var editing by remember { mutableStateOf<Cue?>(null) }
    var showChannels by remember { mutableStateOf(false) }
    /** 直播面板当前标签：0 = 分类，1 = 频道，2 = 节目 */
    var channelSheetTab by remember { mutableIntStateOf(2) }
    val isLive = state.current?.isLive == true
    val recordState by com.aisub.player.live.LiveRecorder.state.collectAsStateWithLifecycle()
    LaunchedEffect(recordState.lastSavedMessage, recordState.error) {
        recordState.lastSavedMessage?.let { msg ->
            indicator = AppIcons.Download to msg
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            com.aisub.player.live.LiveRecorder.clearMessage()
        }
        recordState.error?.let { err ->
            indicator = AppIcons.Info to err
            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            com.aisub.player.live.LiveRecorder.clearMessage()
        }
    }
    val epgVer = EpgRepository.version
    var epgNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isLive) {
        while (isLive) {
            epgNowMs = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    LaunchedEffect(isLive, state.current?.uri) {
        val cur = state.current
        if (isLive && cur != null) {
            EpgRepository.ensureChannel(EpgRepository.channelOf(cur))
        }
    }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    val extras by vm.extras.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { vm.extras.events.collect { indicator = null to it } }
    LaunchedEffect(gesturePreview) { gesturePreview?.let(vm.extras::requestThumbnail) ?: vm.extras.clearThumbnail() }

    LaunchedEffect(controls, interactions, isPlaying, showMore, showTracks, sliderAdjusting) {
        if (controls && isPlaying && !showMore && !showTracks && !sliderAdjusting) {
            delay(3500)
            controls = false
        }
    }
    LaunchedEffect(indicator) {
        if (indicator != null) {
            delay(1000)
            indicator = null
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        if (uri != null) vm.exportSrt(uri, pendingExport)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSubtitles(uri)
    }

    // ---- 音乐：封面和歌词 ----
    val music by vm.music.state.collectAsStateWithLifecycle()
    val isMusic = music.tags != null && !isLive
    /** 整页换成音乐播放界面（推荐 / 歌曲 / 歌词） */
    val musicMode = isMusic && !audioOnly && state.playbackError == null
    var addingToPlaylist by remember { mutableStateOf(false) }
    /** 正在搜索：true 为封面，false 为歌词 */
    var musicSearch by remember { mutableStateOf<Boolean?>(null) }
    var editingSong by remember { mutableStateOf(false) }

    // ---- AI 字幕：本地模型还没下载时先确认（约 160MB 起） ----
    var confirmDownload by remember { mutableStateOf<com.aisub.player.asr.LocalModel?>(null) }
    var confirmTranslate by remember { mutableStateOf(false) }
    // 第一次生成字幕时顺便请求通知权限，进度显示在通知栏（不给也照常识别）
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val startGenerate: (Boolean) -> Unit = { alsoTranslate ->
        if (Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        val model = vm.modelToDownload()
        confirmTranslate = alsoTranslate
        if (model != null) confirmDownload = model else vm.generateSubtitles(alsoTranslate)
    }
    /** 选完语言后是否同时翻译：播放页的「生成字幕」按钮要翻译，菜单里的语音识别不翻译 */
    var generateTranslate by remember { mutableStateOf(false) }
    /** 选好翻译模型后要做的事（翻译、识别后翻译、重新翻译） */
    var afterModel by remember { mutableStateOf<(() -> Unit)?>(null) }
    var modelDialogTitle by remember { mutableStateOf("") }
    fun chooseModel(title: String, then: () -> Unit) {
        modelDialogTitle = title
        afterModel = then
        dialog = PlayerDialog.TRANSLATE_MODEL
    }
    /** 本视频不再显示「生成字幕」提示 */
    var aiChipDismissed by remember(state.current?.uri) { mutableStateOf(false) }
    /** 视频自带的字幕轨（不在 state.cues 里，由播放器直接渲染） */
    var embeddedTracks by remember(player, state.current?.uri) { mutableStateOf(emptyList<EmbeddedTrackInfo>()) }
    var sawLiveTextCues by remember(player, state.current?.uri) { mutableStateOf(false) }
    DisposableEffect(player, isLive, sawLiveTextCues) {
        val p = player
        fun update(tracks: androidx.media3.common.Tracks) {
            embeddedTracks = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g ->
                (0 until g.length).mapNotNull { i ->
                    val f = g.getTrackFormat(i)
                    if (isLive && !sawLiveTextCues && isPhantomLiveCeaTrack(f)) null
                    else EmbeddedTrackInfo(f.language, f.label, (f.codecs ?: f.sampleMimeType) in IMAGE_SUBTITLE_TYPES)
                }
            }
        }
        update(p.currentTracks)
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = update(tracks)
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                if (isLive && !sawLiveTextCues && cueGroup.cues.any { !it.text.isNullOrBlank() }) {
                    sawLiveTextCues = true
                }
            }
        }
        p.addListener(listener)
        onDispose { p.removeListener(listener) }
    }
    val lyricsImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { indicator = null to (if (vm.music.importLyrics(uri)) "已导入歌词" else "无法读取这个歌词文件") }
    }

    // ---- 第一次播放视频 / 音乐时说明操作（各显示一次；电视上说明遥控器按键） ----
    val tv = LocalTv.current
    val tipsKey = when {
        isMusic -> "tips.music"
        state.current?.isVideo == true && !isLive -> if (tv) "tips.tv" else "tips.video"
        else -> null
    }
    val tipsPrefs = remember { context.getSharedPreferences("app", Context.MODE_PRIVATE) }
    var tipsShown by remember(tipsKey) { mutableStateOf(tipsKey == null || tipsPrefs.getBoolean(tipsKey, false)) }
    val dismissTips = { tipsShown = true; tipsKey?.let { tipsPrefs.edit().putBoolean(it, true).apply() } }

    // ---- 电视遥控器：控制栏隐藏时画面本身拿着焦点，左右快退快进、确认键暂停 / 播放、上下呼出控制栏、菜单键打开字幕设置；
    //      控制栏出来时焦点在播放键上，方向键在按钮之间移动 ----
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }
    val problemShown = state.playbackError != null || state.videoProblem != null
    var rootFocused by remember { mutableStateOf(false) }
    var backConsumed by remember { mutableStateOf(false) }
    // 控制栏、更多菜单开合时把焦点放到看得见的地方，不留在隐藏的按钮上；音乐界面用默认的焦点移动
    LaunchedEffect(tv, controls, locked, showMore, musicMode, problemShown) {
        if (musicMode) return@LaunchedEffect
        withFrameNanos { }
        runCatching {
            if (!tv) {
                rootFocus.requestFocus()
            } else {
                when {
                    showMore -> moreFocus.requestFocus()
                    problemShown -> errorFocus.requestFocus()
                    controls && !locked -> playFocus.requestFocus()
                    else -> rootFocus.requestFocus()
                }
            }
        }
    }
    val anySheetOpen = dialog != null || renaming != null || editing != null ||
        showOnline || showStyle || showRoles || showMore || showTracks || showCues || showNav || showBookmarks || showSkip || showChannels
    // 全屏状态下按 Esc 先退出全屏，再按一次才返回上一页；弹窗/更多菜单打开或锁屏时优先级更高
    BackHandler(enabled = isDesktopFullscreen && !locked && !anySheetOpen) {
        com.aisub.player.desktop.DesktopWindowController.setFullscreen(false)
        indicator = AppIcons.FullscreenExit to "已退出全屏"
    }
    // 更多菜单打开时按 Esc 先收起更多菜单，不直接退出播放页
    BackHandler(enabled = showMore) { showMore = false }
    BackHandler(enabled = locked) { indicator = AppIcons.Lock to "已锁定，点右侧锁图标解锁" }
    // 返回键先收起控制栏，再按一次才退出播放页
    BackHandler(enabled = tv && controls && !locked && !showMore && !musicMode) { controls = false }
    val seekBy: (Long) -> Unit = { delta ->
        val duration = player.duration.takeIf { it > 0 }
        if (!isLive || (!player.isCurrentMediaItemLive && duration != null) || (player.isCurrentMediaItemSeekable && duration != null)) {
            val target = (player.currentPosition + delta).coerceIn(0L, duration ?: Long.MAX_VALUE)
            performSeek(target)
            indicator = (if (delta > 0) AppIcons.FastForward else AppIcons.FastRewind) to
                "${formatClock(target)} / ${formatClock(duration ?: 0L)}"
        }
    }
    /** 长按方向键时越跳越远：10 秒起，最多一次 60 秒 */
    fun seekStep(e: KeyEvent) = (10_000L * (1 + android.view.KeyEvent.fromNative(e.nativeKeyEvent).repeatCount / 5)).coerceAtMost(60_000L)
    val onDesktopKey: (KeyEvent) -> Boolean = desktopHandler@{ e ->
        if (tv || musicMode || anySheetOpen) return@desktopHandler false
        val down = e.type == KeyEventType.KeyDown
        val native = android.view.KeyEvent.fromNative(e.nativeKeyEvent)
        val code = native.keyCode
        if (!down) return@desktopHandler false
        if (e.key == Key.F) {
            if (native.repeatCount == 0 && !locked) {
                val nowFull = com.aisub.player.desktop.DesktopWindowController.toggleFullscreen()
                indicator = (if (nowFull) AppIcons.Fullscreen else AppIcons.FullscreenExit) to (if (nowFull) "已进入全屏" else "已退出全屏")
                interactions++
            }
            return@desktopHandler true
        }
        interactions++
        when (code) {
            android.view.KeyEvent.KEYCODE_SPACE -> {
                if (native.repeatCount == 0 && !locked) {
                    vm.togglePlay()
                    indicator = (if (wantsPlay) AppIcons.Pause else AppIcons.PlayArrow) to (if (wantsPlay) "已暂停" else "播放")
                }
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!locked) seekBy(if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) seekStep(e) else -seekStep(e))
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!locked) {
                    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val curVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val step = (maxVol / 20).coerceAtLeast(1)
                    val nextVol = (curVol + if (code == android.view.KeyEvent.KEYCODE_DPAD_UP) step else -step).coerceIn(0, maxVol)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                    indicator = AppIcons.Volume to "音量 ${nextVol * 100 / maxVol}%"
                }
                true
            }
            android.view.KeyEvent.KEYCODE_LEFT_BRACKET, android.view.KeyEvent.KEYCODE_RIGHT_BRACKET -> {
                if (!locked) {
                    val step = if (e.isShiftPressed) 500L else 100L
                    val delta = if (code == android.view.KeyEvent.KEYCODE_RIGHT_BRACKET) step else -step
                    val next = state.subtitleDelayMs + delta
                    vm.setSubtitleDelay(next)
                    indicator = AppIcons.Subtitles to (if (next == 0L) "字幕延迟 0.0 秒" else "字幕延迟 %+.1f 秒".format(next / 1000f))
                }
                true
            }
            android.view.KeyEvent.KEYCODE_BACK -> {
                if (isDesktopFullscreen) {
                    com.aisub.player.desktop.DesktopWindowController.setFullscreen(false)
                    indicator = AppIcons.FullscreenExit to "已退出全屏"
                } else {
                    onBack()
                }
                true
            }
            else -> false
        }
    }
    val onTvKey: (KeyEvent) -> Boolean = handler@{ e ->
        if (!tv) return@handler onDesktopKey(e)
        if (musicMode) return@handler false
        val down = e.type == KeyEventType.KeyDown
        val code = android.view.KeyEvent.fromNative(e.nativeKeyEvent).keyCode
        // 返回键：先关更多菜单、再收起控制栏（Compose 默认会把返回键当成「焦点移出」，要按两下才有反应），都没有时才退出
        if (code == android.view.KeyEvent.KEYCODE_BACK) {
            if (down) {
                backConsumed = showMore || (controls && !locked)
                if (showMore) showMore = false else if (backConsumed) controls = false
                return@handler backConsumed
            }
            // 抬起时跟按下保持一致：按下时已经处理过，抬起也吞掉，免得系统再当成退出
            return@handler backConsumed.also { backConsumed = false }
        }
        if (!tipsShown && state.playbackError == null) {
            if (down) dismissTips()
            return@handler true
        }
        interactions++
        if (code == android.view.KeyEvent.KEYCODE_MENU) {
            if (down) { tracksAi = false; showTracks = true }
            return@handler true
        }
        // 焦点在按钮上（控制栏显示中）：方向键照常在按钮之间移动
        if (!rootFocused) return@handler false
        when (code) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down && !locked) seekBy(if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) seekStep(e) else -seekStep(e))
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && android.view.KeyEvent.fromNative(e.nativeKeyEvent).repeatCount == 0 && !locked) {
                    vm.togglePlay()
                    indicator = (if (wantsPlay) AppIcons.Pause else AppIcons.PlayArrow) to (if (wantsPlay) "已暂停" else "播放")
                }
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) controls = true
                true
            }
            else -> false
        }
    }

    val wakeDistancePx = with(LocalDensity.current) { 36.dp.toPx() }
    val keepAliveDistancePx = with(LocalDensity.current) { 20.dp.toPx() }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(musicMode, wakeDistancePx, keepAliveDistancePx) {
                if (musicMode) return@pointerInput
                var lastPos: Offset? = null
                var lastMoveMs = 0L
                var movedPx = 0f
                var lastBumpMs = 0L
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Move) {
                            val change = event.changes.firstOrNull() ?: continue
                            if (change.pressed) {
                                lastPos = change.position
                                movedPx = 0f
                                continue
                            }
                            val now = System.currentTimeMillis()
                            val prev = lastPos
                            lastPos = change.position
                            if (prev == null || now - lastMoveMs > 600L) {
                                movedPx = 0f
                            } else {
                                movedPx += kotlin.math.hypot(change.position.x - prev.x, change.position.y - prev.y)
                            }
                            lastMoveMs = now
                            if (!controls) {
                                if (now - lastManualHideMs >= 350L && movedPx >= wakeDistancePx) {
                                    controls = true
                                    interactions++
                                    lastBumpMs = now
                                    movedPx = 0f
                                }
                            } else if (movedPx >= keepAliveDistancePx && now - lastBumpMs >= 300L) {
                                interactions++
                                lastBumpMs = now
                                movedPx = 0f
                            }
                        }
                    }
                }
            }
            .onPreviewKeyEvent(onTvKey).onFocusChanged { rootFocused = it.isFocused }
            .focusRequester(rootFocus).focusProperties { canFocus = !musicMode }.focusable(),
    ) {
        // ---- 画面 ----
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    // 遮罩透明：画面背景本来就是黑色；VLC 内核不一定按 ExoPlayer 的方式通知首帧
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
                        ?.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, _ ->
                            videoBottomPx = bottom
                            viewHeightPx = height
                        }
                }.also { playerView = it }
            },
            update = {
                // ASS / SSA 字幕由 libass 画在字幕视图里的这一层上。只给视频挂：
                // 音乐在后台放着时回到播放页，libass 的字幕视图还没准备好就被要求绘制，会让播放出错
                if (state.current?.isVideo != false && it.tag != "ass") {
                    it.subtitleView?.withAssSupport(vm.assHandler)
                    it.tag = "ass"
                }
                if (it.player !== player) it.player = player
                it.resizeMode = RESIZE_MODES[resizeIndex].first
                // 视频自带字幕和 AI 字幕同时显示时，把自带字幕抬高，避免叠在一起
                val aiVisible = state.settings.showAiSubtitles && state.cues.isNotEmpty()
                it.subtitleView?.setBottomPaddingFraction(if (aiVisible) 0.32f else androidx.media3.ui.SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
                // 正在翻译直播自带字幕，或自带字幕已载入 AI 字幕：自带字幕不再原样显示，免得同一句出现两遍
                val embeddedInAi = aiVisible && (state.embeddedTracks != null || state.extractingEmbedded)
                val showNativeSub = !state.liveCaptions && !embeddedInAi
                it.subtitleView?.syncVisible(showNativeSub)
                (it.player as? com.aisub.player.desktop.DesktopExoPlayer)?.let { p ->
                    p.setEmbeddedSubtitlesSuppressed(!showNativeSub)
                    p.setSubtitleDelayMs(effectiveDelayMs)
                }
                (it.player as? com.aisub.player.media.MpvPlayer)?.let { p ->
                    p.setEmbeddedSubtitlesSuppressed(!showNativeSub)
                    p.setSubtitleDelayMs(effectiveDelayMs)
                }
                (it.player as? com.aisub.player.media.VlcPlayer)?.let { p ->
                    p.setEmbeddedSubtitlesSuppressed(!showNativeSub)
                    p.setSubtitleDelayMs(effectiveDelayMs)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (audioOnly) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                IconBadge(AppIcons.MusicNote, size = 96.dp)
                Spacer(Modifier.height(12.dp))
                Text("仅播放声音", color = Color(0xFFB0B0B0))
            }
        }

        // ---- 字幕（音乐有歌词时不显示，避免和歌词重复） ----
        // 画面下面的黑边够放字幕：放在画面正下方，不用贴着屏幕最底下（离画面太远，看字幕要来回移视线）
        val density = LocalDensity.current
        val below = with(density) {
            val bar = (viewHeightPx - videoBottomPx).toDp()
            videoBottomPx.toDp().takeIf { resizeIndex == 0 && videoBottomPx > 0 && bar >= 100.dp && !audioOnly && !PipState.inPip }
        }
        val baseSubBottomPadding = when {
            !controls || PipState.inPip -> 0
            !wantsPlay && !audioOnly && state.current?.isVideo != false && !isLive -> 210
            else -> 150
        }.dp + state.settings.subtitleOffset.dp
        val subTopPadding = (if (controls && !PipState.inPip) 72 else 0).dp
        val aiSubActive = state.settings.showAiSubtitles && state.cues.isNotEmpty()
        val nativeSubEmbeddedInAi = aiSubActive && (state.embeddedTracks != null || state.extractingEmbedded)
        val showStyledEmbeddedCue = !state.liveCaptions && !nativeSubEmbeddedInAi && embeddedCue != null
        if (!musicMode) {
            if (aiSubActive) {
                SubtitleOverlay(
                    cue = current, settings = state.settings, below = below?.plus(12.dp),
                    bottomPadding = baseSubBottomPadding,
                    topPadding = subTopPadding,
                )
                if (showStyledEmbeddedCue) {
                    SubtitleOverlay(
                        cue = embeddedCue,
                        settings = state.settings.copy(showAiSubtitles = true, topLineFromTop = -1),
                        below = null,
                        bottomPadding = baseSubBottomPadding + 68.dp,
                        topPadding = subTopPadding,
                    )
                }
            } else if (showStyledEmbeddedCue) {
                SubtitleOverlay(
                    cue = embeddedCue,
                    settings = state.settings.copy(showAiSubtitles = true),
                    below = below?.plus(12.dp),
                    bottomPadding = baseSubBottomPadding,
                    topPadding = subTopPadding,
                )
            }
        }
        // 直播实时字幕一直出不来：在字幕的位置说明原因（控制栏收起时也看得到）
        if (!musicMode && current == null && state.liveHint != null) {
            val hintShape = RoundedCornerShape(12.dp)
            Text(
                state.liveHint!!,
                color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(start = 24.dp, end = 24.dp, bottom = (if (controls && !PipState.inPip) 150 else 24).dp + state.settings.subtitleOffset.dp)
                    .glassShadow(hintShape, GlassStyle.Pill, 8.dp)
                    .liquidGlass(shape = hintShape, style = GlassStyle.Pill, tint = GlassTokens.DarkOverlayTint)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        // 流式识别 / 直播录屏进行中：控制栏收起时在左上角留一个小标记
        if ((recordState.recording || (state.transcribing && state.streamingAsr)) && !controls && !musicMode && !PipState.inPip) {
            Row(
                Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (recordState.recording) {
                    Text(
                        "● 录屏 ${formatClock(recordState.elapsedMs)}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .liquidGlass(shape = RoundedCornerShape(50), style = GlassStyle.Pill, tint = Color(0xCCD32F2F))
                            .padding(horizontal = 9.dp, vertical = 2.dp),
                    )
                }
                if (state.transcribing && state.streamingAsr) {
                    Text(
                        "● 流式识别", color = Color(0xCCFFFFFF), fontSize = 11.sp,
                        modifier = Modifier
                            .liquidGlass(shape = RoundedCornerShape(50), style = GlassStyle.Pill, tint = Color(0x66F28C00))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        // 同步诊断浮层（Stage 0：可通过「更多 → 同步诊断」随时开关）
        if (showSyncDiag && !musicMode && !PipState.inPip) {
            val clockMode = when (state.liveClock) {
                com.aisub.player.live.LiveClock.Stream -> "直播时移对齐 (Stream)"
                is com.aisub.player.live.LiveClock.Arrival -> "到达顺序兜底 (Arrival)"
                null -> if (isLive) "直播直连" else "文件单调时钟 (File)"
            }
            val latestCueEnd = state.cues.lastOrNull()?.endMs
            val leadSec = if (latestCueEnd != null) (latestCueEnd - subtitleNow) / 1000f else null
            val liveOffsetMs = player.currentLiveOffset.takeIf { it != C.TIME_UNSET && it >= 0L }
            val diagShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = if (controls) 68.dp else 14.dp, end = 14.dp)
                    .liquidGlass(shape = diagShape, style = GlassStyle.Pill, tint = Color(0xCC10141C))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text("音画同步诊断", color = Color(0xFFFFB74D), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("模式：$clockMode", color = Color.White, fontSize = 11.sp)
                Text(
                    buildString {
                        append("字幕时钟：%.2fs".format(subtitleNow / 1000f))
                        if (liveOffsetMs != null) append(" · 距直播前沿：%.1fs".format(liveOffsetMs / 1000f))
                    },
                    color = Color(0xFFD5DCE6), fontSize = 11.sp,
                )
                Text(
                    buildString {
                        append("手动延迟：%+d ms ([ / ] 微调)".format(state.subtitleDelayMs))
                        if (leadSec != null) append(" · 储备：%+.1fs".format(leadSec))
                    },
                    color = Color(0xFFD5DCE6), fontSize = 11.sp,
                )
                current?.let { c ->
                    Text(
                        "当前句：[%.2fs–%.2fs] Δ=%+dms".format(
                            c.startMs / 1000f,
                            c.endMs / 1000f,
                            (subtitleNow - state.subtitleDelayMs) - c.startMs,
                        ),
                        color = Color(0xFF81C784), fontSize = 11.sp,
                    )
                }
            }
        }
        if (PipState.inPip) return@Box

        // ---- 缓冲提示（出错提示在手势层上面，按钮才点得到） ----
        if (state.playbackError == null && buffering && wantsPlay) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Orange)
                Spacer(Modifier.height(8.dp))
                Text("正在缓冲…", color = Color.White, fontSize = 13.sp)
                if (bufferSpeedText.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(bufferSpeedText, color = Color.White.copy(alpha = 0.82f), fontSize = 12.sp)
                }
            }
        }

        // ---- 手势层 ----
        GestureLayer(
            locked = locked,
            onTap = {
                if (controls) lastManualHideMs = System.currentTimeMillis()
                controls = !controls
                interactions++
            },
            onIndicator = { indicator = it },
            onSeekPreview = { gesturePreview = it },
            speed = { speed },
            player = player,
            onSeek = ::performSeek,
            onTogglePlay = vm::togglePlay,
        )

        // ---- 出错提示：先说人话和办法，技术细节点开才看 ----
        state.playbackError?.let { error ->
            val (summary, detail) = error.split(PLAYBACK_ERROR_DETAIL, limit = 2).let { it[0] to it.getOrNull(1) }
            var showDetail by remember(error) { mutableStateOf(false) }
            val errShape = RoundedCornerShape(24.dp)
            Column(
                Modifier.align(Alignment.Center).padding(24.dp)
                    .glassShadow(errShape, GlassStyle.Sheet)
                    .liquidGlass(shape = errShape, style = GlassStyle.Sheet, tint = GlassTokens.DarkSheetTint)
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("无法播放", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Text(summary, color = Color(0xFFDDDDDD), fontSize = 14.sp)
                if (detail != null) {
                    if (showDetail) Text(detail, color = Color(0xFF999999), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                    TextButton(onClick = { showDetail = !showDetail }) {
                        Text(if (showDetail) "收起详细信息" else "详细信息", color = Color(0xFF999999), fontSize = 12.sp)
                    }
                }
                val authExpired = currentServer != null && com.aisub.player.remote.ServerAuth.isServerAuthError(error)
                Row(Modifier.focusRequester(errorFocus)) {
                    if (authExpired && currentServer != null) {
                        TextButton(onClick = { reauthServer = currentServer }) {
                            Text(
                                com.aisub.player.remote.ServerAuth.reauthButtonLabel(currentServer.type),
                                color = Orange,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    TextButton(onClick = { vm.togglePlay() }) { Text("重试", color = Orange) }
                    if (!vm.usingMpv) TextButton(onClick = { vm.switchToMpv() }) { Text("MPV 内核播放", color = Orange) }
                    if (!vm.usingVlc) TextButton(onClick = { vm.switchToVlc() }) { Text("VLC 内核", color = Orange) }
                    if (vm.usingExternalKernel) {
                        TextButton(onClick = { vm.switchKernel(com.aisub.player.PlayerKernel.MEDIA3) }) {
                            Text("Media3 内核", color = Color(0xFFCCCCCC))
                        }
                    }
                }
            }
        }

        if (reauthServer != null && lib != null) {
            val srv = libState?.servers?.firstOrNull { it.id == reauthServer!!.id } ?: reauthServer!!
            AppTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalForceDarkPopup provides true) {
                    ServerReauthDialog(
                        server = srv,
                        onDismiss = { reauthServer = null },
                        onSaved = { updated ->
                            lib.saveServer(updated)
                            reauthServer = null
                            vm.retryPlaybackAfterAuth()
                        },
                    )
                }
            }
        }

        // ---- 画面出不来（手机解不了这种格式）：说明原因，给出办法 ----
        state.videoProblem?.let { msg ->
            val probShape = RoundedCornerShape(24.dp)
            Column(
                Modifier.align(Alignment.Center).padding(24.dp)
                    .glassShadow(probShape, GlassStyle.Sheet)
                    .liquidGlass(shape = probShape, style = GlassStyle.Sheet, tint = GlassTokens.DarkSheetTint)
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(msg, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "推荐切换至 MPV 内核播放（启用 libplacebo 动态色调映射，杜比视界色彩准确不偏紫偏绿）",
                    color = Color(0xFFCCCCCC), fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.focusRequester(errorFocus)) {
                    if (!vm.usingMpv) TextButton(onClick = vm::switchToMpv) { Text("MPV 内核播放", color = Orange) }
                    if (vm.canTranscode) TextButton(onClick = vm::playTranscoded) { Text("服务器转码播放", color = Orange) }
                    if (!vm.usingVlc) TextButton(onClick = vm::switchToVlc) { Text("VLC 内核", color = Color(0xFFCCCCCC)) }
                    TextButton(onClick = vm::dismissVideoProblem) { Text("只听声音", color = Color(0xFFCCCCCC)) }
                }
            }
        }

        // ---- 音乐：整页的音乐播放界面（盖在手势层上） ----
        if (musicMode) {
            MusicView(
                vm, player, music, state.current, state.cues, positionMs, wantsPlay,
                onBack = onBack,
                onSeek = { player.seekTo(it) },
                onMessage = { indicator = null to it },
                onAction = { action ->
                    when (action) {
                        MusicAction.EDIT_INFO -> editingSong = true
                        MusicAction.SEARCH_LYRICS -> musicSearch = false
                        MusicAction.SEARCH_COVER -> musicSearch = true
                        MusicAction.IMPORT_LYRICS -> lyricsImportLauncher.launch(arrayOf("*/*"))
                        MusicAction.SLEEP -> dialog = PlayerDialog.SLEEP
                        MusicAction.SPEED -> dialog = PlayerDialog.SPEED
                        MusicAction.EQUALIZER -> dialog = PlayerDialog.EQUALIZER
                        MusicAction.INFO -> dialog = PlayerDialog.INFO
                        MusicAction.TRACKS -> { tracksAi = false; showTracks = true }
                        MusicAction.ADD_TO_PLAYLIST -> addingToPlaylist = true
                        MusicAction.SETTINGS -> onOpenSettings()
                    }
                },
            )
        }

        // ---- 顶部：返回 + 标题 + 任务状态 ----
        AnimatedVisibility(controls && !locked && !musicMode, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0x88000000), Color.Transparent)))
                    .consumeCardPointerEvents()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.tvFocusRing(CircleShape, color = Color.White, scale = true, fillBackground = true),
                    ) { Icon(AppIcons.ArrowBack, "返回", tint = Color.White) }
                    Text(
                        music.tags?.title?.takeIf { isMusic } ?: state.current?.displayTitle ?: "", color = Color.White, fontSize = 20.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    if (state.current?.isVideo == true || isLive) {
                        val decodeSuffix = if (state.settings.decodeMode != com.aisub.player.DecodeMode.AUTO) {
                            " · ${state.settings.decodeMode.shortLabel}"
                        } else {
                            ""
                        }
                        val kernelText = if (state.selectedKernel == com.aisub.player.PlayerKernel.AUTO) {
                            "自动 · ${activeKernel.shortLabel}$decodeSuffix"
                        } else {
                            "内核: ${activeKernel.shortLabel}$decodeSuffix"
                        }
                        TextButton(
                            onClick = { dialog = PlayerDialog.KERNEL; interactions++ },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .liquidGlass(shape = RoundedCornerShape(50), style = GlassStyle.Pill, tint = GlassTokens.DarkControlTint),
                        ) {
                            Text(
                                kernelText,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    // 字幕全文 / 词表快捷入口（有字幕时一键打开点击词语跳转）
                    if (!isLive && state.cues.isNotEmpty()) {
                        TextButton(
                            onClick = { showCues = true; interactions++ },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true),
                        ) {
                            Icon(AppIcons.Description, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("词表", color = Color.White)
                        }
                    }
                    // 播放队列（直播时提供频道与节目单入口）
                    val hasPlaylist = remember(state.queueVersion) { vm.queueSize > 1 }
                    if (isLive) {
                        if (hasPlaylist) {
                            TextButton(
                                onClick = { channelSheetTab = 1; showChannels = true },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true),
                            ) {
                                Icon(AppIcons.ListIcon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("频道", color = Color.White)
                            }
                        }
                        TextButton(
                            onClick = { channelSheetTab = 2; showChannels = true },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true),
                        ) {
                            Text("节目单", color = Color.White)
                        }
                    } else if (hasPlaylist) {
                        TextButton(
                            onClick = { showChannels = true },
                            modifier = Modifier.tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true),
                        ) {
                            Icon(AppIcons.ListIcon, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("列表", color = Color.White)
                        }
                    }
                }
                if (isLive) {
                    val curEpgProg = remember(state.current?.uri, epgVer, epgNowMs) {
                        state.current?.let { EpgRepository.currentProgram(EpgRepository.channelOf(it), epgNowMs) }
                    }
                    if (curEpgProg != null) {
                        Text(
                            "正在播放：${curEpgProg.title}  ${curEpgProg.timeRangeLabel()}",
                            color = Color(0xFFFF8A65), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 52.dp, end = 12.dp, bottom = 4.dp)
                                .tvFocusRing(RoundedCornerShape(8.dp), color = Color.White, fillBackground = true)
                                .clickable { channelSheetTab = 2; showChannels = true }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
                TaskChip(state, onClick = { tracksAi = true; showTracks = true }, modifier = Modifier.padding(start = 52.dp, bottom = 4.dp))
                // 边播边识别时显示字幕超前画面缓冲秒数，直观反馈同步裕量
                if (state.transcribing && !isLive && state.cues.isNotEmpty()) {
                    val aheadSec = ((state.cues.maxOf { it.endMs } - subtitleNow) / 1000f)
                    if (aheadSec > 0.5f) {
                        Text(
                            "字幕已提前准备好 +%.0f 秒（按 [ / ] 可微调延迟）".format(aheadSec),
                            color = Color(0xFFB2DFDB),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(start = 52.dp, end = 12.dp, bottom = 3.dp),
                        )
                    }
                }
                // 字幕用的识别、翻译服务和模型
                val models = listOfNotNull(state.asrInfo, state.translateInfo)
                if (models.isNotEmpty()) {
                    Text(
                        models.joinToString("　"), color = Color(0xCCFFFFFF), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 52.dp, end = 12.dp, bottom = 4.dp),
                    )
                }
                // 没有目标语言字幕的视频：一键翻译外语字幕，或识别 + 翻译，不用去面板里找
                val quick = remember(state.cues, embeddedTracks, state.settings.targetLanguage, state.asrSettings.asrLanguage, isLive) {
                    val target = state.settings.ttsLocale
                    // 直播流里的文字字幕（多是隐藏式字幕）优先边播边翻译，没有才实时识别；兼容模式拿不到字幕的文字
                    val tracks = if (isLive && vm.usingVlc) embeddedTracks.filter { QuickSubtitles.isTargetTrack(it, target) } else embeddedTracks
                    QuickSubtitles.decide(state.cues, tracks, target) {
                        LanguageCheck.alreadyTarget(it, target, state.asrSettings.asrLanguage, ChineseScript::variant)
                    }
                }
                val idle = !state.transcribing && !state.translating && !state.extractingEmbedded && !state.liveCaptions && state.playbackError == null
                if (isLive && vm.usingVlc && state.playbackError == null) {
                    // 兼容模式下直播不能出字幕：直接说明，不显示「实时生成字幕」
                    Text(
                        MainViewModel.VLC_NO_SUBTITLES, color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.padding(start = 52.dp, bottom = 4.dp)
                            .liquidGlass(shape = RoundedCornerShape(50), style = GlassStyle.Pill, tint = GlassTokens.DarkBadgeTint)
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                } else if (quick != null && idle && (state.current?.isVideo == true || isLive) && !aiChipDismissed) {
                    var quickFocused by remember { mutableStateOf(false) }
                    val quickHighlight = tv && quickFocused
                    Row(Modifier.padding(start = 52.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier
                                .onFocusChanged { quickFocused = it.isFocused }
                                .tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true)
                                .liquidGlass(
                                    shape = RoundedCornerShape(50),
                                    style = GlassStyle.Pill,
                                    tint = if (quickHighlight) Color(0xFFFFB74D) else Orange.copy(alpha = 0.86f),
                                    borderColor = if (quickHighlight) Color.White else Color.Unspecified,
                                )
                                .clickable {
                                    when (quick) {
                                        // 先选视频里说的语言（选错会降低准确率），再识别并翻译
                                        // 生成：识别服务、语言、翻译模型在一个对话框里选；翻译：先选翻译模型
                                        QuickSubtitle.GENERATE -> { generateTranslate = true; dialog = PlayerDialog.ASR_LANGUAGE }
                                        QuickSubtitle.TRANSLATE_LOADED -> chooseModel("选择翻译模型") { vm.startTranslation() }
                                        QuickSubtitle.TRANSLATE_EMBEDDED -> chooseModel("选择翻译模型") { vm.extractEmbeddedSubtitles(translate = true) }
                                    }
                                }
                                .padding(start = 10.dp, end = 14.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                AppIcons.AutoAwesome, null,
                                tint = if (quickHighlight) Color(0xFF2B1700) else Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            val verb = if (quick == QuickSubtitle.GENERATE) (if (isLive) "实时生成" else "生成") else "翻译成"
                            Text(
                                "$verb${state.settings.targetLanguage}字幕",
                                color = if (quickHighlight) Color(0xFF2B1700) else Color.White,
                                fontSize = 13.sp,
                                fontWeight = if (quickHighlight) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = { aiChipDismissed = true },
                            modifier = Modifier.size(28.dp).tvFocusRing(CircleShape, color = Color.White, scale = true, fillBackground = true),
                        ) {
                            Icon(AppIcons.Close, "不用了", tint = Color(0xCCFFFFFF), modifier = Modifier.size(16.dp))
                        }
                    }
                }
                extras.detecting?.let { msg ->
                    Text(
                        msg, color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.padding(start = 52.dp, bottom = 4.dp)
                            .tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true)
                            .liquidGlass(shape = RoundedCornerShape(50), style = GlassStyle.Pill, tint = Color(0x5580DEEA))
                            .clickable { showSkip = true }.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }

        // ---- 底部：时间 + 进度条 + 控制栏（悬浮液态玻璃胶囊 + 水滴点击拉伸与回弹动画，与主页底部风格统一） ----
        AnimatedVisibility(controls && !locked && !musicMode, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            val duration = player.duration.takeIf { it > 0 } ?: 0L
            var dragging by remember { mutableStateOf<Float?>(null) }

            // 底部 7 键液态水滴指示器状态：默认停留在中央播放/暂停键（槽位 3），点击任意按钮或 TV 遥控器移动焦点时触发水滴滑动拉伸与微弹
            var targetSlot by remember { mutableIntStateOf(3) }
            var focusedSlot by remember { mutableIntStateOf(-1) }
            var pulseTick by remember { mutableIntStateOf(0) }
            var pulsing by remember { mutableStateOf(false) }

            LaunchedEffect(pulseTick) {
                if (pulseTick > 0) {
                    pulsing = true
                    delay(95)
                    pulsing = false
                    if (targetSlot != 3 && focusedSlot < 0) {
                        delay(300)
                        if (focusedSlot < 0) targetSlot = 3
                    }
                }
            }

            val effectiveSlot = if (tv && focusedSlot in 0..6) focusedSlot else targetSlot

            Column(
                Modifier
                    .fillMaxWidth()
                    .let {
                        if (LocalLiquidGlassEnabled.current) it
                        else it.background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    }
                    .consumeCardPointerEvents()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                // 暂停时：逐帧、截图、书签
                if (!wantsPlay && !audioOnly && state.current?.isVideo != false && !isLive) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        FrameButton(AppIcons.SkipPrevious, "上一帧") { pulseTick++; indicator = null to formatTime(vm.extras.stepFrame(false)); interactions++ }
                        FrameButton(AppIcons.Image, "截图") {
                            pulseTick++
                            interactions++
                            scope.launch {
                                val pos = player.currentPosition
                                val bmp = vm.extras.captureFrame(playerView?.videoSurfaceView)
                                val ok = bmp != null && vm.extras.saveToGallery(bmp, pos)
                                vm.extras.emit(if (ok) "截图已保存到相册 Pictures/译幕" else "截图失败")
                            }
                        }
                        FrameButton(AppIcons.Star, "书签") { pulseTick++; interactions++; scope.launch { vm.extras.addBookmark(playerView?.videoSurfaceView) } }
                        FrameButton(AppIcons.SkipNext, "下一帧") { pulseTick++; indicator = null to formatTime(vm.extras.stepFrame(true)); interactions++ }
                    }
                }
                if (isLive) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("● 直播", color = Color(0xFFFF5252), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.width(10.dp))
                        val rec = recordState.recording
                        val saving = recordState.saving
                        Row(
                            Modifier
                                .tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true)
                                .liquidGlass(
                                    shape = RoundedCornerShape(50),
                                    style = GlassStyle.Pill,
                                    tint = if (rec) Color(0xDDD32F2F) else GlassTokens.DarkControlTint,
                                )
                                .clickable(enabled = !saving) {
                                    vm.toggleLiveRecording()
                                    interactions++
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                if (rec) AppIcons.StopSquare else AppIcons.RecordDot,
                                contentDescription = if (rec) "停止录屏" else "直播录屏",
                                tint = if (rec) Color.White else Color(0xFFFF5252),
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = when {
                                    saving -> "保存中…"
                                    rec -> "停止 ${formatClock(recordState.elapsedMs)}"
                                    else -> "录屏"
                                },
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        // 实时字幕和画面对不上时手动对齐：字幕早了点「推后」，晚了点「提前」；点中间的数字细调
                        if (state.transcribing || state.cues.isNotEmpty()) {
                            val step = 500L
                            Text("字幕", color = Color.White, fontSize = 13.sp)
                            TextButton(
                                onClick = { vm.setSubtitleDelay(state.subtitleDelayMs - step); interactions++ },
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp), color = Color.White, fillBackground = true),
                            ) {
                                Text("提前", color = Color.White, fontSize = 13.sp)
                            }
                            Text(
                                "%+.1f 秒".format(state.subtitleDelayMs / 1000f), color = Orange, fontSize = 13.sp,
                                modifier = Modifier
                                    .tvFocusRing(RoundedCornerShape(8.dp), color = Color.White, fillBackground = true)
                                    .clickable { dialog = PlayerDialog.DELAY }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                            TextButton(
                                onClick = { vm.setSubtitleDelay(state.subtitleDelayMs + step); interactions++ },
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp), color = Color.White, fillBackground = true),
                            ) {
                                Text("推后", color = Color.White, fontSize = 13.sp)
                            }
                        }
                    }
                } else if (state.loopA != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        Text(if (state.loopB != null) "A-B 循环中" else "A 点已设置", color = Orange, fontSize = 13.sp)
                    }
                }
                // 真正的直播流没有时长、不能拖；有些"直播源"其实是点播流，仍然显示进度条
                val seekable = duration > 0 && (!isLive || !player.isCurrentMediaItemLive || player.isCurrentMediaItemSeekable)
                val fraction = if (duration > 0) ((dragging ?: positionMs.toFloat()) / duration).coerceIn(0f, 1f) else 0f
                dragging?.let { ms ->
                    SeekPreview(
                        fraction, extras.thumbnail?.second, formatClock(ms.toLong()),
                        extras.chapters.lastOrNull { it.startMs <= ms }?.title,
                    )
                }
                // 进度条独立放置在下方控件胶囊上方，两端显示当前播放时间和总时间
                if (seekable) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            formatClock(dragging?.toLong() ?: positionMs),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Box(
                            if (tv) Modifier.weight(1f)
                                .tvFocusRing(RoundedCornerShape(16.dp), color = Color.White, fillBackground = true)
                                .onKeyEvent { e ->
                                    val code = android.view.KeyEvent.fromNative(e.nativeKeyEvent).keyCode
                                    val left = code == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                    if (!left && code != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return@onKeyEvent false
                                    if (e.type == KeyEventType.KeyDown) seekBy(if (left) -seekStep(e) else seekStep(e))
                                    true
                                }
                                .focusable().padding(horizontal = 4.dp)
                            else Modifier.weight(1f),
                        ) {
                            SeekBar(
                                fraction = fraction,
                                durationMs = duration,
                                chapters = extras.chapters.map { it.startMs },
                                skips = extras.skipRanges.map { it.startMs to it.endMs },
                                bookmarks = extras.bookmarks.map { it.positionMs },
                                isDragging = dragging != null,
                                onDrag = { f -> dragging = f * duration; vm.extras.requestThumbnail((f * duration).toLong()); interactions++ },
                                onDragEnd = { dragging?.let { performSeek(it.toLong()) }; dragging = null; vm.extras.clearThumbnail() },
                            )
                        }
                        Text(
                            formatClock(duration),
                            color = Color(0xFFD5DCE6),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else Spacer(Modifier.height(4.dp))
                // 播放键居中，左右各一个上一集/下一集；外侧两组对称：
                // 桌面端宽窗口下左右对称放置「亮度调节条」与「音量调节条」液态玻璃胶囊，窄窗口自适应为双列调节行
                val canSkip = remember(state.queueVersion) { vm.queueSize > 1 }
                var brightnessDragging by remember { mutableStateOf(false) }
                var volumeDragging by remember { mutableStateOf(false) }
                LaunchedEffect(dragging != null, brightnessDragging, volumeDragging) {
                    sliderAdjusting = (dragging != null) || brightnessDragging || volumeDragging
                }
                DisposableEffect(Unit) {
                    onDispose { sliderAdjusting = false }
                }

                val minB = com.aisub.player.desktop.DesktopPlayerEngine.MIN_BRIGHTNESS
                val maxB = com.aisub.player.desktop.DesktopPlayerEngine.MAX_BRIGHTNESS
                val curBrightness = com.aisub.player.desktop.DesktopPlayerEngine.brightnessState.floatValue
                val brightnessFraction = ((curBrightness - minB) / (maxB - minB)).coerceIn(0f, 1f)
                val masterVol = com.aisub.player.desktop.DesktopPlayerEngine.masterVolumeState.floatValue
                val isMuted = com.aisub.player.desktop.DesktopPlayerEngine.mutedState.value
                val effectiveVol = if (isMuted) 0f else masterVol
                val volumeIcon = when {
                    effectiveVol <= 0.005f -> AppIcons.VolumeOff
                    effectiveVol < 0.5f -> AppIcons.VolumeDown
                    else -> AppIcons.Volume
                }

                val brightnessPill: @Composable (Modifier, Dp) -> Unit = { pillMod, pillHeight ->
                    DesktopAdjustPill(
                        icon = AppIcons.Brightness,
                        label = "亮度调节（点击重置 100%）",
                        fraction = brightnessFraction,
                        valueText = "${(curBrightness * 100).roundToInt()}%",
                        modifier = pillMod,
                        height = pillHeight,
                        iconTint = if (abs(curBrightness - 1f) >= 0.02f) Orange else Color(0xFFD5DCE6),
                        centerTick = true,
                        onIconClick = {
                            com.aisub.player.desktop.DesktopPlayerEngine.resetVideoBrightness()
                            indicator = AppIcons.Brightness to "亮度 100%"
                            interactions++
                        },
                        onFractionChange = { f ->
                            val nextB = (minB + f * (maxB - minB)).coerceIn(minB, maxB)
                            com.aisub.player.desktop.DesktopPlayerEngine.setVideoBrightness(nextB)
                            interactions++
                        },
                        onWheelStep = { dir ->
                            val rawB = (curBrightness + dir * 0.05f).coerceIn(minB, maxB)
                            val snappedB = if (abs(rawB - 1f) < 0.025f) 1f else rawB
                            com.aisub.player.desktop.DesktopPlayerEngine.setVideoBrightness(snappedB)
                            indicator = AppIcons.Brightness to "亮度 ${(snappedB * 100).roundToInt()}%"
                            interactions++
                        },
                        onDragActiveChange = { brightnessDragging = it },
                    )
                }

                val volumePill: @Composable (Modifier, Dp) -> Unit = { pillMod, pillHeight ->
                    DesktopAdjustPill(
                        icon = volumeIcon,
                        label = if (isMuted || effectiveVol <= 0.005f) "取消静音" else "静音",
                        fraction = effectiveVol,
                        valueText = "${(effectiveVol * 100).roundToInt()}%",
                        modifier = pillMod,
                        height = pillHeight,
                        iconTint = if (isMuted || effectiveVol <= 0.005f) Color(0xFFFF8A80) else Color(0xFFD5DCE6),
                        centerTick = false,
                        onIconClick = {
                            val mutedNow = com.aisub.player.desktop.DesktopPlayerEngine.toggleMute()
                            val shownPct = (com.aisub.player.desktop.DesktopPlayerEngine.effectiveMasterVolume * 100).roundToInt()
                            indicator = (if (mutedNow) AppIcons.VolumeOff else AppIcons.Volume) to (if (mutedNow) "已静音" else "音量 $shownPct%")
                            interactions++
                        },
                        onFractionChange = { f ->
                            com.aisub.player.desktop.DesktopPlayerEngine.setMasterVolume(f)
                            if (f <= 0.001f) com.aisub.player.desktop.DesktopPlayerEngine.setMuted(true)
                            interactions++
                        },
                        onWheelStep = { dir ->
                            val nextV = (effectiveVol + dir * 0.05f).coerceIn(0f, 1f)
                            com.aisub.player.desktop.DesktopPlayerEngine.setMasterVolume(nextV)
                            if (nextV <= 0.001f) com.aisub.player.desktop.DesktopPlayerEngine.setMuted(true)
                            val shownPct = (nextV * 100).roundToInt()
                            val ic = when {
                                shownPct == 0 -> AppIcons.VolumeOff
                                shownPct < 50 -> AppIcons.VolumeDown
                                else -> AppIcons.Volume
                            }
                            indicator = ic to "音量 $shownPct%"
                            interactions++
                        },
                        onDragActiveChange = { volumeDragging = it },
                    )
                }

                val dockContent: @Composable (Modifier) -> Unit = { dockMod ->
                    LiquidDock(
                        count = 7,
                        activeSlot = targetSlot,
                        focusedSlot = focusedSlot,
                        pulsing = pulsing || dragging != null,
                        modifier = dockMod,
                    ) {
                        DockButton(
                            icon = AppIcons.Subtitles,
                            label = "字幕与音轨",
                            modifier = Modifier.weight(1f),
                            iconSize = 22.dp,
                            active = effectiveSlot == 0 && targetSlot != 3,
                            onFocusChange = { if (it) focusedSlot = 0 else if (focusedSlot == 0) focusedSlot = -1 },
                        ) {
                            targetSlot = 0; pulseTick++; tracksAi = false; showTracks = true; interactions++
                        }
                        DockButton(
                            icon = AppIcons.AutoAwesome,
                            label = "AI 字幕",
                            modifier = Modifier.weight(1f),
                            iconSize = 22.dp,
                            active = effectiveSlot == 1 && targetSlot != 3,
                            onFocusChange = { if (it) focusedSlot = 1 else if (focusedSlot == 1) focusedSlot = -1 },
                        ) {
                            targetSlot = 1; pulseTick++; tracksAi = true; showTracks = true; interactions++
                        }
                        DockButton(
                            icon = AppIcons.SkipPrevious,
                            label = "上一集",
                            modifier = Modifier.weight(1f),
                            iconSize = 27.dp,
                            enabled = canSkip,
                            active = effectiveSlot == 2 && targetSlot != 3,
                            onFocusChange = { if (it) focusedSlot = 2 else if (focusedSlot == 2) focusedSlot = -1 },
                        ) {
                            targetSlot = 2; pulseTick++; vm.skipInQueue(false, restartFirst = true); interactions++
                        }
                        DockButton(
                            icon = if (wantsPlay) AppIcons.Pause else AppIcons.PlayArrow,
                            label = if (wantsPlay) "暂停" else "播放",
                            modifier = Modifier.weight(1f).focusRequester(playFocus),
                            iconSize = 27.dp,
                            isCenter = true,
                            active = effectiveSlot == 3,
                            onFocusChange = { if (it) focusedSlot = 3 else if (focusedSlot == 3) focusedSlot = -1 },
                        ) {
                            targetSlot = 3; pulseTick++; vm.togglePlay(); interactions++
                        }
                        DockButton(
                            icon = AppIcons.SkipNext,
                            label = "下一集",
                            modifier = Modifier.weight(1f),
                            iconSize = 27.dp,
                            enabled = canSkip,
                            active = effectiveSlot == 4 && targetSlot != 3,
                            onFocusChange = { if (it) focusedSlot = 4 else if (focusedSlot == 4) focusedSlot = -1 },
                        ) {
                            targetSlot = 4; pulseTick++; vm.skipInQueue(true); interactions++
                        }
                        if (tv) {
                            // 电视没有手势调速，放个倍速按钮；也让播放两边对称
                            DockButton(
                                icon = AppIcons.Speed,
                                label = "倍速",
                                modifier = Modifier.weight(1f),
                                iconSize = 22.dp,
                                active = effectiveSlot == 5 && targetSlot != 3,
                                onFocusChange = { if (it) focusedSlot = 5 else if (focusedSlot == 5) focusedSlot = -1 },
                            ) {
                                targetSlot = 5; pulseTick++; dialog = PlayerDialog.SPEED; interactions++
                            }
                        } else {
                            DockButton(
                                icon = if (isDesktopFullscreen) AppIcons.FullscreenExit else AppIcons.Fullscreen,
                                label = if (isDesktopFullscreen) "退出全屏" else "全屏",
                                modifier = Modifier.weight(1f),
                                iconSize = 23.dp,
                                active = effectiveSlot == 5 && targetSlot != 3,
                                onFocusChange = { if (it) focusedSlot = 5 else if (focusedSlot == 5) focusedSlot = -1 },
                            ) {
                                targetSlot = 5; pulseTick++
                                val nowFull = com.aisub.player.desktop.DesktopWindowController.toggleFullscreen()
                                indicator = (if (nowFull) AppIcons.Fullscreen else AppIcons.FullscreenExit) to
                                    (if (nowFull) "已进入全屏" else "已退出全屏")
                                interactions++
                            }
                        }
                        DockButton(
                            icon = AppIcons.MoreHoriz,
                            label = "更多",
                            modifier = Modifier.weight(1f),
                            iconSize = 25.dp,
                            active = effectiveSlot == 6 && targetSlot != 3,
                            onFocusChange = { if (it) focusedSlot = 6 else if (focusedSlot == 6) focusedSlot = -1 },
                        ) {
                            targetSlot = 6; pulseTick++; showMore = true; interactions++
                        }
                    }
                }

                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (tv) {
                        dockContent(Modifier.fillMaxWidth())
                    } else if (maxWidth >= 880.dp) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            brightnessPill(Modifier.width(216.dp).padding(top = 4.dp), 60.dp)
                            dockContent(Modifier.weight(1f))
                            volumePill(Modifier.width(216.dp).padding(top = 4.dp), 60.dp)
                        }
                    } else {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                brightnessPill(Modifier.weight(1f), 46.dp)
                                volumePill(Modifier.weight(1f), 46.dp)
                            }
                            dockContent(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        // ---- 第一次播放视频 / 音乐时说明操作 ----
        if (!tipsShown && tipsKey != null && state.playbackError == null) {
            val tips = if (tv && !isMusic) listOf(
                "← / →" to "后退 / 前进 10 秒（按住越跳越远）",
                "确认键" to "暂停 / 播放",
                "↑ / ↓" to "显示控制栏",
                "菜单键" to "字幕与音轨、字幕样式",
                "返回键" to "收起控制栏 / 退出播放",
            ) else if (isMusic) listOf(
                "左右滑" to "推荐 / 歌曲 / 歌词",
                "点一句歌词" to "跳到那里",
                "♡" to "加入「我喜欢的音乐」",
                "「⋮」菜单" to "定时停止、换封面、改歌名",
            ) else listOf(
                "双击左边 / 右边" to "后退 / 前进 10 秒",
                "左右滑动" to "拖动进度",
                "左半边上下滑" to "调亮度",
                "右半边上下滑" to "调音量",
                "长按画面" to "临时 2 倍速",
            )
            Box(
                Modifier.fillMaxSize().background(Color(0xCC000000))
                    .clickable { dismissTips() },
                contentAlignment = Alignment.Center,
            ) {
                Column(Modifier.padding(32.dp)) {
                    Text(if (tv && !isMusic) "遥控器操作" else "手势操作", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(16.dp))
                    tips.forEach { (gesture, effect) ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Text(gesture, color = Orange, fontSize = 15.sp, modifier = Modifier.width(140.dp))
                            Text(effect, color = Color.White, fontSize = 15.sp)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(if (tv) "按任意键关闭" else "点任意处关闭", color = Color(0xFFAAAAAA), fontSize = 13.sp)
                }
            }
        }

        // ---- 锁定按钮在画面右侧中间；锁屏后只留它（显示为已锁）用来解锁。电视不用锁屏 ----
        AnimatedVisibility(
            !tv && controls && (locked || (!musicMode && !showMore && !showTracks)), enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 16.dp),
        ) {
            IconButton(
                onClick = {
                    if (locked) locked = false
                    else { locked = true; controls = true; indicator = AppIcons.Lock to "已锁定屏幕" }
                    interactions++
                },
                modifier = Modifier
                    .glassShadow(CircleShape, GlassStyle.Floating, 8.dp)
                    .liquidGlass(shape = CircleShape, style = GlassStyle.Floating, tint = GlassTokens.DarkControlTint),
            ) { Icon(if (locked) AppIcons.Lock else AppIcons.LockOpen, if (locked) "解锁" else "锁定", tint = Color.White) }
        }

        // ---- 横滑拖动进度时的画面预览 ----
        if (gesturePreview != null) {
            extras.thumbnail?.second?.let { bmp ->
                val thumbShape = RoundedCornerShape(12.dp)
                Image(
                    bmp.asImageBitmap(), null, contentScale = ContentScale.Fit,
                    modifier = Modifier.align(Alignment.Center).offset(y = (-80).dp).width(200.dp).aspectRatio(16f / 9f)
                        .glassShadow(thumbShape, GlassStyle.Floating)
                        .liquidGlass(shape = thumbShape, style = GlassStyle.Floating, tint = GlassTokens.DarkOverlayTint),
                )
            }
        }

        // ---- 片头片尾：没开自动跳过、或往回拖进区间时显示跳过按钮 ----
        extras.activeSkip?.let { r ->
            val skipShape = RoundedCornerShape(14.dp)
            TextButton(
                onClick = vm.extras::skipActive,
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = (if (!controls || locked) 48 else if (!wantsPlay) 250 else 190).dp)
                    .glassShadow(skipShape, GlassStyle.Floating, 12.dp)
                    .liquidGlass(shape = skipShape, style = GlassStyle.Floating, tint = GlassTokens.DarkOverlayTint),
            ) { Text("跳过${r.kind.short} »", color = Color.White, fontSize = 15.sp) }
        }

        // ---- 中央提示 ----
        indicator?.let { (icon, text) ->
            val indShape = RoundedCornerShape(18.dp)
            Row(
                Modifier
                    .align(Alignment.Center)
                    .glassShadow(indShape, GlassStyle.Floating)
                    .liquidGlass(shape = indShape, style = GlassStyle.Floating, tint = GlassTokens.DarkOverlayTint)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(text, color = Color.White, fontSize = 16.sp)
            }
        }

        // ---- 更多菜单（右侧悬浮滑出） ----
        androidx.compose.runtime.CompositionLocalProvider(LocalForceDarkPopup provides true) {
            val moreScrim by animateFloatAsState(if (showMore) popupColors().scrim else 0f, label = "moreScrim")
            if (showMore) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = moreScrim))
                        .focusProperties { canFocus = false }
                        .dismissOnOutsideClick { showMore = false },
                )
            }
            AnimatedVisibility(
                showMore, enter = slideInHorizontally { it }, exit = slideOutHorizontally { it },
                modifier = Modifier.align(Alignment.CenterEnd).focusRequester(moreFocus),
            ) {
                MorePanel(
                    state = state, audioOnly = audioOnly, repeatMode = player.repeatMode, activeKernel = activeKernel, showSyncDiag = showSyncDiag,
                    onClose = { showMore = false },
                    onAction = { action ->
                        showMore = false
                        when (action) {
                            MoreAction.SWITCH_KERNEL -> dialog = PlayerDialog.KERNEL
                            MoreAction.RECORD_LIVE -> vm.toggleLiveRecording()
                            MoreAction.ASPECT -> {
                                resizeIndex = (resizeIndex + 1) % RESIZE_MODES.size
                                indicator = AppIcons.AspectRatio to RESIZE_MODES[resizeIndex].second
                            }
                            MoreAction.SLEEP -> dialog = PlayerDialog.SLEEP
                            MoreAction.SPEED -> dialog = PlayerDialog.SPEED
                            MoreAction.GOTO -> dialog = PlayerDialog.GOTO
                            MoreAction.NAVIGATE -> showNav = true
                            MoreAction.BOOKMARKS -> showBookmarks = true
                            MoreAction.SKIP -> showSkip = true
                            MoreAction.EQUALIZER -> dialog = PlayerDialog.EQUALIZER
                            MoreAction.AUDIO_ONLY -> {
                                audioOnly = !audioOnly
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly).build()
                            }
                            MoreAction.PIP -> enterPip(activity)
                            MoreAction.REPEAT -> {
                                player.repeatMode = when (player.repeatMode) {
                                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
                                    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
                                    else -> Player.REPEAT_MODE_OFF
                                }
                                indicator = AppIcons.Repeat to repeatLabel(player.repeatMode)
                            }
                            MoreAction.INFO -> dialog = PlayerDialog.INFO
                            MoreAction.SYNC_DIAG -> {
                                showSyncDiag = !showSyncDiag
                                indicator = AppIcons.Info to (if (showSyncDiag) "已开启同步诊断" else "已关闭同步诊断")
                            }
                            MoreAction.AB_LOOP -> indicator = AppIcons.Repeat to vm.toggleAbLoop()
                            MoreAction.SAVE_PLAYLIST -> dialog = PlayerDialog.SAVE_PLAYLIST
                            MoreAction.SETTINGS -> onOpenSettings()
                        }
                    },
                )
            }
        }
    }

    // 播放页内的抽屉与对话框统一采用影院级深色毛玻璃，不遮挡中心画面且不刺眼
    AppTheme {
    androidx.compose.runtime.CompositionLocalProvider(LocalForceDarkPopup provides true) {
    // ---- 字幕与音轨面板 ----
    if (showTracks) {
        AppSheet(
            onDismissRequest = { showTracks = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = if (tracksAi) "AI 字幕" else "字幕与音轨",
        ) {
            TrackPanel(
                vm = vm, state = state, ai = tracksAi,
                onSubtitleAction = { action ->
                    when (action) {
                        SubtitleAction.GENERATE -> if (state.transcribing) vm.cancelAll() else { showTracks = false; generateTranslate = false; dialog = PlayerDialog.ASR_LANGUAGE }
                        SubtitleAction.TRANSLATE -> when {
                            state.translating || state.extractingEmbedded || state.liveCaptions -> vm.cancelAll()
                            // 当前还没有 AI 字幕（或当前播放位置没有对应的字幕），且视频有自带文字字幕：读取自带字幕再翻译
                            vm.shouldExtractEmbeddedOnTranslate() -> { showTracks = false; chooseModel("选择翻译模型") { vm.extractEmbeddedSubtitles(translate = true) } }
                            // 已经全部翻译过：换个模型重新翻译
                            state.cues.none { it.translation == null } -> { showTracks = false; chooseModel("重新翻译") { vm.retranslateAll() } }
                            else -> { showTracks = false; chooseModel("选择翻译模型") { vm.startTranslation() } }
                        }
                        SubtitleAction.LIST -> { showTracks = false; showCues = true }
                        SubtitleAction.DELAY -> dialog = PlayerDialog.DELAY
                        SubtitleAction.IMPORT -> { showTracks = false; importLauncher.launch(arrayOf("application/x-subrip", "text/*", "application/octet-stream")) }
                        SubtitleAction.ONLINE -> { showTracks = false; showOnline = true }
                        SubtitleAction.EXPORT -> dialog = PlayerDialog.EXPORT
                        SubtitleAction.ERROR -> dialog = PlayerDialog.ERROR
                        SubtitleAction.ROLES -> { showTracks = false; showRoles = true }
                        SubtitleAction.EMBEDDED -> if (state.extractingEmbedded || state.liveCaptions) vm.cancelAll() else {
                            showTracks = false
                            chooseModel("选择翻译模型") { vm.extractEmbeddedSubtitles(translate = true) }
                        }
                        SubtitleAction.STYLE -> { showTracks = false; showStyle = true }
                    }
                },
            )
        }
    }

    // ---- 视频自带多条字幕轨时选择一条 ----
    if (state.choosingEmbedded) {
        val tracks = state.embeddedTracks.orEmpty().filter { it.cues.isNotEmpty() }
        AppDialog(
            onDismissRequest = vm::dismissEmbeddedChoice,
            title = { Text("选择字幕轨") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("选一条作为字幕，之后可以翻译成${state.settings.targetLanguage}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    tracks.forEach { t ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.useEmbeddedTrack(t) }.padding(horizontal = 8.dp, vertical = 10.dp)) {
                            Text(t.title, fontSize = 16.sp)
                            Text(
                                "${t.cues.size} 句 · " + t.cues.first().let { c -> listOfNotNull(c.translation, c.text).joinToString(" / ") }.take(60),
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = vm::dismissEmbeddedChoice) { Text("取消") } },
        )
    }

    // ---- 角色与配音 ----
    if (showRoles) {
        AppSheet(
            onDismissRequest = { showRoles = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = "角色与配音",
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) { RolesPanel(vm, state) }
        }
    }

    // ---- 音乐：把正在放的歌加进播放列表 ----
    if (addingToPlaylist) {
        AddToPlaylistDialog(
            playlists = remember { vm.playlists() },
            onDismiss = { addingToPlaylist = false },
            onPick = { p -> vm.addCurrentToPlaylist(p.id); addingToPlaylist = false; indicator = null to "已加入「${p.name}」" },
            onCreate = { name -> vm.addCurrentToPlaylist(null, name); addingToPlaylist = false; indicator = null to "已加入「$name」" },
        )
    }

    // ---- 播放队列 / 直播频道与节目单面板 ----
    if (showChannels) {
        val channels = remember(state.queueVersion) { vm.queueEntries }
        val currentIndex = channels.indexOfFirst { it.uri == state.current?.uri }
        AppSheet(
            onDismissRequest = { showChannels = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = if (isLive) "频道与节目单" else "播放列表（${currentIndex + 1} / ${channels.size}）",
        ) {
            if (isLive) {
                LiveChannelEpgSheet(
                    channels = channels,
                    currentEntry = state.current,
                    currentIndex = currentIndex,
                    initialTab = channelSheetTab,
                    onTabChange = { channelSheetTab = it },
                    epgVer = epgVer,
                    nowMs = epgNowMs,
                    onSelectChannel = { idx -> vm.playQueueIndex(idx); showChannels = false },
                    onPlayCatchup = { entry -> vm.play(listOf(entry), 0); showChannels = false },
                )
            } else {
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 3).coerceAtLeast(0))
                LazyColumn(Modifier.heightIn(max = 620.dp), state = listState, contentPadding = PaddingValues(bottom = 12.dp)) {
                    itemsIndexed(channels) { i, c ->
                        val active = i == currentIndex
                        Row(
                            Modifier.fillMaxWidth().background(if (active) Color(0x33F28C00) else Color.Transparent)
                                .clickable { vm.playQueueIndex(i); showChannels = false }.padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NetImage(
                                c.logo.ifEmpty { null }, Modifier.size(width = 56.dp, height = 34.dp), contentScale = ContentScale.Fit, maxSize = 200,
                                fallback = when { c.isLive -> AppIcons.Live; c.isVideo -> AppIcons.Movie; else -> AppIcons.MusicNote }, background = false,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.displayTitle, color = if (active) Orange else MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (c.folder.isNotBlank()) Text(c.folder, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- 章节与片段 ----
    if (showNav) {
        AppSheet(onDismissRequest = { showNav = false }, title = "章节与片段") {
            NavigatorSheet(vm, positionMs) { ms -> player.seekTo(ms); showNav = false }
        }
    }

    // ---- 书签与关键帧 ----
    if (showBookmarks) {
        AppSheet(onDismissRequest = { showBookmarks = false }, title = "书签与关键帧") {
            BookmarksSheet(
                vm,
                onAdd = { scope.launch { vm.extras.addBookmark(playerView?.videoSurfaceView) } },
                onSeek = { ms -> player.seekTo(ms); showBookmarks = false },
                onRename = { renaming = it },
            )
        }
    }
    renaming?.let { b ->
        TextInputDialog("书签备注", "备注", confirm = "保存", initial = b.note, onDismiss = { renaming = null }) { note ->
            vm.extras.renameBookmark(b, note)
            renaming = null
        }
    }

    // ---- 片头片尾与跳过 ----
    if (showSkip) {
        AppSheet(
            onDismissRequest = { showSkip = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = "片头片尾与跳过",
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SkipSheet(
                    vm, positionMs, markStart,
                    onMarkStart = { markStart = positionMs; showSkip = false; indicator = null to "已记下起点，播放到结尾后再打开这里" },
                    onMarkEnd = { kind -> markStart?.let { vm.extras.markRange(kind, it, positionMs) }; markStart = null },
                    onCancelMark = { markStart = null },
                    onSeek = { ms -> player.seekTo(ms) },
                )
            }
        }
    }

    // ---- 字幕样式（边调边看） ----
    if (showStyle) {
        AppSheet(
            onDismissRequest = { showStyle = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = "字幕样式",
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                SubtitleStyleEditor(state.settings) { vm.updateSettings(it) }
            }
        }
    }

    // ---- 在线下载字幕 ----
    if (showOnline) {
        OnlineSubtitleSheet(vm, onDismiss = { showOnline = false }, onOpenSettings = { showOnline = false; onOpenSettings() })
    }

    // ---- 字幕全文 / 词表 / 逐句列表 ----
    if (showCues) {
        val seekToCueWord: (Cue, String) -> Unit = { cue, word ->
            val targetMs = (cue.startMs + state.subtitleDelayMs).coerceAtLeast(0L)
            vm.seekToSubtitleTime(targetMs)
            player.play()
            indicator = null to if (word.isNotBlank()) {
                "已跳至 ${formatSubtitleClock(cue.startMs)} · 「$word」"
            } else {
                "已跳至 ${formatSubtitleClock(cue.startMs)}"
            }
        }
        val filteredListCues = remember(state.cues, subtitleQuery) {
            val q = subtitleQuery.trim()
            if (q.isEmpty()) state.cues
            else state.cues.filter {
                it.text.contains(q, ignoreCase = true) || it.translation?.contains(q, ignoreCase = true) == true
            }
        }
        AppSheet(
            onDismissRequest = { showCues = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            title = "字幕全文与词表",
            headerActions = {
                Text("${state.cues.size} 句", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            },
        ) {
            Column(Modifier.fillMaxHeight(0.88f)) {
                SubtitleBrowserControls(
                    tab = subtitleTab,
                    onTabChange = { subtitleTab = it },
                    query = subtitleQuery,
                    onQueryChange = { subtitleQuery = it },
                )
                Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    DisplayModeSelector(state.settings.showOriginal, state.settings.showTranslation) { o, t ->
                        vm.updateSettings(state.settings.copy(showOriginal = o, showTranslation = t))
                    }
                }
                when (subtitleTab) {
                    SubtitleSheetTab.TRANSCRIPT -> SubtitleTranscriptView(
                        cues = state.cues,
                        current = current,
                        settings = state.settings,
                        roles = state.roles,
                        query = subtitleQuery,
                        onSeekWord = seekToCueWord,
                        modifier = Modifier.weight(1f),
                    )
                    SubtitleSheetTab.WORD_INDEX -> SubtitleWordIndexView(
                        cues = state.cues,
                        current = current,
                        settings = state.settings,
                        query = subtitleQuery,
                        onSeekWord = seekToCueWord,
                        modifier = Modifier.weight(1f),
                    )
                    SubtitleSheetTab.LIST -> CueList(
                        cues = filteredListCues,
                        current = current,
                        settings = state.settings,
                        roles = state.roles,
                        onSeek = { seekToCueWord(it, "") },
                        onRetranslate = { vm.retranslate(it.id) },
                        onEdit = { editing = it },
                        onDelete = { vm.deleteCue(it.id); indicator = null to "已删除这句" },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
    editing?.let { cue ->
        CueEditDialog(
            cue, subtitleNow - effectiveDelayMs,
            onDismiss = { editing = null },
            onDelete = { vm.deleteCue(cue.id); editing = null },
        ) { text, translation, start, end ->
            vm.editCue(cue.id, text, translation, start, end)
            editing = null
        }
    }

    // ---- 先下载识别模型 ----
    confirmDownload?.let { model ->
        AppDialog(
            onDismissRequest = { confirmDownload = null },
            title = { Text("先下载识别模型") },
            text = {
                Text(
                    "识别语音要先下载「${model.label}」模型（约 ${model.sizeMb} MB），只下一次，之后识别不用联网、免费。\n\n" +
                        "也可以在「设置 → 语音识别」换成云端识别，不用下载，但要填对应服务的 Key。",
                )
            },
            confirmButton = { TextButton(onClick = { confirmDownload = null; vm.generateSubtitles(confirmTranslate) }) { Text("下载并开始") } },
            dismissButton = { TextButton(onClick = { confirmDownload = null }) { Text("取消") } },
        )
    }

    // ---- 音乐：编辑歌曲信息 ----
    if (editingSong) SongInfoDialog(
        music = music,
        search = { t, a -> vm.music.searchSongs(t, a) },
        onSave = { t, a, al, c -> vm.music.saveInfo(t, a, al, c); indicator = null to "已保存歌曲信息" },
        onReset = { vm.music.resetInfo() },
        onDismiss = { editingSong = false },
    )

    // ---- 音乐：搜索歌词 / 更换封面 ----
    musicSearch?.let { covers ->
        val tags = music.tags
        MusicSearchDialog(
            covers = covers,
            initialTitle = tags?.title.orEmpty(),
            initialArtist = tags?.artist.orEmpty(),
            search = { t, a -> if (covers) vm.music.searchCovers(t, a) else vm.music.searchLyrics(t, a) },
            onPick = { c -> if (covers) vm.music.applyCover(c) else vm.music.applyLyrics(c) },
            onDismiss = { musicSearch = null },
        )
    }

    // ---- 对话框 ----
    when (dialog) {
        null -> {}
        PlayerDialog.SPEED -> ChoiceDialog(
            "播放速度", SPEEDS.map { "${formatSpeed(it)}x" }, SPEEDS.indexOf(speed),
            onDismiss = { dialog = null },
        ) { i -> speed = SPEEDS[i]; player.setPlaybackSpeed(speed); dialog = null }
        PlayerDialog.SLEEP -> {
            val options = listOf<Pair<String, Int?>>("关闭" to null, "本集结束后" to 0, "15 分钟" to 15, "30 分钟" to 30, "45 分钟" to 45, "60 分钟" to 60, "90 分钟" to 90)
            val selected = when (val at = state.sleepAt) { null -> 0; -1L -> 1; else -> -1.also { at } }
            ChoiceDialog("睡眠计时器", options.map { it.first }, selected, onDismiss = { dialog = null }) { i ->
                vm.setSleepTimer(options[i].second)
                indicator = AppIcons.Timer to if (options[i].second == null) "已关闭睡眠计时" else "将在${options[i].first}暂停"
                dialog = null
            }
        }
        PlayerDialog.GOTO -> GotoDialog(onDismiss = { dialog = null }) { ms -> player.seekTo(ms); dialog = null }
        PlayerDialog.DELAY -> DelayDialog(state.subtitleDelayMs, onChange = vm::setSubtitleDelay, onDismiss = { dialog = null })
        PlayerDialog.INFO -> InfoDialog(vm, onDismiss = { dialog = null })
        PlayerDialog.EQUALIZER -> EqualizerDialog(vm, onDismiss = { dialog = null })
        PlayerDialog.KERNEL -> DesktopKernelSwitchDialog(
            vm = vm,
            state = state,
            activeKernel = activeKernel,
            onSelectKernel = { target ->
                val changed = target != state.selectedKernel
                vm.switchKernel(target, manual = true)
                if (changed) {
                    indicator = null to if (target == com.aisub.player.PlayerKernel.AUTO) {
                        "已切换为自动调度（当前：${vm.activeKernel.shortLabel}）"
                    } else {
                        "已切换至${target.shortLabel}内核"
                    }
                }
                dialog = null
            },
            onSelectDecodeMode = { mode ->
                if (mode != state.settings.decodeMode) {
                    vm.setDecodeMode(mode)
                    indicator = null to "已切换为${mode.label}"
                }
            },
            onDismiss = { dialog = null },
        )
        PlayerDialog.EXPORT -> ChoiceDialog(
            "导出字幕（SRT）", listOf("双语", "仅译文", "仅原文"), -1, onDismiss = { dialog = null },
        ) { i ->
            pendingExport = listOf(SrtMode.BILINGUAL, SrtMode.TRANSLATION, SrtMode.ORIGINAL)[i]
            val base = state.current?.title?.substringBeforeLast('.') ?: "subtitles"
            exportLauncher.launch("$base.${listOf("bilingual", "translated", "original")[i]}.srt")
            dialog = null
        }
        PlayerDialog.SAVE_PLAYLIST -> TextInputDialog(
            "保存播放列表", "名称（当前队列 ${vm.queueSize} 项）", confirm = "保存",
            onDismiss = { dialog = null },
        ) { name -> vm.saveQueueAsPlaylist(name); indicator = AppIcons.PlaylistAdd to "已保存"; dialog = null }
        // 语音识别前选语言：只对这个视频生效，选完直接开始识别
        PlayerDialog.ASR_LANGUAGE -> AsrLanguageDialog(
            state.asrSettings.asrLanguage, state.settings, translate = generateTranslate, onDismiss = { dialog = null },
        ) { code, engine, pick ->
            var updated = state.settings.copy(asrEngine = engine)
            if (pick != null && pick.valid) updated = pick.applyTo(updated)
            if (updated != state.settings) vm.updateSettings(updated)
            vm.setVideoAsrLanguage(code)
            dialog = null
            startGenerate(generateTranslate)
        }
        PlayerDialog.TRANSLATE_MODEL -> TranslateModelDialog(
            settings = state.settings, title = modelDialogTitle,
            onDismiss = { dialog = null; afterModel = null },
        ) { updated ->
            if (updated != state.settings) vm.updateSettings(updated)
            dialog = null
            val then = afterModel
            afterModel = null
            then?.invoke()
        }
        PlayerDialog.ERROR -> AppDialog(
            onDismissRequest = { dialog = null },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("知道了") } },
            title = { Text("出错了") },
            text = { Text(state.error ?: "") },
        )
    }
    } // LocalForceDarkPopup
    } // AppTheme
}

/** 导出模式在选择后、文件选择器返回前暂存。 */
private var pendingExport = SrtMode.BILINGUAL

/** 拖动进度条时浮在上方的预览：画面、时间、所在章节，跟着手指左右移动。 */
@Composable
private fun SeekPreview(fraction: Float, image: android.graphics.Bitmap?, time: String, chapter: String?) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        val w = 168.dp
        val x = (maxWidth * fraction - w / 2).coerceIn(0.dp, (maxWidth - w).coerceAtLeast(0.dp))
        val previewShape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                .offset(x = x)
                .width(w)
                .glassShadow(previewShape, GlassStyle.Floating, 12.dp)
                .liquidGlass(shape = previewShape, style = GlassStyle.Floating, tint = GlassTokens.DarkOverlayTint),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF222222)), contentAlignment = Alignment.Center) {
                if (image != null) Image(image.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
            }
            Text(time, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 2.dp))
            if (!chapter.isNullOrBlank()) Text(chapter, color = Color(0xFFCCCCCC), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp))
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun FrameButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var clickPulse by remember { mutableStateOf(false) }
    LaunchedEffect(clickPulse) {
        if (clickPulse) {
            delay(85)
            clickPulse = false
        }
    }
    val activePress = isPressed || clickPulse
    val scaleX by animateFloatAsState(
        targetValue = if (activePress) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 360f),
        label = "frameBtnScaleX",
    )
    val scaleY by animateFloatAsState(
        targetValue = if (activePress) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.50f, stiffness = 320f),
        label = "frameBtnScaleY",
    )
    Column(
        Modifier
            .graphicsLayer {
                this.scaleX = scaleX
                this.scaleY = scaleY
            }
            .tvFocusRing(RoundedCornerShape(10.dp), color = Color.White, scale = true, fillBackground = true)
            .let {
                if (activePress) {
                    it.liquidGlass(shape = RoundedCornerShape(10.dp), style = GlassStyle.Pill, tint = GlassTokens.DarkDropletTint, lightShift = 0.8f)
                } else it
            }
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { clickPulse = true; onClick() },
            )
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(24.dp))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}

/**
 * 液态玻璃风格的细进度条：半透明流光细线 + 橙色已播放段 + 弹性水滴滑块；点按或拖动跳转。
 * 线上标出章节（白色刻度）、片头片尾等跳过区间（浅色段）和书签（黄点）。
 */
@Composable
private fun SeekBar(
    fraction: Float,
    durationMs: Long,
    chapters: List<Long>,
    skips: List<Pair<Long, Long>>,
    bookmarks: List<Long>,
    isDragging: Boolean = false,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    ThinSeekBar(
        fraction = fraction,
        isDragging = isDragging,
        onDrag = onDrag,
        onDragEnd = onDragEnd,
    ) {
        if (durationMs > 0) {
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val cy = size.height / 2
                for ((s, e) in skips) {
                    val x0 = s.toFloat() / durationMs * size.width
                    val x1 = e.toFloat() / durationMs * size.width
                    drawRect(Color(0x8880DEEA), topLeft = Offset(x0, cy - 1.5.dp.toPx()), size = Size((x1 - x0).coerceAtLeast(2f), 3.dp.toPx()))
                }
                for (c in chapters) {
                    if (c <= 0) continue
                    val x = c.toFloat() / durationMs * size.width
                    drawRect(Color.White, topLeft = Offset(x - 1f, cy - 4.dp.toPx()), size = Size(2.dp.toPx(), 8.dp.toPx()))
                }
                for (b in bookmarks) {
                    drawCircle(Color(0xFFFFE066), radius = 3.dp.toPx(), center = Offset(b.toFloat() / durationMs * size.width, cy - 5.dp.toPx()))
                }
            }
        }
    }
}

/** 标题下方的 AI 任务状态小标签：识别中 / 翻译中 / 失败。 */
@Composable
private fun TaskChip(state: UiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val text = when {
        state.translating && state.cues.isNotEmpty() && !state.transcribing -> "AI 翻译中 ${state.cues.count { it.translation != null }}/${state.cues.size}"
        state.extractingEmbedded -> "读取视频自带字幕 ${((state.progress ?: 0f) * 100).toInt()}%"
        state.transcribing -> state.progress?.takeIf { it >= 0 && state.status.startsWith("正在识别") }
            ?.let { (if (state.streamingAsr) "AI 流式识别字幕中 " else "AI 识别字幕中 ") + "${(it * 100).toInt()}%" }
            ?: state.status.let { if (state.streamingAsr && "流式" !in it) "$it · 流式识别" else it }
        state.translating -> "AI 翻译中 ${state.cues.count { it.translation != null }}/${state.cues.size}"
        state.failedTask != null -> if (state.failedTask == Task.TRANSCRIBE) "字幕识别失败，点此查看" else "翻译失败，点此查看"
        else -> return
    }
    Row(
        modifier
            .tvFocusRing(RoundedCornerShape(50), color = Color.White, scale = true, fillBackground = true)
            .liquidGlass(
                shape = RoundedCornerShape(50),
                style = GlassStyle.Pill,
                tint = if (state.failedTask != null) Color(0x66D93025) else Color(0x66F28C00),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.transcribing || state.translating || state.extractingEmbedded) {
            CircularProgressIndicator(Modifier.size(12.dp), color = Color.White, strokeWidth = 1.5.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = Color.White, fontSize = 12.sp)
    }
}

/** 画面上的 AI 字幕。译文行、原文行的样式和位置见 [StyledSubtitleLines]。 */
@Composable
private fun BoxScope.SubtitleOverlay(cue: Cue?, settings: AppSettings, bottomPadding: Dp, topPadding: Dp, below: Dp? = null) {
    if (cue == null || !settings.showAiSubtitles) return
    // 原文已是目标语言时译文和原文相同，只显示一行；若原文/译文开关均被关闭但存在有效字幕文本，兜底显示一行避免空白
    val lines = if (cue.translation == cue.text) listOf(cue.text to true) else buildList {
        if (settings.showTranslation && !cue.translation.isNullOrBlank()) add(cue.translation to true)
        if (settings.showOriginal || cue.translation.isNullOrBlank()) {
            if (cue.text.isNotBlank()) add(cue.text to false)
        }
    }.ifEmpty {
        val fallback = cue.translation?.takeIf { it.isNotBlank() } ?: cue.text.takeIf { it.isNotBlank() } ?: return
        listOf(fallback to !cue.translation.isNullOrBlank())
    }
    // 放在画面正下方时两行叠在一起（不再分上下）
    if (below != null) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = below)) {
        StyledSubtitleLines(lines, settings.copy(topLineFromTop = -1), 0.dp)
    } else StyledSubtitleLines(lines, settings, bottomPadding, topPadding)
}

/**
 * 手势：单击显示/隐藏控制栏；双击左/右快退快进 10 秒、中间暂停；
 * 左半边上下滑调亮度、右半边调音量、横滑拖动进度；长按 2 倍速。
 */
@Composable
private fun GestureLayer(
    locked: Boolean,
    onTap: () -> Unit,
    onIndicator: (Pair<ImageVector?, String>) -> Unit,
    onSeekPreview: (Long?) -> Unit,
    speed: () -> Float,
    player: Player,
    onSeek: (Long) -> Unit = { player.seekTo(it) },
    onTogglePlay: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnIndicator by rememberUpdatedState(onIndicator)
    val currentOnSeekPreview by rememberUpdatedState(onSeekPreview)
    val currentSpeed by rememberUpdatedState(speed)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnTogglePlay by rememberUpdatedState(onTogglePlay)
    var dragMode by remember { mutableStateOf(DragMode.NONE) }
    var seekTarget by remember { mutableLongStateOf(0L) }
    var brightness by remember { mutableFloatStateOf(0.5f) }
    var volumeF by remember { mutableFloatStateOf(0f) }
    var longPressing by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(locked, player) {
                detectTapGestures(
                    onTap = { currentOnTap() },
                    onDoubleTap = { offset ->
                        if (locked) return@detectTapGestures
                        val third = size.width / 3f
                        when {
                            offset.x < third -> { currentOnSeek((player.currentPosition - 10_000).coerceAtLeast(0)); currentOnIndicator(null to "« 10 秒") }
                            offset.x > third * 2 -> { currentOnSeek(player.currentPosition + 10_000); currentOnIndicator(null to "10 秒 »") }
                            else -> currentOnTogglePlay()
                        }
                    },
                    onLongPress = {
                        if (locked || !player.isPlaying) return@detectTapGestures
                        longPressing = true
                        player.setPlaybackSpeed(2f)
                        currentOnIndicator(null to "2 倍速播放中")
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (longPressing) {
                            longPressing = false
                            player.setPlaybackSpeed(currentSpeed())
                        }
                    },
                )
            }
            .pointerInput(locked, player) {
                if (locked) return@pointerInput
                var accX = 0f
                var accY = 0f
                var startX = 0f
                detectDragGestures(
                    onDragStart = { o ->
                        accX = 0f; accY = 0f; startX = o.x
                        dragMode = DragMode.NONE
                        seekTarget = player.currentPosition
                        brightness = com.aisub.player.desktop.DesktopPlayerEngine.videoBrightness
                        volumeF = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                    },
                    onDragEnd = {
                        if (dragMode == DragMode.SEEK && (player.duration > 0 || player.isCurrentMediaItemSeekable)) {
                            currentOnSeek(seekTarget)
                        }
                        dragMode = DragMode.NONE
                        currentOnSeekPreview(null)
                    },
                    onDragCancel = { dragMode = DragMode.NONE; currentOnSeekPreview(null) },
                    onDrag = { change, delta ->
                        change.consume()
                        accX += delta.x
                        accY += delta.y
                        if (dragMode == DragMode.NONE && (abs(accX) > 24 || abs(accY) > 24)) {
                            dragMode = when {
                                abs(accX) > abs(accY) -> DragMode.SEEK
                                startX < size.width / 2f -> DragMode.BRIGHTNESS
                                else -> DragMode.VOLUME
                            }
                        }
                        when (dragMode) {
                            DragMode.SEEK -> {
                                if (player.duration <= 0 && !player.isCurrentMediaItemSeekable) return@detectDragGestures
                                val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                                seekTarget = (seekTarget + (delta.x / size.width * 120_000).toLong()).coerceIn(0, duration)
                                val diff = seekTarget - player.currentPosition
                                currentOnIndicator(null to "${if (diff >= 0) "+" else "-"}${formatDuration(abs(diff).coerceAtLeast(1000))}  ${formatClock(seekTarget)}")
                                currentOnSeekPreview(seekTarget)
                            }
                            DragMode.BRIGHTNESS -> {
                                val minB = com.aisub.player.desktop.DesktopPlayerEngine.MIN_BRIGHTNESS
                                val maxB = com.aisub.player.desktop.DesktopPlayerEngine.MAX_BRIGHTNESS
                                brightness = (brightness - delta.y / size.height * 1.2f).coerceIn(minB, maxB)
                                val snapped = if (abs(brightness - 1f) < 0.02f) 1f else brightness
                                com.aisub.player.desktop.DesktopPlayerEngine.setVideoBrightness(snapped)
                                currentOnIndicator(AppIcons.Brightness to "亮度 ${(snapped * 100).roundToInt()}%")
                            }
                            DragMode.VOLUME -> {
                                volumeF = (volumeF - delta.y / size.height * maxVolume * 1.5f).coerceIn(0f, maxVolume.toFloat())
                                val pct = (volumeF / maxVolume * 100).roundToInt()
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeF.roundToInt(), 0)
                                val ic = when {
                                    pct == 0 -> AppIcons.VolumeOff
                                    pct < 50 -> AppIcons.VolumeDown
                                    else -> AppIcons.Volume
                                }
                                currentOnIndicator(ic to "音量 $pct%")
                            }
                            DragMode.NONE -> {}
                        }
                    },
                )
            },
    )
}

// ---------------- 更多菜单 ----------------

private enum class MoreAction { ASPECT, SLEEP, SPEED, GOTO, NAVIGATE, BOOKMARKS, SKIP, SWITCH_KERNEL, RECORD_LIVE, EQUALIZER, AUDIO_ONLY, PIP, REPEAT, INFO, SYNC_DIAG, AB_LOOP, SAVE_PLAYLIST, SETTINGS }

@Composable
private fun MorePanel(
    state: UiState,
    audioOnly: Boolean,
    repeatMode: Int,
    activeKernel: com.aisub.player.PlayerKernel = com.aisub.player.PlayerKernel.MEDIA3,
    showSyncDiag: Boolean = false,
    onClose: () -> Unit = {},
    onAction: (MoreAction) -> Unit,
) {
    // 最常用的四个放在最上面一排，其余按用途分组
    val quick = listOf(
        Triple(MoreAction.SPEED, AppIcons.Speed, "倍速"),
        Triple(MoreAction.ASPECT, AppIcons.AspectRatio, "画面比例"),
        Triple(MoreAction.PIP, AppIcons.Pip, "悬浮窗"),
        Triple(MoreAction.SLEEP, AppIcons.Timer, if (state.sleepAt != null) "定时中" else "定时关闭"),
    )
    val kernelSummary = if (state.selectedKernel == com.aisub.player.PlayerKernel.AUTO) "自动 · ${activeKernel.shortLabel}" else activeKernel.shortLabel
    val groups = listOf(
        "播放" to buildList {
            add(Triple(MoreAction.SWITCH_KERNEL, AppIcons.PlayArrow, "播放内核：$kernelSummary · ${state.settings.decodeMode.shortLabel}（点此切换）"))
            if (state.current?.isLive == true) {
                val recording = com.aisub.player.live.LiveRecorder.state.value.recording
                add(Triple(MoreAction.RECORD_LIVE, if (recording) AppIcons.StopSquare else AppIcons.RecordDot, if (recording) "停止直播录屏并保存" else "开始直播录屏"))
            }
            add(Triple(MoreAction.REPEAT, AppIcons.Repeat, "循环：${repeatLabel(repeatMode)}"))
            add(Triple(MoreAction.AB_LOOP, AppIcons.Repeat, if (state.loopA == null) "A-B 循环" else if (state.loopB == null) "A-B 循环：设置 B 点" else "关闭 A-B 循环"))
            add(Triple(MoreAction.GOTO, AppIcons.AccessTime, "转到时间"))
            add(Triple(MoreAction.AUDIO_ONLY, AppIcons.MusicNote, if (audioOnly) "恢复视频画面" else "只播放声音"))
        },
        "跳转" to listOf(
            Triple(MoreAction.NAVIGATE, AppIcons.GridView, "章节与片段"),
            Triple(MoreAction.BOOKMARKS, AppIcons.Star, "书签与关键帧"),
            Triple(MoreAction.SKIP, AppIcons.SkipNext, "片头片尾与跳过"),
        ),
        "其他" to listOf(
            Triple(MoreAction.EQUALIZER, AppIcons.Equalizer, "均衡器"),
            Triple(MoreAction.INFO, AppIcons.Info, "视频信息"),
            Triple(MoreAction.SYNC_DIAG, AppIcons.History, if (showSyncDiag) "关闭同步诊断" else "同步诊断"),
            Triple(MoreAction.SAVE_PLAYLIST, AppIcons.PlaylistAdd, "保存为播放列表"),
            Triple(MoreAction.SETTINGS, AppIcons.Settings, "设置"),
        ),
    )
    PopupTheme {
    val c = LocalPopupColors.current
    val glass = LocalLiquidGlassEnabled.current
    val shape = RoundedCornerShape(22.dp)
    val maxPanelH = (LocalConfiguration.current.screenHeightDp - 32).coerceAtLeast(240).dp
    Column(
        Modifier
            .padding(16.dp)
            .width(380.dp)
            .heightIn(max = maxPanelH)
            .let { base ->
                if (glass) {
                    base.glassShadow(shape, GlassStyle.Sheet, c.shadow)
                        .liquidGlass(shape = shape, style = GlassStyle.Sheet, tint = c.surface)
                } else {
                    base.shadow(c.shadow, shape).clip(shape).background(c.surface)
                }
            }
            .consumeCardPointerEvents(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("更多", color = c.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            PopupCloseButton(onClick = onClose)
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                quick.forEach { (action, icon, label) ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onAction(action) }.padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                    }
                }
            }
            groups.forEach { (title, items) ->
                Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 2.dp))
                items.forEach { (action, icon, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onAction(action) }.heightIn(min = 46.dp).padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(18.dp))
                        Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    }
}

private fun repeatLabel(mode: Int) = when (mode) {
    Player.REPEAT_MODE_ONE -> "单个循环"
    Player.REPEAT_MODE_ALL -> "列表循环"
    else -> "不循环"
}

/** 系统自带的均衡器面板（有的手机厂商有，比如杜比音效）；没有时提示 */
private fun openSystemEqualizer(context: Context, sessionId: Int) {
    val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
        .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MOVIE)
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        Toast.makeText(context, "这台设备没有系统均衡器", Toast.LENGTH_SHORT).show()
    }
}

/**
 * 应用内均衡器：开关、系统预设、每个频段一条滑杆。
 * 设置马上生效并记住；兼容模式（VLC 内核）下用不了。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun EqualizerDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val ctrl = vm.equalizer
    val eq = remember { if (vm.usingVlc) null else ctrl.attach() }
    var enabled by remember { mutableStateOf(ctrl.enabled) }
    var preset by remember { mutableStateOf(ctrl.preset) }
    val range = remember(eq) { eq?.let { runCatching { it.bandLevelRange }.getOrNull() } }
    val bands = remember(eq) { eq?.let { runCatching { it.numberOfBands.toInt() }.getOrNull() } ?: 0 }
    val presets = remember(eq) {
        eq?.let { e -> runCatching { (0 until e.numberOfPresets).map { e.getPresetName(it.toShort()) } }.getOrNull() }.orEmpty()
    }
    val levels = remember(eq) {
        androidx.compose.runtime.mutableStateListOf<Short>().apply {
            eq?.let { e -> runCatching { repeat(bands) { add(e.getBandLevel(it.toShort())) } } }
        }
    }
    // 调了预设或滑杆就自动打开
    fun turnOn() { if (!enabled) { enabled = true; ctrl.setEnabled(true) } }
    fun reloadLevels() {
        eq?.let { e -> runCatching { repeat(bands) { levels[it] = e.getBandLevel(it.toShort()) } } }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("均衡器", Modifier.weight(1f))
                if (eq != null) Switch(checked = enabled, onCheckedChange = { enabled = it; ctrl.setEnabled(it) })
            }
        },
        text = {
            if (eq == null || range == null || bands == 0) {
                Text(if (vm.usingVlc) "兼容模式（VLC 内核）下不能用均衡器" else "这台设备不支持应用内均衡器，可以试试系统均衡器")
            } else Column(Modifier.verticalScroll(rememberScrollState())) {
                if (presets.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = preset == -1 && levels.all { it == 0.toShort() }, onClick = { turnOn(); ctrl.reset(); preset = -1; reloadLevels() }, label = { Text("平直") })
                        presets.forEachIndexed { i, name ->
                            FilterChip(
                                selected = preset == i,
                                onClick = { turnOn(); ctrl.usePreset(i); preset = i; reloadLevels() },
                                label = { Text(name) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                val min = range[0].toFloat()
                val max = range[1].toFloat()
                repeat(bands) { b ->
                    val hz = runCatching { eq.getCenterFreq(b.toShort()) / 1000 }.getOrDefault(0)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (hz >= 1000) "${hz / 1000}k" else "$hz", fontSize = 13.sp, modifier = Modifier.width(44.dp))
                        Slider(
                            value = levels[b].toFloat(), valueRange = min..max,
                            onValueChange = { v -> turnOn(); levels[b] = v.toInt().toShort(); ctrl.setBandLevel(b, levels[b]); preset = -1 },
                            modifier = Modifier.weight(1f),
                        )
                        Text("%+d".format(levels[b] / 100), fontSize = 13.sp, modifier = Modifier.width(36.dp))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                openSystemEqualizer(context, if (vm.usingVlc) 0 else vm.exoPlayer.audioSessionId)
            }) { Text("系统均衡器") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

private fun enterPip(activity: Activity?) {
    if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    runCatching {
        activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
    }.onFailure { Toast.makeText(activity, "这台设备不支持画中画", Toast.LENGTH_SHORT).show() }
}

// ---------------- 字幕与音轨面板 ----------------

private enum class SubtitleAction { GENERATE, TRANSLATE, LIST, DELAY, IMPORT, ONLINE, EXPORT, ERROR, ROLES, EMBEDDED, STYLE }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun TrackPanel(vm: MainViewModel, state: UiState, ai: Boolean, onSubtitleAction: (SubtitleAction) -> Unit) {
    val player by vm.playerFlow.collectAsStateWithLifecycle()
    // 桌面端侧边栏空间充足，默认直接展开字幕与音频两栏，点开即可切换，无需二次点按展开
    var audioOpen by remember(state.current?.uri) { mutableStateOf(true) }
    var embeddedOpen by remember { mutableStateOf(true) }
    var version by remember { mutableIntStateOf(0) } // 选轨或底层音轨/字幕轨异步就绪后刷新
    androidx.compose.runtime.DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                version++
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    val textGroups = remember(version, state.current?.uri, player) { player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT } }
    val hasTextSubtitles = remember(textGroups) {
        textGroups.any { g ->
            (0 until g.length).any { i ->
                val f = g.getTrackFormat(i)
                (f.codecs ?: f.sampleMimeType) !in IMAGE_SUBTITLE_TYPES
            }
        }
    }
    val live = state.current?.isLive == true
    val canRead = if (live) !vm.usingExternalKernel && hasTextSubtitles else hasTextSubtitles || vm.usingExternalKernel

    Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 2.dp, bottom = 12.dp)) {
        // ---------------- AI 字幕：识别、外挂文件或提取出的字幕，由本应用显示 ----------------
        if (ai) {
            PanelHint(
                if (state.cues.isEmpty()) "语音识别、字幕文件或从视频提取的字幕，可以翻译、朗读，样式和位置可调"
                else "当前 ${state.cues.size} 句" + (state.cues.count { it.translation != null }.takeIf { it > 0 }?.let { "，已翻译 $it 句" } ?: ""),
            )

            GroupLabel("获取字幕")
            val gen = when {
                state.transcribing -> "停止识别（${state.progress?.takeIf { it >= 0 }?.let { "${(it * 100).toInt()}%" } ?: "准备中"}）"
                state.cues.isEmpty() -> "语音识别生成字幕"
                else -> "重新语音识别"
            }
            // 点了先选视频里说的语言（选错会降低准确率），再开始识别
            ActionRow(
                AppIcons.AutoAwesome, gen,
                subtitle = if (state.transcribing) "语音语言：" + AsrLanguages.label(state.asrSettings.asrLanguage)
                else "选择视频里说的语言，生成带时间轴的字幕",
            ) { onSubtitleAction(SubtitleAction.GENERATE) }
            if (state.failedTask != null) {
                ActionRow(AppIcons.Info, "上次${if (state.failedTask == Task.TRANSCRIBE) "识别" else "翻译"}失败，查看原因", tint = Color(0xFFFF6B5E)) {
                    onSubtitleAction(SubtitleAction.ERROR)
                }
            }

            GroupLabel("翻译与朗读")
            ActionRow(
                AppIcons.Translate,
                when {
                    state.translating || state.extractingEmbedded || state.liveCaptions -> "停止翻译"
                    state.cues.isNotEmpty() && state.cues.none { it.translation == null } -> "重新翻译"
                    else -> "翻译字幕"
                },
                subtitle = if (state.cues.isEmpty() && canRead) "读取视频自带字幕并翻译成${state.settings.targetLanguage}，可以选择翻译模型"
                else "翻译成${state.settings.targetLanguage}，可以选择翻译模型",
                enabled = state.translating || state.extractingEmbedded || state.liveCaptions || state.cues.isNotEmpty() || canRead,
            ) { onSubtitleAction(SubtitleAction.TRANSLATE) }
            if (Pinyin.available && state.settings.targetIsChinese) {
                ActionRow(
                    AppIcons.Translate, if (state.settings.showPinyin) "关闭译文拼音" else "译文加拼音",
                    subtitle = "在中文译文的每个字上方标注拼音",
                ) { vm.updateSettings(state.settings.copy(showPinyin = !state.settings.showPinyin)) }
            }
            ActionRow(
                AppIcons.Volume, if (state.settings.ttsEnabled) "停止朗读译文" else "朗读译文",
                subtitle = "${state.settings.ttsEngine.label} · 跟随字幕时间朗读",
                enabled = state.settings.ttsEnabled || state.cues.any { it.translation != null },
            ) { vm.updateSettings(state.settings.copy(ttsEnabled = !state.settings.ttsEnabled)) }
            ActionRow(
                AppIcons.People, "角色与配音",
                subtitle = if (state.roles.isEmpty()) "识别说话人，给每个角色配不同的语音" else "${state.roles.size} 个角色",
                enabled = state.cues.isNotEmpty(),
            ) { onSubtitleAction(SubtitleAction.ROLES) }

            GroupLabel("显示")
            SwitchRow(AppIcons.Subtitles, "在画面上显示 AI 字幕", subtitle = "关掉后仍可翻译、朗读", checked = state.settings.showAiSubtitles) {
                vm.updateSettings(state.settings.copy(showAiSubtitles = it))
            }
            Box(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                DisplayModeSelector(state.settings.showOriginal, state.settings.showTranslation) { o, t ->
                    vm.updateSettings(state.settings.copy(showOriginal = o, showTranslation = t))
                }
            }
            ActionRow(AppIcons.Edit, "字幕样式", subtitle = "译文、原文两行分别调字号、颜色、底板和位置") { onSubtitleAction(SubtitleAction.STYLE) }
            ActionRow(AppIcons.History, "字幕延迟", subtitle = if (state.subtitleDelayMs == 0L) "字幕和声音对不上时调整" else "%+.1f 秒".format(state.subtitleDelayMs / 1000f)) {
                onSubtitleAction(SubtitleAction.DELAY)
            }

            GroupLabel("列表与导出")
            ActionRow(AppIcons.ListIcon, "字幕全文与词表", subtitle = if (state.cues.isEmpty()) "还没有字幕" else "${state.cues.size} 句，支持点击词语跳转、搜索、编辑、复制、删除", enabled = state.cues.isNotEmpty()) {
                onSubtitleAction(SubtitleAction.LIST)
            }
            ActionRow(AppIcons.Download, "导出字幕", subtitle = "双语 / 仅译文 / 仅原文 SRT", enabled = state.cues.isNotEmpty()) { onSubtitleAction(SubtitleAction.EXPORT) }
            if (state.cues.any { !it.translation.isNullOrBlank() }) {
                ActionRow(AppIcons.Translate, "清除译文（仅留原文）", subtitle = "清空 AI 译文，完整保留原有字幕文本") { vm.clearTranslations() }
            }
            if (!live && state.hasOriginalSubtitleBackup) {
                ActionRow(AppIcons.History, "恢复原有字幕", subtitle = "还原语音识别或翻译前备份的原始字幕") { vm.restoreOriginalSubtitles() }
            }
            return@Column
        }

        // ---------------- 视频自带与外挂字幕：轨道切换、字幕时间与样式调节 ----------------
        SheetHeader("字幕", embeddedOpen) { embeddedOpen = !embeddedOpen }
        if (embeddedOpen) {
            PanelHint("选择视频自带字幕轨或外挂字幕，可调整字幕延迟与字体样式（图形字幕及特效 ASS 部分样式由原文件决定）")
            val hasLoadedCues = state.cues.isNotEmpty()
            val textDisabled = remember(version, player) { C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes }
            if (hasLoadedCues) {
                TrackRow("不显示", !state.settings.showAiSubtitles && (textDisabled || textGroups.none { it.isSelected })) {
                    vm.extras.disableTrackType(C.TRACK_TYPE_TEXT)
                    if (state.settings.showAiSubtitles) {
                        vm.updateSettings(state.settings.copy(showAiSubtitles = false))
                    }
                    version++
                }
                TrackRow("已载入字幕（${state.cues.size} 句）", state.settings.showAiSubtitles) {
                    if (!state.settings.showAiSubtitles) {
                        vm.updateSettings(state.settings.copy(showAiSubtitles = true))
                    }
                    if (state.settings.preferLoadedSubtitles) {
                        vm.extras.disableTrackType(C.TRACK_TYPE_TEXT)
                    }
                    version++
                }
            }
            if (textGroups.isEmpty()) {
                if (!hasLoadedCues) TrackRow("这个视频没有自带字幕", false, enabled = false) {}
            } else {
                if (!hasLoadedCues) {
                    TrackRow("不显示", textDisabled || textGroups.none { it.isSelected }) {
                        vm.extras.disableTrackType(C.TRACK_TYPE_TEXT)
                        version++
                    }
                }
                // 同名的轨道（例如两条「Canadian」）后面加「第 n 条」，分得清
                val names = textGroups.flatMapIndexed { gi, g -> (0 until g.length).map { subtitleTrackName(g.getTrackFormat(it), gi) } }
                val seen = HashMap<String, Int>()
                val nativeCoveredByAi = hasLoadedCues && state.settings.showAiSubtitles && state.settings.preferLoadedSubtitles
                textGroups.forEachIndexed { gi, group ->
                    for (i in 0 until group.length) {
                        val f = group.getTrackFormat(i)
                        val base = subtitleTrackName(f, gi)
                        val n = (seen[base] ?: 0) + 1
                        seen[base] = n
                        val name = if (names.count { it == base } > 1) "$base（第 $n 条）" else base
                        TrackRow(name, !textDisabled && !nativeCoveredByAi && group.isTrackSelected(i)) {
                            if (hasLoadedCues && state.settings.showAiSubtitles) {
                                vm.updateSettings(state.settings.copy(showAiSubtitles = false))
                            }
                            vm.extras.selectTrack(C.TRACK_TYPE_TEXT, group, i)
                            version++
                        }
                    }
                }
            }
            // 读出自带字幕的文字交给 AI 字幕，比语音识别准
            if (canRead || state.extractingEmbedded || state.liveCaptions) {
                ActionRow(
                    AppIcons.Translate,
                    when {
                        state.liveCaptions -> "停止翻译自带字幕"
                        state.extractingEmbedded -> "停止读取（${state.progress?.let { "${(it * 100).toInt()}%" } ?: "准备中"}）"
                        else -> "翻译自带字幕"
                    },
                    subtitle = if (live) "提前读出自带字幕翻译成${state.settings.targetLanguage}，和画面对齐（画面会延后几秒，比语音识别准）"
                    else "读出自带字幕的文字，翻译成${state.settings.targetLanguage}，也能朗读、导出（比语音识别准）",
                ) { onSubtitleAction(SubtitleAction.EMBEDDED) }
            }
            if (!live && state.hasOriginalSubtitleBackup) {
                ActionRow(AppIcons.History, "恢复原有字幕", subtitle = "还原语音识别或翻译前备份的原始字幕") { vm.restoreOriginalSubtitles() }
            }
            GroupLabel("时间与样式")
            if (hasLoadedCues && state.settings.showAiSubtitles && state.cues.any { !it.translation.isNullOrBlank() }) {
                Box(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    DisplayModeSelector(state.settings.showOriginal, state.settings.showTranslation) { o, t ->
                        vm.updateSettings(state.settings.copy(showOriginal = o, showTranslation = t))
                    }
                }
            }
            ActionRow(
                AppIcons.History,
                "字幕延迟",
                subtitle = if (state.subtitleDelayMs == 0L) "字幕和声音对不上时调整（也可按 [ / ] 微调）" else "%+.1f 秒".format(state.subtitleDelayMs / 1000f),
            ) { onSubtitleAction(SubtitleAction.DELAY) }
            ActionRow(
                AppIcons.Edit,
                "字幕样式",
                subtitle = "调整字号、颜色、底板、粗细和位置",
            ) { onSubtitleAction(SubtitleAction.STYLE) }
            GroupLabel("字幕文件")
            ActionRow(AppIcons.File, "选择字幕文件", subtitle = "SRT / ASS / VTT / SMI / ZIP，可以翻译、朗读") { onSubtitleAction(SubtitleAction.IMPORT) }
            ActionRow(AppIcons.Search, "在线下载字幕", subtitle = "射手网 / OpenSubtitles") { onSubtitleAction(SubtitleAction.ONLINE) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SheetHeader("音频", audioOpen) { audioOpen = !audioOpen }
        if (audioOpen) {
            Text(
                "选过的音轨和字幕按视频记住，下次打开自动选好；首选语言在「设置 → 播放」里改",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp),
            )
            val groups = remember(version, state.current?.uri, player) { player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO } }
            val disabled = remember(version, state.current?.uri) { C.TRACK_TYPE_AUDIO in player.trackSelectionParameters.disabledTrackTypes }
            TrackRow("不播放声音", disabled) {
                vm.extras.disableTrackType(C.TRACK_TYPE_AUDIO)
                version++
            }
            if (groups.isEmpty()) TrackRow("没有音轨", false, enabled = false) {}
            groups.forEachIndexed { gi, group ->
                for (i in 0 until group.length) {
                    val f = group.getTrackFormat(i)
                    val name = listOfNotNull(
                        f.label ?: f.language?.takeIf { it != "und" }?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "Track ${gi + 1}",
                        f.sampleMimeType?.substringAfter('/')?.uppercase(),
                        f.channelCount.takeIf { it > 0 }?.let { "${it} 声道" },
                    ).joinToString(" · ")
                    TrackRow(name, !disabled && group.isTrackSelected(i)) {
                        vm.extras.selectTrack(C.TRACK_TYPE_AUDIO, group, i)
                        version++
                    }
                }
            }
        }
    }
}

/** 图形字幕（没有文字，读不出来翻译）的格式 */
private val IMAGE_SUBTITLE_TYPES = setOf("application/pgs", "application/vobsub", "application/dvbsubs")

/** TS 解复用器在直播流里常挂出无语言、无标签的空 CEA-608/708 占位轨；未真正收到字幕前不当作有效自带字幕 */
private fun isPhantomLiveCeaTrack(f: androidx.media3.common.Format): Boolean {
    if (!f.language.isNullOrBlank() || !f.label.isNullOrBlank()) return false
    val codec = (f.codecs ?: f.sampleMimeType).orEmpty()
    val sample = f.sampleMimeType.orEmpty()
    return "cea-608" in codec || "cea-708" in codec || "cea-608" in sample || "cea-708" in sample
}

/** 自带字幕轨的名字：语言 + 强制 / SDH / 格式，方便区分同语言的几条 */
private fun subtitleTrackName(f: androidx.media3.common.Format, groupIndex: Int): String {
    val base = f.label ?: f.language?.takeIf { it != "und" }?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "字幕 ${groupIndex + 1}"
    val tags = buildList {
        if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) add("强制")
        if (f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) add("SDH")
        // 新版 Media3 解析后 sampleMimeType 统一成 cues，原始格式在 codecs 里
        when (f.codecs ?: f.sampleMimeType) {
            "text/x-ssa" -> add("ASS")
            "application/x-subrip" -> add("SRT")
            "text/vtt" -> add("VTT")
            "application/pgs" -> add("图形字幕")
            "application/vobsub" -> add("图形字幕")
        }
    }
    return if (tags.isEmpty()) base else "$base · ${tags.joinToString(" · ")}"
}

/** 面板分组下的说明文字 */
@Composable
private fun PanelHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 3.dp))
}

/** 分组里的小标题（获取字幕、显示…） */
@Composable
private fun GroupLabel(text: String) {
    Text(text, color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 2.dp))
}

@Composable
private fun SheetHeader(title: String, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(8.dp)).tvSecondaryClick(allowDpadRight = true, onSecondaryClick = onClick).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Icon(if (open) AppIcons.ArrowDropUp else AppIcons.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun TrackRow(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(38.dp)) { if (selected) Icon(AppIcons.Check, null, tint = MaterialTheme.colorScheme.onSurface) }
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, label: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.heightIn(min = 46.dp).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, color = color, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

// ---------------- 字幕列表 ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CueList(
    cues: List<Cue>,
    current: Cue?,
    settings: AppSettings,
    roles: List<com.aisub.player.subtitle.Role>,
    onSeek: (Cue) -> Unit,
    onRetranslate: (Cue) -> Unit,
    onEdit: (Cue) -> Unit,
    onDelete: (Cue) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(current?.id, settings.followPlayback) {
        if (!settings.followPlayback) return@LaunchedEffect
        val index = cues.indexOfFirst { it.id == current?.id }
        if (index >= 0) listState.animateScrollToItem((index - 2).coerceAtLeast(0))
    }
    LazyColumn(modifier.fillMaxWidth(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
        items(cues, key = { it.id }) { cue ->
            val active = cue.id == current?.id
            var menu by remember { mutableStateOf(false) }
            Box {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                        .tvFocusRing(RoundedCornerShape(6.dp))
                        .background(if (active) Color(0x33F28C00) else Color.Transparent)
                        .tvSecondaryClick(allowDpadRight = true) { menu = true }
                        .combinedClickable(onClick = { onSeek(cue) }, onLongClick = { menu = true }),
                ) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(if (active) Orange else Color.Transparent))
                    Column(Modifier.weight(1f).padding(start = 13.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
                        val speaker = cue.speaker?.let { id -> roles.firstOrNull { it.id == id }?.name }
                        Text(
                            "${formatTime(cue.startMs)} – ${formatTime(cue.endMs)}" + (speaker?.let { "  ·  $it" } ?: ""),
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val sameText = cue.translation == cue.text
                        if (!sameText && (settings.showOriginal || cue.translation == null)) Text(cue.text, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                        if ((settings.showTranslation || sameText) && cue.translation != null) {
                            if (settings.pinyinActive) PinyinText(cue.translation, Orange, 15.sp)
                            else Text(cue.translation, color = Orange, fontSize = 15.sp)
                        }
                    }
                    IconButton(onClick = { onEdit(cue) }, modifier = Modifier.align(Alignment.CenterVertically)) {
                        Icon(AppIcons.Edit, "编辑这句", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f), modifier = Modifier.size(18.dp))
                    }
                }
                AppMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("从这里播放") }, onClick = { menu = false; onSeek(cue) })
                    DropdownMenuItem(text = { Text("编辑这句") }, onClick = { menu = false; onEdit(cue) })
                    DropdownMenuItem(text = { Text("复制原文") }, onClick = { menu = false; clipboard.setText(AnnotatedString(cue.text)) })
                    cue.translation?.let { t ->
                        DropdownMenuItem(text = { Text("复制译文") }, onClick = { menu = false; clipboard.setText(AnnotatedString(t)) })
                        DropdownMenuItem(text = { Text("复制双语") }, onClick = { menu = false; clipboard.setText(AnnotatedString("${cue.text}\n$t")) })
                    }
                    DropdownMenuItem(text = { Text("重新翻译这句") }, onClick = { menu = false; onRetranslate(cue) })
                    DropdownMenuItem(text = { Text("删除这句", color = Color(0xFFFF6B5E)) }, onClick = { menu = false; onDelete(cue) })
                }
            }
        }
    }
}

// ---------------- 对话框 ----------------

@Composable
internal fun ChoiceDialog(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            val c = LocalPopupColors.current
            if (options.size >= 6) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.withIndex().chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { (i, label) ->
                                val active = i == selected
                                Row(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) c.selectedBg else c.card.copy(alpha = 0.45f))
                                        .clickable { onPick(i) }
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        label,
                                        fontSize = 15.sp,
                                        color = if (active) c.selectedText else c.textPrimary,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (active) Icon(AppIcons.Check, null, tint = Orange, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEachIndexed { i, label ->
                        val active = i == selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) c.selectedBg else Color.Transparent)
                                .clickable { onPick(i) }
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(30.dp)) { if (active) Icon(AppIcons.Check, null, tint = Orange, modifier = Modifier.size(18.dp)) }
                            Text(
                                label,
                                fontSize = 15.sp,
                                color = if (active) c.selectedText else c.textPrimary,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 编辑一句字幕：原文、译文、起止时间。时间可以手填，也可以点「用当前位置」取播放进度。
 * 译文清空表示去掉译文，之后可以重新翻译。
 */
@Composable
private fun CueEditDialog(
    cue: Cue,
    positionMs: Long,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (text: String, translation: String?, startMs: Long, endMs: Long) -> Unit,
) {
    var text by remember { mutableStateOf(cue.text) }
    var translation by remember { mutableStateOf(cue.translation.orEmpty()) }
    var start by remember { mutableStateOf(formatTime(cue.startMs)) }
    var end by remember { mutableStateOf(formatTime(cue.endMs)) }
    var confirmDelete by remember { mutableStateOf(false) }
    val startMs = parseCueTime(start)
    val endMs = parseCueTime(end)
    val timeError = when {
        startMs == null || endMs == null -> "时间格式：分:秒.十分之一秒，如 01:23.4 或 1:02:03.4"
        endMs <= startMs -> "结束时间要晚于开始时间"
        else -> null
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑字幕") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text("原文") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    translation, { translation = it }, label = { Text("译文") },
                    placeholder = { Text("留空表示去掉译文") }, modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(start, { start = it }, label = { Text("开始") }, singleLine = true, isError = startMs == null, modifier = Modifier.weight(1f))
                    TextButton(onClick = { start = formatTime(positionMs.coerceAtLeast(0)) }) { Text("用当前位置", fontSize = 12.sp) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(end, { end = it }, label = { Text("结束") }, singleLine = true, isError = endMs == null, modifier = Modifier.weight(1f))
                    TextButton(onClick = { end = formatTime(positionMs.coerceAtLeast(0)) }) { Text("用当前位置", fontSize = 12.sp) }
                }
                timeError?.let { Text(it, color = Color(0xFFFF6B5E), fontSize = 12.sp) }
                TextButton(onClick = { if (confirmDelete) onDelete() else confirmDelete = true }) {
                    Text(if (confirmDelete) "再点一次确认删除" else "删除这句", color = Color(0xFFFF6B5E))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(text.trim(), translation.trim().ifEmpty { null }, startMs!!, endMs!!) },
                enabled = timeError == null && text.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 解析字幕时间："01:23.4"、"1:02:03.45"、"83.5"（秒）→ 毫秒 */
private fun parseCueTime(s: String): Long? {
    val parts = s.trim().replace('：', ':').replace(',', '.').split(':')
    if (parts.isEmpty() || parts.size > 3) return null
    val seconds = parts.last().toDoubleOrNull()?.takeIf { it >= 0 } ?: return null
    var total = 0L
    for (p in parts.dropLast(1)) total = total * 60 + (p.toLongOrNull()?.takeIf { it >= 0 } ?: return null)
    return total * 60_000 + (seconds * 1000).roundToInt()
}

/**
 * 开始识别前选识别服务和视频语言：服务只列能用的，语言常用的直接点选，其他填代码。语言只对这个视频生效。
 * translate 为 true（识别后接着翻译）时，同一个对话框里也选翻译服务和模型。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AsrLanguageDialog(
    current: String,
    settings: AppSettings,
    translate: Boolean,
    onDismiss: () -> Unit,
    languageHint: String = "视频语言（只对这个视频生效，不确定选「自动」；点一下就开始识别）",
    onPick: (code: String, engine: AsrEngine, pick: TranslatePick?) -> Unit,
) {
    val pick = if (translate) rememberTranslatePick(settings) else null
    var custom by remember { mutableStateOf(if (AsrLanguages.isCommon(current)) "" else current) }
    val parsed = AsrLanguages.normalize(custom)
    // 能用的识别服务：本机离线识别，加上设置里填好了的云端服务
    val engines = remember(settings) { AsrEngine.entries.filter { it == AsrEngine.LOCAL || settings.copy(asrEngine = it).asrProblem() == null } }
    var engine by remember { mutableStateOf(settings.asrEngine) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (translate) "识别、翻译用哪家，视频里说什么语言？" else "用哪家识别、视频里说什么语言？") },
        text = {
            val c = LocalPopupColors.current
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("识别服务", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    engines.forEach { e ->
                        FilterChip(selected = engine == e, onClick = { engine = e }, label = { Text(if (e == AsrEngine.LOCAL) "本机离线识别" else e.label) })
                    }
                }
                Text(
                    "没出现的服务要先到 设置 → 语音识别 填好 Key。选的服务会记下来，下次默认用它。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                )
                if (pick != null) {
                    Text("翻译服务和模型（会记下来，下次默认用它）", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TranslateModelPicker(pick, settings)
                    Spacer(Modifier.height(12.dp))
                }
                Text(languageHint, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AsrLanguages.COMMON.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { (code, label) ->
                                val active = code == current
                                val warn = settings.copy(asrEngine = engine, asrLanguage = code).asrLanguageWarning()
                                Row(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) c.selectedBg else c.card.copy(alpha = 0.45f))
                                        .clickable { onPick(code, engine, pick) }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            label,
                                            fontSize = 15.sp,
                                            color = if (active) c.selectedText else c.textPrimary,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        if (warn != null) {
                                            Text(warn, fontSize = 11.sp, color = Color(0xFFFF8A65))
                                        }
                                    }
                                    if (active) Icon(AppIcons.Check, null, tint = Orange, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                OutlinedTextField(
                    custom, { custom = it }, singleLine = true,
                    label = { Text("其他语言代码") },
                    placeholder = { Text("如 sv、cs、pt-BR") },
                    supportingText = {
                        Text(
                            when {
                                custom.isBlank() -> "ISO 639-1 代码，可带地区"
                                parsed == null -> "格式不对：两三位字母，可加「-地区」"
                                else -> "识别为：" + AsrLanguages.label(parsed)
                            },
                        )
                    },
                    isError = custom.isNotBlank() && parsed == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        // 没填代码时直接按现在的语言开始：语言列表在下面，不用翻下去点
        confirmButton = {
            if (custom.isBlank()) TextButton(onClick = { onPick(current, engine, pick) }) { Text("开始识别（${AsrLanguages.label(current)}）") }
            else TextButton(onClick = { parsed?.let { onPick(it, engine, pick) } }, enabled = parsed != null) { Text("用这个代码识别") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun GotoDialog(onDismiss: () -> Unit, onGo: (Long) -> Unit) {
    var text by remember { mutableStateOf("") }
    val parsed = parseClock(text)
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("转到时间") },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true,
                label = { Text("时间，例如 12:30 或 1:02:03") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { parsed?.let(onGo) }, enabled = parsed != null) { Text("转到") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun DelayDialog(delayMs: Long, onChange: (Long) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("字幕延迟") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text("%+.1f 秒".format(delayMs / 1000f), fontSize = 28.sp, fontWeight = FontWeight.Medium)
                Text("字幕比声音早就调大，晚就调小", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-1000L, -100L, 100L, 1000L).forEach { step ->
                        TextButton(onClick = { onChange(delayMs + step) }) { Text("%+.1f".format(step / 1000f)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
        dismissButton = { TextButton(onClick = { onChange(0) }) { Text("重置") } },
    )
}

@Composable
private fun DesktopKernelSwitchDialog(
    vm: MainViewModel,
    state: UiState,
    activeKernel: com.aisub.player.PlayerKernel,
    onSelectKernel: (com.aisub.player.PlayerKernel) -> Unit,
    onSelectDecodeMode: (com.aisub.player.DecodeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val curDecodeMode = state.settings.decodeMode
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换播放内核与软硬解") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "切换内核或软硬解均自动保留当前播放进度与 AI 字幕",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                com.aisub.player.PlayerKernel.entries.forEach { k ->
                    val selected = state.selectedKernel == k
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) Orange.copy(alpha = 0.14f) else Color.Transparent)
                            .tvFocusRing(RoundedCornerShape(14.dp), color = Orange, fillBackground = true)
                            .clickable { onSelectKernel(k) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = { onSelectKernel(k) })
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (k == com.aisub.player.PlayerKernel.AUTO) "${k.label}（当前：${activeKernel.shortLabel}）" else k.label,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                            Text(
                                k.description,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    "解码方式（对全部内核统一生效）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    com.aisub.player.DecodeMode.entries.forEach { mode ->
                        val selected = curDecodeMode == mode
                        val segShape = RoundedCornerShape(9.dp)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .tvFocusRing(segShape, color = Orange, scale = true)
                                .clip(segShape)
                                .background(if (selected) Orange else Color.Transparent)
                                .clickable { onSelectDecodeMode(mode) }
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Text(
                    curDecodeMode.description,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            vm.updateSettings(state.settings.copy(autoDolbyMpv = !state.settings.autoDolbyMpv))
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("杜比视界自动切 MPV 防偏色", fontSize = 14.sp)
                        Text(
                            "检测到杜比视界（尤其 Profile 5）时自动启用 D3D11VA 硬解 + libplacebo 色彩映射，告别紫绿偏色与卡顿",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.settings.autoDolbyMpv,
                        onCheckedChange = { vm.updateSettings(state.settings.copy(autoDolbyMpv = it)) },
                    )
                }
            }
        },
        dismissButton = {
            val chosen = state.selectedKernel
            if (state.settings.preferredKernel != chosen) {
                TextButton(onClick = {
                    vm.updateSettings(state.settings.copy(preferredKernel = chosen))
                }) {
                    Text("设为默认(${chosen.shortLabel})")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun InfoDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val p = vm.player
    val exo = p as? androidx.media3.exoplayer.ExoPlayer
    val v = exo?.videoFormat
    val a = exo?.audioFormat
    val entry = vm.state.value.current
    val rows = listOfNotNull(
        "文件" to (entry?.title ?: ""),
        "时长" to formatClock(p.duration.coerceAtLeast(0)),
        "播放内核" to if (vm.state.value.selectedKernel == com.aisub.player.PlayerKernel.AUTO) "自动（当前：${vm.activeKernel.label}）" else vm.activeKernel.label,
        "解码方式" to vm.state.value.settings.decodeMode.label,
        vm.mpvPipelineLabel?.let { "色彩与渲染管线" to it },
        if (exo == null && p.videoSize.width > 0) "画面" to "${p.videoSize.width}×${p.videoSize.height}" else null,
        v?.let { "画面" to "${it.width}×${it.height}" + (it.frameRate.takeIf { f -> f > 0 }?.let { f -> " · %.0f fps".format(f) } ?: "") },
        v?.let { "视频编码" to (it.sampleMimeType ?: "") + (it.codecs?.let { c -> " ($c)" } ?: "") },
        a?.let { "音频编码" to (it.sampleMimeType ?: "") },
        a?.let { "音频" to "${it.sampleRate} Hz · ${it.channelCount} 声道" },
        "地址" to (entry?.uri ?: ""),
    )
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("视频信息") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { (k, value) ->
                    Column {
                        Text(k, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun parseClock(s: String): Long? {
    val parts = s.trim().split(':', '：').map { it.trim().toLongOrNull() ?: return null }
    if (parts.isEmpty() || parts.size > 3) return null
    return parts.fold(0L) { acc, v -> acc * 60 + v } * 1000
}

private fun formatSpeed(s: Float) = if (s == s.toInt().toFloat()) "${s.toInt()}.0" else s.toString()

internal fun formatClock(ms: Long): String {
    val t = ms / 1000
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}

/** 字幕时间，精确到 0.1 秒，例如 01:23.4 或 1:02:03.4 */
private fun formatTime(ms: Long): String {
    val total = ms / 1000
    val tenth = ms % 1000 / 100
    return if (total >= 3600) "%d:%02d:%02d.%d".format(total / 3600, total / 60 % 60, total % 60, tenth)
    else "%02d:%02d.%d".format(total / 60, total % 60, tenth)
}

private sealed interface EpgSheetRow {
    data class DateHeader(val date: String) : EpgSheetRow
    data class Item(val program: EpgProgram) : EpgSheetRow
}

/**
 * 直播面板：顶部分段标签（分类 | 频道 | 节目），支持按分组切台、浏览节目单、显示已播放 / 正在直播 / 未播放状态及回看。
 */
@Composable
private fun LiveChannelEpgSheet(
    channels: List<MediaEntry>,
    currentEntry: MediaEntry?,
    currentIndex: Int,
    initialTab: Int,
    onTabChange: (Int) -> Unit,
    epgVer: Int,
    nowMs: Long,
    onSelectChannel: (Int) -> Unit,
    onPlayCatchup: (MediaEntry) -> Unit,
) {
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    val groups = remember(channels) {
        channels.mapNotNull { it.folder.takeIf(String::isNotBlank) }.distinct()
    }
    var selectedGroup by remember(currentEntry?.folder) {
        mutableStateOf(currentEntry?.folder?.takeIf { it.isNotBlank() && groups.size > 1 })
    }
    val liveCoral = Color(0xFFE85D4A)
    val pastBlue = Color(0xFF2196F3)

    Column(Modifier.fillMaxWidth().fillMaxHeight(0.78f)) {
        // 顶部分段标签栏：分类 | 频道 | 节目（液态玻璃水滴滑动动画）
        LiquidGlassSegmentedControl(
            options = listOf("分类", "频道", "节目"),
            selectedIndex = tab,
            onSelect = { idx -> tab = idx; onTabChange(idx) },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        when (tab) {
            // ---- 0: 分类 ----
            0 -> {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    item {
                        val allChosen = selectedGroup == null
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (allChosen) Color(0x26F28C00) else Color.Transparent)
                                .clickable { selectedGroup = null; tab = 1; onTabChange(1) }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "全部频道",
                                fontSize = 16.sp,
                                fontWeight = if (allChosen) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (allChosen) Orange else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${channels.size} 个", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                    items(groups) { g ->
                        val chosen = selectedGroup == g
                        val count = channels.count { it.folder == g }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (chosen) Color(0x26F28C00) else Color.Transparent)
                                .clickable { selectedGroup = g; tab = 1; onTabChange(1) }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                g,
                                fontSize = 16.sp,
                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (chosen) Orange else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text("$count 个", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }

            // ---- 1: 频道 ----
            1 -> {
                val indexedChannels = remember(channels, selectedGroup) {
                    channels.mapIndexedNotNull { idx, entry ->
                        if (selectedGroup == null || entry.folder == selectedGroup) idx to entry else null
                    }
                }
                val activeInFiltered = indexedChannels.indexOfFirst { it.first == currentIndex }
                val listState = rememberLazyListState(
                    initialFirstVisibleItemIndex = (activeInFiltered - 3).coerceAtLeast(0),
                )
                if (groups.size > 1) {
                    LiveGroupBar(
                        groups = groups,
                        selectedGroup = selectedGroup,
                        onSelectGroup = { selectedGroup = it },
                    )
                }
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    itemsIndexed(indexedChannels, key = { _, pair -> "${pair.first}|${pair.second.uri}" }) { _, (realIdx, c) ->
                        val active = realIdx == currentIndex
                        val chObj = remember(c.uri, epgVer) { EpgRepository.channelOf(c) }
                        val curProg = remember(chObj, epgVer, nowMs) { EpgRepository.currentProgram(chObj, nowMs) }
                        LaunchedEffect(chObj.tvgId, chObj.tvgName, chObj.name) {
                            delay(250)
                            EpgRepository.ensureChannel(chObj)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (active) Color(0x33F28C00) else Color.Transparent)
                                .clickable { onSelectChannel(realIdx) }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NetImage(
                                c.logo.ifEmpty { null },
                                Modifier.size(width = 56.dp, height = 34.dp),
                                contentScale = ContentScale.Fit,
                                maxSize = 200,
                                fallback = AppIcons.Live,
                                background = false,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    c.displayTitle,
                                    color = if (active) Orange else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = curProg?.let { "正在播放：${it.title}" } ?: c.folder
                                if (sub.isNotBlank()) {
                                    Text(
                                        sub,
                                        color = if (curProg != null) liveCoral else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    if (!active) onSelectChannel(realIdx)
                                    tab = 2
                                    onTabChange(2)
                                },
                            ) {
                                Text("节目单", fontSize = 12.sp)
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }

            // ---- 2: 节目 ----
            2 -> {
                val scope = rememberCoroutineScope()
                val liveChannel = remember(currentEntry?.uri, epgVer) {
                    currentEntry?.let { EpgRepository.channelOf(it) }
                }
                val programs = remember(liveChannel, epgVer) {
                    liveChannel?.let { EpgRepository.programsFor(it) }.orEmpty()
                }
                val curProg = remember(programs, nowMs) {
                    programs.firstOrNull { nowMs in it.startMs until it.endMs }
                }
                var loadingEpg by remember(liveChannel?.url) { mutableStateOf(programs.isEmpty()) }
                LaunchedEffect(liveChannel?.url, epgVer) {
                    if (programs.isNotEmpty()) {
                        loadingEpg = false
                    } else if (liveChannel != null) {
                        loadingEpg = true
                        EpgRepository.ensureChannel(liveChannel)
                        delay(2500)
                        loadingEpg = false
                    }
                }

                // 节目单头部：左侧「节目单」，右侧珊瑚红「正在播放: xxx \n yyyy-MM-dd HH:mm - HH:mm」
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "节目单",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(12.dp))
                    if (curProg != null) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                            Text(
                                "正在播放: ${curProg.title}",
                                color = liveCoral,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                            )
                            Text(
                                curProg.dateTimeRangeLabel(),
                                color = liveCoral,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.End,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Text(
                            currentEntry?.displayTitle.orEmpty(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (programs.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (loadingEpg) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = Orange, modifier = Modifier.size(32.dp))
                                Spacer(Modifier.height(10.dp))
                                Text("正在加载节目单…", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                            }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("暂无该频道的节目单", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
                                Spacer(Modifier.height(8.dp))
                                if (liveChannel != null) {
                                    TextButton(onClick = {
                                        loadingEpg = true
                                        scope.launch {
                                            EpgRepository.ensureChannel(liveChannel)
                                            loadingEpg = false
                                        }
                                    }) {
                                        Text("重新加载")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val rows = remember(programs) {
                        buildList {
                            var lastDate = ""
                            for (p in programs) {
                                val d = p.dateKey()
                                if (d != lastDate) {
                                    add(EpgSheetRow.DateHeader(d))
                                    lastDate = d
                                }
                                add(EpgSheetRow.Item(p))
                            }
                        }
                    }
                    val liveRowIndex = remember(rows, nowMs) {
                        val liveIdx = rows.indexOfFirst { it is EpgSheetRow.Item && nowMs in it.program.startMs until it.program.endMs }
                        if (liveIdx >= 0) liveIdx
                        else rows.indexOfLast { it is EpgSheetRow.Item && it.program.endMs <= nowMs }.coerceAtLeast(0)
                    }
                    val targetScrollIndex = (liveRowIndex - 2).coerceIn(0, (rows.size - 1).coerceAtLeast(0))
                    val epgListState = rememberLazyListState(
                        initialFirstVisibleItemIndex = targetScrollIndex,
                    )
                    LaunchedEffect(targetScrollIndex, rows.size) {
                        if (rows.isNotEmpty() && liveRowIndex > 0) {
                            runCatching { epgListState.scrollToItem(targetScrollIndex) }
                        }
                    }
                    val canCatchup = remember(liveChannel) { liveChannel != null && CatchupUrl.canCatchup(liveChannel) }

                    LazyColumn(Modifier.fillMaxSize(), state = epgListState) {
                        itemsIndexed(
                            rows,
                            key = { idx, r ->
                                when (r) {
                                    is EpgSheetRow.DateHeader -> "d|$idx|${r.date}"
                                    is EpgSheetRow.Item -> "p|$idx|${r.program.startMs}"
                                }
                            },
                        ) { _, row ->
                            when (row) {
                                is EpgSheetRow.DateHeader -> {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                            .padding(horizontal = 16.dp, vertical = 7.dp),
                                    ) {
                                        Text(
                                            row.date,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                is EpgSheetRow.Item -> {
                                    val prog = row.program
                                    val status = prog.statusAt(nowMs)
                                    val isCurrent = status == EpgStatus.LIVE
                                    val clickablePast = status == EpgStatus.PAST && canCatchup && liveChannel != null && currentEntry != null
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(if (isCurrent) Color(0x1AE85D4A) else Color.Transparent)
                                            .then(
                                                if (clickablePast) {
                                                    Modifier.clickable {
                                                        val url = CatchupUrl.build(liveChannel!!, prog)
                                                        if (url != null) {
                                                            onPlayCatchup(
                                                                currentEntry!!.copy(
                                                                    uri = url,
                                                                    title = "${liveChannel.name}（回看：${prog.title}）",
                                                                    isLive = false,
                                                                ),
                                                            )
                                                        }
                                                    }
                                                } else if (isCurrent && currentIndex >= 0) {
                                                    Modifier.clickable { onSelectChannel(currentIndex) }
                                                } else Modifier,
                                            )
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        // 左侧开播时间（HH:mm）
                                        Text(
                                            prog.startClock(),
                                            color = liveCoral,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.width(56.dp),
                                        )
                                        // 中间节目标题 + 时长
                                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text(
                                                prog.title,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                fontSize = 15.sp,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                prog.durationLabel(),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                        // 右侧状态标签：已播放（蓝） / 正在直播（珊瑚红） / 未播放（灰）
                                        val (statusText, statusColor) = when (status) {
                                            EpgStatus.PAST -> (if (canCatchup) "回看" else "已播放") to pastBlue
                                            EpgStatus.LIVE -> "正在直播" to liveCoral
                                            EpgStatus.UPCOMING -> "未播放" to MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                        Text(
                                            statusText,
                                            color = statusColor,
                                            fontSize = 14.sp,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                        )
                                    }
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
