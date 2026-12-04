package com.voxmusic.app.ui

import android.content.Context
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.voxmusic.app.MusicViewModel
import com.voxmusic.app.media.MediaEntry
import com.voxmusic.app.music.Lyrics
import com.voxmusic.app.music.MusicState
import com.voxmusic.app.music.SongCandidate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** 音乐播放页里要交给播放页处理的操作（对话框、选文件等） */
enum class MusicAction {
    EDIT_INFO, SEARCH_LYRICS, IMPORT_LYRICS, SEARCH_COVER,
    SLEEP, SPEED, EQUALIZER, INFO, TRACKS, ADD_TO_PLAYLIST, SETTINGS,
}

private val Dim = Color(0x99FFFFFF)
private val Faint = Color(0x66FFFFFF)

/**
 * 计算当前应展示的封面：只要已有正在播放/切歌中的曲目，绝不回退到待机列表首曲封面（standbyCover），
 * 避免新曲目封面异步加载期间闪现列表第 1 首歌的封面。
 */
internal fun <T> resolveDisplayCover(
    activeMusic: Boolean,
    hasCurrentEntry: Boolean,
    activeCover: T?,
    standbyCover: T?,
): T? = if (activeMusic || hasCurrentEntry) activeCover else standbyCover

/** 融合播放页（歌曲 + 歌词）自动切歌词等待时长（毫秒） */
internal const val AUTO_LYRICS_DELAY_MS = 5_500L

/** 沉浸歌词态下点击下方播放控件后的短暂高亮唤醒保持时长（毫秒） */
internal const val LYRICS_CONTROLS_WAKE_HOLD_MS = 2_200L

/** 沉浸歌词态下方播放控件弱化目标不透明度 */
internal fun resolveLyricsControlsAlpha(weakened: Boolean, isDark: Boolean): Float =
    if (!weakened) 1f else if (isDark) 0.36f else 0.38f

/**
 * 判断当前是否应弱化下方播放控件（沉浸歌词模式）：
 * 1. 处于歌曲页（非发现/乐库浏览页），且非 TV 遥控器模式
 * 2. 当前正在展示沉浸歌词视图（[showLyrics] == true）
 * 3. 未在拖动进度条、未打开菜单/队列/歌词时间微调/外部弹层，且不在点按控件后的短暂唤醒窗口内
 */
internal fun shouldWeakenLyricsControls(
    onBrowsePage: Boolean,
    isTv: Boolean,
    showLyrics: Boolean,
    hasActiveControlInteraction: Boolean,
    temporarilyAwake: Boolean,
): Boolean = !onBrowsePage &&
    !isTv &&
    showLyrics &&
    !hasActiveControlInteraction &&
    !temporarilyAwake

/**
 * 切歌后决定是否保持歌词视图：
 * - 若用户此前主动点击打开了歌词（[lyricsPinnedByUser] == true），播放下一曲继续显示歌词；
 * - 否则默认先展示新歌黑胶封面，待播放满 [AUTO_LYRICS_DELAY_MS] 后再按防打扰规则自动切入歌词。
 */
internal fun resolveTrackChangeShowLyrics(lyricsPinnedByUser: Boolean): Boolean = lyricsPinnedByUser

/**
 * 判断当前是否满足「播放数秒后自动从黑胶唱片切到歌词视图」的条件（防打扰约束）：
 * 1. 处于歌曲页（非发现/乐库浏览页），且非 TV 遥控器模式
 * 2. 有正在播放的曲目（暂停时不自动切换）
 * 3. 拥有非空的同步歌词（纯音乐、暂无歌词、无时间戳纯文本歌词时不自动隐藏黑胶）
 * 4. 当前处于唱片视图，且用户本首歌尚未手动切回唱片锁定
 * 5. 没有菜单/队列/外部弹层打开，且未在拖动进度条
 */
internal fun shouldScheduleAutoLyrics(
    onBrowsePage: Boolean,
    isTv: Boolean,
    activeMusic: Boolean,
    isPlaying: Boolean,
    hasSyncedLyrics: Boolean,
    showLyrics: Boolean,
    suppressedForTrack: Boolean,
    hasOverlayOrDragging: Boolean,
): Boolean = !onBrowsePage &&
    !isTv &&
    activeMusic &&
    isPlaying &&
    hasSyncedLyrics &&
    !showLyrics &&
    !suppressedForTrack &&
    !hasOverlayOrDragging

