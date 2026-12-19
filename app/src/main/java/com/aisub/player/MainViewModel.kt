package com.aisub.player

import android.app.Application
import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import com.aisub.player.live.LiveAnchors
import com.aisub.player.live.LiveCaptions
import com.aisub.player.live.LiveClock
import com.aisub.player.live.LiveKey
import com.aisub.player.live.LiveTimeline
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.aisub.player.media.withAiff
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import com.aisub.player.media.AppStore
import com.aisub.player.media.MediaEntry
import com.aisub.player.media.DolbyAwareRenderersFactory
import com.aisub.player.media.DolbyVisionHelper
import com.aisub.player.media.LegacyDolbyExoBridge
import com.aisub.player.media.LegacyExoShaderMode
import com.aisub.player.media.withLegacyDolbyExoSupport
import com.aisub.player.media.MediaProxy
import com.aisub.player.media.MpvPlayer
import com.aisub.player.media.VideoQueueResolver
import com.aisub.player.media.VlcPlayer
import com.aisub.player.music.toMusicMediaEntry
import com.aisub.player.remote.AuthRegistry
import com.aisub.player.remote.Endpoints
import com.aisub.player.remote.clientFor
import com.aisub.player.remote.cloud.CloudRegistry
import com.aisub.player.remote.cloud.MediaBrowser
import com.aisub.player.remote.cloud.ServerProgress
import com.aisub.player.asr.AudioDecoder
import com.aisub.player.asr.LocalModel
import com.aisub.player.asr.ModelCatalog
import com.aisub.player.asr.ModelManager
import com.aisub.player.asr.RangeSet
import com.aisub.player.asr.SpeechEngine
import com.aisub.player.asr.Transcriber
import com.aisub.player.subtitle.Cue
import com.aisub.player.download.Downloaders
import com.aisub.player.download.LinkDownloader
import com.aisub.player.download.LinkProgress
import com.aisub.player.download.LinkStage
import com.aisub.player.download.PlatformSubtitles
import com.aisub.player.media.MediaLibrary
import com.aisub.player.subtitle.EmbeddedSubtitles
import com.aisub.player.subtitle.SidecarSrt
import com.aisub.player.subtitle.SrtMode
import com.aisub.player.subtitle.SubtitleParser
import com.aisub.player.subtitle.SubtitleStore
import com.aisub.player.subtitle.OnlineSubtitle
import com.aisub.player.subtitle.OnlineSubtitleSource
import com.aisub.player.subtitle.OnlineSubtitles
import com.aisub.player.subtitle.decodeText
import com.aisub.player.subtitle.writeSrt
import com.aisub.player.translate.ChineseScript
import com.aisub.player.translate.LanguageCheck
import com.aisub.player.translate.Translator
import com.aisub.player.subtitle.Role
import com.aisub.player.tts.AzureTts
import com.aisub.player.tts.RoleDetector
import com.aisub.player.tts.SystemTts
import com.aisub.player.tts.TtsEngine
import com.aisub.player.tts.TtsEngineType
import com.aisub.player.tts.TtsReader
import com.aisub.player.tts.TtsSnapshot
import com.aisub.player.tts.TtsVoice
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UiState(
    val current: MediaEntry? = null,
    val videoUri: Uri? = null,
    val cues: List<Cue> = emptyList(),
    val transcribing: Boolean = false,
    val translating: Boolean = false,
    val status: String = "",
    /** 0..1；-1 表示进度不确定；null 表示不显示进度条 */
    val progress: Float? = null,
    val error: String? = null,
    /** 最近失败的任务，用于在播放页显示"失败，点击重试" */
    val failedTask: Task? = null,
    /** 字幕延迟（毫秒，正数表示字幕推后出现） */
    val subtitleDelayMs: Long = 0,
    /** 睡眠计时器结束时间（System.currentTimeMillis），-1 表示本集结束，null 表示未开启 */
    val sleepAt: Long? = null,
    /** A-B 循环的 A、B 点（毫秒） */
    val loopA: Long? = null,
    val loopB: Long? = null,
    /** 播放失败的原因；null 表示正常 */
    val playbackError: String? = null,
    val settings: AppSettings = AppSettings(),
    /** 当前视频识别出的角色（朗读时按角色分配语音） */
    val roles: List<Role> = emptyList(),
    /** 正在识别角色时的进度说明；null 表示没在识别 */
    val roleStatus: String? = null,
    /** 正在读取视频自带的字幕轨 */
    val extractingEmbedded: Boolean = false,
    /** 读出的字幕轨（多条时让用户选），null 表示还没读 */
    val embeddedTracks: List<EmbeddedSubtitles.Track>? = null,
    /** 有多条字幕轨，等用户选择 */
    val choosingEmbedded: Boolean = false,
    /** 下载版：正在从分享的链接下载的任务 */
    val linkTask: LinkTask? = null,
    /** 在播放页给当前视频单独选的语音语言；null 表示用设置里的默认语言 */
    val videoAsrLanguage: String? = null,
    /** 有声音但画面出不来时的说明（多半是手机解不了这种格式）；null 表示正常 */
    val videoProblem: String? = null,
    /** 正在播放服务器转码后的流 */
    val transcoding: Boolean = false,
    /** 直播实时字幕用的时钟（见 [LiveClock]）；null 表示没开，字幕按播放位置显示 */
    val liveClock: LiveClock? = null,
    /** 这次识别用的是流式识别（直播、远程视频，见设置里的开关） */
    val streamingAsr: Boolean = false,
    /** 这个视频的字幕用的识别服务和模型（显示在播放页顶部），如「识别：阿里 Fun-ASR · fun-asr-flash」；null 表示没识别过 */
    val asrInfo: String? = null,
    /** 用的翻译服务和模型，如「翻译：DeepSeek · deepseek-chat」 */
    val translateInfo: String? = null,
    /** 直播实时字幕一直出不来时的说明（显示在字幕的位置）；正常时为 null */
    val liveHint: String? = null,
    /** 正在边播边翻译直播自带的隐藏式字幕（见 [MainViewModel.startLiveCaptions]）；这时画面上不再原样显示自带字幕 */
    val liveCaptions: Boolean = false,
    /** 是否存在当前视频的原有字幕备份（用于识别或翻译后一键恢复） */
    val hasOriginalSubtitleBackup: Boolean = false,
    /** 当前视频/直播实际生效的内核选项（AUTO / MEDIA3 / MPV / VLC） */
    val selectedKernel: PlayerKernel = PlayerKernel.AUTO,
    /** 是否开启音乐「无限相似推荐」模式（点击相似推荐后自动无限续播当前歌曲的相似曲目） */
    val infiniteShuffle: Boolean = false,
    val similarRecommending: Boolean = false,
    /** 播放模式与播放队列变更代次（驱动播放页控制栏与队列抽屉实时同步刷新） */
    val playModeVersion: Int = 0,
    val queueVersion: Int = 0,
) {
    /** 当前视频识别时用的设置：语音语言换成这个视频单独选的 */
    val asrSettings: AppSettings get() = videoAsrLanguage?.let { settings.copy(asrLanguage = it) } ?: settings

    /** 按到达顺序显示的直播实时字幕（VLC 等）没有未来的句子可提前取，负延迟会导致刚识别出的句子立即过期不显示 */
    val effectiveSubtitleDelayMs: Long get() = if (liveClock is LiveClock.Arrival) subtitleDelayMs.coerceAtLeast(0L) else subtitleDelayMs
}

/** 链接下载任务的状态。done 时界面跳到播放页。 */
data class LinkTask(
    val url: String,
    val title: String? = null,
    val progress: LinkProgress = LinkProgress(LinkStage.INFO, null),
    val error: String? = null,
    val done: Boolean = false,
)

enum class Task { TRANSCRIBE, TRANSLATE }

