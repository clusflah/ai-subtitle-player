package com.aisub.player.media

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout

/**
 * 用 libVLC 实现的 Media3 [Player]：播放 ISO（DVD / 蓝光镜像）和 ExoPlayer 解不了的格式。
 * 对外和 ExoPlayer 一样是 Player 接口，播放页的控制、手势、字幕叠加都不用改。
 * 媒体通过 [MediaProxy] 转成本机地址交给 VLC，网盘和 WebDAV 的鉴权沿用应用自己的实现。
 * 一次只播一个文件（不做播放队列）。
 */
@UnstableApi
class VlcPlayer(context: Context, private val proxy: MediaProxy) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val libVlc = LibVLC(context.applicationContext, arrayListOf("--http-reconnect", "--network-caching=2000", "--audio-time-stretch"))
    private val mp = MediaPlayer(libVlc)

    private var items: List<MediaItem> = emptyList()
    private var startPositionMs = 0L
    private var vlcPlayWhenReady = false
    private var vlcPlaybackState = Player.STATE_IDLE
    private var durationMs = C.TIME_UNSET
    private var vlcVideoSize = VideoSize.UNKNOWN
    private var error: PlaybackException? = null
    private var speed = 1f
    private var vlcVolume = 1f
    private var trackParams = TrackSelectionParameters.DEFAULT
    private var tracks = Tracks.EMPTY
    /** ENDED 之后或起播 Opening 阶段拖动：进入 Playing 后再跳到目标位置 */
    private var pendingSeekMs: Long? = null
    private var hasEnteredPlaying = false
    private var seekHoldTargetMs: Long = C.TIME_UNSET
    private var seekHoldUntilMs: Long = 0L
    /** 当前媒体是否已经调用过 play() */
    private var started = false
    /** 下一次状态里带上"已渲染首帧" */
    private var firstFrame = false
    private var videoView: View? = null
    private val layoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (v.width > 0 && v.height > 0) mp.vlcVout.setWindowSize(v.width, v.height)
    }

    init {
        mp.setEventListener { e -> onVlcEvent(e) }
    }

    private fun onVlcEvent(e: MediaPlayer.Event) {
        when (e.type) {
            MediaPlayer.Event.Opening -> vlcPlaybackState = Player.STATE_BUFFERING
            MediaPlayer.Event.Buffering -> if (vlcPlaybackState != Player.STATE_IDLE) {
                vlcPlaybackState = if (e.buffering >= 100f) Player.STATE_READY else Player.STATE_BUFFERING
            }
            MediaPlayer.Event.Playing -> {
                hasEnteredPlaying = true
                vlcPlaybackState = Player.STATE_READY
                pendingSeekMs?.let { mp.setTime(it); pendingSeekMs = null }
                applyTrackParamsToMp()
                refreshTracks()
            }
            MediaPlayer.Event.Paused -> if (vlcPlaybackState == Player.STATE_BUFFERING) vlcPlaybackState = Player.STATE_READY
            MediaPlayer.Event.EndReached -> {
                hasEnteredPlaying = false
                vlcPlaybackState = Player.STATE_ENDED
                vlcPlayWhenReady = false
            }
            MediaPlayer.Event.EncounteredError -> {
                hasEnteredPlaying = false
                val rawUri = items.firstOrNull()?.localConfiguration?.uri?.toString()
                error = mp.lastError
                    ?: com.aisub.player.desktop.DesktopPlayerEngine.classifyMediaOpenFailure(rawUri, rawUri)
                    ?: PlaybackException(
                        "VLC 无法打开这个文件（可能是加密的蓝光、损坏的镜像或网络中断）",
                        null, PlaybackException.ERROR_CODE_UNSPECIFIED,
                    )
                vlcPlaybackState = Player.STATE_IDLE
            }
            MediaPlayer.Event.LengthChanged -> durationMs = e.lengthChanged.takeIf { it > 0 } ?: C.TIME_UNSET
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted -> {
                applyTrackParamsToMp()
                refreshTracks()
            }
            MediaPlayer.Event.ESSelected -> refreshTracks()
            // 画面开始输出：通知 PlayerView 去掉黑色遮罩，并更新视频尺寸（决定画面比例）
            MediaPlayer.Event.Vout -> if (e.voutCount > 0) {
                firstFrame = true
                mp.currentVideoTrack?.let { t ->
                    if (t.width > 0 && t.height > 0) {
                        val sar = if (t.sarNum > 0 && t.sarDen > 0) t.sarNum.toFloat() / t.sarDen else 1f
                        vlcVideoSize = if (t.orientation in 4..7) VideoSize(t.height, t.width, if (sar > 0f) 1f / sar else 1f) else VideoSize(t.width, t.height, sar)
                    }
                }
                refreshTracks()
            }
            else -> return
        }
        invalidateState()
    }

    var userForceHwdec: Boolean? = null
        private set

    val decodeSummaryLabel: String
        get() = mp.activePipelineDescription.ifBlank {
            when (userForceHwdec) {
                true -> "LibVLC 硬件加速管线"
                false -> "LibVLC 纯软解管线"
                null -> "LibVLC 智能混合管线"
            }
        }

    fun setHwdecPreference(forceHwdec: Boolean?) {
        if (userForceHwdec == forceHwdec) return
        userForceHwdec = forceHwdec
        mp.setHwdecPreference(forceHwdec)
        invalidateState()
    }

    /** 当前标题的章节（DVD / 蓝光、MKV 等）；VLC 开始播放后才有。 */
    fun chapters(): List<Chapter> = runCatching {
        mp.getChapters(-1).orEmpty().map { Chapter(it.timeOffset, (it.timeOffset + it.duration).takeIf { _ -> it.duration > 0 }, it.name.orEmpty()) }
    }.getOrDefault(emptyList())

    /** 是否暂不显示内嵌 SPU 字幕（AI 字幕已覆盖显示时避让双重字幕） */
    fun setEmbeddedSubtitlesSuppressed(suppressed: Boolean) {
        mp.setEmbeddedSubtitlesSuppressed(suppressed)
    }

    fun setSubtitleDelayMs(delayMs: Long) {
        mp.setSubtitleDelayMs(delayMs)
    }

    /** VLC 的音轨、内嵌字幕轨转成 Media3 的 Tracks，播放页的音轨列表直接可用。 */
    private fun refreshTracks() {
        val groups = ArrayList<Tracks.Group>()
        val vt = mp.currentVideoTrack
        val vw = vt?.width?.takeIf { it > 0 } ?: vlcVideoSize.width
        val vh = vt?.height?.takeIf { it > 0 } ?: vlcVideoSize.height
        if (vw > 0 && vh > 0) {
            val vSelected = C.TRACK_TYPE_VIDEO !in trackParams.disabledTrackTypes
            val vf = Format.Builder().setId("v0").setSampleMimeType(MimeTypes.VIDEO_UNKNOWN).setWidth(vw).setHeight(vh).build()
            groups += Tracks.Group(TrackGroup("v0", vf), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(vSelected))
        }
        val audio = mp.audioTracks.orEmpty().filter { it.id >= 0 }
        val currentAudio = mp.audioTrack
        audio.forEach { t ->
            val lang = com.aisub.player.subtitle.EmbeddedSubtitles.parseLanguageFromLabel(t.name)
            val fb = Format.Builder().setId("a${t.id}").setLabel(t.name).setSampleMimeType(MimeTypes.AUDIO_UNKNOWN)
            if (lang != null) fb.setLanguage(lang)
            groups += Tracks.Group(TrackGroup("a${t.id}", fb.build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.id == currentAudio))
        }
        val spu = mp.spuTracks.orEmpty().filter { it.id >= 0 }
        val currentSpu = mp.spuTrack
        spu.forEach { t ->
            val lang = com.aisub.player.subtitle.EmbeddedSubtitles.parseLanguageFromLabel(t.name)
            val selFlag = if ("forced" in t.name.lowercase()) C.SELECTION_FLAG_FORCED else 0
            val fb = Format.Builder()
                .setId("s${t.id}")
                .setLabel(t.name)
                .setSampleMimeType(MimeTypes.TEXT_UNKNOWN)
                .setSelectionFlags(selFlag)
            if (lang != null) fb.setLanguage(lang)
            groups += Tracks.Group(TrackGroup("s${t.id}", fb.build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.id == currentSpu))
        }
        tracks = Tracks(groups)
    }

    override fun getState(): State {
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS, Player.COMMAND_SET_VIDEO_SURFACE, Player.COMMAND_GET_TRACKS,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS, Player.COMMAND_SET_VOLUME, Player.COMMAND_GET_VOLUME,
            Player.COMMAND_RELEASE,
        ).build()
        val playlist = items.mapIndexed { i, item ->
            MediaItemData.Builder(item.mediaId.ifEmpty { "item$i" })
                .setMediaItem(item)
                .setMediaMetadata(item.mediaMetadata)
                .setDurationUs(if (durationMs == C.TIME_UNSET) C.TIME_UNSET else durationMs * 1000)
                .setIsSeekable(true)
                .setTracks(tracks)
                .build()
        }
        val newlyRendered = firstFrame.also { firstFrame = false }
        return State.Builder()
            .setNewlyRenderedFirstFrame(newlyRendered)
            .setAvailableCommands(commands)
            .setPlayWhenReady(vlcPlayWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (items.isEmpty()) Player.STATE_IDLE else vlcPlaybackState)
            .setPlayerError(error)
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(
                PositionSupplier {
                    val rawTime = mp.time.coerceAtLeast(0)
                    when {
                        vlcPlaybackState == Player.STATE_ENDED && durationMs != C.TIME_UNSET -> durationMs
                        pendingSeekMs != null -> pendingSeekMs!!
                        System.currentTimeMillis() < seekHoldUntilMs &&
                            seekHoldTargetMs != C.TIME_UNSET &&
                            (rawTime <= 0L || kotlin.math.abs(rawTime - seekHoldTargetMs) > 2_000L) -> seekHoldTargetMs
                        else -> rawTime
                    }
                },
            )
            .setPlaybackParameters(PlaybackParameters(speed))
            .setTrackSelectionParameters(trackParams)
            .setVolume(vlcVolume)
            .setVideoSize(vlcVideoSize)
            .build()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        items = mediaItems.take(1)
        this.startPositionMs = startPositionMs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        durationMs = C.TIME_UNSET
        tracks = Tracks.EMPTY
        vlcVideoSize = VideoSize.UNKNOWN
        hasEnteredPlaying = false
        pendingSeekMs = null
        seekHoldTargetMs = C.TIME_UNSET
        seekHoldUntilMs = 0L
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val item = items.firstOrNull() ?: return Futures.immediateVoidFuture()
        val uri = item.localConfiguration?.uri ?: Uri.parse(item.mediaId)
        val name = item.mediaMetadata.title?.toString() ?: uri.lastPathSegment.orEmpty()
        error = null
        vlcVideoSize = VideoSize.UNKNOWN
        val scheme = uri.scheme?.lowercase().orEmpty()
        val isLocalFile = scheme.isEmpty() || scheme == "file" || scheme == "content"
        val targetUri = if (isLocalFile && !needsVlc(name)) {
            runCatching { Uri.parse(proxy.register(uri, name)) }.getOrDefault(uri)
        } else {
            uri
        }
        val live = item.localConfiguration?.tag == "live" ||
            item.liveConfiguration.targetOffsetMs != C.TIME_UNSET ||
            item.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8 ||
            uri.toString().contains(".m3u8", ignoreCase = true)
        val media = Media(libVlc, targetUri).apply {
            this.title = name
            this.isLive = live
        }
        when (userForceHwdec) {
            true -> media.setHWDecoderEnabled(true, true)
            false -> {
                media.setHWDecoderEnabled(false, false)
                media.addOption(":avcodec-hw=none")
            }
            null -> media.setHWDecoderEnabled(true, false)
        }
        // 光盘镜像不进菜单，直接播放正片（应用里没有光盘菜单的操作界面）
        media.addOption(":no-dvdnav-menu")
        media.addOption(":no-bluray-menu")
        if (startPositionMs > 0) media.addOption(":start-time=${startPositionMs / 1000.0}")
        mp.media = media
        media.release()
        hasEnteredPlaying = false
        vlcPlaybackState = Player.STATE_BUFFERING
        // VLC 在打开过程中暂停容易卡住，所以未要求播放时先不启动，等 setPlayWhenReady(true) 再开始
        started = vlcPlayWhenReady
        if (vlcPlayWhenReady) mp.play()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        this.vlcPlayWhenReady = playWhenReady
        if (playWhenReady && !started && items.isNotEmpty() && vlcPlaybackState != Player.STATE_IDLE) {
            started = true
            mp.play()
            return Futures.immediateVoidFuture()
        }
        if (vlcPlaybackState != Player.STATE_IDLE && vlcPlaybackState != Player.STATE_ENDED) {
            if (playWhenReady) mp.play() else mp.pause()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val target = positionMs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        seekHoldTargetMs = target
        seekHoldUntilMs = System.currentTimeMillis() + 500L
        if (vlcPlaybackState == Player.STATE_ENDED) {
            pendingSeekMs = target
            hasEnteredPlaying = false
            vlcPlaybackState = Player.STATE_BUFFERING
            mp.stop()
            mp.play()
        } else if (!hasEnteredPlaying) {
            pendingSeekMs = target
            startPositionMs = target
        } else {
            mp.setTime(target)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        mp.rate = speed
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(volume: Float, volumeOperationType: Int): ListenableFuture<*> {
        this.vlcVolume = volume
        mp.volume = (volume * 100).toInt()
        return Futures.immediateVoidFuture()
    }

    private fun applyTrackParamsToMp(params: TrackSelectionParameters = trackParams) {
        val audioOverride = params.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
        val audioDescs = mp.audioTracks.orEmpty().filter { it.id >= 0 }
        when {
            C.TRACK_TYPE_AUDIO in params.disabledTrackTypes -> mp.setAudioTrack(-1)
            audioOverride != null -> audioOverride.mediaTrackGroup.id.removePrefix("a").toIntOrNull()?.let { mp.setAudioTrack(it) }
            params.preferredAudioLanguages.isNotEmpty() && audioDescs.isNotEmpty() -> {
                for (rawPref in params.preferredAudioLanguages) {
                    val pref = com.aisub.player.subtitle.EmbeddedSubtitles.normalizeLang(rawPref) ?: rawPref.lowercase()
                    val hit = audioDescs.firstOrNull { com.aisub.player.subtitle.EmbeddedSubtitles.parseLanguageFromLabel(it.name) == pref }
                    if (hit != null) {
                        mp.setAudioTrack(hit.id)
                        break
                    }
                }
            }
        }
        val textOverride = params.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_TEXT }
        val spuDescs = mp.spuTracks.orEmpty().filter { it.id >= 0 }
        when {
            C.TRACK_TYPE_TEXT in params.disabledTrackTypes -> mp.setSpuTrack(-1)
            textOverride != null -> textOverride.mediaTrackGroup.id.removePrefix("s").toIntOrNull()?.let { mp.setSpuTrack(it) }
            params.preferredTextLanguages.isNotEmpty() && spuDescs.isNotEmpty() -> {
                for (rawPref in params.preferredTextLanguages) {
                    val pref = com.aisub.player.subtitle.EmbeddedSubtitles.normalizeLang(rawPref) ?: rawPref.lowercase()
                    val hit = spuDescs.firstOrNull { t ->
                        !"forced".equals(t.name.trim(), ignoreCase = true) && !t.name.contains("forced", ignoreCase = true) &&
                            com.aisub.player.subtitle.EmbeddedSubtitles.parseLanguageFromLabel(t.name) == pref
                    } ?: spuDescs.firstOrNull { com.aisub.player.subtitle.EmbeddedSubtitles.parseLanguageFromLabel(it.name) == pref }
                    if (hit != null) {
                        mp.setSpuTrack(hit.id)
                        break
                    }
                }
            }
        }
        mp.setVideoTrackEnabled(C.TRACK_TYPE_VIDEO !in params.disabledTrackTypes)
    }

    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> {
        trackParams = trackSelectionParameters
        applyTrackParamsToMp(trackSelectionParameters)
        refreshTracks()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        val vout = mp.vlcVout
        if (vout.areViewsAttached()) vout.detachViews()
        videoView?.removeOnLayoutChangeListener(layoutListener)
        when (videoOutput) {
            is SurfaceView -> vout.setVideoView(videoOutput)
            is TextureView -> vout.setVideoView(videoOutput)
            else -> return Futures.immediateVoidFuture()
        }
        val view = videoOutput as View
        videoView = view
        view.addOnLayoutChangeListener(layoutListener)
        vout.attachViews(IVLCVout.OnNewVideoLayoutListener { _, _, _, visibleWidth, visibleHeight, sarNum, sarDen ->
            if (visibleWidth > 0 && visibleHeight > 0) {
                val ratio = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen else 1f
                vlcVideoSize = VideoSize(visibleWidth, visibleHeight, ratio)
                invalidateState()
            }
        })
        if (view.width > 0 && view.height > 0) vout.setWindowSize(view.width, view.height)
        return Futures.immediateVoidFuture()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        videoView?.removeOnLayoutChangeListener(layoutListener)
        videoView = null
        if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        mp.stop()
        vlcPlaybackState = Player.STATE_IDLE
        vlcVideoSize = VideoSize.UNKNOWN
        tracks = Tracks.EMPTY
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        mp.setEventListener(null)
        mp.stop()
        if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
        mp.release()
        libVlc.release()
        return Futures.immediateVoidFuture()
    }

    companion object {
        /** 需要用 VLC 内核的文件：光盘镜像。 */
        fun needsVlc(name: String) = name.substringAfterLast('.', "").lowercase() == "iso"
    }
}