/**
 * 播放音乐时的整页：上方「发现 / 歌曲 / 乐库」左右滑，
 * 歌曲页内融合黑胶唱片与滚动歌词（播放数秒自动切歌词，点空白或小黑胶切回唱片且本首不再自动切走）；
 * 下方常驻显示歌名、喜欢、菜单、进度条和播放按钮。背景是模糊的封面。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MusicView(
    vm: MusicViewModel,
    player: Player,
    music: MusicState,
    current: MediaEntry?,
    positionMs: Long,
    wantsPlay: Boolean,
    onBack: (() -> Unit)?,
    onSeek: (Long) -> Unit,
    onAction: (MusicAction) -> Unit,
    onMessage: (String) -> Unit,
    inHomeTab: Boolean = false,
    bottomOverlayPadding: androidx.compose.ui.unit.Dp = 0.dp,
    applyNavigationBarInset: Boolean = true,
    standbyTags: com.voxmusic.app.music.TrackTags? = null,
    standbyCover: android.graphics.Bitmap? = null,
    onIdlePlay: (() -> Unit)? = null,
    topTrailingContent: (@Composable () -> Unit)? = null,
    externalHoldVisible: Boolean = false,
    onBarsVisibleChange: ((Boolean) -> Unit)? = null,
    externalPager: androidx.compose.foundation.pager.PagerState? = null,
    externalTvPage: Int? = null,
    onExternalTvPageChange: ((Int) -> Unit)? = null,
    discoverTabContent: (@Composable () -> Unit)? = null,
    libraryTabContent: (@Composable () -> Unit)? = null,
    onArtistClick: ((String) -> Unit)? = null,
    onAlbumClick: ((String) -> Unit)? = null,
) {
    val activeMusic = music.tags != null
    val tags = music.tags ?: standbyTags ?: return
    val displayCover = resolveDisplayCover(
        activeMusic = activeMusic,
        hasCurrentEntry = current != null,
        activeCover = music.cover,
        standbyCover = standbyCover,
    )
    val effectiveEntry = current?.takeIf { activeMusic }
    val effectiveWantsPlay = activeMusic && wantsPlay
    val mainState by vm.state.collectAsStateWithLifecycle()
    val loopA = if (activeMusic) mainState.loopA else null
    val loopB = if (activeMusic) mainState.loopB else null
    val effectiveDuration = if (activeMusic) (player.duration.takeIf { it > 0 } ?: tags.durationMs) else tags.durationMs
    val config = LocalConfiguration.current
    val tv = LocalTv.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE || tv
    val scope = rememberCoroutineScope()
    val hasDiscover = discoverTabContent != null
    val hasLibrary = libraryTabContent != null
    val discoverPageIdx = if (hasDiscover) 0 else -1
    val songPageIdx = if (hasDiscover) 1 else 0
    val libraryPageIdx = if (hasLibrary) songPageIdx + 1 else -1
    val pageCount = (if (hasDiscover) 1 else 0) + 1 + (if (hasLibrary) 1 else 0)
    val internalPager = rememberPagerState(initialPage = songPageIdx) { pageCount }
    val pager = externalPager ?: internalPager
    var internalTvPage by rememberSaveable { mutableIntStateOf(songPageIdx) }
    val currentPage = if (tv) (externalTvPage ?: internalTvPage).coerceIn(0, pageCount - 1) else pager.currentPage
    val selectPage: (Int) -> Unit = { targetPage ->
        val safeTarget = targetPage.coerceIn(0, pageCount - 1)
        if (tv) {
            if (onExternalTvPageChange != null) onExternalTvPageChange(safeTarget) else internalTvPage = safeTarget
        } else {
            scope.launch { pager.animateScrollToPage(safeTarget) }
        }
    }
    val onDiscoverPage = hasDiscover && currentPage == discoverPageIdx
    val onLibraryPage = hasLibrary && currentPage == libraryPageIdx
    val onBrowsePage = onDiscoverPage || onLibraryPage
    var showQueue by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var liked by remember(effectiveEntry?.uri) { mutableStateOf(effectiveEntry?.let { vm.isLiked(it.uri) } == true) }
    val toggleLike = {
        if (effectiveEntry != null) {
            val nowLiked = vm.toggleLiked { syncedLiked, syncRes ->
                if (syncRes.attempted) {
                    onMessage(
                        com.voxmusic.app.music.WebStreamingMusic.formatFavoriteSyncFeedback(
                            liked = syncedLiked,
                            result = syncRes,
                            playlistName = MusicViewModel.LIKED_PLAYLIST,
                        ),
                    )
                }
            }
            liked = nowLiked
            onMessage(if (nowLiked) "已加入「${MusicViewModel.LIKED_PLAYLIST}」" else "已从「${MusicViewModel.LIKED_PLAYLIST}」移除")
        } else {
            onMessage("开始播放歌曲后即可加入我喜欢的音乐")
        }
    }
    val lyrics = if (!activeMusic) null else music.lyrics
    val translations = if (!activeMusic) null else music.translations
    val hasSyncedLyrics = lyrics != null && lyrics.synced && lyrics.lines.isNotEmpty()

    // 融合歌曲页状态：
    // - 用户主动点击进入歌词后（lyricsPinnedByUser = true），播放下一曲也持续显示歌词；
    // - 用户点击空白处/封面缩略图切回唱片后，取消持续歌词且本首歌不再自动跳走；
    // - 非手动钉住状态下，切歌展示黑胶封面，播放满数秒有同步歌词后自动平滑切入歌词。
    val trackKey = effectiveEntry?.uri ?: "${tags.title}|${tags.artist.orEmpty()}"
    var lyricsPinnedByUser by rememberSaveable { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(lyricsPinnedByUser) }
    var autoLyricsSuppressed by remember(trackKey) { mutableStateOf(false) }
    var interactNonce by remember { mutableIntStateOf(0) }
    var seekDragging by remember { mutableStateOf(false) }

    LaunchedEffect(trackKey) {
        showLyrics = resolveTrackChangeShowLyrics(lyricsPinnedByUser)
    }

    val context = LocalContext.current
    val isDark = isAppDarkTheme()
    val browseTokens = playerSurfaceTokens(isDark)
    val songPageOffset = if (tv) {
        (currentPage - songPageIdx).toFloat()
    } else {
        (pager.currentPage - songPageIdx) + pager.currentPageOffsetFraction
    }
    val songImmersion = (1f - abs(songPageOffset)).coerceIn(0f, 1f)
    val tokens = lerpPlayerSurfaceTokens(browseTokens, ImmersiveAppleMusicTokens, songImmersion)
    var adjustingLyrics by remember(trackKey) { mutableStateOf(false) }
    var showLyricsMenu by remember { mutableStateOf(false) }
    var controlWakeSeq by remember { mutableIntStateOf(0) }
    var controlsTemporarilyAwake by remember { mutableStateOf(false) }
    val wakeControls: () -> Unit = {
        interactNonce++
        if (showLyrics) controlWakeSeq++
    }
    LaunchedEffect(showLyrics, trackKey) {
        if (!showLyrics) controlsTemporarilyAwake = false
    }
    LaunchedEffect(controlWakeSeq) {
        if (controlWakeSeq > 0 && showLyrics) {
            controlsTemporarilyAwake = true
            delay(LYRICS_CONTROLS_WAKE_HOLD_MS)
            controlsTemporarilyAwake = false
        }
    }
    val immersivePalette = remember(displayCover) { AmbientPalettes.extract(displayCover, dark = true) }
    val browsePalette = remember(displayCover, isDark) { AmbientPalettes.extract(displayCover, dark = isDark) }
    val targetAccent = if (songImmersion >= 0.45f) immersivePalette.accent else browsePalette.accent
    val accentColor by animateColorAsState(targetAccent, tween(750), label = "playerAccent")

    val enterLyrics: () -> Unit = {
        showLyrics = true
        lyricsPinnedByUser = true
        autoLyricsSuppressed = false
        controlsTemporarilyAwake = false
        interactNonce++
    }
    val returnToVinyl: () -> Unit = {
        showLyrics = false
        lyricsPinnedByUser = false
        autoLyricsSuppressed = true
        controlsTemporarilyAwake = false
        interactNonce++
    }

    val canAutoLyrics = shouldScheduleAutoLyrics(
        onBrowsePage = onBrowsePage,
        isTv = tv,
        activeMusic = activeMusic,
        isPlaying = effectiveWantsPlay,
        hasSyncedLyrics = hasSyncedLyrics,
        showLyrics = showLyrics,
        suppressedForTrack = autoLyricsSuppressed,
        hasOverlayOrDragging = showMenu || showQueue || showLyricsMenu || seekDragging || externalHoldVisible,
    )
    LaunchedEffect(trackKey, canAutoLyrics, interactNonce) {
        if (canAutoLyrics) {
            delay(AUTO_LYRICS_DELAY_MS)
            showLyrics = true
        }
    }
    LaunchedEffect(onBarsVisibleChange) {
        onBarsVisibleChange?.invoke(true)
    }
    val controlsPanelShown = !onBrowsePage || landscape
    val controlsWeakened = shouldWeakenLyricsControls(
        onBrowsePage = onBrowsePage,
        isTv = tv,
        showLyrics = showLyrics,
        hasActiveControlInteraction = seekDragging || showMenu || showQueue || showLyricsMenu || adjustingLyrics || externalHoldVisible,
        temporarilyAwake = controlsTemporarilyAwake,
    )
    val controlsAlpha by animateFloatAsState(
        targetValue = resolveLyricsControlsAlpha(weakened = controlsWeakened, isDark = tokens.isDark),
        animationSpec = tween(
            durationMillis = if (controlsWeakened) 420 else 220,
            easing = FastOutSlowInEasing,
        ),
        label = "lyricsControlsAlpha",
    )

    val lyricsCoverFraction by animateFloatAsState(
        targetValue = if (showLyrics) 0f else 1f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "lyricsCoverFraction",
    )
    val heroVisibility = (songImmersion * lyricsCoverFraction).coerceIn(0f, 1f)
    val heroHeight = minOf((config.screenHeightDp.dp * 0.62f), (config.screenWidthDp.dp * 1.24f))

    val songPageVisible = if (tv) currentPage == songPageIdx else (pager.currentPage == songPageIdx || pager.targetPage == songPageIdx)
    CompositionLocalProvider(
        LocalPlayerAccentColor provides accentColor,
        LocalPlayerSurfaceTokens provides browseTokens,
    ) {
        Box(Modifier.fillMaxSize().background(ImmersiveAppleMusicTokens.baseBg)) {
            AppleMusicFluidBackdrop(
                bmp = displayCover,
                immersivePalette = immersivePalette,
                browsePalette = browsePalette,
                playing = effectiveWantsPlay,
                songImmersion = songImmersion,
                baseIsDark = isDark,
                browseTokens = browseTokens,
            )
            if (!landscape && heroVisibility > 0.004f) {
                ImmersiveAlbumHero(
                    cover = displayCover,
                    playing = effectiveWantsPlay && songPageVisible && !showLyrics,
                    visibility = heroVisibility,
                    lyricsExpandProgress = 1f - lyricsCoverFraction,
                    pagerOffset = songPageOffset,
                    accent = accentColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .align(Alignment.TopCenter),
                )
            }
            val controlsBottomPad = when {
                landscape -> 8.dp
                inHomeTab -> 8.dp
                else -> 18.dp
            }
            val pages: @Composable (Modifier) -> Unit = { mod ->
                Column(mod) {
                    CompositionLocalProvider(LocalPlayerSurfaceTokens provides tokens) {
                        TopTabs(
                            page = currentPage,
                            showDiscoverTab = hasDiscover,
                            showLibraryTab = hasLibrary,
                            tokens = tokens,
                            onBack = onBack,
                            trailingContent = topTrailingContent,
                            modifier = Modifier.graphicsLayer {
                                compositingStrategy = if (controlsAlpha < 0.995f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                                alpha = controlsAlpha
                            },
                        ) { targetPage ->
                            wakeControls()
                            selectPage(targetPage)
                        }
                    }
                    val renderPageContent: @Composable (Int) -> Unit = { page ->
                        when (page) {
                            discoverPageIdx -> discoverTabContent?.invoke()
                            libraryPageIdx -> libraryTabContent?.invoke()
                            else -> AnimatedContent(
                                targetState = showLyrics,
                                transitionSpec = {
                                    if (targetState) {
                                        (fadeIn(tween(380, delayMillis = 80)) + scaleIn(tween(380, delayMillis = 80), initialScale = 0.96f)) togetherWith
                                            (fadeOut(tween(300)) + scaleOut(tween(320), targetScale = 0.92f))
                                    } else {
                                        (fadeIn(tween(320, delayMillis = 60)) + scaleIn(tween(340, delayMillis = 60), initialScale = 0.94f)) togetherWith
                                            fadeOut(tween(240))
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                                label = "songLyricsFusion",
                            ) { lyricsMode ->
                                if (lyricsMode) {
                                    LyricsPage(
                                        vm = vm,
                                        music = music,
                                        lyrics = lyrics,
                                        translations = translations,
                                        positionMs = positionMs,
                                        durationMs = effectiveDuration,
                                        loopA = loopA,
                                        loopB = loopB,
                                        accent = accentColor,
                                        tokens = tokens,
                                        adjusting = adjustingLyrics,
                                        onAdjustingChange = { adjustingLyrics = it },
                                        onSeek = { target ->
                                            interactNonce++
                                            onSeek(target)
                                        },
                                        onBlankTap = returnToVinyl,
                                        onInteract = { interactNonce++ },
                                        onAction = { interactNonce++; onAction(it) },
                                        onMessage = onMessage,
                                        activeMusic = activeMusic,
                                    )
                                } else if (landscape) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        AppleMusicAlbumCard(
                                            cover = displayCover,
                                            playing = effectiveWantsPlay && songPageVisible && !showLyrics,
                                            accent = accentColor,
                                            tokens = tokens,
                                            onClick = enterLyrics,
                                            modifier = Modifier.vinylSquareSize(
                                                widthFraction = 0.72f,
                                                maxDiameter = 392.dp,
                                                maxHeightFraction = 0.84f,
                                            ),
                                        )
                                    }
                                } else {
                                    // 竖屏沉浸式全出血封面已在底层延伸至状态栏与顶栏后方，此处保留无感触控热区点击展开滚动歌词
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 16.dp, vertical = 8.dp)
                                            .tvFocusRing(RoundedCornerShape(20.dp), color = tokens.focusRing)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = enterLyrics,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                    if (tv) {
                        // TV 端不使用 HorizontalPager：彻底移除其内部横向 ContentInViewNode / PagerBringIntoViewSpec，
                        // 根治遥控器聚焦曲库/歌词列表项时触发横向 BringIntoView 与页面吸附对抗导致的 60Hz 左右闪动重影
                        Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { clip = true }) {
                            renderPageContent(currentPage)
                        }
                    } else {
                        HorizontalPager(
                            state = pager,
                            modifier = Modifier.weight(1f).fillMaxWidth().graphicsLayer { clip = true },
                        ) { page ->
                            renderPageContent(page)
                        }
                    }
                }
            }
            val controls: @Composable (Modifier) -> Unit = { mod ->
                val albumSwitchTint by animateColorAsState(
                    targetValue = if (showLyrics && !controlsWeakened) accentColor else tokens.inkSecondary,
                    animationSpec = tween(320),
                    label = "albumSwitchTint",
                )
                Column(
                    mod.graphicsLayer {
                        compositingStrategy = if (controlsAlpha < 0.995f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                        alpha = controlsAlpha
                    },
                ) {
                    // 三个极简无框微图标移至歌名正上方：唱片/歌词切换、LRC 歌词选项、系统音量
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 22.dp, end = 22.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { if (showLyrics) returnToVinyl() else enterLyrics() },
                            modifier = Modifier.size(34.dp).tvFocusRing(CircleShape, color = tokens.focusRing),
                        ) {
                            Icon(
                                if (showLyrics) AppIcons.Image else AppIcons.Lyrics,
                                contentDescription = if (showLyrics) "切回沉浸封面" else "展开滚动歌词",
                                tint = albumSwitchTint,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { interactNonce++; showLyricsMenu = true },
                                modifier = Modifier.size(34.dp).tvFocusRing(CircleShape, color = tokens.focusRing),
                            ) {
                                Icon(
                                    AppIcons.Subtitles,
                                    contentDescription = "歌词选项",
                                    tint = if ((music.translations != null || adjustingLyrics) && !controlsWeakened) accentColor else tokens.inkSecondary,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            AppMenu(showLyricsMenu, onDismissRequest = { showLyricsMenu = false }) {
                                val own = music.lyrics
                                MenuRow("调整歌词时间", AppIcons.SwapVert, enabled = own?.synced == true) {
                                    showLyricsMenu = false
                                    enterLyrics()
                                    adjustingLyrics = true
                                }
                                when {
                                    music.translating -> MenuRow("正在翻译…", AppIcons.Translate, enabled = false) {}
                                    music.translations != null -> MenuRow("隐藏翻译", AppIcons.Translate) {
                                        showLyricsMenu = false
                                        vm.music.clearTranslations()
                                    }
                                    else -> MenuRow("翻译歌词", AppIcons.Translate, enabled = own != null) {
                                        showLyricsMenu = false
                                        enterLyrics()
                                        onMessage("正在翻译歌词…")
                                        scope.launch { vm.music.translateLyrics()?.let(onMessage) }
                                    }
                                }
                                MenuRow("切换歌词", AppIcons.Search) {
                                    showLyricsMenu = false
                                    onAction(MusicAction.SEARCH_LYRICS)
                                }
                                MenuRow("导入歌词文件", AppIcons.File) {
                                    showLyricsMenu = false
                                    onAction(MusicAction.IMPORT_LYRICS)
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                wakeControls()
                                (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                                    .adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                            },
                            modifier = Modifier.size(34.dp).tvFocusRing(CircleShape, color = tokens.focusRing),
                        ) {
                            Icon(
                                AppIcons.Volume,
                                contentDescription = "音量",
                                tint = tokens.inkSecondary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    SongTitleRow(
                        title = tags.title,
                        artist = tags.artist,
                        album = tags.album,
                        liked = liked,
                        cover = displayCover,
                        accent = accentColor,
                        tokens = tokens,
                        showMiniCover = showLyrics && !onBrowsePage,
                        weakened = controlsWeakened,
                        onMiniCoverClick = returnToVinyl,
                        onArtistClick = onArtistClick?.takeIf { activeMusic },
                        onAlbumClick = onAlbumClick?.takeIf { activeMusic },
                        onLike = { wakeControls(); toggleLike() },
                        onMenu = { interactNonce++; showMenu = true },
                    )
                    // 黑胶唱片态下在歌名下方显示正在唱的一句，轻点即可平滑展开完整歌词
                    val lyricIdx = lyrics?.takeIf { it.synced && !showLyrics }?.indexAt(positionMs) ?: -1
                    val line = if (lyricIdx >= 0) lyrics?.lines?.getOrNull(lyricIdx)?.text else null
                    AnimatedVisibility(
                        visible = !showLyrics && line != null,
                        enter = fadeIn(tween(240)) + expandVertically(tween(260)),
                        exit = fadeOut(tween(200)) + shrinkVertically(tween(240)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 3.dp)
                                .tvFocusRing(RoundedCornerShape(8.dp), color = tokens.focusRing)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = enterLyrics,
                                )
                                .padding(horizontal = 4.dp, vertical = 5.dp),
                        ) {
                            Text(
                                line.orEmpty().ifEmpty { "♪" },
                                color = tokens.inkSecondary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Normal,
                                lineHeight = 22.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (showLyrics || line == null) {
                        Spacer(Modifier.height(8.dp))
                    }
                    MusicSeekBar(
                        positionMs = if (activeMusic) positionMs else positionMs.coerceAtMost(effectiveDuration),
                        durationMs = effectiveDuration,
                        accent = accentColor,
                        tokens = tokens,
                        loopA = loopA,
                        loopB = loopB,
                        onSeek = { target ->
                            wakeControls()
                            if (activeMusic) onSeek(target) else onIdlePlay?.invoke()
                        },
                        onDragActiveChange = { active ->
                            seekDragging = active
                            if (!active) wakeControls() else interactNonce++
                        },
                    )
                    PlayControls(
                        vm = vm,
                        player = player,
                        wantsPlay = effectiveWantsPlay,
                        activeMusic = activeMusic,
                        accent = accentColor,
                        tokens = tokens,
                        weakened = controlsWeakened,
                        onIdlePlay = onIdlePlay,
                        onInteract = wakeControls,
                        onMessage = { wakeControls(); onMessage(it) },
                        onQueue = {
                            interactNonce++
                            if (activeMusic && vm.queueSize > 0) showQueue = true
                            else if (hasLibrary) selectPage(libraryPageIdx)
                        },
                    )
                }
            }
            val insetMod = Modifier.fillMaxSize()
                .statusBarsPadding()
                .let { if (applyNavigationBarInset) it.navigationBarsPadding() else it }
                .padding(bottom = bottomOverlayPadding)
            if (landscape) {
                // 横屏与 TV 下左侧 Pager 宽度保持恒定，严禁随 pager.currentPage 动态跳变，彻底消除 Pager 重测导致的 60Hz 抖动重叠
                Row(insetMod) {
                    pages(Modifier.weight(if (hasDiscover || hasLibrary) 1.25f else 1f).fillMaxHeight())
                    controls(Modifier.weight(1f).align(Alignment.CenterVertically).padding(bottom = controlsBottomPad))
                }
            } else {
                Box(insetMod) {
                    Column(Modifier.fillMaxSize()) {
                        pages(Modifier.weight(1f).fillMaxWidth())
                        AnimatedVisibility(
                            controlsPanelShown,
                            enter = fadeIn(tween(240)) + expandVertically(tween(280)),
                            exit = fadeOut(tween(360)) + shrinkVertically(tween(380)),
                        ) { controls(Modifier.fillMaxWidth().padding(bottom = controlsBottomPad)) }
                    }
                    // 在「发现」与「乐库」浏览页底部悬浮液态玻璃 MiniBar，点击丝滑切回歌曲页
                    AnimatedVisibility(
                        visible = onBrowsePage && activeMusic,
                        enter = fadeIn(tween(240)) + slideInVertically(tween(280)) { it / 2 } + scaleIn(tween(280), initialScale = 0.94f),
                        exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 2 } + scaleOut(tween(220), targetScale = 0.94f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        val miniProgress = if (effectiveDuration > 0L) (positionMs.toFloat() / effectiveDuration).coerceIn(0f, 1f) else 0f
                        FloatingGlassMiniBar(
                            title = tags.title,
                            subtitle = listOfNotNull(tags.artist, tags.album).joinToString(" · "),
                            cover = displayCover,
                            accent = browsePalette.accent,
                            tokens = browseTokens,
                            playing = effectiveWantsPlay,
                            progress = miniProgress,
                            onOpen = { selectPage(songPageIdx) },
                            onTogglePlay = { vm.togglePlay() },
                            onNext = { vm.skipInQueue(true) },
                        )
                    }
                }
            }
        }
    }

    if (showQueue) AppSheet(
        onDismissRequest = { showQueue = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) { QueueSheet(vm, player, effectiveEntry, onMessage) }

    if (showMenu) AppSheet(
        onDismissRequest = { showMenu = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        ActionSheet(tags, displayCover, effectiveEntry, activeMusic, liked, toggleLike) { action -> showMenu = false; onAction(action) }
    }
}

/**
 * 仿 Apple Music 多层流体模糊动态背景：
 * - 基于当前专辑封面提取 64x64 色彩调优高阶模糊贴图，以 3 层不同尺度与反向慢速漂移旋转叠加，切歌时平滑交叉溶解；
 * - 歌曲/歌词页始终保持全屏沉浸流体视觉；浅色模式下向右/左滑入「发现 / 乐库」时顺滑过渡至清透柔雾底色，兼顾两套界面可读性。
 */