@OptIn(UnstableApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {

    /** 视频自带 ASS / SSA 字幕的 libass 渲染；播放页创建画面时把它的图层加到字幕视图上 */
    val assHandler = AssHandler(AssRenderType.OVERLAY_OPEN_GL)

    /** 用户在播放页对某个视频/频道手动指定的内核（优先级高于自动切核，防止手动切回默认内核后又被自动切走） */
    private val manualEntryKernel = HashMap<String, PlayerKernel>()

    /** 当前条目是否由杜比视界色彩保护自动切入 MPV 内核 */
    @Volatile
    var isCurrentDolbyShunted: Boolean = false
        private set

    @Volatile
    private var pendingExoUri: String? = null

    private fun isExplicitMedia3Locked(uri: String? = pendingExoUri ?: _state.value.current?.uri): Boolean {
        val chosen = uri?.let { manualEntryKernel[it] } ?: _state.value.settings.preferredKernel
        return chosen == PlayerKernel.MEDIA3
    }

    private fun isManualExoLockedForCurrent(): Boolean {
        return isExplicitMedia3Locked() || !_state.value.settings.autoDolbyMpv
    }

    /** 默认播放内核 */
    val exoPlayer: ExoPlayer = run {
        val assParsers = AssSubtitleParserFactory(assHandler)
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            )
            .withAssMkvSupport(assParsers, assHandler)
            .withAiff()
            .withLegacyDolbyExoSupport(
                context = app,
                decodeModeProvider = { _state.value.settings.decodeMode },
                manualExoLockedProvider = { isManualExoLockedForCurrent() },
            )
        val sources = DefaultMediaSourceFactory(authDataSourceFactory(app), extractors)
        sources.setSubtitleParserFactory(assParsers)
        ExoPlayer.Builder(app)
            .setRenderersFactory(
                renderersFactory(
                    app = app,
                    decodeModeProvider = { _state.value.settings.decodeMode },
                    allowBlockedProfile5DirectRender = { isManualExoLockedForCurrent() },
                ).withAssSupport(assHandler),
            )
            .setMediaSourceFactory(sources)
            // 后台播放需要：来电、别的应用放声音时暂停，拔耳机暂停，锁屏后播放网络文件不断
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also(assHandler::init)
    }

    /** 应用内均衡器，挂在默认内核上 */
    val equalizer = AudioEqualizer(app, exoPlayer)

    /** MPV 内核：杜比视界 Profile 5 / 7 / 8 动态色调映射（libplacebo）与全格式软硬解。用到时才创建。 */
    private var mpvPlayer: MpvPlayer? = null

    /** VLC 内核：ISO 光盘镜像、单连接直播音频分流，或兼容回退。用到时才创建。 */
    private var vlcPlayer: VlcPlayer? = null

    /** Apple Music / Spotify 应用内登录流媒体播放内核（基于后台 Widevine DRM WebView）。用到时才创建。 */
    private var webMusicPlayer: com.aisub.player.media.WebStreamingMusicPlayer? = null
    private var proxyInstance: MediaProxy? = null
    private fun mediaProxy(): MediaProxy =
        proxyInstance ?: MediaProxy(authDataSourceFactory(getApplication(), wrapCloudSingleConn = false)).also { proxyInstance = it }

    private val _player = MutableStateFlow<Player>(exoPlayer)
    /** 当前使用的播放内核，切换时播放页会重新绑定画面 */
    val playerFlow: StateFlow<Player> = _player.asStateFlow()
    val player: Player get() = _player.value
    val activeKernel: PlayerKernel
        get() = when {
            mpvPlayer != null && player === mpvPlayer -> PlayerKernel.MPV
            vlcPlayer != null && player === vlcPlayer -> PlayerKernel.VLC
            else -> PlayerKernel.MEDIA3
        }
    val usingMpv: Boolean get() = activeKernel == PlayerKernel.MPV
    val usingVlc: Boolean get() = activeKernel == PlayerKernel.VLC
    val usingExternalKernel: Boolean get() = player !== exoPlayer
    val mpvPipelineLabel: String? get() = mpvPlayer?.takeIf { usingMpv }?.pipelineSummary
    val exoDolbyPipelineLabel: String?
        get() = LegacyDolbyExoBridge.shaderModeFlow.value
            .takeIf { !usingExternalKernel && it != LegacyExoShaderMode.OFF }
            ?.summaryLabel
    val mpvVideoCodecLabel: String? get() = mpvPlayer?.takeIf { usingMpv }?.activeVideoCodec
    val mpvAudioCodecLabel: String? get() = mpvPlayer?.takeIf { usingMpv }?.activeAudioCodec
    val decodeMode: DecodeMode get() = _state.value.settings.decodeMode
    val mpvHwdecPref: Boolean? get() = _state.value.settings.decodeMode.forceHwdecFlag
    val vlcDecodeLabel: String? get() = vlcPlayer?.takeIf { usingVlc }?.decodeSummaryLabel
    val vlcAudioBackendLabel: String? get() = vlcPlayer?.takeIf { usingVlc }?.audioBackendLabel

    /** 全局切换视频软硬解策略（自动 / 硬解 / 软解），立即同步至默认 ExoPlayer、MPV 与 VLC 三大内核并持久化。 */
    fun setDecodeMode(mode: DecodeMode) {
        if (_state.value.settings.decodeMode == mode &&
            mpvPlayer?.userForceHwdec == mode.forceHwdecFlag &&
            vlcPlayer?.userForceHwdec == mode.forceHwdecFlag
        ) return
        updateSettings(_state.value.settings.copy(decodeMode = mode))
    }

    fun setMpvHwdecPreference(forceHwdec: Boolean?) {
        setDecodeMode(DecodeMode.fromForceHwdecFlag(forceHwdec))
    }

    /** 应用没开着时从桌面小组件开始的后台播放：先停掉它，界面打开后接着放（见 [resumeWidgetPlayback]） */
    private var widgetHandover = WidgetPlayback.takeOver()

    /** 媒体会话：通知栏、锁屏、耳机按键控制播放；切换内核时跟着换播放器 */
    private val session: MediaSession = MediaSession.Builder(app, exoPlayer)
        // 同一进程里会话 ID 不能重复：旧界面还没销毁时新界面就建好了（刚退出又马上打开），用默认 ID 会闪退
        .setId(java.util.UUID.randomUUID().toString())
        .setSessionActivity(
            PendingIntent.getActivity(
                // 点通知栏、锁屏的播放控件回到播放页
                app, 0, Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_PLAYER).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()
        .also { PlaybackService.session = it }

    /** 界面打开前小组件在后台放着歌：从同一首、同一位置接着放（进度已记进历史） */
    fun resumeWidgetPlayback() {
        val h = widgetHandover ?: return
        widgetHandover = null
        play(h.queue, h.index)
        if (!h.playing) player.pause()
    }

    /** 开始播放时启动后台播放服务（应用在前台时才能启动），之后由 Media3 管理前台通知 */
    private fun startPlaybackService() {
        val app = getApplication<Application>()
        runCatching { app.startService(Intent(app, PlaybackService::class.java)) }
            .onFailure { android.util.Log.w("Voxtitle", "无法启动后台播放服务", it) }
    }

    /** 退出播放页且不需要后台播放时，停掉媒体会话服务，避免通知栏残留已暂停的视频/直播播放卡片 */
    fun stopPlaybackService() {
        if (PlaybackService.session !== session) return
        val app = getApplication<Application>()
        runCatching { app.stopService(Intent(app, PlaybackService::class.java)) }
    }

    /** 切到后台时是否继续播放：音乐看设置，视频选了「继续播放声音」时继续 */
    fun keepPlayingInBackground(): Boolean {
        val e = _state.value.current ?: return false
        if (!player.playWhenReady) return false
        val s = _state.value.settings
        return if (e.isVideo || e.isLive) s.videoLeaveAction == VideoLeaveAction.AUDIO else s.musicBackground
    }

    // ---- 画面出不来：手机解不了这种格式时提示，并可请服务器转码 ----

    private var sawFirstFrame = false
    private var frameWatch: Job? = null

    /** 视频开始播放后 6 秒还没出第一帧（或解码器明说不支持），就提示 */
    private fun watchFirstFrame() {
        if (usingExternalKernel || sawFirstFrame || frameWatch?.isActive == true) return
        val e = _state.value.current?.takeIf { it.isVideo && !it.isLive } ?: return
        frameWatch = viewModelScope.launch {
            delay(6000)
            // 解码器说不支持时，ExoPlayer 干脆不选视频轨、只放声音，所以看「有视频轨」而不是「选中了视频轨」
            val video = exoPlayer.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            if (sawFirstFrame || video.isEmpty() || _state.value.current?.uri != e.uri || !exoPlayer.isPlaying) return@launch
            // 用户自己选了「作为音频播放」（关掉视频轨）时不提示
            if (C.TRACK_TYPE_VIDEO in exoPlayer.trackSelectionParameters.disabledTrackTypes) return@launch
            val f = exoPlayer.videoFormat ?: video.first().getTrackFormat(0)
            val codec = when (f.sampleMimeType) {
                "video/hevc" -> "HEVC"
                "video/avc" -> "H.264"
                "video/av01" -> "AV1"
                "video/x-vnd.on2.vp9" -> "VP9"
                "video/dolby-vision" -> "杜比视界"
                else -> f.sampleMimeType?.substringAfter('/')?.uppercase()
            }
            // 宽银幕的 4K 是 3840×1606 这样，按宽度算
            val size = if (f.width >= 3800 || f.height >= 2000) "4K" else if (f.height > 0) "${f.height}p" else null
            val desc = listOfNotNull(size, codec).joinToString(" ").ifEmpty { "这个视频" }
            _state.update { it.copy(videoProblem = "这台手机放不了 $desc 的画面，声音照常播放") }
        }
    }

    /** 当前视频来自 Plex / Emby / Jellyfin，可以请服务器转码 */
    val canTranscode: Boolean
        get() = !_state.value.transcoding && _state.value.current?.let { it.uri != transcodeFailedUri && ServerProgress.find(it.uri) != null } == true

    /** 服务器说转不了的视频，不再显示「服务器转码播放」 */
    private var transcodeFailedUri: String? = null

    /** 换成服务器转码的 1080p H.264 流，从当前位置接着放 */
    fun playTranscoded() {
        val e = _state.value.current ?: return
        val p = ServerProgress.find(e.uri) ?: return
        val server = CloudRegistry.serverLookup(p.serverId) ?: return
        val browser = CloudRegistry.client(server) as? MediaBrowser ?: return
        val position = exoPlayer.currentPosition
        val index = exoPlayer.currentMediaItemIndex
        viewModelScope.launch {
            val url = runCatching { withContext(Dispatchers.IO) { browser.transcodeUrl(p.ratingKey) } }.getOrElse {
                transcodeFailedUri = e.uri
                _state.update { s -> s.copy(videoProblem = "画面放不了，而且${it.message}") }
                return@launch
            }
            sawFirstFrame = false
            _state.update { it.copy(videoProblem = null, transcoding = true, playbackError = null) }
            exoPlayer.replaceMediaItem(
                index,
                itemOf(e).buildUpon().setUri(url).setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8).build(),
            )
            exoPlayer.seekTo(index, position)
            exoPlayer.prepare()
            exoPlayer.play()
        }
    }

    fun dismissVideoProblem() = _state.update { it.copy(videoProblem = null) }

    /** 生成字幕前要先下载的本地识别模型（已经下好、或用云端识别时为 null） */
    fun modelToDownload(): LocalModel? {
        val s = _state.value.asrSettings
        if (s.asrEngine != AsrEngine.LOCAL) return null
        return ModelCatalog.byId(s.localModel).takeIf { !models.isReady(it) }
    }

    /** 正在放的是音乐（不是视频、直播） */
    val playingMusic: Boolean get() = _state.value.current?.let { !it.isVideo && !it.isLive } == true

    /** 从播放页返回时音乐是否继续放（跟随「音乐后台播放」设置） */
    fun keepMusicPlayingOutsidePlayer(): Boolean = playingMusic && _state.value.settings.musicBackground

    /** 离开应用时是否自动进入画中画（悬浮窗）：正在播放视频且设置里选了悬浮窗 */
    fun wantsAutoPip(): Boolean {
        val e = _state.value.current ?: return false
        return (e.isVideo || e.isLive) && player.playWhenReady && _state.value.settings.videoLeaveAction == VideoLeaveAction.PIP
    }

    private val settingsRepo = SettingsRepository(app)
    private val store = SubtitleStore(app)
    private val models = ModelManager(app)
    private val library = AppStore(app)

    private val _state = MutableStateFlow(
        UiState(
            settings = settingsRepo.load(),
            infiniteShuffle = app.getSharedPreferences("playback", Context.MODE_PRIVATE).getBoolean("infinite_shuffle", false),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var transcribeJob: Job? = null
    private var translateJob: Job? = null

    /** 按播放位置边看边识别：已经识别过的时间段，以及这个视频是否还只识别了一部分 */
    private val coverage = RangeSet()
    private var coverageActive = false
    private var coverageLimit = UNKNOWN_END
    private var nextCueId = 1

    /** 已识别范围是用哪个引擎、哪种语言识别的（"引擎/语言"）；换了就从头识别。null 表示不知道（重新打开的视频） */
    private var coverageKey: String? = null

    /** 上次点生成字幕时是否要求同时翻译；自动接着识别时沿用 */
    private var lastAlsoTranslate = false

    /** 网盘视频识别到结尾后，盯着播放位置：拖回没识别过的地方就接着识别 */
    private var gapWatch: Job? = null
    private var embeddedGapWatch: Job? = null
    private val embeddedCoveredWindows = mutableListOf<LongRange>()

    /** 这次翻译用的服务和模型；翻出第一批后才显示到播放页 */
    private var pendingTranslateInfo: String? = null

    /** 这次识别同时要翻译：Gemini 识别时顺带翻译，省掉单独翻译的一轮 */
    private var inlineTranslate = false
    private var roleJob: Job? = null
    private var embeddedJob: Job? = null
    private var captionJob: Job? = null
    private var playbackStatsJob: Job? = null
    private var playbackStatsCheckpoint = 0L
    /** 读出的自带字幕轨载入后一定翻译（播放页的「翻译成…字幕」按钮），不看自动翻译设置 */
    private var translateEmbedded = false
    private var streamingEmbeddedTrackId: Int? = null
    private var streamingEmbeddedTranslate = false
    private var embeddedCueListenerPlayer: Player? = null
    private val embeddedCueListener = object : Player.Listener {
        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            if (!streamingEmbeddedTranslate && _state.value.embeddedTracks == null) return
            // 解复用拦截器已拿到精确容器时间戳和结束时间，不再用渲染回调生成 3.5s 近似字幕
            if (EmbeddedSubtitles.demuxedTracks().any { it.cues.isNotEmpty() }) return
            val lines = captionLines(cueGroup.cues)
            if (lines.isEmpty()) return
            val startMs = subtitleTime().coerceAtLeast(0L)
            val cue = SubtitleParser.cueOf(1, startMs, startMs + 3500L, lines)
            if (_state.value.cues.any { it.text == cue.text && kotlin.math.abs(it.startMs - startMs) < 10_000L }) return
            val fallbackTrack = EmbeddedSubtitles.Track(
                id = streamingEmbeddedTrackId ?: 0,
                language = null,
                label = "自带字幕",
                codec = null,
                imageBased = false,
                cues = listOf(cue),
            )
            applyProgressiveEmbeddedTrack(fallbackTrack, streamingEmbeddedTranslate)
        }
    }
    private var linkJob: Job? = null

    /** 下载版才有；标准版为 null */
    val linkDownloader: LinkDownloader? = Downloaders.create(app)

    /** 下载版：yt-dlp 用的登录 cookies */
    val cookieJar = com.aisub.player.download.CookieJar(app)

    // ---- 朗读 ----
    private val ttsEngines = HashMap<String, TtsEngine>()
    private val voiceCache = HashMap<String, List<TtsVoice>>()
    private var previewPlayer: android.media.MediaPlayer? = null
    private val ttsReader = TtsReader(
        app, viewModelScope,
        player = { player },
        snapshot = {
            val s = _state.value
            TtsSnapshot(
                s.cues, s.roles, s.effectiveSubtitleDelayMs, s.settings.ttsEngine, s.settings.ttsVoices[s.settings.ttsEngine],
                s.settings.ttsLocale, s.settings.ttsDuckVolume,
            )
        },
        engineFor = ::ttsEngine,
        onError = { msg -> _state.update { it.copy(status = "朗读失败：$msg") } },
        clock = { subtitleTime() },
    )
    private var queue: List<MediaEntry> = emptyList()
    private var queueEnrichJob: Job? = null

    /** 进度条缩略图、章节、片头片尾、轨道记忆、逐帧与书签 */
    val extras = PlaybackFeatures(
        app, viewModelScope, exoPlayer,
        player = { player },
        settings = { _state.value.settings },
        queue = { queue },
        hasLoadedSubtitles = { _state.value.cues.isNotEmpty() },
    )

    /** 音乐的歌词与封面 */
    val music = com.aisub.player.music.MusicFeatures(app, viewModelScope, player = { player }, settings = { _state.value.settings })

    /** 本次会话中已因硬解报错自动尝试过切入 MPV 的普通视频地址，防止死循环 */
    private val mpvAutoTried = HashSet<String>()

    /** 无限随机模式：记录本轮已播曲目地址与归一化歌名键值，优先播放未听过的新歌 */
    private val infinitePlayedUris = LinkedHashSet<String>()
    private val infinitePlayedKeys = LinkedHashSet<String>()
    private var infiniteReplenishJob: Job? = null
    @Volatile
    private var pendingJumpAfterReplenish = false
    private val cachedServerTracks = HashMap<String, Pair<Long, List<MediaEntry>>>()

    @Volatile
    private var cleared: Boolean = false
    private val taskRemovedCallback: () -> Unit = {
        savePosition(sync = true)
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (cleared) return
            val counting = playbackStatsJob?.isActive == true
            if (counting) savePlaybackStatsCheckpoint()
            // 自动连播下一集：上一集算看完，告诉 Plex
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) _state.value.current?.let { prev ->
                ServerProgress.find(prev.uri)?.let { p -> reportPlex(prev.uri, "stopped", p.durationMs, p.durationMs) }
            }
            if (!usingExternalKernel) {
                if (exoPlayer.mediaItemCount == 0) return
                val nextEntry = queue.getOrNull(exoPlayer.currentMediaItemIndex)
                val isIdlePaused = exoPlayer.playbackState == Player.STATE_IDLE && !exoPlayer.playWhenReady
                if (isIdlePaused && nextEntry?.uri == _state.value.current?.uri) return
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                    _state.value.infiniteShuffle &&
                    nextEntry != null &&
                    nextEntry.isMusic &&
                    nextEntry.uri in infinitePlayedUris
                ) {
                    val unplayedIdx = queue.indices.filter { idx ->
                        val cand = queue[idx]
                        cand.isMusic && cand.uri != _state.value.current?.uri && cand.uri !in infinitePlayedUris
                    }
                    if (unplayedIdx.isNotEmpty()) {
                        exoPlayer.seekTo(unplayedIdx.random(), 0L)
                        exoPlayer.play()
                        return
                    }
                }
                nextEntry?.let(::onEntryChanged)
            } else if (webMusicPlayer != null && player === webMusicPlayer) {
                if (player.mediaItemCount == 0) return
                val nextEntry = queue.getOrNull(player.currentMediaItemIndex)
                val isIdlePaused = player.playbackState == Player.STATE_IDLE && !player.playWhenReady
                if (isIdlePaused && nextEntry?.uri == _state.value.current?.uri) return
                nextEntry?.let(::onEntryChanged)
            }
            if (counting) _state.value.current?.let { library.recordPlayback(it, 0, started = true) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (cleared) return
            reportPlexNow(if (isPlaying) "playing" else "paused")
            if (isPlaying) watchFirstFrame()
            else if (_state.value.current?.isMusic == true) savePosition()
            updatePlaybackStats(isPlaying)
        }

        override fun onRenderedFirstFrame() {
            sawFirstFrame = true
            frameWatch?.cancel()
            _state.update { it.copy(videoProblem = null) }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            // 默认自动调度下检测到需要色彩保护的杜比视界（如无兼容底流的 Profile 5），在首帧上屏前无感切换至 MPV 内核动态映射色彩
            val cur = _state.value.current
            if (cur != null && cur.isVideo && !cur.isLive && !usingExternalKernel &&
                _state.value.settings.autoDolbyMpv && !isExplicitMedia3Locked(cur.uri)
            ) {
                val dvFormat = tracks.groups
                    .asSequence()
                    .filter { it.type == C.TRACK_TYPE_VIDEO }
                    .flatMap { g -> (0 until g.length).asSequence().map { g.getTrackFormat(it) } }
                    .firstOrNull { DolbyVisionHelper.requiresMpvForColorAccuracy(getApplication(), it, _state.value.settings.decodeMode) }
                if (dvFormat != null) {
                    val desc = DolbyVisionHelper.describeFormat(dvFormat) ?: "杜比视界"
                    android.util.Log.i("Voxtitle", "检测到 $desc 且当前屏幕不支持原生直出，自动切换 MPV 内核（libplacebo 色调映射）：${cur.uri}")
                    switchKernel(
                        target = PlayerKernel.MPV,
                        manual = false,
                        dolbyP5Hint = DolbyVisionHelper.isProfile5(dvFormat),
                        reasonBanner = "检测到 $desc，已自动切换 MPV 内核映射标准色彩",
                    )
                    return
                }
            }
            if (!usingExternalKernel) {
                val selectedVideoFormats = tracks.groups
                    .asSequence()
                    .filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                    .flatMap { g ->
                        (0 until g.length).asSequence()
                            .filter { g.isTrackSelected(it) }
                            .map { g.getTrackFormat(it) }
                    }
                LegacyDolbyExoBridge.syncFromSelectedTracks(
                    context = getApplication(),
                    formats = selectedVideoFormats,
                    decodeMode = _state.value.settings.decodeMode,
                    manualExoLocked = isManualExoLockedForCurrent(),
                )
            }
            if (usingMpv && mpvPlayer?.detectedDolbyProfile != null) {
                isCurrentDolbyShunted = true
            }
            extras.onTracksChanged(tracks)
            music.onTracksChanged(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            android.util.Log.e("Voxtitle", "播放失败 (${activeKernel.name})", error)
            if (recoverLive(error)) return
            if (retryLiveAsOtherType(error)) return
            if (autoSwitchVideoToMpv(error)) return
            if (autoSwitchLiveToVlc(error)) return
            // 自动记住要用兼容模式的频道，兼容模式也打不开：忘掉，下次先用默认内核试（手动切核除外）
            _state.value.current?.takeIf { usingVlc && it.isLive && manualEntryKernel[it.uri] != PlayerKernel.VLC }?.let { forgetVlcChannel(it.uri) }
            // 默认/MPV 内核下直播或远程识别另开了一路连接（VLC 内核走原生音频回调分流，不占第二路连接）
            val extra = _state.value.takeIf { s -> s.transcribing && !usingVlc && s.current?.let { it.isLive || isRemote(it) } == true }
                ?.let { s ->
                    "\n\n$CONCURRENCY_HINT。" + if (s.current?.isLive == true) {
                        "单连接直播源可切换为「VLC 内核」（无需第二路连接即可生成 AI 字幕），或有自带字幕时改用「翻译自带字幕」"
                    } else {
                        "可以先停止识别再播放"
                    }
                }
            _state.update { it.copy(playbackError = describePlaybackError(error, activeKernel) + extra.orEmpty()) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                _state.update { it.copy(playbackError = null) }
                _state.value.current?.takeIf { it.isLive && !usingExternalKernel }?.let { liveWorked += it.uri }
            } else if (playbackState == Player.STATE_ENDED && usingExternalKernel) {
                // MPV / VLC 内核单集播完后：若未在识别/翻译且队列还有下一集，自动连播下一集
                val cur = _state.value.current
                val busy = _state.value.transcribing || _state.value.translating
                if (cur != null && !cur.isLive && !busy && queue.size > 1) {
                    val idx = queue.indexOfFirst { it.uri == cur.uri }
                    val nextIdx = when {
                        idx >= 0 && idx + 1 < queue.size -> idx + 1
                        player.repeatMode == Player.REPEAT_MODE_ALL -> 0
                        else -> -1
                    }
                    if (nextIdx >= 0) {
                        ServerProgress.find(cur.uri)?.let { p -> reportPlex(cur.uri, "stopped", p.durationMs, p.durationMs) }
                        play(queue, nextIdx)
                    }
                }
            }
        }
    }

    private fun updatePlaybackStats(playing: Boolean) {
        if (playing) {
            if (playbackStatsJob?.isActive == true) return
            _state.value.current?.let { library.recordPlayback(it, 0, started = true) }
            playbackStatsCheckpoint = android.os.SystemClock.elapsedRealtime()
            playbackStatsJob = viewModelScope.launch {
                while (true) {
                    delay(30_000)
                    savePlaybackStatsCheckpoint()
                }
            }
        } else {
            if (playbackStatsJob == null) return
            savePlaybackStatsCheckpoint()
            playbackStatsJob?.cancel()
            playbackStatsJob = null
        }
    }

    private fun savePlaybackStatsCheckpoint() {
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = (now - playbackStatsCheckpoint).coerceAtLeast(0)
        playbackStatsCheckpoint = now
        _state.value.current?.let { library.recordPlayback(it, elapsed) }
    }

    /** 这次打开后默认内核放出过画面的直播频道：中途出错是直播流的问题，不是内核打不开 */
    private val liveWorked = HashSet<String>()

    /** 直播中途出错后原地重连的时间（elapsedRealtime），用来限制次数 */
    private val liveRecoveries = ArrayDeque<Long>()

    /**
     * 默认内核放得好好的直播中途出错（落后直播窗口、分片暂时下载失败等）：回到直播最新处重新加载，
     * 不换兼容模式、也不记住（不然这个频道以后都用兼容模式，有的直播在兼容模式下根本放不出来）。
     * 一分钟内最多重连 3 次，还不行就照常报错。
     */
    private fun recoverLive(error: PlaybackException): Boolean {
        val entry = _state.value.current?.takeIf { it.isLive } ?: return false
        if (usingExternalKernel) return false
        val behind = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        if (!behind && entry.uri !in liveWorked) return false
        val now = android.os.SystemClock.elapsedRealtime()
        while (liveRecoveries.isNotEmpty() && now - liveRecoveries.first() > 60_000) liveRecoveries.removeFirst()
        if (liveRecoveries.size >= 3) return false
        liveRecoveries.addLast(now)
        android.util.Log.w("Voxtitle", "直播中途出错（${error.errorCodeName}），回到最新处重连：${entry.uri}")
        exoPlayer.seekToDefaultPosition()
        exoPlayer.prepare()
        exoPlayer.play()
        return true
    }

    private val taskNotifier = TaskNotifier(app)
    private var remoteAsrSuspended = false

    init {
        if (_state.value.settings.ttsEnabled) ttsReader.start()
        if (_state.value.infiniteShuffle) {
            exoPlayer.shuffleModeEnabled = true
            exoPlayer.repeatMode = Player.REPEAT_MODE_ALL
        }
        PlaybackService.onBeforeTaskRemoved = taskRemovedCallback
        exoPlayer.addListener(listener)
        if (widgetHandover == null) {
            restoreSavedMusicSession()
        }
        // 音乐播放期间每 5 秒轻量持久化当前进度，防止后台划掉或进程被杀丢失进度
        viewModelScope.launch {
            while (true) {
                delay(5_000L)
                val cur = _state.value.current
                if (!cleared && cur != null && cur.isMusic && queue.isNotEmpty() && player.isPlaying && player.mediaItemCount > 0) {
                    val idx = resolveMusicQueueIndex(queue, cur.uri, player.mediaItemCount, player.currentMediaItemIndex)
                    val dur = player.duration.takeIf { it > 0L } ?: cur.durationMs
                    library.saveMusicProgress(cur, idx, player.currentPosition.coerceAtLeast(0L), durationMs = dur)
                }
            }
        }
        // 内嵌字幕默认不显示（避免和 AI 字幕重叠），除非设置了首选字幕语言
        extras.applyTrackDefaults()
        // 识别、翻译的进度放到通知栏，离开播放页也看得到（直播实时字幕是持续流，不放通知栏）
        viewModelScope.launch {
            var wasBusy = false
            var lastTitle = ""
            _state.collect { s ->
                val isLive = s.current?.isLive == true
                val busy = !isLive && (s.transcribing || s.translating || s.extractingEmbedded)
                val title = s.current?.displayTitle.orEmpty()
                if (busy) {
                    val step = s.status.ifEmpty { if (s.translating) "正在翻译字幕…" else "正在识别字幕…" }
                    taskNotifier.progress(title, step, s.progress)
                    lastTitle = title
                } else if (wasBusy) {
                    val completed = !isLive && !remoteAsrSuspended && s.error == null && s.cues.isNotEmpty() && s.status != "已取消"
                    taskNotifier.done(title.ifEmpty { lastTitle }, if (completed) "字幕准备好了" else null)
                }
                wasBusy = busy
            }
        }
        // 媒体服务器：播放时每 10 秒报一次进度
        viewModelScope.launch {
            while (true) {
                delay(10_000)
                if (player.isPlaying) reportPlexNow("playing")
            }
        }
        // 换了播放内核（ExoPlayer ↔ VLC）或读到歌曲信息时，更新媒体会话：通知栏、锁屏显示歌名、歌手和封面；桌面小组件也跟着刷新
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(_player, music.state) { p, m -> p to m }
                .distinctUntilChanged { a, b -> a.first === b.first && a.second.tags == b.second.tags && a.second.cover === b.second.cover }
                .collect { (p, m) ->
                    session.player = SessionPlayer(p, musicMetadata(m))
                    if (PlaybackService.session === session) NowPlayingWidget.attach(getApplication(), session.player)
                }
        }
        // 桌面小组件显示正在唱的那句歌词
        viewModelScope.launch {
            music.state.map { it.lyrics }.distinctUntilChanged().collect { l ->
                if (PlaybackService.session === session) NowPlayingWidget.setLyrics(getApplication(), l)
            }
        }
    }

    private fun mpv(): MpvPlayer = mpvPlayer ?: MpvPlayer(getApplication(), mediaProxy()).also {
        it.setHwdecPreference(_state.value.settings.decodeMode.forceHwdecFlag)
        it.addListener(listener)
        mpvPlayer = it
    }

    private fun vlc(): VlcPlayer = vlcPlayer ?: VlcPlayer(getApplication(), mediaProxy()).also {
        it.setHwdecPreference(_state.value.settings.decodeMode.forceHwdecFlag)
        it.addListener(listener)
        vlcPlayer = it
    }

    private fun webMusic(): com.aisub.player.media.WebStreamingMusicPlayer =
        webMusicPlayer ?: com.aisub.player.media.WebStreamingMusicPlayer(
            context = getApplication(),
            onLiveMetadata = { uri, title, artist, album, durMs, coverUrl ->
                music.onStreamingMetadataUpdated(uri, title, artist, album, durMs, coverUrl)
            },
        ).also {
            it.addListener(listener)
            webMusicPlayer = it
        }

    /** 冷启动时自动恢复上次音乐播放列表、当前曲目与精确进度（保持暂停态，不自动发声）。 */
    private fun restoreSavedMusicSession() {
        val saved = library.loadMusicSession() ?: return
        if (saved.queue.isEmpty()) return
        val safeIdx = saved.index.coerceIn(saved.queue.indices)
        val target = saved.queue[safeIdx]
        if (!target.isMusic) return
        val safePos = AppStore.sanitizeMusicResumePosition(saved.positionMs, target.durationMs)
        queue = saved.queue
        val items = queue.map(::itemOf)
        _state.update {
            it.copy(
                current = target,
                videoUri = Uri.parse(target.uri),
                playbackError = null,
                videoProblem = null,
                queueVersion = it.queueVersion + 1,
            )
        }
        if (com.aisub.player.music.WebStreamingMusic.isStreamingUri(target.uri)) {
            val w = webMusic()
            if (_state.value.infiniteShuffle) {
                w.shuffleModeEnabled = true
                w.repeatMode = Player.REPEAT_MODE_ALL
            }
            w.setMediaItems(items, safeIdx, safePos)
            _player.value = w
        } else {
            exoPlayer.setMediaItems(items, safeIdx, safePos)
            _player.value = exoPlayer
        }
        music.onEntryChanged(target)
    }

    private fun itemOf(e: MediaEntry) = MediaItem.Builder()
        .setUri(e.uri)
        .setMediaId(e.uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(e.title).build())
        .apply {
            if (e.isLive) {
                setMimeType(liveMimeFor(e.uri))
                setTag("live")
            }
        }
        .build()

    /**
     * 直播流的类型。很多直播源的地址是 live.php?id=xxx 这种，看不出是 HLS，
     * 播放器会当成普通视频文件解析失败。地址看不出类型时先当 HLS；打不开再换成普通流重试一次（见 [retryLiveAsOtherType]）。
     */
    private val liveMime = HashMap<String, String?>()
    private val liveRetried = HashSet<String>()

    private fun liveMimeFor(uri: String): String? = liveMime.getOrPut(uri) {
        val u = Uri.parse(uri)
        val ext = u.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        when {
            u.scheme == "rtsp" || u.scheme == "rtmp" -> null
            androidx.media3.common.util.Util.inferContentType(u) != C.CONTENT_TYPE_OTHER -> null // m3u8 / mpd 交给播放器自己判断
            ext in setOf("flv", "ts", "mp4", "mkv", "mp3", "aac", "m4a", "webm", "mov") -> null
            else -> androidx.media3.common.MimeTypes.APPLICATION_M3U8
        }
    }

    /** 直播打不开且是解析错误：换一种类型（HLS ↔ 普通流）重试一次。返回是否已重试。 */
    private fun retryLiveAsOtherType(error: PlaybackException): Boolean {
        val entry = _state.value.current?.takeIf { it.isLive } ?: return false
        if (usingExternalKernel || entry.uri in liveRetried) return false
        val parsing = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )
        if (!parsing) return false
        liveRetried += entry.uri
        liveMime[entry.uri] = if (liveMimeFor(entry.uri) == null) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null
        val index = exoPlayer.currentMediaItemIndex
        android.util.Log.i("Voxtitle", "直播换类型重试：${entry.uri} → ${liveMime[entry.uri] ?: "普通流"}")
        exoPlayer.replaceMediaItem(index, itemOf(entry))
        exoPlayer.prepare()
        exoPlayer.play()
        return true
    }

    // ---- 内核分流、记住频道内核与播放页无缝切换（ExoPlayer ↔ MPV ↔ VLC） ----

    private val playbackPrefs = getApplication<Application>().getSharedPreferences("playback", Context.MODE_PRIVATE)

    /** 要用 VLC 兼容模式播放的直播频道地址 */
    private val vlcChannels: MutableSet<String> = HashSet(playbackPrefs.getStringSet("vlcChannels", emptySet()).orEmpty())

    /** 要用 MPV 内核播放的直播频道地址 */
    private val mpvChannels: MutableSet<String> = HashSet(playbackPrefs.getStringSet("mpvChannels", emptySet()).orEmpty())

    /** 这次打开后已经自动换过兼容模式的频道，兼容模式也不行时不再来回换 */
    private val vlcAutoTried = HashSet<String>()

    private fun rememberVlcChannel(uri: String) {
        mpvChannels.remove(uri)
        if (vlcChannels.add(uri)) {
            playbackPrefs.edit()
                .putStringSet("vlcChannels", HashSet(vlcChannels))
                .putStringSet("mpvChannels", HashSet(mpvChannels))
                .apply()
        }
    }

    private fun forgetVlcChannel(uri: String) {
        if (vlcChannels.remove(uri)) playbackPrefs.edit().putStringSet("vlcChannels", HashSet(vlcChannels)).apply()
    }

    private fun rememberMpvChannel(uri: String) {
        vlcChannels.remove(uri)
        if (mpvChannels.add(uri)) {
            playbackPrefs.edit()
                .putStringSet("mpvChannels", HashSet(mpvChannels))
                .putStringSet("vlcChannels", HashSet(vlcChannels))
                .apply()
        }
    }

    private fun forgetMpvChannel(uri: String) {
        if (mpvChannels.remove(uri)) playbackPrefs.edit().putStringSet("mpvChannels", HashSet(mpvChannels)).apply()
    }

    /**
     * 普通视频在默认 ExoPlayer 硬解报错（如杜比视界 Profile 5 被拦截、Hi10P/AV1/旧封装硬解不支持）时，
     * 自动无损切入 MPV 内核软硬解与色调映射，不打断用户观影。
     */
    private fun autoSwitchVideoToMpv(error: PlaybackException): Boolean {
        val entry = _state.value.current?.takeIf { it.isVideo && !it.isLive } ?: return false
        val forcedSw = _state.value.settings.decodeMode == DecodeMode.SW
        if (usingExternalKernel || (isExplicitMedia3Locked(entry.uri) && !forcedSw)) return false
        val decodeOrContainer = error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
        if (!decodeOrContainer || (!forcedSw && !mpvAutoTried.add(entry.uri))) return false
        val looksDv = DolbyVisionHelper.looksLikeDolbyVisionTitle(entry.title) ||
            (error.cause?.message?.contains("dolby", ignoreCase = true) == true)
        val isExplicitP5 = DolbyVisionHelper.looksLikeProfile5Title(entry.title) ||
            (error.cause?.message?.contains("dvhe.05", ignoreCase = true) == true) ||
            (error.cause?.message?.contains("dvh1.05", ignoreCase = true) == true)
        val banner = when {
            forcedSw -> "系统默认内核缺少该格式的软解器，已自动切至 MPV 纯软解"
            looksDv -> "检测到杜比视界流，已自动切换 MPV 内核还原标准色彩"
            else -> "系统硬解不支持该格式，已自动切换 MPV 内核播放"
        }
        android.util.Log.i("Voxtitle", "$banner：${entry.uri}")
        switchKernel(target = PlayerKernel.MPV, manual = false, dolbyP5Hint = isExplicitP5, reasonBanner = banner)
        return true
    }

    /**
     * 直播用默认内核打不开：自动改用 VLC 兼容内核。网络不通、源失效（HTTP 4xx/5xx）换内核也没用，照常报错。
     */
    private fun autoSwitchLiveToVlc(error: PlaybackException): Boolean {
        val entry = _state.value.current?.takeIf { it.isLive } ?: return false
        if (usingExternalKernel || isExplicitMedia3Locked(entry.uri) || !vlcAutoTried.add(entry.uri)) return false
        if (error.errorCode in setOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            )
        ) return false
        android.util.Log.i("Voxtitle", "直播默认内核打不开，自动换 VLC 内核：${entry.uri}")
        switchKernel(target = PlayerKernel.VLC, manual = false)
        return true
    }

    /** 用 MPV 内核播放一个条目，完整保留剧集或直播队列以便上一集/下一集切集。 */
    private fun playWithMpv(
        entry: MediaEntry,
        positionMs: Long,
        entries: List<MediaEntry>? = null,
        dolbyP5Hint: Boolean = false,
        playWhenReady: Boolean = true,
        speed: Float = 1f,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
    ) {
        vlcLiveWatch?.cancel()
        LegacyDolbyExoBridge.reset()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        vlcPlayer?.deactivateForKernelSwitch()
        webMusicPlayer?.deactivateForKernelSwitch()
        queue = entries ?: listOf(entry)
        isCurrentDolbyShunted = dolbyP5Hint
        val m = mpv()
        m.setHwdecPreference(_state.value.settings.decodeMode.forceHwdecFlag)
        m.dolbyProfile5Hint = dolbyP5Hint
        m.repeatMode = repeatMode
        m.setPlaybackSpeed(speed)
        m.setMediaItem(itemOf(entry), positionMs)
        _state.update { it.copy(playbackError = null, videoProblem = null, queueVersion = it.queueVersion + 1) }
        _player.value = m
        val sameEntry = _state.value.current?.uri == entry.uri
        if (sameEntry) extras.onKernelSwitched(entry) else onEntryChanged(entry)
        m.playWhenReady = playWhenReady
        m.prepare()
        startPlaybackService()
    }

    /** 用 VLC 内核播放一个文件。保留播放列表/频道列表。 */
    private fun playWithVlc(
        entry: MediaEntry,
        positionMs: Long,
        channels: List<MediaEntry>? = null,
        playWhenReady: Boolean = true,
        speed: Float = 1f,
    ) {
        LegacyDolbyExoBridge.reset()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        mpvPlayer?.deactivateForKernelSwitch()
        webMusicPlayer?.deactivateForKernelSwitch()
        queue = channels ?: listOf(entry)
        isCurrentDolbyShunted = false
        val v = vlc()
        v.setHwdecPreference(_state.value.settings.decodeMode.forceHwdecFlag)
        v.setPlaybackSpeed(speed)
        v.setMediaItem(itemOf(entry), positionMs)
        _state.update { it.copy(playbackError = null, videoProblem = null, queueVersion = it.queueVersion + 1) }
        _player.value = v
        val sameEntry = _state.value.current?.uri == entry.uri
        if (sameEntry) extras.onKernelSwitched(entry) else onEntryChanged(entry)
        v.playWhenReady = playWhenReady
        v.prepare()
        startPlaybackService()
        if (entry.isLive) watchVlcLive(entry)
    }

    /** 用 Apple Music / Spotify 应用内流媒体内核播放曲目队列，复用原生音乐播放界面与歌词同步。 */
    private fun playWithWebMusic(
        start: MediaEntry,
        entries: List<MediaEntry>,
        positionMs: Long,
    ) {
        vlcLiveWatch?.cancel()
        LegacyDolbyExoBridge.reset()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        mpvPlayer?.deactivateForKernelSwitch()
        vlcPlayer?.deactivateForKernelSwitch()
        isCurrentDolbyShunted = false
        val streamQueue = entries.filter { com.aisub.player.music.WebStreamingMusic.isStreamingUri(it.uri) }
            .ifEmpty { listOf(start) }
        val startIdx = streamQueue.indexOfFirst { it.uri == start.uri }.coerceAtLeast(0)
        queue = streamQueue
        val w = webMusic()
        if (_state.value.infiniteShuffle) {
            w.shuffleModeEnabled = true
            w.repeatMode = Player.REPEAT_MODE_ALL
        }
        w.setMediaItems(streamQueue.map(::itemOf), startIdx, positionMs)
        _state.update { it.copy(playbackError = null, videoProblem = null, queueVersion = it.queueVersion + 1) }
        _player.value = w
        onEntryChanged(start)
        library.saveMusicSession(streamQueue, startIdx, positionMs)
        if (_state.value.infiniteShuffle && start.isMusic) {
            recordInfinitePlayed(start)
            replenishInfiniteShuffleIfNeeded(forceIfSingle = true)
        }
        w.playWhenReady = true
        w.prepare()
        startPlaybackService()
    }

    private var vlcLiveWatch: Job? = null

    /**
     * 自动记成要用兼容模式的直播频道，若一直放不出来（黑屏不动）：忘掉，改回默认内核。
     * 用户手动指定 VLC 内核时不自动切回，避免干扰手动切换。
     */
    private fun watchVlcLive(entry: MediaEntry) {
        vlcLiveWatch?.cancel()
        if (manualEntryKernel[entry.uri] == PlayerKernel.VLC) return
        vlcLiveWatch = viewModelScope.launch {
            delay(VLC_LIVE_START_MS)
            val v = vlcPlayer ?: return@launch
            if (!usingVlc || _state.value.current?.uri != entry.uri || v.playbackState == Player.STATE_READY) return@launch
            if (manualEntryKernel[entry.uri] == PlayerKernel.VLC || !vlcFallbackTried.add(entry.uri)) return@launch
            android.util.Log.w("Voxtitle", "兼容模式 ${VLC_LIVE_START_MS / 1000} 秒还没放出直播，改回默认内核：${entry.uri}")
            forgetVlcChannel(entry.uri)
            vlcAutoTried += entry.uri
            val channels = queue
            play(channels, channels.indexOf(entry).coerceAtLeast(0))
        }
    }

    /** 这次打开后已经从兼容模式退回过默认内核的频道 */
    private val vlcFallbackTried = HashSet<String>()

    private fun resolveAutoKernel(entry: MediaEntry): PlayerKernel = when {
        VlcPlayer.needsVlc(entry.title) -> PlayerKernel.VLC
        entry.isLive -> when {
            entry.uri in vlcChannels -> PlayerKernel.VLC
            entry.uri in mpvChannels -> PlayerKernel.MPV
            else -> PlayerKernel.MEDIA3
        }
        else -> PlayerKernel.MEDIA3
    }

    /**
     * 播放页一键无缝切换播放内核（自动 / Media3 / MPV 内核 / VLC 内核）：
     * - 点播视频：精确继承当前毫秒进度、播放/暂停状态、倍速、循环模式，且**不中断已生成的 AI 字幕与后台识别/翻译任务**；
     * - 直播频道：按频道记忆所选内核，若正在实时语音识别字幕则在新内核音频源上自动无缝续跑。
     */
    fun switchKernel(
        target: PlayerKernel,
        manual: Boolean = true,
        dolbyP5Hint: Boolean = false,
        reasonBanner: String? = null,
    ) {
        val entry = _state.value.current ?: return
        val resolvedTarget = if (target == PlayerKernel.AUTO) resolveAutoKernel(entry) else target
        if (VlcPlayer.needsVlc(entry.title) && resolvedTarget != PlayerKernel.VLC) {
            extras.emit("光盘镜像（ISO）仅支持 VLC 内核播放")
            return
        }
        if (manual) {
            if (target == PlayerKernel.AUTO) manualEntryKernel.remove(entry.uri) else manualEntryKernel[entry.uri] = target
            _state.update { it.copy(selectedKernel = target) }
        }
        if (resolvedTarget == activeKernel && _state.value.playbackError == null && _state.value.videoProblem == null) {
            val msg = reasonBanner ?: if (manual && target == PlayerKernel.AUTO) "已切换为自动调度（当前：${activeKernel.shortLabel}）" else null
            msg?.let(extras::emit)
            return
        }

        val savedQueue = queue.takeIf { it.isNotEmpty() } ?: listOf(entry)
        val wasPlaying = player.playWhenReady || _state.value.playbackError != null
        val curSpeed = player.playbackParameters.speed
        val curRepeat = player.repeatMode
        val resumePos = if (entry.isLive) 0L else player.currentPosition.coerceAtLeast(0L)

        vlcLiveWatch?.cancel()
        frameWatch?.cancel()
        sawFirstFrame = false

        if (entry.isLive) {
            when (resolvedTarget) {
                PlayerKernel.VLC -> rememberVlcChannel(entry.uri)
                PlayerKernel.MPV -> rememberMpvChannel(entry.uri)
                PlayerKernel.MEDIA3, PlayerKernel.AUTO -> {
                    forgetVlcChannel(entry.uri)
                    forgetMpvChannel(entry.uri)
                }
            }
            val resumeAsr = transcribeJob?.isActive == true
            val resumeTranslate = lastAlsoTranslate || (translateJob?.isActive == true)
            if (resumeAsr || translateJob?.isActive == true || captionJob?.isActive == true || embeddedJob?.isActive == true) {
                cancelAll()
            }
            vlcPlayer?.setAsrAudioConsumer(null, null)
            _state.update {
                it.copy(
                    cues = emptyList(),
                    liveClock = null,
                    liveHint = null,
                    liveCaptions = false,
                    playbackError = null,
                    videoProblem = null,
                    error = null,
                    failedTask = null,
                    status = "",
                )
            }
            when (resolvedTarget) {
                PlayerKernel.MPV -> playWithMpv(entry, 0L, savedQueue, dolbyP5Hint = false, playWhenReady = true, speed = curSpeed, repeatMode = curRepeat)
                PlayerKernel.VLC -> playWithVlc(entry, 0L, savedQueue, playWhenReady = true, speed = curSpeed)
                PlayerKernel.MEDIA3, PlayerKernel.AUTO -> {
                    mpvPlayer?.deactivateForKernelSwitch()
                    vlcPlayer?.deactivateForKernelSwitch()
                    isCurrentDolbyShunted = false
                    pendingExoUri = entry.uri
                    LegacyDolbyExoBridge.reset()
                    val cleanQueue = savedQueue.filter { it == entry || !VlcPlayer.needsVlc(it.title) }
                    queue = cleanQueue
                    val targetIdx = cleanQueue.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
                    exoPlayer.repeatMode = curRepeat
                    exoPlayer.setPlaybackSpeed(curSpeed)
                    exoPlayer.setMediaItems(cleanQueue.map(::itemOf), targetIdx, 0L)
                    exoPlayer.prepare()
                    exoPlayer.play()
                    _player.value = exoPlayer
                    startPlaybackService()
                }
            }
            if (resumeAsr) {
                generateSubtitles(alsoTranslate = resumeTranslate)
            }
            reasonBanner?.let(extras::emit)
            return
        }

        // 点播视频 / 音频切换内核：完整保留当前字幕 cues 与正在进行的识别/翻译任务
        if (captionJob?.isActive == true) captionJob?.cancel()
        _state.update { it.copy(playbackError = null, videoProblem = null) }

        when (resolvedTarget) {
            PlayerKernel.MPV -> {
                val effectiveDolbyP5Hint = dolbyP5Hint ||
                    isCurrentDolbyShunted ||
                    DolbyVisionHelper.looksLikeProfile5Title(entry.title) ||
                    exoPlayer.videoFormat?.let(DolbyVisionHelper::isProfile5) == true
                playWithMpv(
                    entry = entry,
                    positionMs = resumePos,
                    entries = savedQueue,
                    dolbyP5Hint = effectiveDolbyP5Hint,
                    playWhenReady = wasPlaying,
                    speed = curSpeed,
                    repeatMode = curRepeat,
                )
            }
            PlayerKernel.VLC -> {
                val wasDolbyP5 = isCurrentDolbyShunted ||
                    LegacyDolbyExoBridge.shaderModeFlow.value == LegacyExoShaderMode.PROFILE_5_IPTPQC2 ||
                    mpvPlayer?.detectedDolbyProfile == 5 ||
                    DolbyVisionHelper.looksLikeProfile5Title(entry.title)
                playWithVlc(
                    entry = entry,
                    positionMs = resumePos,
                    channels = savedQueue,
                    playWhenReady = wasPlaying,
                    speed = curSpeed,
                )
                if (manual && wasDolbyP5 && reasonBanner == null) {
                    extras.emit("提示：VLC 3.x 暂不支持杜比 Profile 5 色彩还原，若画面偏紫请切回「自动」或「MPV」内核")
                }
            }
            PlayerKernel.MEDIA3, PlayerKernel.AUTO -> {
                mpvPlayer?.deactivateForKernelSwitch()
                vlcPlayer?.deactivateForKernelSwitch()
                isCurrentDolbyShunted = false
                pendingExoUri = entry.uri
                LegacyDolbyExoBridge.reset()
                val cleanQueue = savedQueue.filter { it == entry || !VlcPlayer.needsVlc(it.title) }
                queue = cleanQueue
                val targetIdx = cleanQueue.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
                exoPlayer.repeatMode = curRepeat
                exoPlayer.setPlaybackSpeed(curSpeed)
                exoPlayer.setMediaItems(cleanQueue.map(::itemOf), targetIdx, resumePos)
                _player.value = exoPlayer
                extras.onKernelSwitched(entry)
                exoPlayer.playWhenReady = wasPlaying
                exoPlayer.prepare()
                startPlaybackService()
            }
        }
        reasonBanner?.let(extras::emit)
    }

    /** 兼容旧调用入口 */
    fun setLiveKernel(useVlc: Boolean) = switchKernel(if (useVlc) PlayerKernel.VLC else PlayerKernel.MEDIA3, manual = true)

    fun toggleLiveKernel() {
        val next = when (activeKernel) {
            PlayerKernel.AUTO, PlayerKernel.MEDIA3 -> PlayerKernel.MPV
            PlayerKernel.MPV -> PlayerKernel.VLC
            PlayerKernel.VLC -> PlayerKernel.MEDIA3
        }
        switchKernel(next, manual = true)
    }

    fun switchToMpv() = switchKernel(PlayerKernel.MPV, manual = true)

    fun switchToVlc() = switchKernel(PlayerKernel.VLC, manual = true)

    /**
     * 播放/暂停。出错后（播放器处于空闲状态）重新加载并从当前位置继续；播完后从头播放。
     * 以 playWhenReady 判断而不是 isPlaying：缓冲中 isPlaying 为 false，按"播放"不会有任何效果。
     */
    fun togglePlay() {
        when (player.playbackState) {
            Player.STATE_IDLE -> {
                _state.update { it.copy(playbackError = null) }
                startPlaybackService()
                player.prepare()
                player.play()
            }
            Player.STATE_ENDED -> {
                player.seekTo(player.currentMediaItemIndex, 0)
                player.play()
            }
            else -> if (player.playWhenReady) player.pause() else player.play()
        }
    }

    fun retryPlaybackAfterAuth() {
        val current = _state.value.current
        if (current != null && CloudRegistry.isCloud(current.uri)) {
            CloudRegistry.invalidate(current.uri)
        }
        _state.update { it.copy(playbackError = null, videoProblem = null) }
        if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
            player.play()
        } else if (current != null) {
            val q = queueEntries.ifEmpty { listOf(current) }
            val idx = q.indexOfFirst { it.uri == current.uri }.coerceAtLeast(0)
            play(q, idx)
        }
    }

    /** 播放一组媒体，从 index 开始；上次看到一半的会自动续播。 */
    fun play(entries: List<MediaEntry>, index: Int) {
        if (entries.isEmpty()) return
        savePosition()
        queueEnrichJob?.cancel()
        val rawIndex = index.coerceIn(entries.indices)
        val rawStart = entries[rawIndex]
        val resolved = if (entries.size == 1 && rawStart.isVideo && !rawStart.isLive) {
            VideoQueueResolver.resolveSync(getApplication(), library, rawStart)
        } else {
            null
        }
        val effectiveEntries = resolved?.entries ?: entries
        val effectiveIndex = resolved?.index ?: rawIndex
        val start = effectiveEntries[effectiveIndex]
        if (start.isVideo && !start.isLive && effectiveEntries.size > 1) {
            library.saveVideoQueue(effectiveEntries, effectiveIndex)
        }
        val resume = resumePosition(start)
        if (com.aisub.player.music.WebStreamingMusic.isStreamingUri(start.uri)) {
            playWithWebMusic(start, effectiveEntries, resume)
            return
        }
        // 光盘镜像只能用 VLC 内核播放
        if (VlcPlayer.needsVlc(start.title)) {
            playWithVlc(start, resume, effectiveEntries)
            if (start.isVideo && !start.isLive && effectiveEntries.size <= 1) enrichSingleVideoQueueAsync(start)
            return
        }
        val manualKernel = manualEntryKernel[start.uri]
        if (start.isLive) {
            val chosen = manualKernel ?: _state.value.settings.preferredKernel
            val targetLiveKernel = when (chosen) {
                PlayerKernel.AUTO -> when {
                    start.uri in vlcChannels -> PlayerKernel.VLC
                    start.uri in mpvChannels -> PlayerKernel.MPV
                    else -> PlayerKernel.MEDIA3
                }
                else -> chosen
            }
            when (targetLiveKernel) {
                PlayerKernel.VLC -> {
                    playWithVlc(start, 0L, effectiveEntries)
                    return
                }
                PlayerKernel.MPV -> {
                    playWithMpv(start, 0L, effectiveEntries)
                    return
                }
                PlayerKernel.MEDIA3, PlayerKernel.AUTO -> {}
            }
        } else if (start.isVideo) {
            val chosen = manualKernel ?: _state.value.settings.preferredKernel
            val targetVideoKernel = if (chosen == PlayerKernel.AUTO) PlayerKernel.MEDIA3 else chosen
            when (targetVideoKernel) {
                PlayerKernel.MPV -> {
                    playWithMpv(start, resume, effectiveEntries, dolbyP5Hint = DolbyVisionHelper.looksLikeProfile5Title(start.title))
                    if (effectiveEntries.size <= 1) enrichSingleVideoQueueAsync(start)
                    return
                }
                PlayerKernel.VLC -> {
                    playWithVlc(start, resume, effectiveEntries)
                    if (effectiveEntries.size <= 1) enrichSingleVideoQueueAsync(start)
                    return
                }
                PlayerKernel.MEDIA3, PlayerKernel.AUTO -> {}
            }
        }

        vlcLiveWatch?.cancel()
        mpvPlayer?.deactivateForKernelSwitch()
        vlcPlayer?.deactivateForKernelSwitch()
        webMusicPlayer?.deactivateForKernelSwitch()
        isCurrentDolbyShunted = false
        pendingExoUri = start.uri
        LegacyDolbyExoBridge.reset()
        _player.value = exoPlayer
        // 连播队列里跳过光盘镜像，ExoPlayer 打不开
        queue = effectiveEntries.filter { it == start || !VlcPlayer.needsVlc(it.title) }
        if (start.isVideo || start.isLive) {
            if (_state.value.infiniteShuffle) exoPlayer.shuffleModeEnabled = false
        } else if (_state.value.infiniteShuffle) {
            exoPlayer.shuffleModeEnabled = true
            exoPlayer.repeatMode = Player.REPEAT_MODE_ALL
        }
        exoPlayer.setMediaItems(queue.map(::itemOf), queue.indexOf(start), resume)
        _state.update { it.copy(playbackError = null, videoProblem = null, queueVersion = it.queueVersion + 1) }
        exoPlayer.prepare()
        exoPlayer.play()
        startPlaybackService()
        onEntryChanged(start)
        if (start.isMusic) {
            val startIdx = queue.indexOf(start).coerceAtLeast(0)
            library.saveMusicSession(queue, startIdx, resume)
        }
        if (_state.value.infiniteShuffle && start.isMusic) {
            recordInfinitePlayed(start)
            replenishInfiniteShuffleIfNeeded(forceIfSingle = true)
        }
        if (start.isVideo && !start.isLive && queue.size <= 1) {
            enrichSingleVideoQueueAsync(start)
        }
    }

    /** 单集续播时异步补全 NAS（WebDAV / OpenList）、媒体服务器（Emby / Jellyfin / Plex）或本地同目录剧集队列，不打断当前播放。 */
    private fun enrichSingleVideoQueueAsync(start: MediaEntry) {
        if (!start.isVideo || start.isLive) return
        queueEnrichJob?.cancel()
        queueEnrichJob = viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                VideoQueueResolver.resolveAsync(getApplication(), library, start)
            } ?: return@launch
            if (_state.value.current?.uri != start.uri || queue.size > 1) return@launch
            val expanded = if (usingExternalKernel) {
                resolved.entries
            } else {
                resolved.entries.filter { it.uri == start.uri || !VlcPlayer.needsVlc(it.title) }
            }
            val curIdx = expanded.indexOfFirst { it.uri == start.uri }
            if (curIdx < 0 || expanded.size <= 1) return@launch
            queue = expanded
            if (!usingExternalKernel && exoPlayer.mediaItemCount == 1) {
                val before = expanded.subList(0, curIdx).map(::itemOf)
                val after = expanded.subList(curIdx + 1, expanded.size).map(::itemOf)
                if (before.isNotEmpty()) exoPlayer.addMediaItems(0, before)
                if (after.isNotEmpty()) exoPlayer.addMediaItems(after)
            }
            library.saveVideoQueue(expanded, curIdx)
            _state.update { it.copy(queueVersion = it.queueVersion + 1) }
        }
    }

    /** 上次看到的位置；快看完的从头开始。直播没有"上次看到哪"，总是从最新画面开始。 */
    private fun resumePosition(e: MediaEntry): Long {
        if (e.isLive) return 0L
        // 媒体服务器的条目以服务器记的进度为准（在别的设备上看过也能接着看）
        ServerProgress.find(e.uri)?.let { p ->
            return p.viewOffsetMs.takeIf { it > 0 && (p.durationMs <= 0 || it < p.durationMs - 10_000) } ?: 0L
        }
        // 媒体库没给时长（例如 AIFF）时用上次播放时记下的，不然听完的歌会从结尾续播、马上结束
        val saved = library.history().firstOrNull { it.entry.uri == e.uri } ?: return 0L
        val duration = e.durationMs.takeIf { it > 0 } ?: saved.entry.durationMs
        return saved.positionMs.takeIf { duration <= 0 || it < duration - 10_000 } ?: 0L
    }

    // ---- 媒体服务器（Plex、Emby / Jellyfin）：把播放进度报给服务器，官方客户端里的「继续观看」「已看」跟着更新 ----

    private fun reportPlex(uri: String, state: String, positionMs: Long, durationMs: Long) {
        val p = ServerProgress.find(uri) ?: return
        val duration = durationMs.takeIf { it > 0 } ?: p.durationMs
        ServerProgress.updateOffset(uri, if (state == "stopped" && duration > 0 && positionMs >= duration * 0.9) 0 else positionMs)
        val server = CloudRegistry.serverLookup(p.serverId) ?: return
        val client = CloudRegistry.client(server) as? MediaBrowser ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.timeline(p.ratingKey, state, positionMs, duration) }
                .onFailure { android.util.Log.w("Voxtitle", "进度上报失败", it) }
        }
    }

    private fun reportPlexNow(state: String) {
        val e = _state.value.current ?: return
        if (player.mediaItemCount == 0) return
        reportPlex(e.uri, state, player.currentPosition.coerceAtLeast(0), player.duration)
    }

    private fun onEntryChanged(entry: MediaEntry) {
        if (_state.value.current?.uri == entry.uri) return
        stopLiveRecordingIfActive()
        cancelAll()
        com.aisub.player.net.NetworkSpeedTracker.resetNetworkSpeed()
        EmbeddedSubtitles.resetDemuxCache()
        sawFirstFrame = false
        frameWatch?.cancel()
        _state.update { it.copy(videoProblem = null, transcoding = false, liveClock = null, liveHint = null, asrInfo = null, translateInfo = null, loopA = null, loopB = null) }
        lastAbLoopSeekAtMs = 0L
        val uri = Uri.parse(entry.uri)
        coverage.clear()
        coverageLimit = UNKNOWN_END
        coverageKey = null
        coverageActive = false
        store.loadCoverage(uri)?.let { coverage.load(it); coverageActive = true }
        val videoLanguage = store.loadAsrLanguage(uri)
        // 直播字幕的时间是那一次直播的时间轴，下次打开对不上（会一遍遍冒出旧字幕）：不读缓存，旧版存下的也清掉
        if (entry.isLive) store.deleteCues(uri)
        // 旧版流媒体解复用可能存下所有条目全为 0:00 的错位字幕（正常外挂字幕允许片头有 1~2 条 0:00 标题轴，不可误删）
        // 保留已缓存的原有字幕文本与结构，不再通过 sanitizeEmbeddedCue 拼接改写
        val cached = if (entry.isLive) emptyList() else store.load(uri).let { cues ->
            if (cues.size >= 3 && cues.all { it.startMs == 0L }) {
                store.deleteCues(uri)
                emptyList()
            } else {
                cues
            }
        }.ifEmpty {
            loadLocalSidecarSubtitlesIfPresent(uri)
        }
        val hasBackup = !entry.isLive && store.hasOriginalBackup(uri)
        val kernelPolicy = manualEntryKernel[entry.uri] ?: _state.value.settings.preferredKernel
        ttsReader.reset()
        _state.update {
            it.copy(
                current = entry,
                videoUri = uri,
                cues = cached,
                hasOriginalSubtitleBackup = hasBackup,
                selectedKernel = kernelPolicy,
                // 直播频道用这个台上次调好的延迟；从直播切回普通视频时不带着直播的延迟
                subtitleDelayMs = when {
                    entry.isLive -> extras.liveSubtitleDelay(entry)
                    it.current?.isLive == true -> 0
                    else -> it.subtitleDelayMs
                },
                roles = store.loadRoles(uri),
                videoAsrLanguage = videoLanguage,
                roleStatus = null,
                extractingEmbedded = false,
                embeddedTracks = null,
                choosingEmbedded = false,
                status = "",
                progress = null,
                error = null,
                failedTask = null,
            )
        }
        extras.onEntryChanged(entry)
        music.onEntryChanged(entry)
        library.recordHistory(entry, 0)
        if (entry.isMusic) {
            if (queue.isNotEmpty()) {
                val idx = resolveMusicQueueIndex(queue, entry.uri, player.mediaItemCount, player.currentMediaItemIndex)
                val pos = player.currentPosition.coerceAtLeast(0L)
                library.saveMusicProgress(entry, idx, pos, durationMs = entry.durationMs)
            }
            recordInfinitePlayed(entry)
            if (_state.value.infiniteShuffle) {
                replenishInfiniteShuffleIfNeeded()
            }
        }
    }

    /**
     * 识别或翻译进行中时，当前视频播完就暂停，不自动切到队列里的下一个，
     * 否则切换会取消正在进行的任务。任务结束后恢复连播。
     */
    private fun updateAutoAdvance() {
        val busy = _state.value.transcribing || _state.value.translating
        exoPlayer.pauseAtEndOfMediaItems = busy
    }

    fun seekMusicTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        player.seekTo(target)
        val cur = _state.value.current ?: return
        if (cur.isMusic && queue.isNotEmpty()) {
            val idx = resolveMusicQueueIndex(queue, cur.uri, player.mediaItemCount, player.currentMediaItemIndex)
            val dur = player.duration.takeIf { it > 0L } ?: cur.durationMs
            library.saveMusicProgress(cur, idx, target, durationMs = dur)
        }
    }

    /** 记录当前播放进度，离开播放页或切换视频时调用。 */
    fun savePosition(sync: Boolean = false) {
        if (cleared) return
        val entry = _state.value.current ?: return
        if (player.mediaItemCount == 0) return
        val duration = player.duration.takeIf { it > 0 } ?: entry.durationMs
        val pos = if (entry.isLive) 0L else player.currentPosition.coerceAtLeast(0L)
        val updatedEntry = entry.copy(durationMs = if (entry.isLive) 0 else duration)
        if (entry.isMusic && queue.isNotEmpty()) {
            val idx = resolveMusicQueueIndex(queue, entry.uri, player.mediaItemCount, player.currentMediaItemIndex)
            if (idx in queue.indices && queue[idx].durationMs != updatedEntry.durationMs) {
                queue = queue.toMutableList().apply { this[idx] = updatedEntry }
            }
            library.saveMusicSession(queue, idx, pos, sync = sync)
        }
        library.recordHistory(updatedEntry, pos)
        extras.saveHistoryThumbnail()
        reportPlexNow(if (player.isPlaying) "playing" else "stopped")
        com.aisub.player.sync.MultiDeviceSync.scheduleDebouncedAutoSync(getApplication())
    }

    /** 开启或停止当前直播频道的录屏（支持同步导出实时 AI 字幕 .srt） */
    fun toggleLiveRecording() {
        val app = getApplication<Application>()
        val recState = com.aisub.player.live.LiveRecorder.state.value
        if (recState.recording) {
            com.aisub.player.live.LiveRecorder.stop(app, _state.value.cues)
            return
        }
        val cur = _state.value.current ?: return
        if (!cur.isLive) return
        val mpvHook: ((java.io.File) -> (() -> Unit)?)? = mpvPlayer?.takeIf { usingMpv }?.let { m ->
            { outFile ->
                if (m.setStreamRecordPath(outFile.absolutePath)) {
                    { m.setStreamRecordPath("") }
                } else null
            }
        }
        val startCueMs = (subtitleTime() - _state.value.effectiveSubtitleDelayMs).coerceAtLeast(0L)
        com.aisub.player.live.LiveRecorder.start(
            context = app,
            streamUrl = cur.uri,
            channelTitle = cur.displayTitle,
            startCueTimeMs = startCueMs,
            mpvStreamRecordStarter = mpvHook,
        )
    }

    fun stopLiveRecordingIfActive() {
        if (com.aisub.player.live.LiveRecorder.state.value.recording) {
            com.aisub.player.live.LiveRecorder.stop(getApplication(), _state.value.cues)
        }
    }

    /** 离开直播播放页时彻底停掉直播流（避免仅 pause 导致内核保留旧流连接和陈旧画面尺寸状态）。 */
    fun stopLivePlaybackOnExit() {
        if (_state.value.current?.isLive != true) return
        vlcLiveWatch?.cancel()
        frameWatch?.cancel()
        sawFirstFrame = false
        player.stop()
    }

    /** 离开直播播放页或后台暂停直播时，停掉直播实时字幕识别、实时翻译与自带字幕翻译，避免后台空转和残留状态。 */
    fun stopLiveTasksIfActive() {
        if (_state.value.current?.isLive != true) return
        val hadTask = transcribeJob?.isActive == true ||
            translateJob?.isActive == true ||
            captionJob?.isActive == true ||
            _state.value.liveHint != null
        if (!hadTask) return
        cancelAll()
        _state.update { it.copy(liveHint = null, progress = null) }
    }

    /** 多端同步落盘后热刷新内存中的设置 */
    fun reloadSettings() {
        val loaded = settingsRepo.load()
        val old = _state.value.settings
        _state.update { s ->
            val curUri = s.current?.uri
            val policy = if (curUri != null && manualEntryKernel[curUri] != null) manualEntryKernel[curUri]!! else loaded.preferredKernel
            s.copy(settings = loaded, selectedKernel = policy)
        }
        if (old.proxyType != loaded.proxyType || old.proxyHost != loaded.proxyHost || old.proxyPort != loaded.proxyPort ||
            old.proxyUsername != loaded.proxyUsername || old.proxyPassword != loaded.proxyPassword || old.proxyBypassCn != loaded.proxyBypassCn
        ) {
            com.aisub.player.net.AppProxy.apply(
                getApplication(),
                loaded.proxyType,
                loaded.proxyHost,
                loaded.proxyPort,
                loaded.proxyBypassCn,
                loaded.proxyUsername,
                loaded.proxyPassword,
            )
        }
    }

    /** 只给当前视频选语音语言，不改设置里的默认语言 */
    fun setVideoAsrLanguage(code: String) {
        val uri = _state.value.videoUri ?: return
        store.saveAsrLanguage(uri, code)
        _state.update { it.copy(videoAsrLanguage = code) }
    }

    fun updateSettings(s: AppSettings) {
        val old = _state.value.settings
        settingsRepo.save(s)
        _state.update { st ->
            val curUri = st.current?.uri
            val policy = if (curUri != null && manualEntryKernel[curUri] != null) manualEntryKernel[curUri]!! else s.preferredKernel
            st.copy(settings = s, selectedKernel = policy)
        }
        if (old.ttsEngine != s.ttsEngine || old.ttsVoices != s.ttsVoices || old.ttsAzure() != s.ttsAzure() || old.targetLanguage != s.targetLanguage) {
            ttsReader.reset()
        }
        if (s.ttsEnabled) ttsReader.start() else ttsReader.stop()
        if (old.proxyType != s.proxyType || old.proxyHost != s.proxyHost || old.proxyPort != s.proxyPort ||
            old.proxyUsername != s.proxyUsername || old.proxyPassword != s.proxyPassword || old.proxyBypassCn != s.proxyBypassCn
        ) {
            com.aisub.player.net.AppProxy.apply(
                getApplication(),
                s.proxyType,
                s.proxyHost,
                s.proxyPort,
                s.proxyBypassCn,
                s.proxyUsername,
                s.proxyPassword,
            )
        }
        if (old.preferredAudioLanguages != s.preferredAudioLanguages || old.preferredSubtitleLanguages != s.preferredSubtitleLanguages) {
            extras.applyTrackDefaults()
        }
        if (old.decodeMode != s.decodeMode) {
            applyDecodeModeLive(s.decodeMode)
        }
    }

    private fun applyDecodeModeLive(mode: DecodeMode) {
        val cur = _state.value.current
        // 若此前因杜比 Profile 5 自动分流至 MPV 软解，用户手动切为「硬解」时：
        // 由于安卓 MediaCodec 在 MPV 内会剥离 RPU 造成偏紫，自动切回 Media3 杜比硬解着色器管线，兼顾 4K 硬解流畅度与正常色彩
        if (mode == DecodeMode.HW &&
            cur != null &&
            !cur.isLive &&
            usingMpv &&
            isCurrentDolbyShunted &&
            manualEntryKernel[cur.uri] != PlayerKernel.MPV &&
            (mpvPlayer?.detectedDolbyProfile == 5 || mpvPlayer?.dolbyProfile5Hint == true)
        ) {
            mpvPlayer?.setHwdecPreference(mode.forceHwdecFlag)
            vlcPlayer?.setHwdecPreference(mode.forceHwdecFlag)
            switchKernel(
                target = PlayerKernel.MEDIA3,
                manual = false,
                reasonBanner = "已切换至 Media3 杜比硬解着色管线，兼顾硬解流畅度与正常色彩",
            )
            return
        }
        // 反之若在 Media3 杜比硬解管线下用户手动选了「软解」（且设备支持 GLES 3.0+），无缝切至 MPV 多核软解 + libplacebo
        if (mode == DecodeMode.SW &&
            cur != null &&
            !cur.isLive &&
            !usingExternalKernel &&
            LegacyDolbyExoBridge.shaderModeFlow.value == LegacyExoShaderMode.PROFILE_5_IPTPQC2 &&
            !isExplicitMedia3Locked(cur.uri) &&
            DolbyVisionHelper.supportsOpenGlEs3(getApplication())
        ) {
            mpvPlayer?.setHwdecPreference(mode.forceHwdecFlag)
            vlcPlayer?.setHwdecPreference(mode.forceHwdecFlag)
            switchKernel(
                target = PlayerKernel.MPV,
                manual = false,
                dolbyP5Hint = true,
                reasonBanner = "已切换至 MPV 纯软解 + libplacebo 色调映射管线",
            )
            return
        }

        val flag = mode.forceHwdecFlag
        mpvPlayer?.setHwdecPreference(flag)
        vlcPlayer?.setHwdecPreference(flag)
        if (!usingExternalKernel && cur != null && (cur.isVideo || cur.isLive) && exoPlayer.playbackState != Player.STATE_IDLE) {
            val resumePos = if (cur.isLive) C.TIME_UNSET else exoPlayer.currentPosition.coerceAtLeast(0L)
            val idx = exoPlayer.currentMediaItemIndex.coerceAtLeast(0)
            val wasPlaying = exoPlayer.playWhenReady
            _state.update { it.copy(playbackError = null, videoProblem = null) }
            exoPlayer.stop()
            if (resumePos != C.TIME_UNSET) {
                exoPlayer.seekTo(idx, resumePos)
            }
            exoPlayer.playWhenReady = wasPlaying
            exoPlayer.prepare()
        }
    }

    // ---------------- 朗读与角色 ----------------

    /** 按引擎和配置缓存引擎实例，配置变了就新建。 */
    @Synchronized
    private fun ttsEngine(type: TtsEngineType): TtsEngine {
        val settings = _state.value.settings
        val (key, region, endpoint) = settings.ttsAzure()
        val id = if (type == TtsEngineType.AZURE) "AZURE|$key|$region|$endpoint" else "SYSTEM"
        return ttsEngines.getOrPut(id) {
            when (type) {
                TtsEngineType.AZURE -> AzureTts(key, region, endpoint)
                TtsEngineType.SYSTEM -> SystemTts(getApplication())
            }
        }
    }

    /** 在线拉取（系统引擎为本机）当前目标语言可用的语音。 */
    suspend fun ttsVoices(settings: AppSettings = _state.value.settings, refresh: Boolean = false): List<TtsVoice> {
        val id = "${settings.ttsEngine}|${settings.ttsAzure()}|${settings.ttsLocale}"
        if (!refresh) voiceCache[id]?.let { return it }
        val voices = withContext(Dispatchers.IO) {
            // 设置页里还没保存的改动也要生效：用传入的配置建一个临时引擎
            val engine = if (settings == _state.value.settings) ttsEngine(settings.ttsEngine) else when (settings.ttsEngine) {
                TtsEngineType.AZURE -> settings.ttsAzure().let { (k, r, e) -> AzureTts(k, r, e) }
                TtsEngineType.SYSTEM -> ttsEngine(TtsEngineType.SYSTEM)
            }
            engine.voices(settings.ttsLocale)
        }
        voiceCache[id] = voices
        return voices
    }

    /** 试听某个语音。 */
    suspend fun previewVoice(voice: String?, settings: AppSettings = _state.value.settings) {
        val sample = _state.value.cues.firstOrNull { !it.translation.isNullOrBlank() }?.translation
            ?: sampleText(settings.ttsLocale)
        val file = java.io.File(getApplication<Application>().cacheDir, "tts-preview." + if (settings.ttsEngine == TtsEngineType.AZURE) "mp3" else "wav")
        withContext(Dispatchers.IO) {
            val engine = if (settings.ttsEngine == TtsEngineType.AZURE) settings.ttsAzure().let { (k, r, e) -> AzureTts(k, r, e) }
            else ttsEngine(TtsEngineType.SYSTEM)
            engine.synthesize(sample, voice, settings.ttsLocale, file)
        }
        previewPlayer?.release()
        previewPlayer = android.media.MediaPlayer().apply {
            setDataSource(file.path)
            prepare()
            setOnCompletionListener { it.release(); if (previewPlayer === it) previewPlayer = null }
            start()
        }
    }

    private fun sampleText(locale: String?) = when {
        locale == null -> "Hello, this is a voice preview."
        locale.startsWith("zh") -> "你好，这是一段试听。"
        locale.startsWith("ja") -> "こんにちは、これは試聴です。"
        locale.startsWith("ko") -> "안녕하세요, 미리 듣기입니다."
        else -> "Hello, this is a voice preview."
    }

    /** 创建支持故障回退的翻译器，并在发生切换时弹出明确提示。 */
    private fun buildTranslator(settings: AppSettings, notifyFallback: Boolean = true): Translator? =
        settings.createTranslator { from, to, _ ->
            val msg = "${from.label}不可用，已自动回退到 ${to.label}"
            android.util.Log.w("Voxtitle", msg)
            if (notifyFallback) extras.emit(msg)
        }

    /** 用翻译服务的大模型识别每句台词的角色，并按性别自动分配语音。 */
    fun detectRoles() {
        val uri = _state.value.videoUri ?: return
        if (roleJob?.isActive == true) return
        val settings = _state.value.settings
        val translator = buildTranslator(settings) ?: run {
            _state.update { it.copy(error = settings.translatorProblem() ?: "翻译服务配置不完整") }
            return
        }
        val cues = _state.value.cues
        if (cues.isEmpty()) return
        roleJob = viewModelScope.launch {
            try {
                _state.update { it.copy(roleStatus = "正在识别角色…") }
                val (roles, assigned) = RoleDetector.detect(translator, cues, _state.value.roles) { done, total ->
                    _state.update { it.copy(roleStatus = "正在识别角色 $done/$total…") }
                }
                // 自动配音：拿不到语音列表时先不分配，用默认语音朗读
                val voices = runCatching { ttsVoices() }.getOrDefault(emptyList())
                val withVoices = RoleDetector.autoAssign(roles, voices, settings.ttsEngine.name)
                _state.update { s ->
                    s.copy(
                        cues = s.cues.map { c -> c.copy(speaker = assigned[c.id]) },
                        roles = withVoices,
                        roleStatus = null,
                        status = "识别出 ${withVoices.size} 个角色",
                    )
                }
                persistCues(uri)
                store.saveRoles(uri, withVoices)
                ttsReader.reset()
            } catch (e: CancellationException) {
                _state.update { it.copy(roleStatus = null) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(roleStatus = null, error = "识别角色失败：${e.message}") }
            }
        }
    }

    fun setRoleVoice(roleId: String, voice: String) {
        val uri = _state.value.videoUri ?: return
        val engine = _state.value.settings.ttsEngine.name
        _state.update { s -> s.copy(roles = s.roles.map { if (it.id == roleId) it.copy(voice = voice, voiceEngine = engine) else it }) }
        store.saveRoles(uri, _state.value.roles)
        ttsReader.reset()
    }

    /** 当前引擎下按性别重新给所有角色分配语音。 */
    fun reassignVoices() {
        val uri = _state.value.videoUri ?: return
        viewModelScope.launch {
            try {
                val voices = ttsVoices()
                val engine = _state.value.settings.ttsEngine.name
                val cleared = _state.value.roles.map { it.copy(voice = null, voiceEngine = null) }
                _state.update { it.copy(roles = RoleDetector.autoAssign(cleared, voices, engine)) }
                store.saveRoles(uri, _state.value.roles)
                ttsReader.reset()
            } catch (e: Exception) {
                _state.update { it.copy(error = "获取语音列表失败：${e.message}") }
            }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null, failedTask = null) }

    /**
     * 生成字幕：从当前播放位置开始识别，识别一段、翻译一段，播放到哪里字幕就出现在哪里；
     * 拖动进度条到还没识别的地方，马上改从那里开始；识别到结尾后再回头补前面的。
     * 直播流只识别正在播出的内容（见 [runLive]）。
     * @param alsoTranslate 不看自动翻译设置，识别的同时一定翻译（播放页的一键字幕按钮）
     * @param resume 接着上次没识别完的继续，不清空已有字幕
     */
    fun generateSubtitles(alsoTranslate: Boolean = false, resume: Boolean = false) {
        // 已经识别了一部分（中途退出、失败、网盘视频只识别了播放位置之后）：再点一次是接着识别没识别的部分，
        // 不清空重来；换了识别引擎或视频语言才从头识别
        val key = _state.value.asrSettings.let { "${it.asrEngine}/${it.asrLanguage}" }
        val partial = _state.value.current?.isLive != true && coverageActive && _state.value.cues.isNotEmpty() &&
            (coverageKey == null || coverageKey == key)
        val keep = resume || partial
        val uri = _state.value.videoUri ?: return
        if (transcribeJob?.isActive == true) return
        remoteAsrSuspended = false
        gapWatch?.cancel()
        if (!resume) lastAlsoTranslate = alsoTranslate
        coverageKey = key
        val live = _state.value.current?.isLive == true
        translateJob?.cancel()
        // 手动改用语音识别：停掉直播自带字幕的翻译
        captionJob?.cancel()
        // 语音识别前先为原有字幕留底备份，确保随时可以恢复原字幕
        if (!live && _state.value.cues.isNotEmpty()) {
            store.saveOriginalBackupIfAbsent(uri, _state.value.cues)
            _state.update { it.copy(hasOriginalSubtitleBackup = store.hasOriginalBackup(uri)) }
        }
        if (!keep || live) {
            coverage.clear()
            coverageActive = !live
            store.clearCoverage(uri)
            _state.update { it.copy(cues = emptyList(), liveClock = null, asrInfo = null, translateInfo = null) }
        }
        _state.update { it.copy(transcribing = true, error = null, failedTask = null) }
        nextCueId = (_state.value.cues.maxOfOrNull { it.id } ?: 0) + 1
        updateAutoAdvance()

        transcribeJob = viewModelScope.launch {
            // 识别出第一句之后才在播放页顶部显示用的识别服务（没识别出东西就不显示）
            var asrInfoWatch: Job? = null
            try {
                _state.value.current?.takeIf { VlcPlayer.needsVlc(it.title) }?.let {
                    throw IllegalStateException("光盘镜像（ISO）暂不支持 AI 识别字幕，可以用「在线下载字幕」或选择字幕文件")
                }
                val baseSettings = _state.value.asrSettings
                val candidates = baseSettings.candidateAsrEngines()
                if (candidates.isEmpty()) {
                    throw IllegalStateException(baseSettings.asrProblem() ?: "没有可用的语音识别引擎")
                }
                val wantsTranslate = baseSettings.autoTranslate || alsoTranslate
                val translate = wantsTranslate && baseSettings.createTranslator() != null
                val geminiCanTranslateInline = wantsTranslate && AsrEngine.GEMINI in candidates && baseSettings.asrProblemFor(AsrEngine.GEMINI) == null
                if (wantsTranslate && !translate && !geminiCanTranslateInline) {
                    // 要翻译但翻译服务没设置好：说出来，不要只出原文让人以为翻译坏了
                    _state.update { it.copy(error = "字幕不会翻译：${baseSettings.translatorProblem() ?: "翻译服务没有设置好"}。到「设置 → 字幕翻译」改好后，点「翻译」补上", failedTask = Task.TRANSLATE) }
                }
                inlineTranslate = translate || wantsTranslate
                if (translate) startTranslation()

                // 支持流式的云端引擎若 WebSocket 流式无响应或被代理拦截，先自动退回同一引擎的 HTTPS 分段识别，再退回下一个候选引擎
                val attempts = buildList {
                    for (engineChoice in candidates) {
                        val cs = if (engineChoice == baseSettings.asrEngine) baseSettings else baseSettings.copy(asrEngine = engineChoice)
                        add(cs)
                        if (useStreaming(cs)) {
                            add(cs.copy(streamingAsr = false))
                        }
                    }
                }

                var lastError: Exception? = null
                for ((idx, candidateSettings) in attempts.withIndex()) {
                    ensureActive()
                    val engineChoice = candidateSettings.asrEngine
                    if (idx > 0) {
                        val prev = attempts[idx - 1].asrEngine
                        val notice = if (prev == engineChoice) {
                            "${engineChoice.label} 流式识别无响应，已自动切换为分段识别"
                        } else {
                            "${prev.label} 识别失败，已自动回退到 ${engineChoice.label}"
                        }
                        android.util.Log.w("Voxtitle", notice, lastError)
                        extras.emit(notice)
                    } else if (engineChoice != baseSettings.asrEngine) {
                        val notice = "${baseSettings.asrEngine.label} 未配置，已自动回退到 ${engineChoice.label}"
                        extras.emit(notice)
                    }
                    try {
                        val localModel = ModelCatalog.byId(candidateSettings.localModel)
                        if (candidateSettings.asrEngine == AsrEngine.LOCAL && !models.isReady(localModel)) {
                            models.ensure(localModel, candidateSettings.modelBaseUrl) { msg, p ->
                                _state.update { it.copy(status = msg, progress = p) }
                            }
                        }
                        val streaming = useStreaming(candidateSettings)
                        val engineName = (if (candidateSettings.asrEngine == AsrEngine.LOCAL) localModel.label else candidateSettings.asrEngine.label) +
                            if (streaming) " 流式" else ""
                        // 播放页顶部显示用的是哪家、哪个模型（流式识别的模型由引擎自己定，不写）
                        val asrModel = candidateSettings.asrValue(candidateSettings.asrEngine, "model").takeIf { !streaming && candidateSettings.asrEngine != AsrEngine.LOCAL && it.isNotEmpty() }
                        val asrInfo = "识别：$engineName" + (asrModel?.let { " · $it" } ?: "")
                        // Gemini 流式：先说清字幕时间是估的
                        val note = if (streaming && candidateSettings.asrEngine == AsrEngine.GEMINI) "；$GEMINI_STREAMING_NOTE" else ""
                        _state.update { it.copy(status = "正在识别语音（$engineName）…$note", progress = 0f, streamingAsr = streaming) }
                        asrInfoWatch?.cancel()
                        val cuesBefore = _state.value.cues.size
                        asrInfoWatch = launch {
                            _state.map { it.cues.size }.first { it > cuesBefore }
                            _state.update { s ->
                                val inlineTrInfo = if (!streaming && candidateSettings.asrEngine == AsrEngine.GEMINI && wantsTranslate && s.translateInfo == null && s.cues.any { !it.translation.isNullOrBlank() }) {
                                    "翻译：Gemini" + (asrModel?.let { " · $it" } ?: "")
                                } else s.translateInfo
                                s.copy(asrInfo = asrInfo, translateInfo = inlineTrInfo)
                            }
                        }
                        if (live) runLive(candidateSettings) else runOnDemand(candidateSettings, uri)
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: com.aisub.player.asr.SourceReadException) {
                        // 读取媒体音频源本身出错时，切换识别引擎也无法读源，直接抛给外层提示
                        throw e
                    } catch (e: Exception) {
                        if (!isActive) throw CancellationException("cancelled")
                        lastError = e
                        android.util.Log.w("Voxtitle", "语音识别引擎 ${engineChoice.label}（streaming=${useStreaming(candidateSettings)}）失败", e)
                        if (idx == attempts.lastIndex) throw e
                    }
                }
                ensureActive()
                if (!live) {
                    if (!remoteAsrSuspended) {
                        val count = _state.value.cues.size
                        _state.update { it.copy(status = "识别完成，共 $count 条字幕", progress = null) }
                    }
                    persistCues(uri)
                    saveSidecar()
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(status = "已取消", progress = null) }
                _state.value.videoUri?.let { if (!live) persistCues(it) }
                throw e
            } catch (e: Exception) {
                // 取消时被中断的网络请求会抛 IOException，不算失败
                if (!isActive) {
                    _state.update { it.copy(status = "已取消", progress = null) }
                    _state.value.videoUri?.let { if (!live) persistCues(it) }
                    throw CancellationException("cancelled")
                }
                android.util.Log.e("Voxtitle", "识别失败", e)
                _state.update { it.copy(status = "识别失败", progress = null, error = e.message ?: e.toString(), failedTask = Task.TRANSCRIBE) }
                _state.value.videoUri?.let { if (!live) persistCues(it) }
            } finally {
                asrInfoWatch?.cancel()
                _state.update { it.copy(transcribing = false, streamingAsr = false) }
                updateAutoAdvance()
            }
        }
    }

    /**
     * 按已识别的范围往前推进：从播放位置开始，到结尾后回头补前面没识别的。
     *
     * 网盘、NAS 等远程视频：识别要另外下载一遍视频，所以只领先播放 [REMOTE_AHEAD_MS]，
     * 领先够了就停下断开连接，播放追到只剩 [REMOTE_RESUME_MS] 时再接着识别；也不回头补播放位置之前的。
     * 这样流量和只看视频差不多，也不和播放抢带宽。
     */
    private suspend fun runOnDemand(settings: AppSettings, uri: Uri) {
        val dispatcher = if (settings.asrEngine == AsrEngine.LOCAL) Dispatchers.Default else Dispatchers.IO
        val remote = _state.value.current?.let { isRemote(it) } == true
        var duration = player.duration
        var tries = 0
        while (duration <= 0 && tries++ < 20) { delay(200); duration = player.duration }
        if (duration <= 0) duration = UNKNOWN_END
        coverageLimit = duration
        var cursor = player.currentPosition - LEAD_IN_MS
        var waiting = false
        var readFailures = 0
        while (true) {
            coroutineContext.ensureActive()
            if (coverage.isFull(duration)) break
            val gap = if (remote) {
                val position = player.currentPosition
                // 从播放位置到结尾都识别过了：结束（不然一直算"识别中"，播完不会自动放下一集）；
                // 前面没识别的部分：用户启动识别后，拖回去时接着识别（[startGapWatch]）
                val ahead = coverage.nextGap((position - LEAD_IN_MS).coerceAtLeast(0), duration) ?: run {
                    startGapWatch(uri)
                    break
                }
                ahead.takeIf { it.first < position + REMOTE_RESUME_MS }
            } else {
                coverage.nextGap(cursor.coerceAtLeast(0), duration) ?: coverage.nextGap(0, duration) ?: break
            }
            if (gap == null) {
                // 远程视频/音频已经领先播放够多了：播放暂停或离开播放页时先收尾退出，由 gapWatch 在恢复播放后无缝续上，避免常驻通知栏
                if (!player.isPlaying) {
                    remoteAsrSuspended = true
                    _state.update { it.copy(status = "已识别当前进度，恢复播放后继续", progress = null) }
                    startGapWatch(uri)
                    break
                }
                if (!waiting) {
                    waiting = true
                    _state.update { it.copy(status = "已识别到播放位置之后几分钟，跟着播放继续识别（省流量）") }
                }
                delay(1000)
                continue
            }
            if (waiting) {
                waiting = false
                _state.update { it.copy(status = "正在识别语音…") }
            }
            val coveredBefore = coverage.coveredMs(duration)
            val restartAt = try {
                withContext(dispatcher) { recognizeRange(settings, uri, gap.first, gap.second, duration, remote) }
            } catch (e: com.aisub.player.asr.SourceReadException) {
                // 网盘、NAS 读到一半断了（网络抖动、直链过期）：换个新直链，从断开的地方接着识别
                persistCues(uri)
                if (remote && !player.isPlaying) {
                    remoteAsrSuspended = true
                    _state.update { it.copy(status = "已暂停识别，恢复播放后继续", progress = null) }
                    startGapWatch(uri)
                    break
                }
                // 断开前识别了不少：不算连续失败
                if (coverage.coveredMs(duration) > coveredBefore + 30_000) readFailures = 0
                val cloud = CloudRegistry.isCloud(uri.toString())
                // 播放正常、识别这一路被拒（115 等网盘限制同时连接时是 403，换新直链也一样）：多等一会儿再试，别一直连
                val refused = e.httpCode in REFUSED_CODES
                if (++readFailures > REMOTE_READ_RETRIES) {
                    val why = if (refused) "网盘拒绝了识别另开的连接（HTTP ${e.httpCode}），播放那一路不受影响。" else "${e.message}\n"
                    throw com.aisub.player.asr.SourceReadException("$why$CONCURRENCY_HINT。可以先下载到手机再识别", e)
                }
                android.util.Log.w("Voxtitle", "识别时读取视频中断（第 $readFailures 次），重连：${e.message}")
                if (cloud) CloudRegistry.invalidate(uri.toString())
                val wait = if (refused) 10_000L * readFailures else 2_000L * readFailures
                val reason = e.httpCode?.let { "HTTP $it" + if (refused) "，服务器拒绝了识别另开的连接" else "" } ?: "网络断了或太慢"
                _state.update { it.copy(status = "读取视频中断（$reason），${wait / 1000} 秒后重连…") }
                delay(wait)
                continue
            }
            readFailures = 0
            persistCues(uri)
            cursor = restartAt ?: gap.second
        }
    }

    /**
     * 识别 [from, to) 这一段。播放位置跳到了这一段够不到、也没识别过的地方时提前结束，返回新的位置；
     * 正常识别完（或到视频结尾）返回 null。识别过的范围记入 [coverage]。
     */
    private suspend fun recognizeRange(
        settings: AppSettings, uri: Uri, from: Long, to: Long, duration: Long, remote: Boolean = false,
    ): Long? {
        val ctx = coroutineContext
        val consumed = java.util.concurrent.atomic.AtomicLong(0)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val seekTo = java.util.concurrent.atomic.AtomicLong(-1)
        val sampleRate = Transcriber.SAMPLE_RATE
        val frontier = { from + consumed.get() * 1000 / sampleRate }
        var readError: com.aisub.player.asr.SourceReadException? = null

        val watcher = viewModelScope.launch(Dispatchers.Main) {
            var ticks = 0
            while (true) {
                delay(400)
                val p = player.currentPosition
                val away = p in 0 until duration && !coverage.contains(p) && (p < from - 1500 || p > frontier() + AHEAD_MS)
                if (away) {
                    seekTo.set(p)
                    stop.set(true)
                    break
                }
                // 远程视频领先播放够多了：先停下，断开这一路下载
                if (remote && p >= 0 && frontier() > p + REMOTE_AHEAD_MS) {
                    stop.set(true)
                    break
                }
                // 识别很长时每隔一会儿存一次，中途退出也不会白识别
                if (++ticks % 50 == 0) persistCues(uri)
            }
        }
        try {
            createEngine(settings).use { engine ->
                val cancelHandle = ctx.job.invokeOnCompletion { engine.cancel() }
                try {
                    val onCue: (Cue) -> Unit = { c ->
                        val start = c.startMs + from
                        // 已经取消（换了语言重新识别等）：正在识别的这一段出来的结果不要，免得混进新的字幕
                        if (start < to && ctx.isActive) addCues(listOf(c.copy(startMs = start, endMs = c.endMs + from)))
                    }
                    var lastProgress = 0L
                    try {
                        AudioDecoder(getApplication(), uri, authDataSourceFactory(getApplication())).decode(
                            startMs = from,
                            isActive = { ctx.isActive && !stop.get() },
                            onProgress = {},
                            onChunk = { chunk ->
                                engine.accept(chunk, onCue)
                                val n = consumed.addAndGet(chunk.size.toLong())
                                if (from + n * 1000 / sampleRate >= to) stop.set(true)
                                val now = System.currentTimeMillis()
                                if (duration < UNKNOWN_END && now - lastProgress > 500) {
                                    lastProgress = now
                                    val done = coverage.coveredMs(duration) + n * 1000 / sampleRate
                                    _state.update { it.copy(progress = (done.toFloat() / duration).coerceIn(0f, 1f)) }
                                }
                            },
                        )
                    } catch (e: com.aisub.player.asr.SourceReadException) {
                        // 远程视频读到一半断了：已经解码的部分照样识别完、记下来，由 [runOnDemand] 从断开处重连
                        if (!remote) throw e
                        readError = e
                    }
                    if (ctx.isActive) engine.finish(onCue)
                } finally {
                    cancelHandle.dispose()
                }
            }
            if (!ctx.isActive) return null
            readError?.let {
                if (frontier() > from) coverage.add(from, minOf(frontier(), to))
                throw it
            }
            // 没被打断就是一直解码到了音轨结尾；被打断或到了这一段的终点，就只算解码到的部分
            val reachedEnd = !stop.get()
            coverage.add(from, if (reachedEnd) maxOf(duration, frontier()) else minOf(frontier(), to))
            return seekTo.get().takeIf { it >= 0 }
        } finally {
            watcher.cancel()
        }
    }

    /**
     * 直播实时字幕，所有时间都放在同一条时间轴上（屏幕播放器的位置，见 [LiveTimeline]）：
     * 1. 另开一个不出声的播放器，用和屏幕播放器完全一样的条目（类型、请求头）在直播最新处解码声音，
     *    它天然比屏幕上的画面早十几秒；
     * 2. 解码时定期记下"音频第几毫秒 ↔ 直播内容位置"（[LiveAnchors]），识别出的每句都换算成屏幕播放器上的开始、结束时间；
     * 3. 字幕按屏幕播放器的位置显示，和画面用同一个时钟。字幕赶不上画面时把画面再往回拖一点（只拖一两次）；
     * 4. 原文先显示，译文由实时翻译（[translateLoop]）按播放位置就近补上。
     * 换算不了时间的直播流（普通 HTTP 流、VLC 内核）退回按到达先后显示。
     */
    private suspend fun runLive(settings: AppSettings) {
        val entry = _state.value.current ?: return
        val vlcMode = usingVlc
        val arrivalMode = usingExternalKernel
        val item = itemOf(entry)
        val anchors = LiveAnchors()
        liveDelayAdded = 0
        liveDelayChangedAt = 0
        _state.update {
            it.copy(
                cues = emptyList(), progress = null,
                status = if (vlcMode) "正在从 VLC 内核获取实时音频…" else "正在连接直播的声音…",
                liveClock = if (arrivalMode) LiveClock.Arrival(android.os.SystemClock.elapsedRealtime()) else LiveClock.Stream,
            )
        }
        val incoming = java.util.concurrent.ConcurrentLinkedQueue<Pair<Cue, Long>>()
        val dispatcher = if (settings.asrEngine == AsrEngine.LOCAL) Dispatchers.Default else Dispatchers.IO
        // 识别引擎收到的音频总长（样本数）；重连后接着往后数，字幕的时间都相对它
        val samples = java.util.concurrent.atomic.AtomicLong(0)
        val heard = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastError: String? = null

        val watchdog = com.aisub.player.live.LiveWatchdog(
            android.os.SystemClock.elapsedRealtime(),
            language = settings.asrLanguage.takeIf { it != "auto" }?.let { com.aisub.player.asr.AsrLanguages.label(it) },
            streaming = _state.value.streamingAsr,
            onDevice = settings.asrEngine == AsrEngine.LOCAL,
            vlcKernel = vlcMode,
        )
        val shower = viewModelScope.launch {
            val waiting = ArrayList<Pair<Cue, Long>>()
            val state = LivePublishState()
            var tick = 0
            while (true) {
                delay(100)
                val now = android.os.SystemClock.elapsedRealtime()
                if (heard.getAndSet(false)) {
                    if (_state.value.cues.isEmpty() && _state.value.liveHint == null) {
                        _state.update { it.copy(status = "已连上直播，正在识别…（第一句要等几秒）") }
                    }
                    watchdog.audio(now)
                }
                val before = waiting.size
                while (true) waiting.add(incoming.poll() ?: break)
                if (waiting.size > before) watchdog.cue(now)
                if (waiting.isNotEmpty()) publishLive(waiting, anchors, state)
                // 每秒看一次：一直没有字的时候在画面上说明原因
                if (++tick % 10 == 0) {
                    val hint = watchdog.hint(now)
                    if (hint != _state.value.liveHint) {
                        _state.update { it.copy(liveHint = hint, status = hint ?: if (it.cues.isEmpty()) "正在识别…" else "实时字幕") }
                    }
                }
            }
        }
        try {
            withContext(dispatcher) {
                createEngine(settings, live = true).use { engine ->
                    (engine as? com.aisub.player.asr.cloud.ChunkedCloudEngine)?.apply {
                        useChunks(
                            if (vlcMode) LIVE_VLC_FIRST_CHUNK_SEC else LIVE_FIRST_CHUNK_SEC,
                            if (vlcMode) LIVE_VLC_CHUNK_SEC else LIVE_CHUNK_SEC,
                        )
                        useLiveTimeout(25)
                    }
                    val cancelHandle = coroutineContext.job.invokeOnCompletion { engine.cancel() }
                    val onCue: (Cue) -> Unit = { incoming.add(it to android.os.SystemClock.elapsedRealtime()) }
                    // 解码和识别分开两条线程：识别引擎会等（流式识别控制发送速度、断线重连，
                    // 分段识别在途太多时等结果），不能卡住解码线程，不然收不到新的声音，
                    // 画面上会误报「声音断了」，卡久了解码器还会掉出直播窗口、真的断开重连
                    val pending = java.util.concurrent.LinkedBlockingQueue<FloatArray>()
                    val decodingDone = java.util.concurrent.atomic.AtomicBoolean(false)
                    val feeder = launch(Dispatchers.IO) {
                        while (true) {
                            val chunk = pending.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            if (chunk == null) {
                                if (decodingDone.get()) break else continue
                            }
                            // 重连了：断开前没说完的那段先识别完，不和重连后的声音连成一句（本地识别才能接着用，云端的分段会自己断开）
                            if (chunk === LIVE_RECONNECTED) {
                                if (engine is Transcriber) engine.finish(onCue)
                                continue
                            }
                            engine.accept(chunk, onCue)
                        }
                    }
                    try {
                        if (vlcMode) {
                            val v = vlc()
                            var firstLogged = false
                            val startedAt = System.currentTimeMillis()
                            android.util.Log.i("Voxtitle", "直播声音：通过 VLC 原生音频回调直取 16kHz 单声道音频（单连接模式） ${entry.uri}")
                            try {
                                v.setAsrAudioConsumer(
                                    onChunk = { chunk ->
                                        if (!firstLogged) {
                                            firstLogged = true
                                            android.util.Log.i("Voxtitle", "VLC 直播音频分流已就绪，${System.currentTimeMillis() - startedAt} ms 收到首段 16kHz PCM")
                                        }
                                        samples.addAndGet(chunk.size.toLong())
                                        heard.set(true)
                                        // 限制待识别队列最多缓存约 30 秒音频，兼顾 32 位 Android 6.0 老电视内存与实时性
                                        while (pending.size > LIVE_VLC_MAX_PENDING_CHUNKS) {
                                            pending.poll()
                                        }
                                        pending.offer(chunk)
                                    },
                                    onDiscontinuity = {
                                        pending.offer(LIVE_RECONNECTED)
                                    },
                                )
                                while (coroutineContext.isActive && usingVlc && _state.value.current?.uri == entry.uri) {
                                    delay(250)
                                }
                            } finally {
                                v.setAsrAudioConsumer(null, null)
                            }
                        } else {
                        // 直播流断了或一连上就结束时，重连几次
                        var quickEnds = 0
                        var connects = 0
                        while (coroutineContext.isActive && quickEnds < 3) {
                            val startedAt = System.currentTimeMillis()
                            // 收不到新声音太久就断开重连：解码器可能卡住了（不报错也不结束）
                            val lastAudioAt = java.util.concurrent.atomic.AtomicLong(startedAt)
                            val gotAudio = java.util.concurrent.atomic.AtomicBoolean(false)
                            val stalled = java.util.concurrent.atomic.AtomicBoolean(false)
                            android.util.Log.i("Voxtitle", "直播声音：第 ${++connects} 次连接 ${entry.uri}")
                            if (connects > 1) pending.add(LIVE_RECONNECTED)
                            val baseMs = samples.get() * 1000 / Transcriber.SAMPLE_RATE
                            anchors.newSegment(baseMs)
                            var lastWall = -1L
                            var lastMs = -1L
                            var anchorCount = 0
                            try {
                                com.aisub.player.asr.ExoAudioDecoder(
                                    getApplication(), Uri.parse(entry.uri), authDataSourceFactory(getApplication()),
                                    mediaItem = item, lowestBitrate = true, diagnostics = true,
                                    onTick = { p, ms ->
                                        // 解码器在追缓冲时一下子解出很多，这时读到的位置不准；
                                        // 只在它停下来等新数据、或按正常速度解码时记锚点
                                        val wall = android.os.SystemClock.elapsedRealtime()
                                        val steady = lastWall >= 0 && (ms == lastMs || kotlin.math.abs((ms - lastMs) - (wall - lastWall)) <= 200)
                                        lastWall = wall
                                        lastMs = ms
                                        if (steady && ms > 0) LiveTimeline.keyOf(p)?.let {
                                            anchors.add(baseMs + ms, it)
                                            // 诊断：对照点（识别用的音频时间 ↔ 直播内容位置）
                                            if (anchorCount++ % 10 == 0) {
                                                android.util.Log.i("Voxtitle-map", "对照点 音频 ${baseMs + ms} → 分片 ${it.seq} +${it.ms}ms；解码器进度 ${p.currentPosition} 离直播最新处 ${p.currentLiveOffset}ms")
                                            }
                                        }
                                    },
                                ).decode(
                                    isActive = {
                                        val limit = if (gotAudio.get()) LIVE_AUDIO_STALL_MS else LIVE_AUDIO_FIRST_MS
                                        val quiet = System.currentTimeMillis() - lastAudioAt.get()
                                        if (quiet > limit && stalled.compareAndSet(false, true)) {
                                            android.util.Log.w("Voxtitle", "直播声音：${quiet / 1000} 秒没收到新声音，断开重连")
                                        }
                                        coroutineContext.isActive && !stalled.get()
                                    },
                                    onProgress = {},
                                    onChunk = { chunk ->
                                        if (!gotAudio.getAndSet(true)) {
                                            android.util.Log.i("Voxtitle", "直播声音：连上了，${System.currentTimeMillis() - startedAt} ms 收到第一段")
                                        }
                                        lastAudioAt.set(System.currentTimeMillis())
                                        samples.addAndGet(chunk.size.toLong())
                                        heard.set(true)
                                        pending.add(chunk)
                                    },
                                )
                                if (stalled.get()) lastError = "直播声音卡住了"
                                else if (coroutineContext.isActive) android.util.Log.w("Voxtitle", "直播声音：直播流结束了，重连")
                            } catch (e: java.io.IOException) {
                                // 直播流断开、解不了：记下原因，重连
                                if (!coroutineContext.isActive) throw e
                                android.util.Log.w("Voxtitle", "直播声音解码中断：${e.message}")
                                lastError = e.message
                            }
                            if (System.currentTimeMillis() - startedAt < 10_000) quickEnds++ else quickEnds = 0
                            delay(500)
                        }
                        }
                        // 等识别把已经收到的声音处理完
                        decodingDone.set(true)
                        feeder.join()
                        if (coroutineContext.isActive) engine.finish(onCue)
                    } finally {
                        decodingDone.set(true)
                        feeder.cancel()
                        cancelHandle.dispose()
                    }
                }
            }
            if (!vlcMode) {
                delay(2000)
                if (_state.value.cues.isEmpty() && lastError != null) {
                    throw java.io.IOException("直播的声音连不上：$lastError。$CONCURRENCY_HINT；单连接直播源可切换为「VLC 内核」直接生成字幕，或有自带字幕时改用「翻译自带字幕」")
                }
                _state.update { it.copy(status = "直播字幕已停止：直播的声音断了" + (lastError?.let { "（$it）" } ?: "")) }
            }
        } finally {
            shower.cancel()
            // 时钟留着：已有字幕的时间是按它算的，清掉后会按播放器的窗口位置比，旧字幕反复冒出来。
            // 换台、重新识别、改看自带字幕时各自会重设
            _state.update { it.copy(liveHint = null) }
            if (liveDelayAdded > 0) restoreLivePlayback(entry)
        }
    }

    /** 直播字幕上屏过程中要记住的东西（只在主线程用） */
    private class LivePublishState {
        /** 按到达先后显示时，上一句的开始时间 */
        var lastStart = Long.MIN_VALUE

        /** 按到达先后显示时，上一句的结束时间 */
        var lastEnd = 0L

        /** 换算出的时间明显不对的次数，多了就不再换算 */
        var badMappings = 0
    }

    /** 已经识别出的直播字幕：换算到屏幕播放器的时间上，加进字幕列表。换算不了的先留在 [waiting] 里等锚点。 */
    private fun publishLive(waiting: MutableList<Pair<Cue, Long>>, anchors: LiveAnchors, ps: LivePublishState) {
        val clock = _state.value.liveClock ?: return
        val wall = android.os.SystemClock.elapsedRealtime()
        val shown = ArrayList<Cue>()
        if (clock == LiveClock.Stream) {
            val now = LiveTimeline.periodPosition(exoPlayer)
            var latest = Long.MIN_VALUE
            val mapped = ArrayList<Pair<Cue, Long>>()
            val it = waiting.iterator()
            while (it.hasNext()) {
                val (c, arrivedAt) = it.next()
                val start = anchors.keyAt(c.startMs)?.let { k -> LiveTimeline.positionOf(k, exoPlayer) }
                if (start == null) {
                    // 等了十几秒还换算不了：这个直播流对不上时间，改成按到达先后显示
                    if (wall - arrivedAt > LIVE_MAP_TIMEOUT_MS) return switchToArrival(waiting, ps, "这个直播流对不上时间")
                    continue
                }
                it.remove()
                if (start !in now - 60_000..now + 180_000) {
                    if (++ps.badMappings >= 3) return switchToArrival(waiting, ps, "换算出的时间不对")
                    continue
                }
                ps.badMappings = 0
                // 诊断：这句字幕换算到屏幕上的时间，和它到达时屏幕播到哪了（差为负 = 程序认为字幕晚了）
                android.util.Log.i("Voxtitle-map", "字幕 音频 ${c.startMs} → 屏幕 $start，屏幕现在 $now（差 ${start - now}ms）；屏幕离直播最新处 ${exoPlayer.currentLiveOffset}ms「${c.text.take(12)}」")
                mapped += c to start
                latest = maxOf(latest, now + LIVE_SAFETY_MS - start)
            }
            // 字幕赶不上画面：画面再往回拖一点，这几句和之后的字幕就都能赶在画面之前准备好
            val after = if (latest > 0 && delayLive(latest)) LiveTimeline.periodPosition(exoPlayer) else now
            for ((c, start) in mapped) {
                val length = (c.endMs - c.startMs).coerceIn(LIVE_MIN_CUE_MS, 8_000)
                // 还是晚了（画面已经播过这句）也显示出来，从现在开始
                val from = maxOf(start, after)
                shown += Cue(nextCueId++, from, from + length, c.text, c.translation)
            }
        } else {
            val now = wall - (clock as LiveClock.Arrival).baseMs
            if (usingVlc) {
                // VLC 原生音频回调是和画面同步的实时流：
                // 1) ps.lastStart 只锚定「当前已上屏的首句开始时间」，绝不让之前拆分出的未来句把新到达的句子不断往后推；
                // 2) 若前一句刚上屏不久（<=600ms），留 600ms 可见余量后再切新句；否则立即在 now 上屏；
                // 3) 同一句被 CueSplitter 拆成多行同时到达时，中间行压缩到 900~1800ms，最后一行保留至少 4.5s 余量等待译文返回（下一句到达时自动裁尾）。
                var cursor = if (ps.lastStart != Long.MIN_VALUE && ps.lastStart <= now) {
                    maxOf(now, ps.lastStart + 600L)
                } else {
                    now
                }
                val lastIdx = waiting.lastIndex
                var naturalEnd = cursor
                waiting.forEachIndexed { idx, (c, _) ->
                    val rawLen = (c.endMs - c.startMs).coerceAtLeast(0L)
                    val start = cursor
                    if (idx < lastIdx) {
                        val length = rawLen.coerceIn(900L, 1_800L)
                        cursor = start + length
                        naturalEnd = cursor
                    } else {
                        naturalEnd = start + rawLen.coerceIn(LIVE_MIN_CUE_MS, 5_000L)
                        cursor = start + rawLen.coerceIn(4_500L, 7_500L)
                    }
                    shown += Cue(nextCueId++, start, cursor, c.text, c.translation)
                }
                if (shown.isNotEmpty()) {
                    ps.lastStart = shown.first().startMs
                }
                ps.lastEnd = naturalEnd
            } else {
                var cursor = if (ps.lastEnd - now > LIVE_MAX_BACKLOG_MS) now else maxOf(now, ps.lastEnd)
                val first = waiting.first().first.startMs
                val lastIdx = waiting.lastIndex
                var naturalEnd = cursor
                waiting.forEachIndexed { idx, (c, _) ->
                    val rawLen = (c.endMs - c.startMs).coerceIn(LIVE_MIN_CUE_MS, 6_000)
                    // 保持同一批里各句原来的间隔
                    val start = maxOf(cursor, now + (c.startMs - first))
                    ps.lastStart = start
                    naturalEnd = start + rawLen
                    cursor = if (idx == lastIdx) start + rawLen.coerceIn(4_500L, 7_500L) else naturalEnd
                    shown += Cue(nextCueId++, start, cursor, c.text, c.translation)
                }
                ps.lastEnd = naturalEnd
            }
            waiting.clear()
        }
        if (shown.isEmpty()) return
        val firstNewStart = shown.first().startMs
        _state.update { st ->
            val prev = if (clock is LiveClock.Arrival && st.cues.isNotEmpty()) {
                // 新句到达时，裁掉旧句超出 firstNewStart 的留屏尾巴并丢弃尚未轮到的陈旧排队句
                st.cues.filter { it.startMs < firstNewStart }.map { c ->
                    if (c.endMs > firstNewStart) c.copy(endMs = firstNewStart) else c
                }
            } else {
                st.cues
            }
            st.copy(
                cues = (prev + shown).sortedBy { it.startMs }.takeLast(LIVE_KEEP_CUES),
                status = if (liveDelayAdded > 0) "实时字幕 · 画面延后了 ${liveDelayAdded / 1000} 秒，和说话对齐" else "实时字幕",
            )
        }
    }

    private fun switchToArrival(waiting: MutableList<Pair<Cue, Long>>, ps: LivePublishState, why: String) {
        android.util.Log.w("Voxtitle", "直播字幕改为按到达顺序显示：$why")
        ps.lastStart = Long.MIN_VALUE
        ps.lastEnd = 0
        _state.update { it.copy(cues = emptyList(), liveClock = LiveClock.Arrival(android.os.SystemClock.elapsedRealtime())) }
        if (waiting.isNotEmpty()) publishLive(waiting, LiveAnchors(), ps)
    }

    /** 实时字幕让画面额外延后了多久（毫秒） */
    private var liveDelayAdded = 0L
    private var liveDelayChangedAt = 0L

    /**
     * 字幕比画面晚了 [lateMs]：把画面往回拖这么多（再多留一秒余量）。隔一会儿才调一次，总共最多 [LIVE_MAX_DELAY_MS]。
     * 带绝对时间的直播流播放器会自动加速追回直播位置，所以同时把目标延迟加上、固定 1 倍速。
     */
    private fun delayLive(lateMs: Long): Boolean {
        val wall = android.os.SystemClock.elapsedRealtime()
        if (usingExternalKernel || liveDelayAdded >= LIVE_MAX_DELAY_MS) return false
        if (liveDelayChangedAt > 0 && wall - liveDelayChangedAt < 15_000) return false
        val p = exoPlayer
        if (!p.isCurrentMediaItemLive) return false
        val step = minOf(lateMs + 1_000, LIVE_MAX_DELAY_MS - liveDelayAdded, p.currentPosition - 1_000)
        if (step < 500) return false
        val offset = p.currentLiveOffset
        if (offset != C.TIME_UNSET) {
            val item = p.currentMediaItem ?: return false
            val config = item.liveConfiguration.buildUpon()
                .setTargetOffsetMs(offset + step)
                .setMinPlaybackSpeed(1f)
                .setMaxPlaybackSpeed(1f)
                .build()
            p.replaceMediaItem(p.currentMediaItemIndex, item.buildUpon().setLiveConfiguration(config).build())
        }
        p.seekTo(p.currentPosition - step)
        liveDelayAdded += step
        liveDelayChangedAt = wall
        android.util.Log.i("Voxtitle", "直播画面延后 $step ms，共 $liveDelayAdded ms")
        return true
    }

    /** 实时字幕停了：恢复正常的直播延迟，回到直播最新位置。 */
    private fun restoreLivePlayback(entry: MediaEntry) {
        liveDelayAdded = 0
        if (usingExternalKernel) return
        val p = exoPlayer
        if (p.currentMediaItem?.mediaId != entry.uri) return
        p.replaceMediaItem(p.currentMediaItemIndex, itemOf(entry))
        p.seekToDefaultPosition()
    }

    /** 跳到字幕时间轴上的某个时间（点字幕列表里的一句）；直播按到达先后显示时跳不了。 */
    fun seekToSubtitleTime(ms: Long) {
        when (_state.value.liveClock) {
            null -> player.seekTo(ms)
            LiveClock.Stream -> if (!usingExternalKernel) exoPlayer.seekTo(ms - LiveTimeline.periodPosition(exoPlayer, 0))
            is LiveClock.Arrival -> {}
        }
    }

    /** 字幕时间轴上的"现在"：普通视频就是播放位置；直播实时字幕见 [LiveClock]。 */
    fun subtitleTime(positionMs: Long = player.currentPosition): Long = when (val c = _state.value.liveClock) {
        null -> positionMs
        LiveClock.Stream -> if (usingExternalKernel) positionMs else LiveTimeline.periodPosition(exoPlayer, positionMs)
        is LiveClock.Arrival -> android.os.SystemClock.elapsedRealtime() - c.baseMs
    }

    /** 新识别出的字幕按开始时间排进列表；编号用不重复的新号，翻译、朗读靠编号找字幕。 */
    private fun addCues(new: List<Cue>) {
        val numbered = new.map { it.copy(id = nextCueId++) }
        _state.update { s -> s.copy(cues = (s.cues + numbered).sortedBy { it.startMs }) }
    }

    /** 存字幕；只识别了一部分时连同已识别的范围一起存，下次打开接着识别。 */
    private fun persistCues(uri: Uri) {
        if (_state.value.videoUri != uri) return
        // 直播字幕只在这次观看时有用，不存
        if (_state.value.current?.isLive == true) return
        store.save(uri, _state.value.cues)
        if (!coverageActive) return
        if (coverage.isFull(coverageLimit)) {
            store.clearCoverage(uri)
            coverageActive = false
        } else {
            store.saveCoverage(uri, coverage.snapshot())
        }
    }

    /** 字幕换成了导入的、视频自带的等别的来源：不再按识别范围续识别。 */
    private fun dropCoverage(uri: Uri) {
        coverageActive = false
        coverage.clear()
        store.clearCoverage(uri)
    }

    /** 这次识别用流式：打开了流式识别开关、引擎支持、正在放直播或远程视频（本地视频照用分段识别，跑得比播放快） */
    private fun useStreaming(settings: AppSettings): Boolean {
        val current = _state.value.current ?: return false
        return settings.streamingAsr && settings.streamingAvailable && (current.isLive || isRemote(current))
    }

    /** live：直播实时字幕，流式开启低延迟断句（end_window_size=450 等），本地模型缩短单句上限 */
    private fun createEngine(settings: AppSettings, live: Boolean = false): SpeechEngine {
        if (useStreaming(settings)) {
            settings.createStreamingEngine()?.let { engine ->
                if (live && engine is com.aisub.player.asr.cloud.StreamingCloudEngine) {
                    engine.liveStream = true
                }
                return engine
            }
        }
        return createChunkedEngine(settings, live)
    }

    private fun createChunkedEngine(settings: AppSettings, live: Boolean = false): SpeechEngine = when (settings.asrEngine) {
        AsrEngine.LOCAL -> {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val maxSec = when {
                live && usingVlc -> 4.5f
                live -> 6f
                else -> 12f
            }
            val minSilence = if (live && usingVlc) 0.28f else 0.35f
            Transcriber(ModelCatalog.byId(settings.localModel), models, com.aisub.player.asr.AsrLanguages.primary(settings.asrLanguage), threads, maxSec, minSilence)
        }
        else -> settings.createCloudEngine().also { e ->
            if (e is com.aisub.player.asr.cloud.GeminiTranscriber && inlineTranslate) e.translateTo = settings.targetLanguage
        }
    }

    // ---- 本地模型管理（设置页用） ----

    fun isModelInstalled(model: LocalModel) = models.isInstalled(model)

    fun deleteModel(model: LocalModel) = models.delete(model)

    /** 翻译所有还没有译文的字幕。识别进行中时会持续等待新字幕。 */
    /** 播放页顶部显示的翻译服务和模型；Azure 翻译的「模型」一栏填的是区域，不显示 */
    private fun translateInfoOf(settings: AppSettings): String {
        val provider = settings.provider
        val model = settings.configOf(provider).model.takeIf { provider != Provider.AZURE_TRANSLATOR && it.isNotEmpty() }
        return "翻译：${provider.label}" + (model?.let { " · $it" } ?: "")
    }

    fun startTranslation() {
        if (translateJob?.isActive == true) return
        val curSettings = _state.value.settings
        if (!curSettings.showAiSubtitles || !curSettings.showTranslation) {
            updateSettings(curSettings.copy(showAiSubtitles = true, showTranslation = true))
        }
        val settings = _state.value.settings
        val translator = buildTranslator(settings)
        if (translator == null) {
            _state.update { it.copy(error = settings.translatorProblem() ?: "翻译服务配置不完整", failedTask = Task.TRANSLATE) }
            return
        }
        // 翻译前先保留一份原字幕快照，确保不会覆盖/破坏用户原有字幕
        val curUri = _state.value.videoUri
        val curCues = _state.value.cues
        if (curUri != null && _state.value.current?.isLive != true && curCues.isNotEmpty()) {
            store.saveOriginalBackupIfAbsent(curUri, curCues)
            _state.update { it.copy(hasOriginalSubtitleBackup = true) }
        }
        // 真的有句子翻出来了才在播放页顶部显示（例如中文直播一句都不用翻，就不显示翻译服务）
        pendingTranslateInfo = translateInfoOf(settings)
        _state.update { it.copy(translating = true, error = null, failedTask = null) }
        updateAutoAdvance()
        translateJob = viewModelScope.launch {
            try {
                translateLoop(translator)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "翻译失败：${e.message}", failedTask = Task.TRANSLATE) }
            } finally {
                _state.update { it.copy(translating = false) }
                updateAutoAdvance()
                _state.value.videoUri?.let { persistCues(it) }
                saveSidecar()
            }
        }
    }

    /**
     * 同时翻译几批：先翻播放位置之后的，再回头翻前面的。
     *
     * 两种方案：
     * - 本地视频（普通翻译）：识别还在进行时，没有在途的请求就马上翻手上有的，有在途的请求就攒够 [BATCH_SIZE] 句再发，
     *   上下文多、请求少，译文更连贯；
     * - 直播和网盘、NAS 等远程文件（实时翻译）：
     *   - 本地翻译（本地模型、Offline Translator）没有限流，识别出来就翻（快速翻译），一次最多 [REALTIME_BATCH] 句；
     *   - 云端翻译：播放位置之后 [REALTIME_HORIZON_MS] 内的句子识别出来就翻，一次最多 [REALTIME_BATCH] 句、不攒批，
     *     更远的照普通方案攒批翻，不然识别跑在播放前面很远时会一下子发出一大串小请求、被限流。
     *   直播已经播过去的句子不再翻。
     *   实时翻译失败了不停下来：原文照常显示，等一会儿再试。
     */
    private suspend fun translateLoop(translator: Translator) = coroutineScope {
        val current = _state.value.current
        val live = current?.isLive == true
        val realtime = live || current?.let { isRemote(it) } == true
        val batchSize = if (realtime) REALTIME_BATCH else BATCH_SIZE
        // 本地翻译不怕请求多：实时翻译时所有句子都马上翻
        val localTranslator = _state.value.settings.provider.isLocal
        val horizon = if (localTranslator) Long.MAX_VALUE / 4 else REALTIME_HORIZON_MS
        val slots = Semaphore(TRANSLATE_PARALLEL)
        val inFlight = HashSet<Int>()
        var running = 0
        var skipped = 0
        var failures = 0
        var retryAt = 0L
        while (true) {
            // 实时翻译刚失败过：先等一会儿再发
            val wait = retryAt - android.os.SystemClock.elapsedRealtime()
            if (wait > 0) {
                delay(minOf(wait, 250))
                continue
            }
            // 原文已经是目标语言（或没有文字）的句子不发给大模型，原文直接当译文
            val target = _state.value.settings.ttsLocale
            val asrLanguage = _state.value.asrSettings.asrLanguage
            val same = _state.value.cues
                .filter { it.translation == null && LanguageCheck.alreadyTarget(it.text, target, asrLanguage, ChineseScript::variant) }
                .map { it.id }.toSet()
            if (same.isNotEmpty()) {
                skipped += same.size
                _state.update { s -> s.copy(cues = s.cues.map { c -> if (c.id in same) c.copy(translation = c.text) else c }) }
            }

            val snapshot = _state.value
            val position = subtitleTime()
            // 直播：画面已经播过去太久的不翻了
            val pending = snapshot.cues.filter { it.translation == null && it.id !in inFlight && (!live || it.endMs >= position - 5_000) }
            if (pending.isEmpty()) {
                if (running > 0 || snapshot.transcribing || snapshot.liveCaptions || snapshot.extractingEmbedded) {
                    delay(if (live) 100L else 250L)
                    continue
                }
                if (skipped > 0) {
                    _state.update { it.copy(status = "翻译完成，其中 $skipped 句原文已是${it.settings.targetLanguage}，没有翻译") }
                }
                return@coroutineScope
            }
            val ahead = pending.filter { it.endMs >= position - 5_000 }
            // 实时翻译只对快播到的句子不攒批
            // 云端翻译时，播放位置之前的句子（拖动进度条跳过的）不着急，照普通方案攒批
            val quick = if (localTranslator) ahead.ifEmpty { pending } else ahead
            val urgent = realtime && quick.firstOrNull()?.let { it.startMs < position + horizon } == true
            val size = if (urgent || live) batchSize else BATCH_SIZE
            val batch = (if (urgent) quick.filter { it.startMs < position + horizon } else ahead.ifEmpty { pending }).take(size)
            if (!urgent && !live && (snapshot.transcribing || snapshot.extractingEmbedded) && batch.size < size && running > 0) {
                delay(250)
                continue
            }
            slots.acquire()
            val ids = batch.map { it.id }
            inFlight += ids
            running++
            val first = snapshot.cues.indexOfFirst { it.id == batch.first().id }
            val context = snapshot.cues.subList(maxOf(0, first - CONTEXT_SIZE), first).map { it.text }
            launch {
                try {
                    val results = translator.translate(batch.map { it.text }, context, snapshot.settings.targetLanguage)
                    if (results.any { it != null }) _state.update { it.copy(translateInfo = pendingTranslateInfo) }
                    // 模型漏掉的条目用原文占位，避免死循环反复请求
                    val translated = batch.indices.associate { i -> batch[i].id to (results[i] ?: batch[i].text) }
                    _state.update { s ->
                        s.copy(cues = s.cues.map { c -> translated[c.id]?.let { c.copy(translation = it) } ?: c })
                    }
                    failures = 0
                    if (!_state.value.transcribing && !live) {
                        val done = _state.value.cues.count { it.translation != null }
                        _state.update { it.copy(status = "翻译中 $done/${it.cues.size}") }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 实时翻译失败不停下来（限流、网络抖动常见）：原文照常显示，越失败等得越久；
                    // 远程文件连续失败多次多半是配置问题，停下来报错
                    failures++
                    if (!realtime || (!live && failures >= REALTIME_MAX_FAILURES)) throw e
                    android.util.Log.w("Voxtitle", "实时翻译失败（第 $failures 次）：${e.message}")
                    retryAt = android.os.SystemClock.elapsedRealtime() + minOf(3_000L shl minOf(failures - 1, 4), 30_000L)
                    _state.update { it.copy(status = "翻译暂时失败，稍后重试：${e.message?.take(60)}") }
                } finally {
                    inFlight -= ids.toSet()
                    running--
                    slots.release()
                }
            }
        }
    }

    /** 网盘、NAS、网络地址等不在手机上的文件：边下边识别，翻译走实时方案。 */
    private fun isRemote(e: MediaEntry) = Uri.parse(e.uri).scheme?.lowercase().let { it != null && it !in LOCAL_SCHEMES }

    /** 识别结束后盯着播放位置：拖到没识别过的地方，或远程文件快追上已识别进度时，就接着识别那里（等这次识别真正结束后才开始） */
    private fun startGapWatch(uri: Uri) {
        gapWatch?.cancel()
        embeddedGapWatch?.cancel()
        gapWatch = viewModelScope.launch {
            while (true) {
                delay(1000)
                if (_state.value.videoUri != uri || !coverageActive) return@launch
                if (transcribeJob?.isActive == true || !player.isPlaying) continue
                val p = player.currentPosition
                if (p !in 0 until coverageLimit) continue
                val remote = _state.value.current?.let(::isRemote) == true
                val needResume = !coverage.contains(p) || (
                    remote && coverage.nextGap((p - LEAD_IN_MS).coerceAtLeast(0), coverageLimit)
                        ?.let { it.first < p + REMOTE_RESUME_MS } == true
                )
                if (needResume) {
                    generateSubtitles(alsoTranslate = lastAlsoTranslate, resume = true)
                    return@launch
                }
            }
        }
    }

    /** 远程大文件按窗口读取自带字幕后，盯住播放位置：拖到还没读取过的时间段时自动补读。 */
    private fun startEmbeddedGapWatch(uri: Uri) {
        embeddedGapWatch?.cancel()
        if (_state.value.current?.let(::isRemote) != true) return
        embeddedGapWatch = viewModelScope.launch {
            while (true) {
                delay(1000)
                if (_state.value.videoUri != uri) return@launch
                if (embeddedJob?.isActive == true || transcribeJob?.isActive == true || !player.isPlaying) continue
                if (streamingEmbeddedTrackId == null) continue
                val p = player.currentPosition
                if (p < 0L) continue
                val inWindow = synchronized(embeddedCoveredWindows) {
                    embeddedCoveredWindows.any { p in it }
                }
                if (inWindow) continue
                val coveredByCues = _state.value.cues.any { p in (it.startMs - 5_000L)..(it.endMs + 25_000L) }
                if (coveredByCues) continue
                runEmbeddedExtract(
                    translate = streamingEmbeddedTranslate || translateEmbedded,
                    overrideStartMs = p,
                )
                return@launch
            }
        }
    }

    fun cancelAll() {
        gapWatch?.cancel()
        embeddedGapWatch?.cancel()
        synchronized(embeddedCoveredWindows) { embeddedCoveredWindows.clear() }
        transcribeJob?.cancel()
        translateJob?.cancel()
        embeddedJob?.cancel()
        captionJob?.cancel()
        EmbeddedSubtitles.setDemuxListener(null)
        streamingEmbeddedTrackId = null
        streamingEmbeddedTranslate = false
        embeddedCueListenerPlayer?.removeListener(embeddedCueListener)
        embeddedCueListenerPlayer = null
    }

    /** 全部重新翻译（例如换了翻译模型）：清掉已有译文，从头翻。 */
    fun retranslateAll() {
        if (translateJob?.isActive == true) return
        if (_state.value.settings.translatorProblem() != null) return startTranslation()
        _state.update { s -> s.copy(cues = s.cues.map { it.copy(translation = null) }) }
        startTranslation()
    }

    /** 重新翻译某一句（带前后文）。 */
    fun retranslate(cueId: Int) {
        val settings = _state.value.settings
        val translator = buildTranslator(settings) ?: run {
            _state.update { it.copy(error = settings.translatorProblem(), failedTask = Task.TRANSLATE) }
            return
        }
        viewModelScope.launch {
            val cues = _state.value.cues
            val i = cues.indexOfFirst { it.id == cueId }.takeIf { it >= 0 } ?: return@launch
            try {
                val context = cues.subList(maxOf(0, i - CONTEXT_SIZE), i).map { it.text }
                val result = translator.translate(listOf(cues[i].text), context, settings.targetLanguage).firstOrNull()
                if (result != null) {
                    _state.update { s ->
                        s.copy(cues = s.cues.map { if (it.id == cueId) it.copy(translation = result) else it }, translateInfo = translateInfoOf(settings))
                    }
                    _state.value.videoUri?.let { persistCues(it) }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = "翻译失败：${e.message}", failedTask = Task.TRANSLATE) }
            }
        }
    }

    /**
     * 手动修改一句：原文、译文、起止时间。译文为 null 表示清除（之后可以重新翻译）。
     * 改了时间后按开始时间重新排序，字幕显示用二分查找依赖这个顺序。
     */
    fun editCue(cueId: Int, text: String, translation: String?, startMs: Long, endMs: Long) {
        _state.update { s ->
            s.copy(
                cues = s.cues.map { if (it.id == cueId) it.copy(text = text, translation = translation, startMs = startMs, endMs = endMs) else it }
                    .sortedBy { it.startMs },
            )
        }
        _state.value.videoUri?.let { persistCues(it) }
        saveSidecar()
        ttsReader.reset()
    }

    fun deleteCue(cueId: Int) {
        _state.update { s -> s.copy(cues = s.cues.filter { it.id != cueId }) }
        _state.value.videoUri?.let { persistCues(it) }
        saveSidecar()
        ttsReader.reset()
    }

    private val sidecarLock = Mutex()

    /** 开了「在视频旁保存字幕文件」时，把当前字幕写到本地视频旁边的同名 .srt */
    private fun saveSidecar() {
        val s = _state.value
        val entry = s.current ?: return
        if (!s.settings.autoSaveSrt || s.cues.isEmpty() || entry.isLive) return
        val cues = s.cues
        viewModelScope.launch(Dispatchers.IO) {
            sidecarLock.withLock {
                try {
                    SidecarSrt.write(getApplication(), entry, cues)
                } catch (e: Exception) {
                    android.util.Log.w("Voxtitle", "保存字幕文件失败", e)
                    _state.update { it.copy(status = "没能在视频旁保存字幕：${e.message}") }
                }
            }
        }
    }

    // ---------------- 播放器"更多"菜单 ----------------

    fun setSubtitleDelay(ms: Long) {
        _state.update { it.copy(subtitleDelayMs = ms) }
        // 直播频道：按频道记住，下次看这个台不用再调
        _state.value.current?.takeIf { it.isLive }?.let { extras.saveLiveSubtitleDelay(it, ms) }
    }

    private var sleepJob: Job? = null

    /** 睡眠计时：minutes > 0 为倒计时；0 为本集结束后暂停；null 为取消。 */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        exoPlayer.pauseAtEndOfMediaItems = false
        when {
            minutes == null -> _state.update { it.copy(sleepAt = null) }
            minutes == 0 -> {
                exoPlayer.pauseAtEndOfMediaItems = true
                _state.update { it.copy(sleepAt = -1) }
            }
            else -> {
                val at = System.currentTimeMillis() + minutes * 60_000L
                _state.update { it.copy(sleepAt = at) }
                sleepJob = viewModelScope.launch {
                    delay(minutes * 60_000L)
                    player.pause()
                    _state.update { it.copy(sleepAt = null) }
                }
            }
        }
    }

    private var lastAbLoopSeekAtMs: Long = 0L

    /** A-B 循环：依次设置 A、B，第三次清除。 */
    fun toggleAbLoop(): String {
        val s = _state.value
        val pos = player.currentPosition
        lastAbLoopSeekAtMs = 0L
        return when {
            s.loopA == null -> { _state.update { it.copy(loopA = pos, loopB = null) }; "已设置 A 点，再点一次设置 B 点" }
            s.loopB == null && pos > s.loopA -> { _state.update { it.copy(loopB = pos) }; "A-B 循环已开启" }
            else -> { _state.update { it.copy(loopA = null, loopB = null) }; "A-B 循环已关闭" }
        }
    }

    /** 设置 A-B 循环起点（清空旧终点，等待设置终点）。 */
    fun setAbLoopStart(startMs: Long) {
        val a = startMs.coerceAtLeast(0L)
        lastAbLoopSeekAtMs = 0L
        _state.update { it.copy(loopA = a, loopB = null) }
    }

    /** 直接设置完整的 A-B 循环区间（起点 ~ 终点）。 */
    fun setAbLoopRange(startMs: Long, endMs: Long) {
        val a = startMs.coerceAtLeast(0L)
        val b = endMs.coerceAtLeast(a + 300L)
        lastAbLoopSeekAtMs = 0L
        _state.update { it.copy(loopA = a, loopB = b) }
    }

    /** 关闭并清除当前 A-B 循环。 */
    fun clearAbLoop() {
        lastAbLoopSeekAtMs = 0L
        _state.update { it.copy(loopA = null, loopB = null) }
    }

    /** 由播放页/音乐页的位置轮询调用：到达 B 点跳回 A 点（带防抖，兼容在线流媒体 seek 延迟）。 */
    fun checkAbLoop(positionMs: Long) {
        val a = _state.value.loopA ?: return
        val b = _state.value.loopB ?: return
        if (b <= a) return
        if (positionMs >= b) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastAbLoopSeekAtMs >= 450L) {
                lastAbLoopSeekAtMs = now
                player.seekTo(a)
            }
        } else if (positionMs < b - 600L) {
            lastAbLoopSeekAtMs = 0L
        }
    }

    /** 载入外挂字幕文件（SRT / ASS / SSA / VTT / SMI / SUB / ZIP），替换当前字幕并立即在画面上启用显示。 */
    fun importSubtitles(file: Uri) {
        val video = _state.value.videoUri ?: _state.value.current?.uri?.let(Uri::parse) ?: return
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(file)?.use { it.readBytes() }
                        ?: file.path?.let { java.io.File(it) }?.takeIf { it.isFile }?.readBytes()
                        ?: throw IllegalArgumentException("无法读取所选字幕文件")
                    OnlineSubtitles.decodeSubtitleBytes(bytes, file.lastPathSegment ?: file.toString())
                }
                val count = applySubtitleText(video, text)
                extras.emit("已载入本地字幕（${count} 句）")
            } catch (e: Exception) {
                val msg = "载入字幕失败：${e.message ?: "无法识别字幕格式"}"
                _state.update { it.copy(error = msg) }
                extras.emit(msg)
            }
        }
    }

    /** 自动探测本地 file:// 视频同目录下的同名前缀外挂字幕。 */
    private fun loadLocalSidecarSubtitlesIfPresent(videoUri: Uri): List<Cue> = runCatching {
        if (videoUri.scheme != "file") return emptyList()
        val videoFile = videoUri.path?.let { java.io.File(it) }?.takeIf { it.isFile } ?: return emptyList()
        val dir = videoFile.parentFile?.takeIf { it.isDirectory } ?: return emptyList()
        val stem = videoFile.nameWithoutExtension
        if (stem.isBlank()) return emptyList()
        val subExts = setOf("srt", "ass", "ssa", "vtt", "smi", "sami", "sub")
        val candidates = dir.listFiles()?.filter { f ->
            if (!f.isFile || f.length() <= 4L || f.length() > 32L * 1024 * 1024) return@filter false
            val ext = f.extension.lowercase()
            if (ext !in subExts) return@filter false
            val fStem = f.nameWithoutExtension
            fStem.equals(stem, ignoreCase = true) ||
                (fStem.startsWith(stem, ignoreCase = true) && fStem.length > stem.length && fStem[stem.length] in charArrayOf('.', '_', '-', ' '))
        }.orEmpty()
        val best = candidates.maxByOrNull { f ->
            (if (f.name.endsWith(".voxtitle.srt", ignoreCase = true)) -10_000 else 0) + OnlineSubtitles.scoreName(f.name)
        } ?: return emptyList()
        val text = OnlineSubtitles.decodeSubtitleBytes(best.readBytes(), best.name)
        val parsed = SubtitleParser.parse(text)
        if (parsed.isNotEmpty()) {
            store.save(videoUri, parsed)
            if (!best.name.endsWith(".voxtitle.srt", ignoreCase = true)) {
                store.saveOriginalBackupIfAbsent(videoUri, parsed)
            }
        }
        parsed
    }.getOrDefault(emptyList())

    /** 清理非目标语言的预填译文（例如把双语拆行或旧版误拆的韩/日文还原回原文并置空译文，确保大模型会翻译）。 */
    private fun sanitizeEmbeddedCue(c: Cue, targetLocale: String?, asrLanguage: String): Cue {
        val tr = c.translation ?: return c
        if (LanguageCheck.alreadyTarget(tr, targetLocale, asrLanguage, ChineseScript::variant)) return c
        val combined = if (tr == c.text || tr.isBlank()) c.text else "$tr ${c.text}".trim()
        return c.copy(text = combined, translation = null)
    }

    private fun isForcedFormat(format: androidx.media3.common.Format): Boolean =
        (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 ||
            (format.label?.contains("forced", ignoreCase = true) == true)

    private fun isForcedTrack(label: String?): Boolean =
        label?.contains("forced", ignoreCase = true) == true

    /** 点 AI 字幕面板的「翻译字幕」时，是否应该读取并翻译视频自带字幕。 */
    fun shouldExtractEmbeddedOnTranslate(): Boolean {
        val s = _state.value
        val live = s.current?.isLive == true
        if (live && usingExternalKernel) return false
        val hasTextSubtitles = player.currentTracks.groups.any { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { i ->
                val f = g.getTrackFormat(i)
                val nonImage = (f.codecs ?: f.sampleMimeType) !in listOf("application/pgs", "application/vobsub", "application/dvbsubs")
                val phantomLiveCea = live && f.language.isNullOrBlank() && f.label.isNullOrBlank() && isDictatedCaptions(f)
                nonImage && !phantomLiveCea
            }
        }
        if (live) return s.cues.isEmpty() && hasTextSubtitles
        if (s.cues.isEmpty()) return true
        if (!hasTextSubtitles) return false
        val pos = player.currentPosition.coerceAtLeast(0L)
        return s.asrInfo == null && s.embeddedTracks == null && s.cues.none { pos in (it.startMs - 15_000L)..(it.endMs + 30_000L) }
    }

    /** 优先选当前播放器已选中的字幕轨（或已经开始流式提取的那条），跳过强制空轨，否则选第一条有文字的字幕轨。 */
    private fun preferredEmbeddedTrack(tracks: List<EmbeddedSubtitles.Track>): EmbeddedSubtitles.Track? {
        val usable = tracks.filter { it.cues.isNotEmpty() }
        if (usable.isEmpty()) return null
        streamingEmbeddedTrackId?.let { id -> usable.firstOrNull { it.id == id }?.let { return it } }
        val nonForced = usable.filterNot { isForcedTrack(it.label) }
        val selected = player.currentTracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            ?.takeIf { it.length > 0 }
            ?.getTrackFormat(0)
        if (selected != null && (!isForcedFormat(selected) || nonForced.isEmpty())) {
            selected.id?.removePrefix("s")?.toIntOrNull()?.let { sid -> usable.firstOrNull { it.id == sid } }?.let { return it }
            usable.firstOrNull {
                (selected.language != null && it.language == selected.language) &&
                    (selected.label == null || it.label == selected.label)
            }?.let { return it }
            usable.firstOrNull { selected.language != null && it.language == selected.language }?.let { return it }
        }
        return nonForced.firstOrNull() ?: usable.first()
    }

    /**
     * 边读边把自带字幕合并进当前字幕列表，保留已有 cue 的 id 和译文（避免打乱正在进行的翻译批次），
     * 并立即启动实时翻译。
     */
    private fun applyProgressiveEmbeddedTrack(track: EmbeddedSubtitles.Track, translate: Boolean) {
        if (track.cues.isEmpty()) return
        if (streamingEmbeddedTrackId == null) streamingEmbeddedTrackId = track.id
        val settings = _state.value.settings
        val asrLanguage = _state.value.videoAsrLanguage ?: settings.asrLanguage
        val cleanTrackCues = track.cues.map { sanitizeEmbeddedCue(it, settings.ttsLocale, asrLanguage) }
        var addedNew = false
        _state.update { s ->
            val byKey = s.cues.associateBy { it.startMs to it.text }
            var maxId = s.cues.maxOfOrNull { it.id } ?: 0
            val merged = (s.cues + cleanTrackCues)
                .distinctBy { it.startMs to it.text }
                .sortedBy { it.startMs }
                .map { c ->
                    val existing = byKey[c.startMs to c.text]
                    if (existing != null) existing else {
                        addedNew = true
                        c.copy(id = ++maxId)
                    }
                }
            if (merged.size == s.cues.size && !addedNew && s.embeddedTracks != null) return@update s
            val updatedTrack = track.copy(cues = merged)
            s.copy(
                cues = merged,
                embeddedTracks = s.embeddedTracks ?: listOf(updatedTrack),
                status = if (s.translating) s.status else "已读取视频自带字幕「${track.title}」${merged.size} 句",
                error = null,
                failedTask = null,
            )
        }
        if ((translate || (settings.autoTranslate && settings.createTranslator() != null)) &&
            _state.value.cues.any { it.translation == null }
        ) {
            startTranslation()
        }
    }

    /**
     * 读取视频自带的文字字幕轨。只有一条可用时直接用；有多条时放进 embeddedTracks 让用户选，
     * 选中后调用 [useEmbeddedTrack]。
     * @param translate 载入后一定翻译，不看自动翻译设置
     */
    fun extractEmbeddedSubtitles(translate: Boolean = false) =
        runEmbeddedExtract(translate = translate, overrideStartMs = null)

    private fun runEmbeddedExtract(translate: Boolean, overrideStartMs: Long?) {
        // 直播读不完整个文件：改成边播边翻译
        if (_state.value.current?.isLive == true) return startLiveCaptions()
        val uri = _state.value.videoUri ?: return
        if (translate) {
            val curSettings = _state.value.settings
            if (!curSettings.showAiSubtitles || !curSettings.showTranslation) {
                updateSettings(curSettings.copy(showAiSubtitles = true, showTranslation = true))
            }
        }
        translateEmbedded = translate
        streamingEmbeddedTranslate = translate
        if (embeddedJob?.isActive == true) {
            if (translate && _state.value.cues.isNotEmpty()) startTranslation()
            return
        }
        val remote = _state.value.current?.let(::isRemote) == true
        if (!remote && overrideStartMs == null) {
            _state.value.embeddedTracks?.takeIf { it.any { t -> t.cues.isNotEmpty() } }?.let { tracks ->
                offerEmbedded(tracks)
                return
            }
        }
        if (overrideStartMs == null) {
            synchronized(embeddedCoveredWindows) { embeddedCoveredWindows.clear() }
        }
        transcribeJob?.cancel()
        gapWatch?.cancel()
        embeddedGapWatch?.cancel()
        if (streamingEmbeddedTrackId == null && overrideStartMs == null) {
            store.deleteCues(uri)
            _state.update { it.copy(cues = emptyList(), embeddedTracks = null) }
        }
        if (streamingEmbeddedTrackId == null) {
            val activePlayer = player
            val texts = activePlayer.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
            if (texts.isNotEmpty() && (C.TRACK_TYPE_TEXT in activePlayer.trackSelectionParameters.disabledTrackTypes || texts.none { it.isSelected })) {
                val preferred = texts.firstOrNull { g -> (0 until g.length).any { !isForcedFormat(g.getTrackFormat(it)) } } ?: texts[0]
                extras.selectTrack(C.TRACK_TYPE_TEXT, preferred, 0)
            }
            if (embeddedCueListenerPlayer !== activePlayer) {
                embeddedCueListenerPlayer?.removeListener(embeddedCueListener)
                activePlayer.addListener(embeddedCueListener)
                embeddedCueListenerPlayer = activePlayer
            }
        }
        EmbeddedSubtitles.setDemuxListener { partial ->
            viewModelScope.launch {
                preferredEmbeddedTrack(partial)?.let { applyProgressiveEmbeddedTrack(it, streamingEmbeddedTranslate) }
            }
        }
        val initialDemuxed = EmbeddedSubtitles.demuxedTracks()
        preferredEmbeddedTrack(initialDemuxed)?.let {
            applyProgressiveEmbeddedTrack(it, translate)
        }
        val posNow = player.currentPosition.coerceAtLeast(0L)
        val hasNearbyDemuxed = initialDemuxed.any { t -> t.cues.any { posNow in (it.startMs - 30_000L)..(it.endMs + 30_000L) } }
        // 115 等网盘严格限制单连接（另开连接会被 403 拒绝或挤断播放），若播放内核已经解封装出当前位置附近字幕轨，直接跟随播放流式提取与翻译
        if (overrideStartMs == null && CloudRegistry.isCloud(uri.toString()) && !usingVlc && hasNearbyDemuxed) {
            _state.update { it.copy(extractingEmbedded = false, embeddedTracks = initialDemuxed, progress = null, error = null) }
            offerEmbedded(initialDemuxed)
            return
        }
        _state.update { it.copy(extractingEmbedded = true, status = "正在读取视频自带的字幕…", progress = 0f, error = null) }
        val startMs = overrideStartMs ?: if (remote) posNow else 0L
        embeddedJob = viewModelScope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) {
                    EmbeddedSubtitles.extract(
                        uri = uri,
                        dataSourceFactory = authDataSourceFactory(getApplication(), wrapCloudSingleConn = false),
                        isActive = { isActive },
                        startMs = startMs,
                        onPartial = { partial ->
                            viewModelScope.launch {
                                preferredEmbeddedTrack(partial)?.let { applyProgressiveEmbeddedTrack(it, streamingEmbeddedTranslate) }
                            }
                        },
                    ) { p ->
                        _state.update { it.copy(progress = p) }
                    }
                }
                val merged = EmbeddedSubtitles.mergeTracks(tracks, EmbeddedSubtitles.demuxedTracks())
                if (remote) {
                    val maxCueEnd = merged.maxOfOrNull { t -> t.cues.maxOfOrNull { it.endMs } ?: 0L } ?: 0L
                    val windowEnd = maxOf(startMs + 60_000L, maxCueEnd + 15_000L)
                    synchronized(embeddedCoveredWindows) {
                        embeddedCoveredWindows.add((startMs - 5_000L).coerceAtLeast(0L)..windowEnd)
                    }
                }
                _state.update { it.copy(embeddedTracks = merged, progress = null) }
                if (overrideStartMs != null && streamingEmbeddedTrackId != null) {
                    preferredEmbeddedTrack(merged)?.let { applyProgressiveEmbeddedTrack(it, translate || streamingEmbeddedTranslate) }
                } else {
                    offerEmbedded(merged)
                }
                if (remote) startEmbeddedGapWatch(uri)
            } catch (e: CancellationException) {
                _state.update { it.copy(status = "已取消", progress = null) }
                throw e
            } catch (e: InterruptedException) {
                _state.update { it.copy(status = "已取消", progress = null) }
            } catch (e: Exception) {
                android.util.Log.e("Voxtitle", "读取内嵌字幕失败", e)
                val demuxed = EmbeddedSubtitles.demuxedTracks()
                preferredEmbeddedTrack(demuxed)?.let { applyProgressiveEmbeddedTrack(it, streamingEmbeddedTranslate) }
                val hasPlayerTextTrack = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                if (_state.value.cues.isNotEmpty() || hasPlayerTextTrack) {
                    _state.update {
                        it.copy(
                            embeddedTracks = it.embeddedTracks ?: demuxed.takeIf { d -> d.isNotEmpty() },
                            status = if (it.cues.isNotEmpty()) "正在翻译视频自带字幕…" else "正在跟随播放翻译自带字幕…",
                            progress = null,
                            error = null,
                        )
                    }
                    if (streamingEmbeddedTranslate) startTranslation()
                } else {
                    _state.update { it.copy(status = "", progress = null, error = "读取视频自带字幕失败：${e.message ?: e}") }
                }
            } finally {
                _state.update { it.copy(extractingEmbedded = false) }
            }
        }
    }

    /**
     * 直播自带的隐藏式字幕（CEA-608 等）翻译成目标语言，和画面对齐：
     * 1. 另开一路不出声的解码（[ExoAudioDecoder]，和语音识别的实时字幕一样），在直播最新处读字幕，
     *    比屏幕上的画面早十几秒；字幕拼成整句（[LiveCaptions]），记下这句在直播内容里的位置（[LiveKey]）；
     * 2. 每句换算到屏幕播放器的时间上（[LiveClock.Stream]），提前交给实时翻译，到时候原文、译文一起出现；
     *    赶不上画面时把画面往回拖一点（[delayLive]）；
     * 3. 那一路连不上、读不到字幕或者换算不了时间（不是 HLS、也没有绝对时间）时，退回读屏幕播放器自己的字幕：
     *    一句说完才出现，比画面晚一点。
     * 这期间画面上不再原样显示自带字幕，免得同一句出现两遍。想改用语音识别时点「语音识别生成字幕」，会先停掉这里。
     */
    fun startLiveCaptions() {
        val entry = _state.value.current?.takeIf { it.isLive } ?: return
        if (usingExternalKernel) {
            _state.update { it.copy(error = "${activeKernel.shortLabel} 内核下直播自带字幕直接在画面上显示，暂不支持提取文字翻译；请点「AI 字幕 → 语音识别生成字幕」，或切回「默认内核」翻译自带字幕") }
            return
        }
        val p = exoPlayer
        val texts = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        if (texts.isEmpty()) {
            _state.update { it.copy(error = "这个直播没有自带字幕，可以用语音识别生成字幕") }
            return
        }
        // 正在进行的语音识别、翻译：停掉，等它们真正收尾（收尾时会改状态）后再接手
        val previous = listOfNotNull(transcribeJob, translateJob, embeddedJob, captionJob)
        cancelAll()
        // 自带字幕关着（选了「不显示」）时打开第一条，不然收不到字幕
        val chosen = texts.firstOrNull { it.isSelected }?.takeIf { C.TRACK_TYPE_TEXT !in p.trackSelectionParameters.disabledTrackTypes }
            ?: texts[0].also { extras.selectTrack(C.TRACK_TYPE_TEXT, it, 0) }
        val format = chosen.getTrackFormat(0)
        // 听写的隐藏式字幕（CEA-608 / 708）比说话晚几秒，要往前挪；WebVTT 等事先对好时间的不用
        val leadMs = if (isDictatedCaptions(format)) LIVE_CAPTION_LEAD_MS else 0L
        val sameTrack: (androidx.media3.common.Format) -> Boolean = { f ->
            f.language == format.language && f.label == format.label && captionCodec(f) == captionCodec(format)
        }
        // 编号接着往后排：还没回来的旧翻译按编号找字幕，不能和新字幕撞号
        fun takeOver() = _state.update {
            it.copy(
                cues = emptyList(), liveClock = LiveClock.Stream, liveHint = null, liveCaptions = true,
                asrInfo = "字幕：直播自带", translateInfo = null, status = "正在读取直播自带的字幕…",
                error = null, failedTask = null,
            )
        }
        takeOver()

        // 提前读的那一路：拼好的句子和它在直播内容里的起止位置
        val ahead = java.util.concurrent.ConcurrentLinkedQueue<AheadCaption>()
        // 那一路读到了字幕，而且时间换算得了：屏幕播放器的字幕就不再用
        val useAhead = java.util.concurrent.atomic.AtomicBoolean(false)
        val aheadUsable = java.util.concurrent.atomic.AtomicBoolean(true)
        val screen = LiveCaptions()
        val listener = object : Player.Listener {
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                if (!useAhead.get()) publishCaptions(screen.update(captionLines(cueGroup.cues), android.os.SystemClock.elapsedRealtime()))
            }
        }
        captionJob = viewModelScope.launch {
            val selfJob = coroutineContext.job
            var autoSwitchToAsr = false
            try {
                previous.joinAll()
                takeOver()
                liveDelayAdded = 0
                liveDelayChangedAt = 0
                p.addListener(listener)
                // 翻译没设置好时也调用，好提示出原因；原文照样显示
                startTranslation()
                launch(Dispatchers.IO) {
                    try {
                        readCaptionsAhead(entry, sameTrack, ahead) { isActive && aheadUsable.get() }
                    } catch (e: Exception) {
                        if (!isActive) throw e
                        android.util.Log.w("Voxtitle", "提前读直播字幕失败，改读屏幕上的字幕：${e.message}")
                    } finally {
                        aheadUsable.set(false)
                    }
                }
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val ps = AheadPublishState(leadMs)
                while (true) {
                    delay(300)
                    val now = android.os.SystemClock.elapsedRealtime()
                    val batch = generateSequence { ahead.poll() }.toList()
                    if (batch.isNotEmpty() && aheadUsable.get()) {
                        if (publishAhead(batch, ps)) {
                            if (!useAhead.getAndSet(true)) android.util.Log.i("Voxtitle", "直播字幕：改用提前读的字幕，和画面对齐")
                        } else if (++ps.unmapped >= 3) {
                            android.util.Log.w("Voxtitle", "直播字幕：提前读的字幕换算不了时间，改读屏幕上的字幕")
                            aheadUsable.set(false)
                        }
                    }
                    if (!aheadUsable.get()) useAhead.set(false)
                    if (!useAhead.get()) publishCaptions(screen.tick(now))
                    if (_state.value.cues.isEmpty() && now - startedAt >= 10_000L) {
                        android.util.Log.i("Voxtitle", "直播自带字幕 10 秒内未收到任何文字，自动切换为语音识别实时字幕")
                        autoSwitchToAsr = true
                        break
                    }
                }
            } finally {
                p.removeListener(listener)
                if (captionJob === selfJob) captionJob = null
                // 被新开的一次顶掉时不要把它的状态清掉；时钟留着，已有字幕按它算时间（见 runLive 的收尾）
                if (captionJob?.isActive != true) {
                    _state.update {
                        it.copy(
                            liveCaptions = false,
                            asrInfo = if (it.cues.isEmpty() && it.asrInfo == "字幕：直播自带") null else it.asrInfo,
                            status = if (it.cues.isEmpty() && it.status == "正在读取直播自带的字幕…") "" else it.status,
                        )
                    }
                    if (liveDelayAdded > 0 && !_state.value.transcribing) restoreLivePlayback(entry)
                }
                if (autoSwitchToAsr && _state.value.current?.uri == entry.uri && !_state.value.transcribing) {
                    extras.emit("未检测到直播自带字幕，已自动切换为语音识别实时字幕")
                    viewModelScope.launch { generateSubtitles(alsoTranslate = true) }
                }
            }
        }
    }

    /** 提前读到的一句直播字幕：起止是直播内容位置 */
    private data class AheadCaption(val text: String, val start: LiveKey, val end: LiveKey)

    /** 提前读的字幕上屏时要记住的东西（只在主线程用） */
    private class AheadPublishState(
        /** 字幕整体往前挪多少（听写字幕比说话晚） */
        val leadMs: Long,
    ) {
        /** 连续几批都换算不了时间 */
        var unmapped = 0
    }

    /**
     * 另开一路在直播最新处读自带字幕，拼成整句放进 [out]。阻塞调用，断了重连，[isActive] 返回 false 时结束。
     * 解码线程上：字幕变化时、每 300 毫秒各拼一次，句子的起点记成这句第一次出现字时的直播内容位置。
     */
    private fun readCaptionsAhead(
        entry: MediaEntry, track: (androidx.media3.common.Format) -> Boolean, out: java.util.Queue<AheadCaption>, isActive: () -> Boolean,
    ) {
        var quickEnds = 0
        while (isActive() && quickEnds < 3) {
            val assembler = LiveCaptions()
            var startKey: LiveKey? = null
            fun emit(sentences: List<String>, key: LiveKey?) {
                if (key == null || sentences.isEmpty()) return
                // 一次凑成好几句时，把这段时间平分给它们
                val from = startKey ?: key
                val span = if (from.seq == key.seq) key.ms - from.ms else 0L
                sentences.forEachIndexed { i, s ->
                    val a = from + span * i / sentences.size
                    out.add(AheadCaption(s, a, from + span * (i + 1) / sentences.size))
                }
                startKey = null
            }
            val startedAt = System.currentTimeMillis()
            try {
                com.aisub.player.asr.ExoAudioDecoder(
                    getApplication(), Uri.parse(entry.uri), authDataSourceFactory(getApplication()),
                    mediaItem = itemOf(entry), lowestBitrate = true,
                    onTick = { player, _ -> emit(assembler.tick(android.os.SystemClock.elapsedRealtime()), LiveTimeline.keyOf(player)) },
                    onCues = { player, cues ->
                        val key = LiveTimeline.keyOf(player)
                        val lines = captionLines(cues)
                        // 诊断：字幕原样的各行和位置（adb logcat 看 "Voxtitle-cc"），排查拼句拼错
                        if (lines.isNotEmpty()) android.util.Log.d("Voxtitle-cc", cues.joinToString(" | ") { "${it.line}/${it.lineType}:${it.text}" })
                        if (startKey == null && lines.isNotEmpty()) startKey = key
                        emit(assembler.update(lines, android.os.SystemClock.elapsedRealtime()), key)
                    },
                    captionTrack = track,
                ).decode(isActive = isActive, onProgress = {}, onChunk = {})
            } catch (e: java.io.IOException) {
                android.util.Log.w("Voxtitle", "提前读直播字幕中断：${e.message}")
            }
            if (System.currentTimeMillis() - startedAt < 10_000) quickEnds++ else quickEnds = 0
            if (isActive()) Thread.sleep(500)
        }
    }

    /**
     * 提前读到的字幕换算到屏幕播放器的时间上，加进字幕列表；赶不上画面时把画面往回拖。
     * @return 是否换算成功（一句都换算不了说明这个直播流对不上时间）
     */
    private fun publishAhead(batch: List<AheadCaption>, ps: AheadPublishState): Boolean {
        if (!_state.value.liveCaptions) return true
        val now = LiveTimeline.periodPosition(exoPlayer)
        val mapped = batch.mapNotNull { c ->
            // 听写的隐藏式字幕比说话晚几秒：往前挪回说话的时候
            val start = (LiveTimeline.positionOf(c.start, exoPlayer) ?: return@mapNotNull null) - ps.leadMs
            val end = LiveTimeline.positionOf(c.end, exoPlayer)?.minus(ps.leadMs) ?: start
            Triple(c.text, start, end).takeIf { start in now - 60_000..now + 180_000 }
        }
        if (mapped.isEmpty()) return false
        ps.unmapped = 0
        // 字幕得比画面早一点到（留出翻译的时间），赶不上就把画面往回拖
        val late = mapped.maxOf { now + LIVE_SAFETY_MS - it.second }
        val after = if (late > 0 && delayLive(late)) LiveTimeline.periodPosition(exoPlayer) else now
        val cues = mapped.map { (text, start, end) ->
            val from = maxOf(start, after)
            Cue(nextCueId++, from, (end + LIVE_CAPTION_LINGER_MS).coerceIn(from + LIVE_MIN_CUE_MS, from + LIVE_CAPTION_MAX_MS), text)
        }
        addCaptionCues(cues, if (liveDelayAdded > 0) "实时翻译直播自带字幕 · 画面延后了 ${liveDelayAdded / 1000} 秒，和字幕对齐" else "实时翻译直播自带字幕")
        return true
    }

    /** 拼好的整句上屏（读屏幕播放器字幕时）：从现在开始显示，上一句显示到这一句出现为止 */
    private fun publishCaptions(sentences: List<String>) {
        if (sentences.isEmpty() || !_state.value.liveCaptions) return
        val start = subtitleTime()
        addCaptionCues(listOf(Cue(nextCueId++, start, start + LIVE_CAPTION_MAX_MS, sentences.joinToString(" "))), "实时翻译直播自带字幕")
    }

    /** 直播字幕加进列表：按开始时间排好，和后一句重叠的前一句提前结束（同一时间只显示一句） */
    private fun addCaptionCues(cues: List<Cue>, status: String) {
        // 电视台的隐藏式字幕多是全大写：改成普通写法，读起来不费劲
        val new = cues.map { c -> if (com.aisub.player.subtitle.CueSplitter.isAllCaps(c.text)) c.copy(text = com.aisub.player.subtitle.CueSplitter.sentenceCase(c.text)) else c }
        _state.update { s ->
            val all = (s.cues + new).sortedBy { it.startMs }
            val trimmed = all.mapIndexed { i, c ->
                val next = all.getOrNull(i + 1)
                if (next != null && c.endMs > next.startMs) c.copy(endMs = maxOf(c.startMs, next.startMs)) else c
            }
            s.copy(cues = trimmed.takeLast(LIVE_KEEP_CUES), status = status)
        }
    }

    private fun offerEmbedded(tracks: List<EmbeddedSubtitles.Track>) {
        val usable = tracks.filter { it.cues.isNotEmpty() }
        when {
            usable.size == 1 -> useEmbeddedTrack(usable[0])
            usable.isEmpty() -> {
                val hasPlayerTextTrack = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSupported } &&
                    tracks.none { it.imageBased }
                if (_state.value.cues.isNotEmpty() || hasPlayerTextTrack) {
                    _state.update {
                        it.copy(
                            status = if (it.cues.isNotEmpty()) "正在翻译视频自带字幕…" else "正在跟随播放翻译自带字幕…",
                            error = null,
                        )
                    }
                    if (translateEmbedded) startTranslation()
                } else {
                    _state.update {
                        it.copy(
                            status = "",
                            error = if (tracks.any { t -> t.imageBased }) "视频自带的是图形字幕（PGS / VobSub），没有文字，无法翻译。可以用 AI 识别字幕"
                            else "视频里没有找到文字字幕轨。画面里烧录的字幕无法提取，可以用 AI 识别字幕",
                        )
                    }
                }
            }
            // 多条：如果已经在边读边翻译首选字幕轨，直接完成合并继续翻；否则弹出选择
            else -> {
                val preferred = preferredEmbeddedTrack(usable)
                if (translateEmbedded && preferred != null && _state.value.cues.isNotEmpty()) {
                    useEmbeddedTrack(preferred)
                } else {
                    _state.update { it.copy(status = "找到 ${usable.size} 条字幕轨，请选择一条", choosingEmbedded = true) }
                }
            }
        }
    }

    // ---------------- 下载版：分享链接 → 下载 → 字幕 → 播放 ----------------

    /**
     * 用 yt-dlp 下载链接里的视频和平台字幕，保存到 Movies/Voxtitle，
     * 载入字幕（没有就按设置自动 AI 识别），需要时开始翻译，然后播放。
     */
    fun downloadLink(url: String) {
        val downloader = linkDownloader ?: return
        if (linkJob?.isActive == true) {
            downloader.cancel()
            linkJob?.cancel()
        }
        _state.update { it.copy(linkTask = LinkTask(url)) }
        fun progress(p: LinkProgress, title: String? = null) =
            _state.update { s -> s.copy(linkTask = s.linkTask?.copy(progress = p, title = title ?: s.linkTask.title)) }

        linkJob = viewModelScope.launch {
            val app = getApplication<Application>()
            val settings = _state.value.settings
            try {
                // 临时目录放在应用的外部存储里，视频可能很大
                val dir = java.io.File(app.getExternalFilesDir(null) ?: app.filesDir, "link-downloads")
                val cookies = cookieJar.file.takeIf { cookieJar.exists }
                val result = downloader.download(url, dir, settings.dlQuality, settings.ttsLocale, cookies) { p ->
                    progress(p, p.detail.takeIf { p.stage == LinkStage.DOWNLOAD && it.isNotEmpty() && '%' !in it })
                }
                progress(LinkProgress(LinkStage.SAVE, 0f), result.title)
                val savedSize = result.video.length().coerceAtLeast(0L)
                val savedExt = result.video.extension.ifEmpty { "mp4" }
                val uri = withContext(Dispatchers.IO) {
                    com.aisub.player.download.MovieSaver.save(app, result.video, result.title) { f ->
                        progress(LinkProgress(LinkStage.SAVE, f))
                    }
                }
                com.aisub.player.media.Downloads.recordExternalCompleted(
                    context = app,
                    name = "${result.title}.$savedExt",
                    sourceUrl = url,
                    savedUri = uri.toString(),
                    localPath = if (uri.scheme == "file") uri.path else null,
                    sizeBytes = savedSize,
                    source = com.aisub.player.media.DownloadSource.LINK,
                )

                progress(LinkProgress(LinkStage.SUBTITLE, null))
                val cues = withContext(Dispatchers.IO) {
                    fun read(f: java.io.File?) = f?.let { SubtitleParser.parse(decodeText(it.readBytes())) }.orEmpty()
                    var source = read(result.subtitle)
                    if (result.autoCaption) source = PlatformSubtitles.cleanRolling(source)
                    val target = read(result.translation)
                    listOfNotNull(result.subtitle, result.translation).forEach { it.delete() }
                    if (source.isEmpty()) target else if (target.isEmpty()) source else PlatformSubtitles.mergeTranslation(source, target)
                }
                if (cues.isNotEmpty()) store.save(uri, cues)

                play(listOf(MediaLibrary.entryFor(app, uri)), 0)
                val s = _state.value.settings
                when {
                    _state.value.cues.isEmpty() && s.dlAutoAsr -> generateSubtitles()
                    s.autoTranslate && cues.any { it.translation == null } && s.createTranslator() != null -> startTranslation()
                }
                _state.update { st -> st.copy(linkTask = st.linkTask?.copy(done = true)) }
            } catch (e: CancellationException) {
                _state.update { it.copy(linkTask = null) }
                throw e
            } catch (e: Exception) {
                android.util.Log.e("Voxtitle", "链接下载失败", e)
                _state.update { s -> s.copy(linkTask = s.linkTask?.copy(error = e.message ?: e.toString())) }
            }
        }
    }

    fun cancelLink() {
        linkDownloader?.cancel()
        linkJob?.cancel()
        _state.update { it.copy(linkTask = null) }
    }

    /** 界面已经跳到播放页（或关闭了出错提示）。 */
    fun clearLinkTask() = _state.update { it.copy(linkTask = null) }

    /** 用某条自带字幕轨作为当前字幕（之后可以翻译、朗读、导出）。 */
    fun useEmbeddedTrack(track: EmbeddedSubtitles.Track) {
        val video = _state.value.videoUri ?: return
        if (track.cues.isEmpty()) return
        val sameStreamingTrack = streamingEmbeddedTrackId == null || streamingEmbeddedTrackId == track.id
        gapWatch?.cancel()
        transcribeJob?.cancel()
        embeddedJob?.cancel()
        captionJob?.cancel()
        if (!sameStreamingTrack) {
            translateJob?.cancel()
        }
        streamingEmbeddedTrackId = track.id
        val settings = _state.value.settings
        val asrLanguage = _state.value.asrSettings.asrLanguage
        val cleanTrackCues = track.cues.map { sanitizeEmbeddedCue(it, settings.ttsLocale, asrLanguage) }
        var finalCues: List<Cue> = cleanTrackCues
        _state.update { s ->
            val merged = if (sameStreamingTrack && s.cues.isNotEmpty()) {
                val byKey = s.cues.associateBy { it.startMs to it.text }
                var maxId = s.cues.maxOfOrNull { it.id } ?: 0
                (s.cues + cleanTrackCues)
                    .distinctBy { it.startMs to it.text }
                    .sortedBy { it.startMs }
                    .map { c -> byKey[c.startMs to c.text] ?: c.copy(id = ++maxId) }
            } else {
                cleanTrackCues
            }
            finalCues = merged
            s.copy(
                cues = merged,
                status = if (s.translating) s.status else "已载入视频自带字幕「${track.title}」${merged.size} 句",
                error = null,
                failedTask = null,
                choosingEmbedded = false,
            )
        }
        dropCoverage(video)
        if (_state.value.current?.isLive != true) {
            store.overwriteOriginalBackup(video, finalCues)
            _state.update { it.copy(hasOriginalSubtitleBackup = store.hasOriginalBackup(video)) }
        }
        if (_state.value.current?.let(::isRemote) != true) {
            store.save(video, finalCues)
        }
        val translate = translateEmbedded || streamingEmbeddedTranslate
        translateEmbedded = false
        if (finalCues.none { it.translation == null }) return
        // 点「翻译」进来的：翻译没配置好时也调用，好提示出原因
        if (translate || (settings.autoTranslate && settings.createTranslator() != null)) startTranslation()
    }

    fun dismissEmbeddedChoice() {
        translateEmbedded = false
        _state.update { it.copy(choosingEmbedded = false) }
    }

    private fun applySubtitleText(video: Uri, text: String): Int {
        val cues = SubtitleParser.parse(text)
        if (cues.isEmpty()) throw IllegalArgumentException("文件里没有识别到字幕")
        cancelAll()
        val curSettings = _state.value.settings
        val hasTrans = cues.any { !it.translation.isNullOrBlank() }
        val needEnableAi = !curSettings.showAiSubtitles
        val needShowTrans = hasTrans && !curSettings.showTranslation
        val needShowOrig = !hasTrans && !curSettings.showOriginal && !curSettings.showTranslation
        if (needEnableAi || needShowTrans || needShowOrig) {
            updateSettings(
                curSettings.copy(
                    showAiSubtitles = true,
                    showTranslation = if (needShowTrans) true else curSettings.showTranslation,
                    showOriginal = if (needShowOrig) true else curSettings.showOriginal,
                ),
            )
        }
        val liveNow = _state.value.current?.isLive == true
        if (!liveNow) {
            store.overwriteOriginalBackup(video, cues)
        }
        _state.update {
            it.copy(
                cues = cues,
                hasOriginalSubtitleBackup = !liveNow && store.hasOriginalBackup(video),
                choosingEmbedded = false,
                status = "已载入 ${cues.size} 句字幕",
                error = null,
                failedTask = null,
            )
        }
        if (_state.value.settings.preferLoadedSubtitles) {
            extras.disableTrackType(C.TRACK_TYPE_TEXT)
        }
        dropCoverage(video)
        store.save(video, cues)
        return cues.size
    }

    // ---------------- 在线字幕 ----------------

    private var online: Pair<AppSettings, OnlineSubtitles>? = null

    /** 按当前设置创建（设置没变就复用，保留 OpenSubtitles 的登录状态）。 */
    fun onlineSubtitles(): OnlineSubtitles {
        val s = _state.value.settings
        online?.takeIf { it.first == s }?.let { return it.second }
        return OnlineSubtitles(s.osApiKey, s.osUsername, s.osPassword, s.assrtToken).also { online = s to it }
    }

    /** 详情页识别出的影片名（按视频地址，每个字幕来源一个）：播放时搜字幕默认用它，比文件名好搜 */
    private val subtitleQueries = HashMap<String, Map<OnlineSubtitleSource, String>>()

    fun rememberSubtitleQueries(video: String, queries: Map<OnlineSubtitleSource, String>) {
        queries.filterValues { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { subtitleQueries[video] = it }
    }

    fun subtitleQueries(video: Uri?): Map<OnlineSubtitleSource, String> = video?.let { subtitleQueries[it.toString()] }.orEmpty()

    /** 搜索框的默认内容：识别出的影片名，没有就是去掉扩展名的文件名。 */
    fun defaultSubtitleQuery(video: Uri? = _state.value.videoUri, source: OnlineSubtitleSource? = null): String =
        subtitleQueries(video).let { q -> source?.let(q::get) ?: q.values.firstOrNull() }
            ?: _state.value.current?.title?.substringBeforeLast('.').orEmpty()

    /** [video]：给哪个视频找字幕，默认是正在放的 */
    suspend fun searchOnlineSubtitles(source: OnlineSubtitleSource, query: String, video: Uri? = _state.value.videoUri): List<OnlineSubtitle> = withContext(Dispatchers.IO) {
        // 本地文件附带哈希，能精确匹配到同一版本的字幕
        val hash = if (source == OnlineSubtitleSource.OPENSUBTITLES && video != null) {
            OnlineSubtitles.movieHash(getApplication(), video)
        } else {
            null
        }
        onlineSubtitles().search(source, query, _state.value.settings.subtitleLanguages, hash)
    }

    /** 下载字幕，返回句数。是正在放的视频就直接替换当前字幕；不是的话存起来，播放时自动载入。 */
    suspend fun downloadOnlineSubtitle(sub: OnlineSubtitle, video: Uri? = _state.value.videoUri): Int {
        video ?: throw IllegalStateException("没有正在播放的视频")
        val text = withContext(Dispatchers.IO) { onlineSubtitles().download(sub) }
        if (video == _state.value.videoUri) return applySubtitleText(video, text)
        val cues = SubtitleParser.parse(text)
        if (cues.isEmpty()) throw IllegalArgumentException("文件里没有识别到字幕")
        withContext(Dispatchers.IO) {
            // 换成了下载的字幕，不再按识别范围续识别（正在放的是别的视频，只清它存着的）
            store.clearCoverage(video)
            store.save(video, cues)
            store.overwriteOriginalBackup(video, cues)
        }
        return cues.size
    }

    /** 当前播放队列存为播放列表。 */
    fun saveQueueAsPlaylist(name: String) {
        val p = library.createPlaylist(name)
        library.savePlaylists(library.playlists().map { if (it.id == p.id) it.copy(items = queue, updatedAt = System.currentTimeMillis()) else it })
    }

    val queueSize get() = queue.size

    /** 当前播放队列（直播时就是频道列表） */
    val queueEntries: List<MediaEntry> get() = queue

    /** 切到队列里的第 index 个。直播从最新画面开始，其他的从上次看到的地方继续。 */
    fun playQueueIndex(index: Int) {
        if (index !in queue.indices) return
        val e = queue[index]
        if (webMusicPlayer != null && player === webMusicPlayer && com.aisub.player.music.WebStreamingMusic.isStreamingUri(e.uri)) {
            val w = webMusicPlayer!!
            if (index in 0 until w.mediaItemCount) {
                savePosition()
                w.seekTo(index, 0L)
                w.play()
                return
            }
        }
        if (usingExternalKernel || (e.isLive && (e.uri in vlcChannels || e.uri in mpvChannels)) || manualEntryKernel[e.uri] != null) {
            play(queue, index)
            return
        }
        savePosition()
        if (e.isLive) exoPlayer.seekToDefaultPosition(index) else exoPlayer.seekTo(index, resumePosition(e))
        exoPlayer.play()
    }

    private fun jumpToMusicTrackStart(index: Int) {
        if (index !in queue.indices) return
        val e = queue[index]
        if (webMusicPlayer != null && player === webMusicPlayer && com.aisub.player.music.WebStreamingMusic.isStreamingUri(e.uri)) {
            val w = webMusicPlayer!!
            if (index in 0 until w.mediaItemCount) {
                savePosition()
                w.seekTo(index, 0L)
                w.play()
                return
            }
        }
        if (!usingExternalKernel && manualEntryKernel[e.uri] == null && !VlcPlayer.needsVlc(e.title)) {
            savePosition()
            exoPlayer.seekTo(index, 0L)
            exoPlayer.play()
            return
        }
        playQueueIndex(index)
    }

    /** 从播放队列里去掉第 index 个；去掉的是正在放的就接着放下一个。 */
    fun removeQueueIndex(index: Int) {
        if (index !in queue.indices || queue.size <= 1) return
        val removingCurrent = queue[index].uri == _state.value.current?.uri
        val updated = queue.toMutableList().also { it.removeAt(index) }
        queue = updated
        if (usingExternalKernel) {
            if (removingCurrent) {
                play(updated, index.coerceAtMost(updated.lastIndex))
            } else if (webMusicPlayer != null && player === webMusicPlayer) {
                webMusicPlayer?.removeMediaItem(index)
            }
        } else {
            exoPlayer.removeMediaItem(index)
        }
        _state.update { it.copy(queueVersion = it.queueVersion + 1) }
        val cur = _state.value.current
        if (cur != null && cur.isMusic && queue.isNotEmpty()) {
            val idx = resolveMusicQueueIndex(queue, cur.uri, player.mediaItemCount, player.currentMediaItemIndex)
            library.saveMusicSession(queue, idx, player.currentPosition.coerceAtLeast(0L))
        }
    }

    /**
     * 一键开启 / 关闭（或长按刷新）当前播放歌曲的「无限相似推荐」：
     * 开启后立即截断旧队列后续无关曲目（不中断当前歌曲播放），马上追加相似曲目并持续无限续播。
     */
    fun toggleSimilarRecommend(forceRefreshCurrent: Boolean = false): Boolean {
        val turningOn = !_state.value.infiniteShuffle || forceRefreshCurrent
        if (turningOn) {
            pendingJumpAfterReplenish = false
            infiniteReplenishJob?.cancel()
            truncateUpcomingMusicTail()
            applyMusicPlayMode(infiniteShuffle = true, shuffleEnabled = false, repeatMode = Player.REPEAT_MODE_OFF)
            return true
        } else {
            applyMusicPlayMode(infiniteShuffle = false, shuffleEnabled = false, repeatMode = Player.REPEAT_MODE_ALL)
            return false
        }
    }

    private fun truncateUpcomingMusicTail() {
        val cur = _state.value.current?.takeIf { it.isMusic } ?: return
        if (queue.size <= 1) return
        val curIdx = queue.indexOfFirst { it.uri == cur.uri }.takeIf { it >= 0 } ?: return
        if (curIdx >= queue.lastIndex) return
        val oldSize = queue.size
        queue = queue.subList(0, curIdx + 1).toList()
        if (!usingExternalKernel && exoPlayer.mediaItemCount > curIdx + 1) {
            exoPlayer.removeMediaItems(curIdx + 1, minOf(oldSize, exoPlayer.mediaItemCount))
        } else if (webMusicPlayer != null && player === webMusicPlayer && webMusicPlayer!!.mediaItemCount > curIdx + 1) {
            webMusicPlayer?.removeMediaItems(curIdx + 1, minOf(oldSize, webMusicPlayer!!.mediaItemCount))
        }
        _state.update { it.copy(queueVersion = it.queueVersion + 1) }
    }

    /** 切换音乐播放模式（顺序 / 列表循环 / 单曲循环 / 随机播放 / 相似推荐），同步各内核与队列抽屉状态。 */
    fun applyMusicPlayMode(infiniteShuffle: Boolean, shuffleEnabled: Boolean, repeatMode: Int) {
        val wasInfinite = _state.value.infiniteShuffle
        val effectiveShuffle = if (infiniteShuffle) false else shuffleEnabled
        val effectiveRepeat = if (infiniteShuffle) Player.REPEAT_MODE_OFF else repeatMode
        player.shuffleModeEnabled = effectiveShuffle
        player.repeatMode = effectiveRepeat
        if (_state.value.current?.let { !it.isVideo && !it.isLive } != false) {
            exoPlayer.shuffleModeEnabled = effectiveShuffle
            exoPlayer.repeatMode = effectiveRepeat
        }
        webMusicPlayer?.let { w ->
            w.shuffleModeEnabled = effectiveShuffle
            w.repeatMode = effectiveRepeat
        }
        playbackPrefs.edit().putBoolean("infinite_shuffle", infiniteShuffle).apply()
        if (infiniteShuffle && !wasInfinite) {
            truncateUpcomingMusicTail()
        }
        _state.update {
            it.copy(
                infiniteShuffle = infiniteShuffle,
                similarRecommending = if (infiniteShuffle) it.similarRecommending else false,
                playModeVersion = it.playModeVersion + 1,
            )
        }
        if (infiniteShuffle) {
            _state.value.current?.takeIf { it.isMusic }?.let(::recordInfinitePlayed)
            replenishInfiniteShuffleIfNeeded(forceIfSingle = true)
        } else {
            pendingJumpAfterReplenish = false
            infiniteReplenishJob?.cancel()
        }
    }

    private fun extractMusicTitleArtist(entry: MediaEntry): Triple<String, String, String> {
        val liveTags = if (_state.value.current?.uri == entry.uri) music.state.value.tags else null
        val prog = ServerProgress.find(entry.uri)
        val rawTitle = liveTags?.title?.takeIf { it.isNotBlank() }
            ?: prog?.title?.takeIf { it.isNotBlank() }
            ?: entry.displayTitle
        val rawArtist = liveTags?.artist?.takeIf { it.isNotBlank() }
            ?: prog?.artist?.takeIf { it.isNotBlank() }
            ?: entry.folder.substringBefore(" - ").trim()
        val rawAlbum = liveTags?.album?.takeIf { it.isNotBlank() }
            ?: prog?.album.orEmpty()
        return Triple(rawTitle, rawArtist, rawAlbum)
    }

    private fun recordInfinitePlayed(entry: MediaEntry) {
        if (!entry.isMusic) return
        infinitePlayedUris.remove(entry.uri)
        infinitePlayedUris.add(entry.uri)
        while (infinitePlayedUris.size > 200) {
            val first = infinitePlayedUris.iterator().next()
            infinitePlayedUris.remove(first)
        }
        val (t, a, _) = extractMusicTitleArtist(entry)
        val key = com.aisub.player.meta.MusicDiscoverRepository.songNormKey(t, a)
        if (key.isNotBlank() && key != "|") {
            infinitePlayedKeys.remove(key)
            infinitePlayedKeys.add(key)
            while (infinitePlayedKeys.size > 200) {
                val first = infinitePlayedKeys.iterator().next()
                infinitePlayedKeys.remove(first)
            }
        }
    }

    private fun appendEntriesToQueue(newEntries: List<MediaEntry>): Int {
        if (newEntries.isEmpty()) return 0
        val cur = _state.value.current
        val curStreamSvc = com.aisub.player.music.WebMusicService.fromUri(cur?.uri)
        val existingUris = queue.mapTo(HashSet(queue.size + newEntries.size)) { it.uri }
        val filtered = ArrayList<MediaEntry>(newEntries.size)
        for (e in newEntries) {
            if (e.uri.isBlank() || !existingUris.add(e.uri)) continue
            if (curStreamSvc != null) {
                if (com.aisub.player.music.WebMusicService.fromUri(e.uri) != curStreamSvc) continue
            } else {
                if (com.aisub.player.music.WebStreamingMusic.isStreamingUri(e.uri)) continue
                if (VlcPlayer.needsVlc(e.title)) continue
            }
            filtered += e
        }
        if (filtered.isEmpty()) return 0
        queue = queue + filtered
        if (!usingExternalKernel) {
            exoPlayer.addMediaItems(filtered.map(::itemOf))
        } else if (webMusicPlayer != null && player === webMusicPlayer) {
            webMusicPlayer?.addMediaItems(filtered.map(::itemOf))
        }
        _state.update { it.copy(queueVersion = it.queueVersion + 1) }
        return filtered.size
    }

    private fun jumpToNextInfiniteCandidate(currentUri: String?) {
        val curIdx = queue.indexOfFirst { it.uri == currentUri }
        val nextSequential = if (curIdx >= 0) {
            ((curIdx + 1) until queue.size).firstOrNull { idx ->
                val cand = queue[idx]
                cand.isMusic && cand.uri != currentUri
            }
        } else null
        if (nextSequential != null) {
            jumpToMusicTrackStart(nextSequential)
            return
        }
        val unplayed = queue.indices.filter { idx ->
            val cand = queue[idx]
            cand.isMusic && cand.uri != currentUri && cand.uri !in infinitePlayedUris
        }
        if (unplayed.isNotEmpty()) {
            jumpToMusicTrackStart(unplayed.first())
            return
        }
        if (queue.isNotEmpty()) {
            player.seekTo(0)
            player.play()
        }
    }

    private fun replenishInfiniteShuffleIfNeeded(
        forceIfSingle: Boolean = false,
        playFirstAppended: Boolean = false,
    ) {
        if (!_state.value.infiniteShuffle) return
        val cur = _state.value.current?.takeIf { it.isMusic } ?: return
        val curIdx = queue.indexOfFirst { it.uri == cur.uri }.coerceAtLeast(0)
        val upcomingCount = (queue.size - 1 - curIdx).coerceAtLeast(0)
        if (!playFirstAppended && !forceIfSingle && upcomingCount > 4) return
        if (playFirstAppended) pendingJumpAfterReplenish = true
        if (infiniteReplenishJob?.isActive == true) return

        val snapshotQueue = queue.toList()
        val snapshotPlayedUris = HashSet(infinitePlayedUris)
        val snapshotPlayedKeys = HashSet(infinitePlayedKeys)
        val (seedTitle, seedArtist, seedAlbum) = extractMusicTitleArtist(cur)
        val sourcePref = _state.value.settings.musicDiscoverSource

        _state.update { it.copy(similarRecommending = true) }
        infiniteReplenishJob = viewModelScope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) {
                    runCatching {
                        fetchInfiniteShuffleCandidates(
                            seedEntry = cur,
                            seedTitle = seedTitle,
                            seedArtist = seedArtist,
                            seedAlbum = seedAlbum,
                            existingQueue = snapshotQueue,
                            playedUris = snapshotPlayedUris,
                            playedKeys = snapshotPlayedKeys,
                            discoverSourcePref = sourcePref,
                        )
                    }.getOrDefault(emptyList())
                }
                if (!_state.value.infiniteShuffle) {
                    pendingJumpAfterReplenish = false
                    return@launch
                }
                val activeCur = _state.value.current?.takeIf { it.isMusic }
                if (activeCur != null) {
                    appendEntriesToQueue(fetched)
                }
                if (pendingJumpAfterReplenish) {
                    pendingJumpAfterReplenish = false
                    jumpToNextInfiniteCandidate(_state.value.current?.uri)
                }
            } finally {
                pendingJumpAfterReplenish = false
                _state.update { it.copy(similarRecommending = false) }
            }
        }
    }

    private suspend fun fetchInfiniteShuffleCandidates(
        seedEntry: MediaEntry,
        seedTitle: String,
        seedArtist: String,
        seedAlbum: String,
        existingQueue: List<MediaEntry>,
        playedUris: Set<String>,
        playedKeys: Set<String>,
        discoverSourcePref: com.aisub.player.MusicDiscoverSource,
    ): List<MediaEntry> {
        val app = getApplication<Application>()
        val existingUris = existingQueue.mapTo(HashSet()) { it.uri }
        val existingKeys = existingQueue.mapTo(HashSet()) { q ->
            val prog = ServerProgress.find(q.uri)
            val t = prog?.title ?: q.displayTitle
            val a = prog?.artist ?: q.folder.substringBefore(" - ").trim()
            com.aisub.player.meta.MusicDiscoverRepository.songNormKey(t, a)
        }

        // 1. 流媒体音乐源（Apple Music / Spotify / YouTube Music / 网易云音乐 / QQ音乐）
        val streamSvc = com.aisub.player.music.WebMusicService.fromUri(seedEntry.uri)
        if (streamSvc != null) {
            val preferredSource = when (streamSvc) {
                com.aisub.player.music.WebMusicService.NETEASE_MUSIC -> com.aisub.player.MusicDiscoverSource.NETEASE
                com.aisub.player.music.WebMusicService.QQ_MUSIC -> com.aisub.player.MusicDiscoverSource.QQ
                com.aisub.player.music.WebMusicService.APPLE_MUSIC -> com.aisub.player.MusicDiscoverSource.APPLE
                else -> discoverSourcePref
            }
            val seedDiscover = com.aisub.player.meta.DiscoverItem(
                id = "seed:${seedEntry.uri}",
                kind = "music",
                title = seedTitle,
                originalTitle = seedArtist,
                year = null,
                overview = "",
                artist = seedArtist,
                album = seedAlbum,
            )
            val excludeTitlesNorm = existingQueue.mapTo(HashSet()) { q ->
                val prog = ServerProgress.find(q.uri)
                com.aisub.player.meta.MusicDiscoverRepository.normMusicText(prog?.title ?: q.displayTitle)
            }
            val dedupedDiscover = runCatching {
                val batch = com.aisub.player.meta.MusicRecommendationEngine.fetchInfiniteSimilarBatch(
                    seed = seedDiscover,
                    sourcePref = preferredSource,
                    excludeKeys = existingKeys + playedKeys,
                    excludeTitlesNorm = excludeTitlesNorm,
                    limit = 12,
                )
                if (batch.isNotEmpty()) batch
                else com.aisub.player.meta.MusicRecommendationEngine.fetchInfiniteSimilarBatch(
                    seed = seedDiscover,
                    sourcePref = preferredSource,
                    excludeKeys = existingKeys,
                    excludeTitlesNorm = setOf(com.aisub.player.meta.MusicDiscoverRepository.normMusicText(seedTitle)),
                    limit = 10,
                )
            }.getOrDefault(emptyList())

            val built = ArrayList<MediaEntry>()
            val seenBuiltUris = HashSet(existingUris)
            for (d in dedupedDiscover) {
                val entry = com.aisub.player.music.WebStreamingMusic.buildEntryFromDiscoverItem(streamSvc, d)
                if (seenBuiltUris.add(entry.uri) && entry.uri !in playedUris) {
                    built += entry
                    if (built.size >= 12) break
                }
            }
            if (built.size < 6) {
                val libItems = runCatching {
                    com.aisub.player.music.WebStreamingMusic.loadLibraryTracks(app, streamSvc)
                }.getOrDefault(emptyList()).shuffled()
                for (si in libItems) {
                    val entry = si.toMusicMediaEntry("web:${streamSvc.name}", streamSvc.label) ?: continue
                    if (seenBuiltUris.add(entry.uri) && entry.uri !in playedUris) {
                        built += entry
                        if (built.size >= 12) break
                    }
                }
            }
            return built
        }

        // 2. 专用远程音乐媒体库（Plex / Navidrome / Subsonic / Emby / Jellyfin）
        val serverId = ServerProgress.find(seedEntry.uri)?.serverId?.takeIf { !it.startsWith("web:") }
        val srv = serverId?.let { id ->
            library.servers().firstOrNull { it.id == id && com.aisub.player.music.MusicSourceStore.isStructuredMusicServer(it.type) }
        }
        if (srv != null) {
            val client = clientFor(srv)
            val candidates = ArrayList<MediaEntry>()
            if (seedArtist.isNotBlank()) {
                runCatching { com.aisub.player.music.MusicSourceStore.searchServerMusic(client, seedArtist) }
                    .getOrDefault(emptyList())
                    .shuffled()
                    .mapNotNull { it.toMusicMediaEntry(srv.id, srv.name) }
                    .take(6)
                    .let { candidates += it }
            }
            val now = System.currentTimeMillis()
            val cached = synchronized(cachedServerTracks) { cachedServerTracks[srv.id] }
            val allServerTracks = if (cached != null && now - cached.first < 5 * 60_000L && cached.second.isNotEmpty()) {
                cached.second
            } else {
                val secKey = com.aisub.player.music.MusicSourceStore.active(app)
                    .takeIf { it.serverId == srv.id }?.sectionKey
                val loaded = runCatching {
                    com.aisub.player.music.MusicSourceStore.loadServerTracks(client, secKey)
                }.getOrDefault(emptyList()).mapNotNull {
                    it.toMusicMediaEntry(srv.id, srv.name)
                }
                if (loaded.isNotEmpty()) {
                    synchronized(cachedServerTracks) { cachedServerTracks[srv.id] = now to loaded }
                }
                loaded
            }
            candidates += allServerTracks.shuffled()
            val unplayed = candidates.distinctBy { it.uri }
                .filter { it.uri !in existingUris && it.uri !in playedUris }
            return (unplayed.ifEmpty { candidates.distinctBy { it.uri }.filter { it.uri !in existingUris } }).take(12)
        }

        // 3. 本机音乐库、歌单与听歌历史（严格过滤隐藏目录与本地音频筛选规则）
        val localHidden = library.hiddenFolders().filter { it.serverId == null }
        fun isHiddenLocal(e: MediaEntry): Boolean =
            !e.isLive && e.folder.isNotEmpty() && localHidden.any { h ->
                e.folder == h.path || e.folder.startsWith(h.path.trimEnd('/') + "/")
            }
        val audioFilter = com.aisub.player.media.LocalMediaFilterStore.ensureInit(app)
        val localAudios = runCatching { MediaLibrary.audios(app) }.getOrDefault(emptyList())
            .filter { !isHiddenLocal(it) && audioFilter.matchesAudio(it) }
        val playlistAudios = library.playlists().asSequence()
            .flatMap { it.items.asSequence() }
            .filter { it.isMusic && !com.aisub.player.music.WebStreamingMusic.isStreamingUri(it.uri) && !isHiddenLocal(it) }
            .toList()
        val historyAudios = library.history().asSequence()
            .map { it.entry }
            .filter { it.isMusic && !com.aisub.player.music.WebStreamingMusic.isStreamingUri(it.uri) && !isHiddenLocal(it) }
            .toList()
        val pool = (localAudios + playlistAudios + historyAudios)
            .distinctBy { it.uri }
            .filter { it.uri !in existingUris && !VlcPlayer.needsVlc(it.title) }

        val sameArtistOrFolder = pool.filter { cand ->
            (seedArtist.length >= 2 && (cand.displayTitle.contains(seedArtist, ignoreCase = true) || cand.folder.contains(seedArtist, ignoreCase = true))) ||
                (seedEntry.folder.isNotBlank() && cand.folder == seedEntry.folder)
        }.shuffled()
        val prioritized = (sameArtistOrFolder.take(6) + pool.shuffled()).distinctBy { it.uri }
        val unplayed = prioritized.filter { it.uri !in playedUris }
        return (unplayed.ifEmpty { prioritized }).take(12)
    }

    // ---- 「我喜欢」：存成一个普通的播放列表，在首页的播放列表里也能看到 ----

    private val favoriteSyncJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private fun syncFavoriteToSourceAsync(
        entry: MediaEntry,
        liked: Boolean,
        titleHint: String = "",
        artistHint: String = "",
        onSyncResult: ((Boolean, com.aisub.player.music.WebStreamingMusic.FavoriteSyncResult) -> Unit)? = null,
    ) {
        val uri = entry.uri
        favoriteSyncJobs.remove(uri)?.cancel()
        val job = viewModelScope.launch {
            val result = com.aisub.player.music.WebStreamingMusic.syncAnyTrackFavorite(
                context = getApplication(),
                uriString = uri,
                titleHint = titleHint.ifBlank { entry.displayTitle },
                artistHint = artistHint,
                liked = liked,
            )
            onSyncResult?.invoke(liked, result)
        }
        favoriteSyncJobs[uri] = job
        job.invokeOnCompletion { favoriteSyncJobs.remove(uri, job) }
    }

    fun isLiked(uri: String): Boolean = library.isLiked(uri)

    /** 喜欢 / 取消喜欢正在播放的歌，返回现在是否喜欢；同时后台同步到在线音源或自建音乐库 */
    fun toggleLiked(
        onSyncResult: ((Boolean, com.aisub.player.music.WebStreamingMusic.FavoriteSyncResult) -> Unit)? = null,
    ): Boolean {
        val e = _state.value.current ?: return false
        val now = library.toggleLiked(e).also { NowPlayingWidget.refresh(getApplication()) }
        val tags = music.state.value.tags
        syncFavoriteToSourceAsync(
            entry = e,
            liked = now,
            titleHint = tags?.title?.takeIf { it.isNotBlank() } ?: e.displayTitle,
            artistHint = tags?.artist.orEmpty(),
            onSyncResult = onSyncResult,
        )
        return now
    }

    fun playlists() = library.playlists()

    /** 把正在播放的加进播放列表；id 为 null 时新建一个叫 newName 的列表 */
    fun addCurrentToPlaylist(
        id: String?,
        newName: String = "",
        onSyncResult: ((Boolean, com.aisub.player.music.WebStreamingMusic.FavoriteSyncResult) -> Unit)? = null,
    ) {
        val e = _state.value.current ?: return
        val target = id ?: library.createPlaylist(newName.ifBlank { "新建播放列表" }).id
        val all = library.playlists()
        val targetPl = all.firstOrNull { it.id == target }
        var added = false
        library.savePlaylists(all.map { p ->
            if (p.id != target || p.items.any { it.uri == e.uri }) p
            else {
                added = true
                p.copy(items = p.items + e, updatedAt = System.currentTimeMillis())
            }
        })
        if (added && targetPl?.name == LIKED_PLAYLIST) {
            NowPlayingWidget.refresh(getApplication())
            val tags = music.state.value.tags
            syncFavoriteToSourceAsync(
                entry = e,
                liked = true,
                titleHint = tags?.title?.takeIf { it.isNotBlank() } ?: e.displayTitle,
                artistHint = tags?.artist.orEmpty(),
                onSyncResult = onSyncResult,
            )
        }
    }

    /**
     * 上一个 / 下一个，按队列顺序（跟随循环、随机与无限随机播放设置）。
     * restartFirst 时「上一个」在播放超过 3 秒时先回到开头，和常见音乐播放器的按钮一样。
     */
    fun skipInQueue(next: Boolean, restartFirst: Boolean = false) {
        if (!next && restartFirst && player.currentPosition > 3000 && _state.value.current?.isLive != true) {
            player.seekTo(0)
            return
        }
        if (next && _state.value.infiniteShuffle && _state.value.current?.isMusic == true) {
            val curUri = _state.value.current?.uri
            val curIdx = queue.indexOfFirst { it.uri == curUri }
            val nextIdx = if (curIdx >= 0) ((curIdx + 1) until queue.size).firstOrNull { queue[it].isMusic } else null
            if (nextIdx != null) {
                jumpToMusicTrackStart(nextIdx)
                replenishInfiniteShuffleIfNeeded()
            } else {
                replenishInfiniteShuffleIfNeeded(forceIfSingle = true, playFirstAppended = true)
            }
            return
        }
        if (usingExternalKernel) {
            if (queue.size > 1) {
                val cur = queue.indexOfFirst { it.uri == _state.value.current?.uri }.coerceAtLeast(0)
                if (next && player.shuffleModeEnabled && _state.value.current?.isMusic == true) {
                    val candidates = queue.indices.filter { it != cur }
                    if (candidates.isNotEmpty()) jumpToMusicTrackStart(candidates.random())
                    return
                }
                val rawTarget = cur + if (next) 1 else -1
                val target = if (player.repeatMode == Player.REPEAT_MODE_ALL || _state.value.current?.isLive == true) {
                    rawTarget.mod(queue.size)
                } else {
                    rawTarget.takeIf { it in queue.indices } ?: return
                }
                playQueueIndex(target)
            }
            return
        }
        val target = if (next) exoPlayer.nextMediaItemIndex else exoPlayer.previousMediaItemIndex
        if (target != C.INDEX_UNSET) playQueueIndex(target)
    }

    /** 设置页的"测试连接"：用 1 秒静音请求一次识别服务。返回给用户看的结果。 */
    suspend fun testAsr(settings: AppSettings): String = withContext(Dispatchers.IO) {
        settings.asrProblem()?.let { return@withContext it }
        if (settings.asrEngine == AsrEngine.LOCAL) {
            val model = ModelCatalog.byId(settings.localModel)
            return@withContext if (models.isReady(model)) "${model.label} 已就绪" else "${model.label} 尚未下载，首次识别时会自动下载"
        }
        try {
            settings.createCloudEngine().use { engine ->
                engine.accept(FloatArray(Transcriber.SAMPLE_RATE)) {}
                engine.finish {}
            }
            "连接成功"
        } catch (e: Exception) {
            "连接失败：${e.message}"
        }
    }

    /** 设置页的"测试连接"：直接测试当前选中的单一翻译服务。 */
    suspend fun testTranslator(settings: AppSettings): String {
        val translator = settings.createSingleTranslator(settings.provider) ?: return settings.translatorProblem() ?: "配置不完整"
        return try {
            val r = translator.translate(listOf("Hello, nice to meet you."), emptyList(), settings.targetLanguage).firstOrNull()
            if (r != null) "连接成功：$r" else "连接成功，但没有返回译文"
        } catch (e: Exception) {
            "连接失败：${e.message}"
        }
    }

    /** 设置页其他 Key（在线字幕、影视信息、朗读）的「测试连接」：在后台跑，出错统一成「连接失败：…」。 */
    suspend fun testService(block: suspend () -> String): String = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: Exception) {
            "连接失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 朗读的「测试连接」：拉一次 Azure 语音列表。 */
    suspend fun testTts(settings: AppSettings): String = testService {
        val (key, region, endpoint) = settings.ttsAzure()
        if (key.isBlank()) return@testService "请先填写 Speech 资源 Key"
        "连接成功：可用 ${AzureTts(key, region, endpoint).voices(null).size} 种语音"
    }

    fun clearTranslations() {
        translateJob?.cancel()
        _state.update { s ->
            s.copy(
                cues = s.cues.map { it.copy(translation = null) },
                status = "已清除译文，保留原有字幕",
            )
        }
        _state.value.videoUri?.let { persistCues(it) }
        ttsReader.reset()
    }

    /** 一键恢复语音识别或翻译前备份的原有字幕（不破坏原有字幕内容）。 */
    fun restoreOriginalSubtitles() {
        val uri = _state.value.videoUri ?: return
        val orig = store.loadOriginalBackup(uri)
        if (orig.isEmpty()) {
            extras.emit("当前视频没有可恢复的原有字幕备份")
            return
        }
        cancelAll()
        dropCoverage(uri)
        store.save(uri, orig)
        _state.update {
            it.copy(
                cues = orig,
                status = "已恢复原有字幕（${orig.size} 句）",
                translating = false,
                transcribing = false,
                error = null,
                failedTask = null,
                hasOriginalSubtitleBackup = true,
            )
        }
        ttsReader.reset()
        extras.emit("已恢复原有字幕（${orig.size} 句）")
    }

    fun exportSrt(target: Uri, mode: SrtMode) {
        val cues = _state.value.cues
        viewModelScope.launch(Dispatchers.IO) {
            try {
                getApplication<Application>().contentResolver.openOutputStream(target)!!.use { writeSrt(cues, mode, it) }
                _state.update { it.copy(status = "已导出 ${cues.size} 条字幕") }
            } catch (e: Exception) {
                _state.update { it.copy(error = "导出失败：${e.message}") }
            }
        }
    }

    override fun onCleared() {
        if (playbackStatsJob != null) {
            savePlaybackStatsCheckpoint()
            playbackStatsJob?.cancel()
            playbackStatsJob = null
        }
        stopLiveRecordingIfActive()
        stopLiveTasksIfActive()
        taskNotifier.cancel()
        equalizer.release()
        ttsReader.stop()
        previewPlayer?.release()
        ttsEngines.values.forEach { it.close() }
        savePosition(sync = true)
        cleared = true
        if (PlaybackService.onBeforeTaskRemoved === taskRemovedCallback) {
            PlaybackService.onBeforeTaskRemoved = null
        }
        exoPlayer.removeListener(listener)
        mpvPlayer?.removeListener(listener)
        vlcPlayer?.removeListener(listener)
        webMusicPlayer?.removeListener(listener)
        extras.release()
        // 新界面已经接管了会话（见 session 的注释）时，不动它的会话和后台服务
        val current = PlaybackService.session === session
        if (current) PlaybackService.session = null
        if (current) NowPlayingWidget.detach(getApplication())
        session.release()
        if (current) getApplication<Application>().let { it.stopService(Intent(it, PlaybackService::class.java)) }
        exoPlayer.release()
        assHandler.release()
        mpvPlayer?.release()
        vlcPlayer?.release()
        webMusicPlayer?.release()
        proxyInstance?.close()
        proxyInstance = null
    }

    companion object {
        private const val BATCH_SIZE = 20
        private val LOCAL_SCHEMES = setOf("content", "file", "android.resource")

        internal fun resolveMusicQueueIndex(
            queue: List<MediaEntry>,
            currentUri: String,
            playerMediaItemCount: Int,
            playerIndex: Int,
        ): Int {
            if (queue.isEmpty()) return 0
            if (playerMediaItemCount > 0 && playerIndex in queue.indices && queue[playerIndex].uri == currentUri) {
                return playerIndex
            }
            return queue.indexOfFirst { it.uri == currentUri }.takeIf { it >= 0 }
                ?: playerIndex.coerceIn(queue.indices)
        }

        /** 实时翻译（直播、远程文件）一次最多翻几句 */
        private const val REALTIME_BATCH = 6

        /** 实时翻译：播放位置之后这么久以内的句子马上翻，更远的攒批 */
        private const val REALTIME_HORIZON_MS = 90_000L

        /** 远程文件实时翻译连续失败这么多次就停下报错 */
        private const val REALTIME_MAX_FAILURES = 5
        private const val CONTEXT_SIZE = 6
        private const val TRANSLATE_PARALLEL = 3

        /** 时长未知时的"结尾" */
        private const val UNKNOWN_END = Long.MAX_VALUE / 4

        /** 从播放位置往前多识别一点，字幕不会晚于画面 */
        private const val LEAD_IN_MS = 3_000L

        /** 播放位置超出已解码位置这么多，就当作拖动了进度条，改从新位置开始 */
        private const val AHEAD_MS = 45_000L

        /** 远程视频的识别最多领先播放这么久；领先够了就停，播放追到只剩 [REMOTE_RESUME_MS] 时再继续 */
        private const val REMOTE_AHEAD_MS = 5 * 60_000L
        private const val REMOTE_RESUME_MS = 3 * 60_000L

        /** 远程视频识别时读取中断，连续重连几次 */
        private const val REMOTE_READ_RETRIES = 3
        /** 直播云端识别的分段（秒）：段越短字幕越早出来，太短识别不准 */
        private const val LIVE_FIRST_CHUNK_SEC = 4
        private const val LIVE_CHUNK_SEC = 6
        private const val LIVE_VLC_FIRST_CHUNK_SEC = 3
        private const val LIVE_VLC_CHUNK_SEC = 5
        private const val LIVE_VLC_MAX_PENDING_CHUNKS = 300

        /** 直播声音重连时塞进识别队列的记号 */
        private val LIVE_RECONNECTED = FloatArray(0)
        private const val LIVE_KEEP_CUES = 200

        /** 兼容模式这么久还没放出直播，就退回默认内核 */
        private const val VLC_LIVE_START_MS = 20_000L

        /** 识别另开连接被服务器拒绝（并发限制、风控）时的状态码 */
        private val REFUSED_CODES = setOf(403, 429, 503)

        /** 直播自带字幕拼成的一句，下一句没来时最多显示多久 */
        private const val LIVE_CAPTION_MAX_MS = 8_000L

        /** 提前读的直播字幕：一句的字在屏幕上消失后再留多久（自带字幕本来就比说话晚一点） */
        private const val LIVE_CAPTION_LINGER_MS = 1_500L

        /** 直播隐藏式字幕比说话晚的时间（听写打字）：提前读到的字幕整体往前挪这么多；各台不一样的用播放页的「提前 / 推后」微调 */
        private const val LIVE_CAPTION_LEAD_MS = 4_000L
        private const val LIVE_MAX_BACKLOG_MS = 8_000L

        /** 直播声音这么久没有新的就断开重连；刚连上时等第一段声音放宽一些 */
        private const val LIVE_AUDIO_STALL_MS = 12_000L
        private const val LIVE_AUDIO_FIRST_MS = 25_000L

        /** 兼容模式下直播不能出字幕时给的提示（播放页也用） */
        /** 识别要另开一路连接读视频（直播、网盘、NAS）：源有并发限制时会出问题 */
        const val CONCURRENCY_HINT = "语音识别要另开一路连接读取视频，直播源、网盘等限制同时连接数时，可能连不上，或把正在播放的画面挤断"

        const val VLC_NO_SUBTITLES = "兼容模式（VLC 内核）下字幕无法工作"
        private const val LIVE_MIN_CUE_MS = 1_200L

        /** 字幕至少要比画面早这么久换算好，留给翻译 */
        private const val LIVE_SAFETY_MS = 2_500L

        /** 为了对齐字幕，画面最多额外往回拖多久 */
        private const val LIVE_MAX_DELAY_MS = 30_000L

        /** 字幕识别出来这么久还换算不了时间，就改成按到达先后显示 */
        private const val LIVE_MAP_TIMEOUT_MS = 15_000L
        /** 播放页点「♡」的歌放在这个播放列表里 */
        const val LIKED_PLAYLIST = com.aisub.player.media.LIKED_PLAYLIST
    }
}