@Composable
private fun AppleMusicFluidBackdrop(
    bmp: android.graphics.Bitmap?,
    immersivePalette: AmbientPalette,
    browsePalette: AmbientPalette,
    playing: Boolean,
    songImmersion: Float,
    baseIsDark: Boolean,
    browseTokens: PlayerSurfaceTokens,
) {
    val c1 by animateColorAsState(immersivePalette.aurora1, tween(950), label = "amAurora1")
    val c2 by animateColorAsState(immersivePalette.aurora2, tween(1100), label = "amAurora2")
    val c3 by animateColorAsState(immersivePalette.aurora3, tween(1250), label = "amAurora3")

    val inf = rememberInfiniteTransition(label = "appleMusicFluid")
    val rot1 by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(52_000, easing = LinearEasing), RepeatMode.Restart),
        label = "fluidRot1",
    )
    val rot2 by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(38_000, easing = LinearEasing), RepeatMode.Restart),
        label = "fluidRot2",
    )
    val drift by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "fluidDrift",
    )
    val energyAlpha by animateFloatAsState(
        targetValue = if (playing) 1f else 0.84f,
        animationSpec = tween(800),
        label = "fluidEnergy",
    )

    val fluidBitmap = remember(bmp) {
        AmbientPalettes.buildFluidBackdropBitmap(bmp, size = 64, radius = 9)?.asImageBitmap()
    }

    Box(Modifier.fillMaxSize().background(ImmersiveAppleMusicTokens.baseBg)) {
        Crossfade(
            targetState = fluidBitmap,
            animationSpec = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            modifier = Modifier.fillMaxSize(),
            label = "fluidCoverCrossfade",
        ) { layerBmp ->
            if (layerBmp != null) {
                Box(Modifier.fillMaxSize().alpha(energyAlpha)) {
                    Image(
                        bitmap = layerBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = 1.65f
                                scaleY = 1.65f
                                rotationZ = rot1
                            },
                    )
                    Image(
                        bitmap = layerBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = 0.74f
                                scaleX = 2.05f
                                scaleY = 2.05f
                                rotationZ = rot2
                                translationX = size.width * (-0.12f + 0.24f * drift)
                                translationY = size.height * (-0.14f + 0.18f * drift)
                            },
                    )
                    Image(
                        bitmap = layerBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = 0.62f
                                scaleX = 1.90f
                                scaleY = 1.90f
                                rotationZ = (rot1 * 0.7f + 135f) % 360f
                                translationX = size.width * (0.14f - 0.22f * drift)
                                translationY = size.height * (0.18f - 0.16f * drift)
                            },
                    )
                }
            } else {
                Canvas(Modifier.fillMaxSize().alpha(energyAlpha)) {
                    val w = size.width
                    val h = size.height
                    val baseR = maxOf(w, h)
                    val o1 = Offset(w * (0.20f + 0.34f * drift), h * 0.22f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c1.copy(alpha = 0.92f), c1.copy(alpha = 0.35f), Color.Transparent),
                            center = o1,
                            radius = baseR * 0.74f,
                        ),
                        center = o1,
                        radius = baseR * 0.74f,
                    )
                    val o2 = Offset(w * (0.82f - 0.30f * drift), h * 0.52f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c2.copy(alpha = 0.86f), c2.copy(alpha = 0.30f), Color.Transparent),
                            center = o2,
                            radius = baseR * 0.70f,
                        ),
                        center = o2,
                        radius = baseR * 0.70f,
                    )
                    val o3 = Offset(w * 0.46f, h * (0.84f - 0.12f * drift))
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c3.copy(alpha = 0.82f), c3.copy(alpha = 0.26f), Color.Transparent),
                            center = o3,
                            radius = baseR * 0.66f,
                        ),
                        center = o3,
                        radius = baseR * 0.66f,
                    )
                }
            }
        }
        // Apple Music 沉浸暗角遮罩：柔化高光并稳住底部歌名、进度条与控制栏对比度
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.00f to Color(0x4705070C),
                        0.38f to Color(0x1F05070C),
                        0.68f to Color(0x4D05070C),
                        1.00f to Color(0x8C05070C),
                    ),
                ),
        )
        // 浅色模式下滑动到「发现 / 乐库」浏览页时平滑叠入清透冰川底色，确保浅色列表文字高对比可读
        val lightBrowseAlpha = if (baseIsDark) 0f else (1f - songImmersion).coerceIn(0f, 1f)
        if (lightBrowseAlpha > 0.004f) {
            val lc1 by animateColorAsState(browsePalette.aurora1, tween(900), label = "lightBrowse1")
            val lc2 by animateColorAsState(browsePalette.aurora2, tween(900), label = "lightBrowse2")
            Box(
                Modifier
                    .fillMaxSize()
                    .alpha(lightBrowseAlpha)
                    .background(browseTokens.baseBg),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val baseR = maxOf(size.width, size.height)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(lc1.copy(alpha = 0.85f), Color.Transparent),
                            center = Offset(size.width * 0.25f, size.height * 0.18f),
                            radius = baseR * 0.70f,
                        ),
                        center = Offset(size.width * 0.25f, size.height * 0.18f),
                        radius = baseR * 0.70f,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(lc2.copy(alpha = 0.78f), Color.Transparent),
                            center = Offset(size.width * 0.80f, size.height * 0.56f),
                            radius = baseR * 0.68f,
                        ),
                        center = Offset(size.width * 0.80f, size.height * 0.56f),
                        radius = baseR * 0.68f,
                    )
                }
            }
        }
    }
}

/**
 * 底部悬浮液态玻璃胶囊迷你播放条（在「发现 / 乐库」页悬浮展示，完整适配浅色与深色模式）：
 * 带磨砂玻璃基底、顶部 1px 斜向高光折射边与极细流光进度条，点击平滑展开回歌曲页。
 */
@Composable
private fun FloatingGlassMiniBar(
    title: String,
    subtitle: String,
    cover: android.graphics.Bitmap?,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    playing: Boolean,
    progress: Float,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val coverBitmap = remember(cover) {
        cover?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.asImageBitmap()
    }
    Box(
        Modifier
            .fillMaxWidth()
            .shadow(16.dp, shape, ambientColor = tokens.miniBarShadowAmbient, spotColor = tokens.miniBarShadowSpot)
            .clip(shape)
            .background(tokens.miniBarBg)
            .border(
                width = 0.75.dp,
                brush = Brush.linearGradient(
                    colors = listOf(tokens.borderTop, tokens.borderMid, tokens.borderBottom),
                    start = Offset(0f, 0f),
                    end = Offset(380f, 120f),
                ),
                shape = shape,
            )
            .clickable(onClick = onOpen),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .shadow(10.dp, RoundedCornerShape(9.dp), ambientColor = accent.copy(alpha = 0.35f), spotColor = accent.copy(alpha = 0.45f))
                        .clip(RoundedCornerShape(9.dp))
                        .background(tokens.pillBg),
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverBitmap != null) {
                        Image(coverBitmap, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(AppIcons.MusicNote, null, tint = tokens.inkSecondary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = tokens.inkPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            color = tokens.inkSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(38.dp)) {
                    Icon(
                        if (playing) AppIcons.Pause else AppIcons.PlayArrow,
                        contentDescription = if (playing) "暂停" else "播放",
                        tint = tokens.inkPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
                    Icon(
                        AppIcons.SkipNext,
                        contentDescription = "下一首",
                        tint = tokens.inkSecondary,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            // 底部 1.5dp 极细流光进度轨
            Box(Modifier.fillMaxWidth().height(1.5.dp).background(tokens.seekTrackBg)) {
                Box(
                    Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .height(1.5.dp)
                        .background(
                            Brush.horizontalGradient(
                                if (tokens.isDark) listOf(accent.copy(alpha = 0.65f), Color.White.copy(alpha = 0.92f))
                                else listOf(accent.copy(alpha = 0.65f), accent),
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
private fun TopTabs(
    page: Int,
    showDiscoverTab: Boolean = false,
    showLibraryTab: Boolean,
    tokens: PlayerSurfaceTokens,
    onBack: (() -> Unit)?,
    trailingContent: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val tabs = buildList {
        if (showDiscoverTab) add("发现")
        add("歌曲")
        if (showLibraryTab) add("乐库")
    }
    val compact = tabs.size >= 4
    if (onBack == null && trailingContent != null) {
        Row(
            modifier.fillMaxWidth().height(56.dp).padding(start = if (compact) 16.dp else 22.dp, end = if (compact) 12.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEachIndexed { i, label ->
                    val selected = i == page
                    Text(
                        label,
                        color = if (selected) tokens.inkPrimary else tokens.inkSecondary,
                        fontSize = if (selected) (if (compact) 18.sp else 19.sp) else (if (compact) 16.sp else 17.sp),
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .tvFocusRing(RoundedCornerShape(6.dp), color = tokens.focusRing)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSelect(i) }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            trailingContent()
        }
    } else {
        Box(modifier.fillMaxWidth().height(56.dp)) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                    Icon(AppIcons.ExpandMore, "返回", tint = tokens.inkPrimary, modifier = Modifier.size(30.dp))
                }
            }
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else if (showLibraryTab) 22.dp else 28.dp)) {
                tabs.forEachIndexed { i, label ->
                    Text(
                        label, color = if (i == page) tokens.inkPrimary else tokens.inkSecondary, fontSize = if (compact) 17.sp else 18.sp,
                        fontWeight = if (i == page) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .tvFocusRing(RoundedCornerShape(6.dp), color = tokens.focusRing)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSelect(i) }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            }
            if (trailingContent != null) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp)) {
                    trailingContent()
                }
            }
        }
    }
}

// ---------------- 歌曲：仿 Apple Music 沉浸式封面 ----------------

private fun Modifier.vinylSquareSize(
    widthFraction: Float,
    maxDiameter: Dp,
    maxHeightFraction: Float,
): Modifier = this.layout { measurable, constraints ->
    val maxByW = if (constraints.hasBoundedWidth) constraints.maxWidth * widthFraction else maxDiameter.toPx()
    val maxByH = if (constraints.hasBoundedHeight) constraints.maxHeight * maxHeightFraction else maxDiameter.toPx()
    val side = minOf(maxByW, maxByH, maxDiameter.toPx()).roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(side, side))
    layout(side, side) { placeable.placeRelative(0, 0) }
}

/**
 * 仿 Apple Music（iOS 17 / iOS 18）竖屏全出血沉浸式专辑封面：
 * - 封面从屏幕最顶端（穿过状态栏与顶栏后方）铺满横向边缘，底部经多段柔雾羽化无痕融入流体动态背景；
 * - 播放时带极细腻的 Album Motion 呼吸微动效，暂停时以物理弹簧平滑收敛静止，告别传统圆形旋转黑胶。
 */
@Composable
private fun ImmersiveAlbumHero(
    cover: android.graphics.Bitmap?,
    playing: Boolean,
    visibility: Float,
    lyricsExpandProgress: Float,
    pagerOffset: Float,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val coverBitmap = remember(cover) {
        cover?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.asImageBitmap()
    }
    val playRestScale by animateFloatAsState(
        targetValue = if (playing) 1.022f else 1.0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow),
        label = "heroPlayScale",
    )
    val pauseVeilAlpha by animateFloatAsState(
        targetValue = if (playing) 0f else 0.10f,
        animationSpec = tween(420),
        label = "heroPauseVeil",
    )
    val inf = rememberInfiniteTransition(label = "heroAlbumMotion")
    val breath by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(15_000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "heroBreath",
    )

    Box(
        modifier
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = visibility
                translationX = -pagerOffset * size.width * 0.28f
                val expandScale = 1f + lyricsExpandProgress * 0.06f
                scaleX = expandScale
                scaleY = expandScale
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black,
                        0.55f to Color.Black,
                        0.70f to Color.Black.copy(alpha = 0.78f),
                        0.83f to Color.Black.copy(alpha = 0.36f),
                        0.93f to Color.Black.copy(alpha = 0.09f),
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = coverBitmap,
            animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
            modifier = Modifier.fillMaxSize(),
            label = "immersiveHeroCover",
        ) { bmp ->
            if (bmp != null) {
                Box(Modifier.fillMaxSize()) {
                    val dynamicBreath = if (playing) breath * 0.026f else 0f
                    Image(
                        bitmap = bmp,
                        contentDescription = "专辑封面",
                        contentScale = ContentScale.Crop,
                        alignment = BiasAlignment(0f, -0.15f),
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val s = playRestScale + dynamicBreath
                                scaleX = s
                                scaleY = s
                                if (playing) {
                                    translationY = (-0.5f + breath) * 8.dp.toPx()
                                }
                            },
                    )
                    if (pauseVeilAlpha > 0.005f) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = pauseVeilAlpha)))
                    }
                    // 顶部状态栏与「发现 / 歌曲 / 乐库」标签轻柔暗角，保证纯白亮色封面上顶栏依然清晰通透
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(126.dp)
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    0.00f to Color(0x6B04060A),
                                    0.55f to Color(0x2904060A),
                                    1.00f to Color.Transparent,
                                ),
                            ),
                    )
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val emblemShape = RoundedCornerShape(28.dp)
                    Box(
                        Modifier
                            .size(116.dp)
                            .shadow(24.dp, emblemShape, ambientColor = accent.copy(alpha = 0.35f), spotColor = accent.copy(alpha = 0.45f))
                            .clip(emblemShape)
                            .background(Color(0x24FFFFFF))
                            .border(0.75.dp, Color(0x40FFFFFF), emblemShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(AppIcons.MusicNote, null, tint = Color(0xCCFFFFFF), modifier = Modifier.size(48.dp))
                    }
                }
            }
        }
    }
}

/**
 * 横屏 / 平板 / TV 端仿 Apple Music 悬浮圆角方形封面卡片：
 * 播放时以弹簧物理放大至满幅并绽放同色弥散阴影，暂停时优雅微缩，不旋转。
 */