/** 字幕轨的原始格式：新版 Media3 解析后 sampleMimeType 统一成 cues，原始格式在 codecs 里 */
private fun captionCodec(f: androidx.media3.common.Format) = f.codecs ?: f.sampleMimeType

/** 听写的隐藏式字幕（CEA-608 / 708）：字幕员边听边打，比说话晚几秒 */
private fun isDictatedCaptions(f: androidx.media3.common.Format) = captionCodec(f).orEmpty().let { "cea-608" in it || "cea-708" in it } ||
    f.sampleMimeType.orEmpty().let { "cea-608" in it || "cea-708" in it }

/** 隐藏式字幕的各行：按在屏幕上的位置从上到下排（每行一个 Cue） */
private fun captionLines(cues: List<androidx.media3.common.text.Cue>): List<String> = cues
    .sortedBy { if (it.line == androidx.media3.common.text.Cue.DIMEN_UNSET) 0f else it.line }
    .mapNotNull { it.text?.toString() }
    .flatMap { it.split('\n') }

/** 给已登记的 WebDAV 地址加上鉴权头，其他地址原样访问。 */
@UnstableApi
internal fun authDataSourceFactory(app: Application, wrapCloudSingleConn: Boolean = true): DataSource.Factory {
    val http = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(20_000)
        .setTransferListener(com.aisub.player.net.NetworkSpeedTracker.transferListener)
    val resolved = resolvingFactory(app, http)
    val base = if (wrapCloudSingleConn) com.aisub.player.media.CloudStreamDataSource.Factory(resolved) else resolved
    // Telegram 的视频（tg://）边下边播，其余照常
    val tg = DataSource.Factory {
        com.aisub.player.telegram.TgDataSource().also {
            it.addTransferListener(com.aisub.player.net.NetworkSpeedTracker.transferListener)
        }
    }
    return com.aisub.player.telegram.RoutingDataSource.Factory(base, tg)
}