@Composable
private fun AppleMusicAlbumCard(
    cover: android.graphics.Bitmap?,
    playing: Boolean,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val coverBitmap = remember(cover) {
        cover?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.asImageBitmap()
    }
    val cardScale by animateFloatAsState(
        targetValue = if (playing) 1f else 0.86f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = Spring.StiffnessLow),
        label = "amCardScale",
    )
    val cardElevation by animateDpAsState(
        targetValue = if (playing) 28.dp else 10.dp,
        animationSpec = tween(380),
        label = "amCardShadow",
    )
    Box(
        modifier
            .graphicsLayer {
                scaleX = cardScale
                scaleY = cardScale
            }
            .shadow(
                cardElevation,
                shape,
                ambientColor = if (playing) accent.copy(alpha = 0.50f) else Color(0x55000000),
                spotColor = if (playing) accent.copy(alpha = 0.65f) else Color(0x77000000),
            )
            .tvFocusRing(shape, color = tokens.focusRing)
            .clip(shape)
            .background(Color(0xFF1A1E28))
            .border(
                width = 0.6.dp,
                brush = Brush.verticalGradient(listOf(tokens.borderTop, tokens.borderBottom)),
                shape = shape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = coverBitmap,
            animationSpec = tween(420),
            modifier = Modifier.fillMaxSize(),
            label = "amCardCoverCrossfade",
        ) { bmp ->
            if (bmp != null) {
                Image(bmp, "专辑封面", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(AppIcons.MusicNote, null, tint = tokens.inkSecondary, modifier = Modifier.size(72.dp))
                }
            }
        }
    }
}

/**
 * 歌词态歌名左侧微圆角方形专辑缩略图，带封面同色柔和弥散阴影，点击丝滑切回大唱片视图。
 */
@Composable
private fun MiniAlbumThumb(
    cover: android.graphics.Bitmap?,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    weakened: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    val coverBitmap = remember(cover) {
        cover?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.asImageBitmap()
    }
    val thumbElevation by animateDpAsState(
        targetValue = if (weakened) 0.dp else 14.dp,
        animationSpec = tween(320),
        label = "miniCoverShadow",
    )
    Box(
        modifier
            .size(48.dp)
            .let {
                if (thumbElevation > 0.2.dp) {
                    it.shadow(thumbElevation, shape, ambientColor = accent.copy(alpha = 0.45f), spotColor = accent.copy(alpha = 0.55f))
                } else it
            }
            .tvFocusRing(shape, color = tokens.focusRing)
            .clip(shape)
            .background(if (tokens.isDark) Color(0xFF1A1E28) else Color(0xFFE7ECF4))
            .border(
                width = 0.5.dp,
                brush = Brush.verticalGradient(listOf(tokens.borderTop, tokens.borderBottom)),
                shape = shape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (coverBitmap != null) {
            Image(coverBitmap, "切回封面视图", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(AppIcons.MusicNote, "切回封面视图", tint = tokens.inkSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

// ---------------- 歌名、喜欢、菜单 ----------------

@Composable
private fun SongTitleRow(
    title: String,
    artist: String?,
    album: String?,
    liked: Boolean,
    cover: android.graphics.Bitmap? = null,
    accent: Color = LocalPlayerAccentColor.current,
    tokens: PlayerSurfaceTokens = playerSurfaceTokens(isAppDarkTheme()),
    showMiniCover: Boolean = false,
    weakened: Boolean = false,
    onMiniCoverClick: () -> Unit = {},
    onArtistClick: ((String) -> Unit)? = null,
    onAlbumClick: ((String) -> Unit)? = null,
    onLike: () -> Unit,
    onMenu: () -> Unit,
) {
    val cleanArtist = artist?.trim()?.takeIf { it.isNotEmpty() }
    val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
    val subtitle = listOfNotNull(cleanArtist, cleanAlbum).joinToString(" - ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 28.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = showMiniCover,
            enter = fadeIn(tween(280)) + expandHorizontally(tween(300)) + scaleIn(tween(300), initialScale = 0.78f),
            exit = fadeOut(tween(200)) + shrinkHorizontally(tween(240)) + scaleOut(tween(220), targetScale = 0.78f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniAlbumThumb(
                    cover = cover,
                    accent = accent,
                    tokens = tokens,
                    weakened = weakened,
                    onClick = onMiniCoverClick,
                )
                Spacer(Modifier.width(13.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            // 放不下时来回滚动显示全名（只在放不下时才动）
            Text(
                title,
                color = tokens.inkPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.1.sp,
                maxLines = 1,
                modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_500, repeatDelayMillis = 2_000),
            )
            if (cleanArtist != null || cleanAlbum != null) {
                if (onArtistClick != null || onAlbumClick != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 3.dp)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (cleanArtist != null) {
                            Text(
                                text = cleanArtist,
                                color = tokens.inkSecondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .let { m -> if (onArtistClick != null) m.clickable { onArtistClick(cleanArtist) } else m }
                                    .padding(vertical = 1.dp),
                            )
                        }
                        if (cleanArtist != null && cleanAlbum != null) {
                            Text(
                                text = " · ",
                                color = tokens.inkMuted,
                                fontSize = 14.sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        if (cleanAlbum != null) {
                            Text(
                                text = cleanAlbum,
                                color = tokens.inkSecondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .let { m -> if (onAlbumClick != null) m.clickable { onAlbumClick(cleanAlbum) } else m }
                                    .padding(vertical = 1.dp),
                            )
                        }
                    }
                } else {
                    Text(
                        subtitle, color = tokens.inkSecondary, fontSize = 14.sp, maxLines = 1,
                        modifier = Modifier.padding(top = 3.dp).basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1_500, repeatDelayMillis = 2_000),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onLike, modifier = Modifier.tvFocusRing(CircleShape, color = tokens.focusRing)) {
                Icon(
                    if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder,
                    if (liked) "取消喜欢" else "喜欢",
                    tint = if (liked) accent else tokens.inkPrimary.copy(alpha = 0.78f),
                    modifier = Modifier.size(23.dp),
                )
            }
            IconButton(onClick = onMenu, modifier = Modifier.tvFocusRing(CircleShape, color = tokens.focusRing)) {
                Icon(AppIcons.MoreVert, "更多", tint = tokens.inkPrimary.copy(alpha = 0.78f), modifier = Modifier.size(22.dp))
            }
        }
    }
}

// ---------------- 隐形流光进度条 ----------------

@Composable
private fun MusicSeekBar(
    positionMs: Long,
    durationMs: Long,
    accent: Color = LocalPlayerAccentColor.current,
    tokens: PlayerSurfaceTokens = playerSurfaceTokens(isAppDarkTheme()),
    loopA: Long? = null,
    loopB: Long? = null,
    onSeek: (Long) -> Unit,
    onDragActiveChange: (Boolean) -> Unit = {},
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val isDragging = dragging != null
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnDragActive by rememberUpdatedState(onDragActiveChange)
    val fraction = dragging ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    // 平时仅保留 2dp 极细光轨并隐藏滑块；按住拖拽时平滑变粗至 5dp 并发出柔和微光
    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) 5.dp else 2.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "seekTrackHeight",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = if (isDragging) (if (tokens.isDark) 0.45f else 0.30f) else 0f,
        animationSpec = tween(200),
        label = "seekGlowAlpha",
    )
    val thumbSize by animateDpAsState(
        targetValue = if (isDragging) 12.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMedium),
        label = "seekThumbSize",
    )
    val finish = {
        dragging?.let { currentOnSeek((it * durationMs).toLong()) }
        dragging = null
        currentOnDragActive(false)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
        Box(
            Modifier.fillMaxWidth().height(26.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(durationMs) {
                    detectTapGestures { o -> if (durationMs > 0) currentOnSeek(((o.x / widthPx).coerceIn(0f, 1f) * durationMs).toLong()) }
                }
                .pointerInput(durationMs) {
                    if (durationMs <= 0) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = (o.x / widthPx).coerceIn(0f, 1f); currentOnDragActive(true) },
                        onDragEnd = finish, onDragCancel = finish,
                    ) { change, _ -> change.consume(); dragging = (change.position.x / widthPx).coerceIn(0f, 1f) }
                }
                .drawBehind {
                    if (glowAlpha > 0.01f && fraction > 0.005f) {
                        val cy = size.height / 2f
                        val progW = (size.width * fraction).coerceAtLeast(4f)
                        val glowH = trackHeight.toPx() * 3.4f
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    accent.copy(alpha = glowAlpha * 0.6f),
                                    if (tokens.isDark) Color.White.copy(alpha = glowAlpha) else accent.copy(alpha = glowAlpha),
                                ),
                                startX = 0f,
                                endX = progW,
                            ),
                            topLeft = Offset(0f, cy - glowH / 2f),
                            size = Size(progW, glowH),
                            cornerRadius = CornerRadius(glowH / 2f, glowH / 2f),
                        )
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.fillMaxWidth().height(trackHeight).clip(RoundedCornerShape(50))
                    .background(if (isDragging) tokens.seekTrackDragBg else tokens.seekTrackBg),
            )
            if (durationMs > 0L && loopA != null && loopB != null && loopB > loopA) {
                val aFrac = (loopA.toFloat() / durationMs).coerceIn(0f, 1f)
                val bFrac = (loopB.toFloat() / durationMs).coerceIn(aFrac, 1f)
                val segFrac = (bFrac - aFrac).coerceAtLeast(0.01f)
                Box(
                    Modifier
                        .offset { IntOffset((aFrac * widthPx).roundToInt(), 0) }
                        .fillMaxWidth(segFrac)
                        .height(trackHeight + 1.dp)
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.85f)),
                )
            }
            Box(
                Modifier.fillMaxWidth(fraction).height(trackHeight).clip(RoundedCornerShape(50))
                    .background(
                        Brush.horizontalGradient(
                            colors = if (tokens.isDark) {
                                listOf(
                                    accent.copy(alpha = if (isDragging) 0.92f else 0.62f),
                                    Color.White.copy(alpha = if (isDragging) 1f else 0.90f),
                                )
                            } else {
                                listOf(
                                    accent.copy(alpha = if (isDragging) 0.85f else 0.62f),
                                    accent.copy(alpha = if (isDragging) 1f else 0.92f),
                                )
                            },
                        ),
                    ),
            )
            if (thumbSize > 0.5.dp) {
                Box(
                    Modifier.offset { IntOffset((fraction * widthPx - thumbSize.toPx() / 2).roundToInt(), 0) }
                        .size(thumbSize)
                        .shadow(8.dp, CircleShape, ambientColor = accent, spotColor = accent)
                        .clip(CircleShape)
                        .background(if (tokens.isDark) Color.White else accent),
                )
            }
        }
        val clockColor by animateColorAsState(
            targetValue = if (isDragging) tokens.inkPrimary else tokens.inkMuted,
            animationSpec = tween(200),
            label = "seekClockColor",
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatClock(dragging?.let { (it * durationMs).toLong() } ?: positionMs), color = clockColor, fontSize = 11.5.sp)
            Spacer(Modifier.weight(1f))
            Text(formatClock(durationMs), color = clockColor, fontSize = 11.5.sp)
        }
    }
}

// ---------------- 播放按钮 ----------------

/** 播放列表抽屉内的播放顺序：顺序播放 → 列表循环 → 单曲循环 → 随机播放 → 相似推荐 */
private enum class PlayMode(val label: String, val toastLabel: String, val icon: ImageVector) {
    ORDER("顺序播放", "顺序播放", AppIcons.PlaylistPlay),
    LOOP("列表循环", "列表循环", AppIcons.Repeat),
    ONE("单曲循环", "单曲循环", AppIcons.RepeatOne),
    SHUFFLE("随机播放", "随机播放", AppIcons.Shuffle),
    INFINITE("相似推荐", "相似推荐 · 自动无限续播相似曲目", AppIcons.AutoAwesome);

    fun apply(vm: MusicViewModel) {
        val inf = this == INFINITE
        val shuf = this == SHUFFLE
        val rep = when (this) {
            ORDER, INFINITE -> Player.REPEAT_MODE_OFF
            ONE -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_ALL
        }
        vm.applyMusicPlayMode(infiniteShuffle = inf, shuffleEnabled = shuf, repeatMode = rep)
    }

    companion object {
        fun of(player: Player, infiniteShuffle: Boolean) = when {
            infiniteShuffle -> INFINITE
            player.shuffleModeEnabled -> SHUFFLE
            player.repeatMode == Player.REPEAT_MODE_ONE -> ONE
            player.repeatMode == Player.REPEAT_MODE_ALL -> LOOP
            else -> ORDER
        }
    }
}

@Composable
private fun rememberPlayMode(vm: MusicViewModel, player: Player): Pair<PlayMode, () -> PlayMode> {
    val mainState by vm.state.collectAsStateWithLifecycle()
    val mode = remember(player, mainState.infiniteShuffle, mainState.playModeVersion) {
        PlayMode.of(player, mainState.infiniteShuffle)
    }
    return mode to {
        val next = PlayMode.entries[(mode.ordinal + 1) % PlayMode.entries.size]
        next.apply(vm)
        next
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SimilarRecommendButton(
    active: Boolean,
    recommending: Boolean,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val pillShape = RoundedCornerShape(12.dp)
    val bg by animateColorAsState(
        targetValue = if (active) tokens.pillSelectedBg else Color.Transparent,
        animationSpec = tween(260),
        label = "similarBtnBg",
    )
    val tint by animateColorAsState(
        targetValue = if (active) (if (tokens.isDark) Color.White else accent) else tokens.inkSecondary,
        animationSpec = tween(260),
        label = "similarBtnTint",
    )
    Box(
        modifier = Modifier
            .size(44.dp)
            .tvFocusRing(pillShape, color = tokens.focusRing)
            .clip(pillShape)
            .background(bg)
            .let { mod ->
                if (active) {
                    mod.border(
                        width = 0.6.dp,
                        color = accent.copy(alpha = 0.62f),
                        shape = pillShape,
                    )
                } else mod
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (recommending) {
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                strokeWidth = 1.6.dp,
                color = accent.copy(alpha = 0.85f),
            )
        }
        Icon(
            AppIcons.AutoAwesome,
            contentDescription = if (active) "已开启相似推荐（点击关闭，长按刷新）" else "相似推荐（无限推荐相似曲目）",
            tint = tint,
            modifier = Modifier.size(23.dp),
        )
    }
}

@Composable
private fun PlayControls(
    vm: MusicViewModel,
    player: Player,
    wantsPlay: Boolean,
    activeMusic: Boolean = true,
    accent: Color = LocalPlayerAccentColor.current,
    tokens: PlayerSurfaceTokens = playerSurfaceTokens(isAppDarkTheme()),
    weakened: Boolean = false,
    onIdlePlay: (() -> Unit)? = null,
    onInteract: () -> Unit = {},
    onMessage: (String) -> Unit,
    onQueue: () -> Unit,
) {
    val mainState by vm.state.collectAsStateWithLifecycle()
    val similarActive = mainState.infiniteShuffle
    val hasMultiQueue = mainState.queueVersion >= 0 && vm.queueSize > 1
    val canSkipPrev = activeMusic && hasMultiQueue
    val canSkipNext = activeMusic && (hasMultiQueue || similarActive)
    val playBtnShadow by animateDpAsState(
        targetValue = if (!tokens.isDark && !weakened) 10.dp else 0.dp,
        animationSpec = tween(320),
        label = "playBtnShadow",
    )
    val playBtnBgColor by animateColorAsState(
        targetValue = when {
            weakened -> tokens.pillBg
            wantsPlay -> tokens.playBtnActiveBg
            else -> tokens.playBtnBg
        },
        animationSpec = tween(320),
        label = "playBtnBgColor",
    )
    val playBtnBorderAlpha by animateFloatAsState(
        targetValue = if (weakened) 0.35f else 1f,
        animationSpec = tween(320),
        label = "playBtnBorderAlpha",
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
    ) {
        SimilarRecommendButton(
            active = similarActive,
            recommending = mainState.similarRecommending,
            accent = accent,
            tokens = tokens,
            onClick = {
                onInteract()
                if (!activeMusic) {
                    onIdlePlay?.invoke()
                    val on = vm.toggleSimilarRecommend(forceRefreshCurrent = true)
                    if (on) onMessage("已开启相似推荐 · 正在无限推荐相似曲目")
                } else {
                    val on = vm.toggleSimilarRecommend()
                    onMessage(if (on) "已开启相似推荐 · 正在无限推荐相似曲目" else "已关闭相似推荐")
                }
            },
            onLongClick = {
                onInteract()
                if (!activeMusic) {
                    onIdlePlay?.invoke()
                }
                vm.toggleSimilarRecommend(forceRefreshCurrent = true)
                onMessage("已按当前歌曲刷新相似推荐曲目")
            },
        )
        IconButton(
            onClick = {
                onInteract()
                if (!activeMusic) onIdlePlay?.invoke()
                else if (canSkipPrev) vm.skipInQueue(false, restartFirst = true)
                else player.seekTo(0)
            },
            modifier = Modifier.tvFocusRing(CircleShape, color = tokens.focusRing),
        ) {
            Icon(AppIcons.SkipPrevious, "上一首", tint = tokens.inkPrimary.copy(alpha = 0.92f), modifier = Modifier.size(34.dp))
        }
        // 去厚重灰框：0.5dp 顶部亮到底部暗的极细高光折射液态玻璃圆钮（沉浸歌词弱化态收敛白底与阴影）
        Box(
            modifier = Modifier
                .size(64.dp)
                .let {
                    if (playBtnShadow > 0.2.dp) {
                        it.shadow(playBtnShadow, CircleShape, ambientColor = tokens.miniBarShadowAmbient, spotColor = tokens.miniBarShadowSpot)
                    } else it
                }
                .tvFocusRing(CircleShape, color = tokens.focusRing)
                .clip(CircleShape)
                .background(playBtnBgColor)
                .border(
                    width = 0.5.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            tokens.borderTop.copy(alpha = tokens.borderTop.alpha * playBtnBorderAlpha),
                            tokens.borderMid.copy(alpha = tokens.borderMid.alpha * playBtnBorderAlpha),
                            tokens.borderBottom.copy(alpha = tokens.borderBottom.alpha * playBtnBorderAlpha),
                        ),
                    ),
                    shape = CircleShape,
                )
                .clickable { onInteract(); if (activeMusic) vm.togglePlay() else onIdlePlay?.invoke() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (wantsPlay) AppIcons.Pause else AppIcons.PlayArrow,
                if (wantsPlay) "暂停" else "播放",
                tint = tokens.inkPrimary,
                modifier = Modifier.size(36.dp),
            )
        }
        IconButton(
            onClick = { onInteract(); if (activeMusic) vm.skipInQueue(true) else onIdlePlay?.invoke() },
            enabled = canSkipNext || (!activeMusic && onIdlePlay != null),
            modifier = Modifier.tvFocusRing(CircleShape, color = tokens.focusRing),
        ) {
            Icon(
                AppIcons.SkipNext,
                "下一首",
                tint = if (canSkipNext || (!activeMusic && onIdlePlay != null)) tokens.inkPrimary.copy(alpha = 0.92f) else tokens.inkMuted,
                modifier = Modifier.size(34.dp),
            )
        }
        IconButton(
            onClick = { onInteract(); onQueue() },
            enabled = (activeMusic && vm.queueSize > 0) || !activeMusic,
            modifier = Modifier.tvFocusRing(CircleShape, color = tokens.focusRing),
        ) {
            Icon(AppIcons.QueueMusic, "播放列表", tint = tokens.inkSecondary, modifier = Modifier.size(25.dp))
        }
    }
}