@UnstableApi
private fun resolvingFactory(app: Application, http: DataSource.Factory): DataSource.Factory {
    return ResolvingDataSource.Factory(DefaultDataSource.Factory(app, http)) { spec ->
        val uri = spec.uri.toString()
        if (CloudRegistry.isCloud(uri)) {
            // 网盘：在加载线程里把 cloud:// 换成临时直链（会联网，结果有缓存）
            val link = CloudRegistry.resolve(uri)
            spec.withUri(Uri.parse(link.url)).withAdditionalHeaders(link.headers)
        } else {
            // 双地址服务器：换成当前能连上的内网 / 外网地址
            val routed = Endpoints.rewrite(uri)
            // 直播频道要求的 User-Agent / Referer 也在这里带上
            val headers = AuthRegistry.headersFor(routed) + com.aisub.player.live.LiveHeaders.headersFor(routed)
            val s = if (routed == uri) spec else spec.withUri(Uri.parse(routed))
            if (headers.isEmpty()) s else s.withAdditionalHeaders(headers)
        }
    }
}

/**
 * 系统解码器优先；AC3/E-AC3/DTS/TrueHD 等系统不支持的音频格式交给 FFmpeg 扩展软解，
 * 否则这类视频（常见于 MKV 电影）会只有画面没有声音。
 */