// ---------------- 歌词（左对齐 + 渐进景深模糊 + 弹簧滚动） ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricsPage(
    vm: MusicViewModel,
    music: MusicState,
    lyrics: Lyrics?,
    translations: List<String?>?,
    positionMs: Long,
    durationMs: Long,
    loopA: Long?,
    loopB: Long?,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    adjusting: Boolean,
    onAdjustingChange: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onBlankTap: () -> Unit,
    onInteract: () -> Unit = {},
    onAction: (MusicAction) -> Unit,
    onMessage: (String) -> Unit,
    activeMusic: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    // 记录正在设置循环的起始歌词行下标（清空循环或完成设置后重置）
    var pendingLoopStartIndex by remember(lyrics) { mutableStateOf<Int?>(null) }
    var activeLoopEndIndex by remember(lyrics) { mutableStateOf<Int?>(null) }
    LaunchedEffect(loopA, loopB) {
        if (loopA == null) {
            pendingLoopStartIndex = null
            activeLoopEndIndex = null
        }
    }

    val handleLyricLongPress: (Int) -> Unit = { lineIdx ->
        val lyr = lyrics
        val startMs = lyr?.lineStartMs(lineIdx)
        val endMs = lyr?.lineEndMs(lineIdx, durationMs)
        if (lyr != null && startMs != null && endMs != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            if (loopA == null || loopB != null) {
                pendingLoopStartIndex = lineIdx
                activeLoopEndIndex = null
                vm.setAbLoopStart(startMs)
                onMessage("已设循环起点 ${formatClock(startMs)}，长按歌词设终点")
            } else {
                val anchorIdx = pendingLoopStartIndex ?: lyr.indexAt(loopA).takeIf { it >= 0 } ?: lineIdx
                val firstIdx = minOf(anchorIdx, lineIdx)
                val lastIdx = maxOf(anchorIdx, lineIdx)
                val finalStart = lyr.lineStartMs(firstIdx) ?: startMs
                val finalEnd = lyr.lineEndMs(lastIdx, durationMs) ?: endMs
                pendingLoopStartIndex = firstIdx
                activeLoopEndIndex = lastIdx
                vm.setAbLoopRange(finalStart, finalEnd)
                if (positionMs < finalStart || positionMs >= finalEnd) {
                    onSeek(finalStart)
                }
                onMessage("已开启区间循环 ${formatClock(finalStart)} - ${formatClock(finalEnd)}")
            }
        }
    }

    val tv = LocalTv.current
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .let { if (tv) it else it.clickable(remember { MutableInteractionSource() }, indication = null) { onBlankTap() } },
        ) {
            when {
                !activeMusic -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("开始播放音乐后自动加载同步歌词", color = tokens.inkSecondary, fontSize = 16.sp)
                }
                lyrics == null -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(music.lyricsStatus?.takeIf { it.startsWith("正在") } ?: "暂无歌词", color = tokens.inkSecondary, fontSize = 17.sp)
                    TextButton(onClick = { onAction(MusicAction.SEARCH_LYRICS) }) { Text("搜索歌词", color = accent) }
                }
                !lyrics.synced -> Column(
                    Modifier.fillMaxSize()
                        .verticalEdgeFade(topFade = 36.dp, bottomFade = 36.dp)
                        .verticalScroll(rememberScrollState())
                        .clickable(remember { MutableInteractionSource() }, indication = null) { onBlankTap() }
                        .padding(horizontal = 28.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.Start,
                ) {
                    lyrics.lines.forEachIndexed { i, l ->
                        Text(l.text, color = tokens.inkPrimary.copy(alpha = 0.88f), fontSize = 19.sp, lineHeight = 30.sp, textAlign = TextAlign.Start)
                        translations?.getOrNull(i)?.let {
                            Text(it, color = tokens.inkSecondary, fontSize = 14.5.sp, textAlign = TextAlign.Start, modifier = Modifier.padding(bottom = 8.dp))
                        }
                    }
                }
                else -> SyncedLyrics(
                    lyrics = lyrics,
                    translations = translations,
                    positionMs = positionMs,
                    loopA = loopA,
                    loopB = loopB,
                    loopStartIndex = pendingLoopStartIndex,
                    loopEndIndex = activeLoopEndIndex,
                    accent = accent,
                    tokens = tokens,
                    onSeek = onSeek,
                    onBlankTap = onBlankTap,
                    onLongPressLine = handleLyricLongPress,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // 循环播放状态条：仅设置 A-B 循环时显示
        if (activeMusic && loopA != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Repeat, null, tint = accent, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (loopB != null) {
                            "区间循环 ${formatClock(loopA)} - ${formatClock(loopB)}"
                        } else {
                            "起点 ${formatClock(loopA)} · 长按设终点"
                        },
                        color = tokens.inkPrimary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (loopB == null && lyrics != null && pendingLoopStartIndex != null) {
                    Pill("循环本句", tokens) {
                        val idx = pendingLoopStartIndex ?: return@Pill
                        handleLyricLongPress(idx)
                    }
                }
                Pill("关闭", tokens) {
                    vm.clearAbLoop()
                    onMessage("已关闭区间循环")
                }
            }
        }
        if (adjusting && lyrics?.synced == true && music.lyrics != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill("提前 0.5 秒", tokens) { onInteract(); vm.music.shiftLyrics(-500) }
                Spacer(Modifier.width(10.dp))
                Pill("延后 0.5 秒", tokens) { onInteract(); vm.music.shiftLyrics(500) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onInteract(); onAdjustingChange(false) }) { Text("完成", color = accent) }
            }
        }
    }
}

@Composable
private fun Pill(text: String, tokens: PlayerSurfaceTokens, onClick: () -> Unit) = Text(
    text, color = tokens.inkPrimary.copy(alpha = 0.90f), fontSize = 12.5.sp,
    modifier = Modifier
        .clip(RoundedCornerShape(50))
        .background(tokens.pillBg)
        .clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 6.dp),
)

@Composable
private fun MenuRow(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(text, fontSize = 17.sp, modifier = Modifier.widthIn(min = 150.dp)) },
    trailingIcon = { Icon(icon, null) },
    enabled = enabled, onClick = onClick,
    colors = LocalPopupColors.current.let {
        MenuDefaults.itemColors(
            textColor = it.textPrimary, trailingIconColor = it.textPrimary,
            disabledTextColor = it.disabled, disabledTrailingIconColor = it.disabled,
        )
    },
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SyncedLyrics(
    lyrics: Lyrics,
    translations: List<String?>?,
    positionMs: Long,
    loopA: Long?,
    loopB: Long?,
    loopStartIndex: Int?,
    loopEndIndex: Int?,
    accent: Color,
    tokens: PlayerSurfaceTokens,
    onSeek: (Long) -> Unit,
    onBlankTap: () -> Unit,
    onLongPressLine: (Int) -> Unit,
    modifier: Modifier,
) {
    val index = lyrics.indexAt(positionMs)
    val listState = rememberLazyListState()
    // 手动滑动后 4 秒内暂停自动滚并临时取消景深模糊，方便用户清晰阅读挑选跳转
    var touchedAt by remember { mutableLongStateOf(0L) }
    var userBrowsing by remember { mutableStateOf(false) }
    val dragging = listState.isScrollInProgress
    LaunchedEffect(dragging) {
        if (dragging) {
            touchedAt = System.currentTimeMillis()
            userBrowsing = true
        } else if (userBrowsing) {
            delay(4_000)
            if (System.currentTimeMillis() - touchedAt >= 3_900) {
                userBrowsing = false
            }
        }
    }
    var viewportPx by remember { mutableIntStateOf(0) }
    val hasViewport = viewportPx > 0
    val anchorRatio = 0.34f
    val density = LocalDensity.current
    val currentOnBlankTap by rememberUpdatedState(onBlankTap)

    // 弹簧阻尼滚动动画：目标项可见时以物理 Spring 平滑牵引，远距跳转时再回退 animateScrollToItem
    LaunchedEffect(index, lyrics, hasViewport) {
        if (!hasViewport) return@LaunchedEffect
        val wait = 4_000 - (System.currentTimeMillis() - touchedAt)
        if (wait > 0) delay(wait)
        val targetItemIdx = index.coerceAtLeast(0) + 1
        val desiredTopOffset = (viewportPx * anchorRatio).roundToInt()
        val visibleTarget = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetItemIdx }
        if (visibleTarget != null) {
            val delta = (visibleTarget.offset - desiredTopOffset).toFloat()
            if (abs(delta) > 2f) {
                listState.animateScrollBy(
                    value = delta,
                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 175f),
                )
            }
        } else {
            listState.animateScrollToItem(targetItemIdx, -desiredTopOffset)
        }
    }

    val tv = LocalTv.current
    val supportsHardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    LazyColumn(
        modifier
            .onSizeChanged { viewportPx = it.height }
            .pointerInput(Unit) { detectTapGestures { currentOnBlankTap() } }
            .verticalEdgeFade(topFade = 36.dp, bottomFade = 36.dp),
        state = listState,
    ) {
        item {
            Spacer(
                Modifier.fillMaxWidth()
                    .height(with(density) { (viewportPx * anchorRatio).toDp() })
                    .let { if (tv) it else it.clickable(remember { MutableInteractionSource() }, indication = null) { onBlankTap() } },
            )
        }
        itemsIndexed(lyrics.lines) { i, line ->
            val active = i == index
            val dist = if (index < 0) i else abs(i - index)
            val hasLyricText = line.text.isNotBlank() && line.timeMs != null
            val lineT = line.timeMs
            val isLoopStart = (loopStartIndex != null && i == loopStartIndex && loopA != null) ||
                (loopStartIndex == null && loopA != null && lineT != null && lineT == loopA)
            val isLoopEnd = loopB != null && (
                (loopEndIndex != null && i == loopEndIndex) ||
                    (loopEndIndex == null && lineT != null && lineT < loopB && (lyrics.lineEndMs(i) ?: Long.MAX_VALUE) >= loopB)
                )
            val inLoopRange = loopA != null && loopB != null && lineT != null && lineT >= loopA && lineT < loopB
            val highlightBg = when {
                isLoopStart || isLoopEnd -> accent.copy(alpha = 0.22f)
                inLoopRange -> accent.copy(alpha = 0.10f)
                else -> Color.Transparent
            }

            // 渐进式景深模糊（1dp -> 3.5dp）与阶梯透明度衰减
            val targetBlur = when {
                userBrowsing || active || isLoopStart || isLoopEnd -> 0.dp
                dist == 1 -> 1.dp
                dist == 2 -> 2.dp
                else -> 3.5.dp
            }
            val targetAlpha = when {
                active -> 1f
                isLoopStart || isLoopEnd || inLoopRange -> 0.88f
                userBrowsing -> 0.72f
                dist == 1 -> 0.56f
                dist == 2 -> 0.36f
                else -> 0.22f
            }
            val animatedBlur by animateDpAsState(targetBlur, tween(340), label = "lyricBlur")
            val animatedAlpha by animateFloatAsState(targetAlpha, tween(340), label = "lyricAlpha")
            val animatedScale by animateFloatAsState(
                targetValue = if (active) 1f else 0.96f,
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 260f),
                label = "lyricScale",
            )

            // 整行空白区域点击切回封面视图；点击实际歌词文字跳转播放，长按设置 A-B 循环
            Box(
                Modifier.fillMaxWidth()
                    .let { if (tv) it else it.clickable(remember { MutableInteractionSource() }, indication = null) { onBlankTap() } }
                    .padding(horizontal = 24.dp, vertical = 7.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val textMod = Modifier
                    .wrapContentWidth()
                    .graphicsLayer {
                        alpha = animatedAlpha
                        scaleX = animatedScale
                        scaleY = animatedScale
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                    }
                    .let {
                        if (supportsHardwareBlur && animatedBlur > 0.1.dp) {
                            it.blur(animatedBlur, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                        } else it
                    }
                    .let {
                        if (hasLyricText) {
                            it.tvFocusRing(RoundedCornerShape(10.dp), color = tokens.focusRing)
                                .clip(RoundedCornerShape(10.dp))
                                .background(highlightBg)
                                .combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { line.timeMs?.let(onSeek) },
                                    onLongClick = { onLongPressLine(i) },
                                )
                                .padding(horizontal = 4.dp, vertical = 3.dp)
                        } else {
                            it.padding(horizontal = 4.dp, vertical = 3.dp)
                        }
                    }
                Column(textMod, horizontalAlignment = Alignment.Start) {
                    if (isLoopStart || isLoopEnd) {
                        val badge = when {
                            isLoopStart && isLoopEnd -> "循环起止"
                            isLoopStart -> "循环起点"
                            else -> "循环终点"
                        }
                        Text(
                            badge,
                            color = accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                    Text(
                        text = line.text.ifEmpty { "♪" },
                        style = TextStyle(
                            color = tokens.inkPrimary,
                            fontSize = if (active) 26.sp else 20.sp,
                            fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
                            lineHeight = if (active) 34.sp else 28.sp,
                            letterSpacing = if (active) (-0.2).sp else 0.sp,
                            shadow = if (active) Shadow(
                                color = tokens.lyricGlowColor,
                                offset = Offset.Zero,
                                blurRadius = if (tokens.isDark) 20f else 12f,
                            ) else null,
                        ),
                        textAlign = TextAlign.Start,
                    )
                    translations?.getOrNull(i)?.let {
                        Text(
                            it,
                            color = tokens.inkSecondary.copy(alpha = if (active) 0.90f else 0.72f),
                            fontSize = if (active) 15.5.sp else 13.5.sp,
                            lineHeight = 21.sp,
                            textAlign = TextAlign.Start,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        item {
            Spacer(
                Modifier.fillMaxWidth()
                    .height(with(density) { (viewportPx * 0.58f).toDp() })
                    .let { if (tv) it else it.clickable(remember { MutableInteractionSource() }, indication = null) { onBlankTap() } },
            )
        }
    }
}

// ---------------- 播放列表 ----------------

@Composable
private fun QueueSheet(vm: MusicViewModel, player: Player, current: MediaEntry?, onMessage: (String) -> Unit) {
    val mainState by vm.state.collectAsStateWithLifecycle()
    val entries = remember(mainState.queueVersion, current?.uri) { vm.queueEntries }
    val currentIndex = entries.indexOfFirst { it.uri == current?.uri }
    val (mode, next) = rememberPlayMode(vm, player)
    val modeTint = if (mode == PlayMode.INFINITE) Orange else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("播放列表", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("(${entries.size})", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp, modifier = Modifier.padding(start = 2.dp))
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.clip(RoundedCornerShape(50)).clickable { onMessage(next().toastLabel) }.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(mode.icon, null, tint = modeTint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Text(mode.label, color = modeTint, fontSize = 15.sp)
        }
    }
    val c = LocalPopupColors.current
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
    // 歌曲放在一块浅灰卡片里；正在播放的那首除了文字变色，整行也有底色
    LazyColumn(
        Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.65f).dp)
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            .liquidGlass(shape = RoundedCornerShape(14.dp), style = GlassStyle.Card, tint = c.card, enableBackdrop = false),
        state = listState, contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        itemsIndexed(entries, key = { i, e -> "$i:${e.uri}" }) { i, e ->
            val active = i == currentIndex
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (active) c.selectedBg else Color.Transparent)
                    .clickable { vm.playQueueIndex(i) }.padding(start = 14.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (active) {
                    Icon(AppIcons.Equalizer, "正在播放", tint = c.selectedText, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    e.displayTitle, color = if (active) c.selectedText else c.textPrimary, fontSize = 17.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                )
                if (entries.size > 1) IconButton(onClick = { vm.removeQueueIndex(i) }) {
                    Icon(AppIcons.Close, "从播放列表移除", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---------------- 「⋮」菜单 ----------------

@Composable
private fun ActionSheet(
    tags: com.voxmusic.app.music.TrackTags,
    cover: android.graphics.Bitmap?,
    current: MediaEntry?,
    activeMusic: Boolean,
    liked: Boolean,
    onLike: () -> Unit,
    onAction: (MusicAction) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .liquidGlass(shape = RoundedCornerShape(14.dp), style = GlassStyle.Card, tint = LocalPopupColors.current.card, enableBackdrop = false)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)).background(LocalPopupColors.current.button), contentAlignment = Alignment.Center) {
                cover?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    ?: Icon(AppIcons.MusicNote, null, tint = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(tags.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(tags.artist, tags.album).joinToString(" - ").ifEmpty { current?.folder.orEmpty() },
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (activeMusic) {
                IconButton(onClick = onLike) {
                    Icon(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder, if (liked) "取消喜欢" else "喜欢", tint = if (liked) Color(0xFFFF5A6E) else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        if (activeMusic) {
            ActionGroup(
                listOf(
                    Triple(MusicAction.ADD_TO_PLAYLIST, AppIcons.PlaylistAdd, "加入歌单"),
                    Triple(MusicAction.SLEEP, AppIcons.Timer, "定时停止"),
                    Triple(MusicAction.SPEED, AppIcons.Speed, "播放速度"),
                    Triple(MusicAction.INFO, AppIcons.Info, "歌曲信息"),
                ),
                onAction,
            )
            ActionGroup(
                listOf(
                    Triple(MusicAction.SEARCH_LYRICS, AppIcons.Search, "搜索歌词"),
                    Triple(MusicAction.IMPORT_LYRICS, AppIcons.File, "导入歌词"),
                    Triple(MusicAction.SEARCH_COVER, AppIcons.Image, "更换封面"),
                    Triple(MusicAction.EDIT_INFO, AppIcons.Edit, "编辑信息"),
                ),
                onAction,
            )
            ActionGroup(
                listOf(
                    Triple(MusicAction.SETTINGS, AppIcons.Settings, "音源设置"),
                ),
                onAction,
            )
        } else {
            ActionGroup(
                listOf(
                    Triple(MusicAction.SLEEP, AppIcons.Timer, "定时停止"),
                    Triple(MusicAction.SPEED, AppIcons.Speed, "播放速度"),
                    Triple(MusicAction.SETTINGS, AppIcons.Settings, "音源设置"),
                ),
                onAction,
            )
        }
    }
}

@Composable
private fun ActionGroup(items: List<Triple<MusicAction, ImageVector, String>>, onAction: (MusicAction) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp)
            .liquidGlass(shape = RoundedCornerShape(14.dp), style = GlassStyle.Card, tint = LocalPopupColors.current.card, enableBackdrop = false)
            .padding(vertical = 12.dp),
    ) {
        items.forEach { (action, icon, label) ->
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onAction(action) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 亮色是浅灰按钮，暗色是中灰按钮
                Box(Modifier.size(50.dp).clip(CircleShape).background(LocalPopupColors.current.button), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
                }
                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        // 不满四个时留空，图标和上面一行对齐
        repeat(4 - items.size) { Spacer(Modifier.weight(1f)) }
    }
}

/**
 * 搜索歌词或封面：可以改歌名、歌手再搜；点一条结果使用。
 * covers 为 true 时只列有封面的结果。
 */
@Composable
fun MusicSearchDialog(
    covers: Boolean,
    initialTitle: String,
    initialArtist: String,
    search: suspend (String, String) -> List<SongCandidate>,
    onPick: suspend (SongCandidate) -> Boolean,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf(initialTitle) }
    var artist by remember { mutableStateOf(initialArtist) }
    var results by remember { mutableStateOf<List<SongCandidate>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val run = {
        scope.launch {
            busy = true
            message = null
            results = search(title.trim(), artist.trim())
            busy = false
            if (results.isNullOrEmpty()) message = "没有找到，试试只填歌名，或换个写法"
        }
    }
    LaunchedEffect(Unit) { if (title.isNotBlank()) run() }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (covers) "更换封面" else "搜索歌词") },
        text = {
            Column {
                OutlinedTextField(title, { title = it }, label = { Text("歌名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("歌手（可不填）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                when {
                    busy -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Orange) }
                    message != null -> Text(message!!, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        itemsIndexed(results.orEmpty()) { _, c ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        busy = true
                                        val ok = onPick(c)
                                        busy = false
                                        if (ok) onDismiss() else message = if (covers) "封面下载失败" else "这条没有可用的歌词，换一条试试"
                                    }
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (covers) {
                                    NetImage(c.coverUrl, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), maxSize = 200, fallback = AppIcons.MusicNote)
                                    Spacer(Modifier.size(12.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(c.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            c.artist.ifEmpty { null }, c.album.ifEmpty { null },
                                            c.durationMs.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60000, it / 1000 % 60) },
                                        ).joinToString(" · "),
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    c.source + if (!covers && c.source == com.voxmusic.app.music.MusicLookup.LRCLIB) (if (c.synced) "\n滚动" else "\n纯文本") else "",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { run() }, enabled = !busy && title.isNotBlank()) { Text("搜索") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/**
 * 编辑歌曲信息：改歌名、歌手、专辑，或者「在线匹配」从搜索结果里挑一条自动填好（可顺便换封面）。
 * 改动只存在译幕里，不改音乐文件。
 */
@Composable
fun SongInfoDialog(
    music: MusicState,
    search: suspend (String, String) -> List<SongCandidate>,
    onSave: suspend (title: String, artist: String, album: String, coverFrom: SongCandidate?) -> Unit,
    onReset: suspend () -> Unit,
    onDismiss: () -> Unit,
) {
    val tags = music.tags ?: return
    var title by remember { mutableStateOf(tags.title) }
    var artist by remember { mutableStateOf(tags.artist.orEmpty()) }
    var album by remember { mutableStateOf(tags.album.orEmpty()) }
    var results by remember { mutableStateOf<List<SongCandidate>?>(null) }
    var picked by remember { mutableStateOf<SongCandidate?>(null) }
    var useCover by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑歌曲信息") },
        text = {
            Column {
                OutlinedTextField(title, { title = it }, label = { Text("歌名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("歌手") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(album, { album = it }, label = { Text("专辑") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (picked?.coverUrl != null) {
                    Row(
                        Modifier.fillMaxWidth().clickable { useCover = !useCover }.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(useCover, { useCover = it })
                        Text("同时使用这首的封面", fontSize = 14.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !busy && title.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                message = null
                                results = search(title.trim(), artist.trim())
                                busy = false
                                if (results.isNullOrEmpty()) message = "没有找到，试试只填歌名，或换个写法"
                            }
                        },
                    ) { Text("在线匹配") }
                    Text("按上面的歌名、歌手搜索，点一条自动填好", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    busy -> Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Orange) }
                    message != null -> Text(message!!, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    results != null -> LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        itemsIndexed(results.orEmpty()) { _, c ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .background(if (c == picked) Color(0x33F28C00) else Color.Transparent)
                                    .clickable {
                                        picked = c
                                        title = c.title
                                        artist = c.artist
                                        if (c.album.isNotBlank()) album = c.album
                                    }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                NetImage(c.coverUrl, Modifier.size(44.dp).clip(RoundedCornerShape(4.dp)), maxSize = 160, fallback = AppIcons.MusicNote)
                                Spacer(Modifier.size(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(
                                            c.artist.ifEmpty { null }, c.album.ifEmpty { null },
                                            c.durationMs.takeIf { it > 0 }?.let { "%d:%02d".format(it / 60000, it / 1000 % 60) },
                                        ).joinToString(" · "),
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(c.source, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Text(
                    "只修改 VoxMusic 内显示的信息（以及用于匹配歌词、封面）",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank(), onClick = {
                scope.launch {
                    busy = true
                    onSave(title, artist, album, picked?.takeIf { useCover })
                    busy = false
                    onDismiss()
                }
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (music.edited) TextButton(onClick = { scope.launch { onReset(); onDismiss() } }) { Text("恢复文件里的") }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}


internal fun formatClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0L)) / 1000L
    val h = total / 3600L
    val m = (total / 60L) % 60L
    val s = total % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