@UnstableApi
internal fun renderersFactory(
    app: Application,
    decodeModeProvider: () -> DecodeMode = { DecodeMode.AUTO },
    allowBlockedProfile5DirectRender: () -> Boolean = { false },
): DefaultRenderersFactory = DolbyAwareRenderersFactory(app, decodeModeProvider, allowBlockedProfile5DirectRender)

/** 出错提示里「人话」和技术细节的分隔，播放页只默认显示前半部分 */
internal const val PLAYBACK_ERROR_DETAIL = "\n\u0001"

/** 播放出错的说明：原因 + 怎么办；错误码和异常信息放在分隔符后面（点「详细信息」才显示）。 */
internal fun describePlaybackError(
    e: PlaybackException,
    activeKernel: PlayerKernel = PlayerKernel.MEDIA3,
): String {
    val explicitExternalReason = e.message?.takeIf {
        (activeKernel != PlayerKernel.MEDIA3 || e.cause is IllegalStateException || e.cause is IllegalArgumentException) &&
            it.isNotBlank() &&
            e.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_UNSPECIFIED,
            )
    }
    val reason = explicitExternalReason ?: when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连不上，网络断了或者太慢。检查网络后点「重试」；NAS 在家里的话，出门时要用外网地址"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
            when ((e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode) {
                401, 403 -> "服务器不让访问，多半是登录过期了。到「浏览」里对这个位置选「重新登录」"
                404 -> "服务器上已经没有这个文件了，可能被删除或改名"
                else -> "服务器出错了，稍后再试；一直这样的话检查服务器或链接是否还有效"
            }
        }
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "找不到这个文件，可能已经被删除或移动。从列表里重新打开试试"
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> "文件不完整或已损坏，可能没下载完"
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有读取这个文件的权限。到系统设置里给译幕「音乐和视频」权限"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "这种文件格式当前内核打不开，或者文件已损坏。点「MPV 内核播放」或「VLC 内核」试试"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            if (activeKernel == PlayerKernel.MEDIA3) {
                "硬件解码不支持这个视频的画面或色彩格式。点「MPV 内核播放」可软硬解并准确还原杜比色彩"
            } else {
                "当前内核解码该视频失败。可点「重试」，或切换「Media3 / VLC 内核」播放"
            }
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "声音输出失败，可能被别的应用占用了。点「重试」"
        else -> "播放出错了。点「重试」，或切换「MPV / VLC 内核」试试"
    }
    val detailParts = buildList {
        e.message?.takeIf { it.isNotBlank() && it != reason }?.let { add(it.take(200)) }
        generateSequence(e.cause) { it.cause }
            .mapNotNull { it.message?.takeIf(String::isNotBlank) }
            .firstOrNull()
            ?.let { add(it.take(200)) }
    }
    return buildString {
        append(reason)
        append(PLAYBACK_ERROR_DETAIL).append("错误码：").append(e.errorCodeName)
        if (detailParts.isNotEmpty()) append("\n").append(detailParts.joinToString("\n"))
    }
}
