package android.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjection
import android.net.Uri
import android.view.Surface
import com.aisub.player.desktop.DesktopBinaryFinder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.nio.ByteBuffer
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent

class AudioManager {
    fun getStreamMaxVolume(streamType: Int): Int = 100

    fun getStreamVolume(streamType: Int): Int =
        (com.aisub.player.desktop.DesktopPlayerEngine.effectiveMasterVolume * 100f)
            .let { kotlin.math.round(it).toInt().coerceIn(0, 100) }

    fun setStreamVolume(streamType: Int, index: Int, flags: Int) {
        val clamped = index.coerceIn(0, 100)
        if (clamped == 0) {
            com.aisub.player.desktop.DesktopPlayerEngine.setMasterVolume(0f)
            com.aisub.player.desktop.DesktopPlayerEngine.setMuted(true)
        } else {
            com.aisub.player.desktop.DesktopPlayerEngine.setMuted(false)
            com.aisub.player.desktop.DesktopPlayerEngine.setMasterVolume(clamped / 100f)
        }
    }

    fun adjustStreamVolume(streamType: Int, direction: Int, flags: Int) {}

    companion object {
        const val STREAM_MUSIC = 3
        const val ADJUST_SAME = 0
        const val FLAG_SHOW_UI = 1
    }
}

class PlaybackParams {
    var speed: Float = 1.0f
        private set

    fun setSpeed(speed: Float): PlaybackParams = apply {
        this.speed = speed.coerceIn(0.25f, 3.0f)
    }
}

class MediaPlayer {
    fun interface OnCompletionListener {
        fun onCompletion(mp: MediaPlayer)
    }

    fun interface OnErrorListener {
        fun onError(mp: MediaPlayer, what: Int, extra: Int): Boolean
    }

    private var sourcePath: String? = null
    private var clip: Clip? = null
    private var completionListener: OnCompletionListener? = null
    private var errorListener: OnErrorListener? = null
    var playbackParams: PlaybackParams = PlaybackParams()
    var duration: Int = 1000
        private set

    val isPlaying: Boolean
        get() = clip?.isRunning == true

    fun setDataSource(path: String) {
        sourcePath = path
    }

    fun prepare() {
        val path = sourcePath ?: return
        val file = File(path)
        if (!file.exists()) return
        val wavFile = if (file.extension.equals("wav", ignoreCase = true)) {
            file
        } else {
            convertToWav(file) ?: file
        }
        runCatching {
            AudioSystem.getAudioInputStream(wavFile).use { ais ->
                val c = AudioSystem.getClip()
                c.open(ais)
                duration = (c.microsecondLength / 1000L).toInt().coerceAtLeast(100)
                c.addLineListener { ev ->
                    if (ev.type == LineEvent.Type.STOP && c.microsecondPosition >= c.microsecondLength - 20_000L) {
                        completionListener?.onCompletion(this)
                    }
                }
                clip = c
            }
        }
    }

    fun start() {
        val c = clip
        if (c != null) {
            c.start()
        } else {
            completionListener?.onCompletion(this)
        }
    }

    fun pause() {
        clip?.stop()
    }

    fun stop() {
        clip?.stop()
    }

    fun release() {
        runCatching { clip?.close() }
        clip = null
    }

    fun setOnCompletionListener(listener: OnCompletionListener?) {
        completionListener = listener
    }

    fun setOnErrorListener(listener: OnErrorListener?) {
        errorListener = listener
    }

    private fun convertToWav(input: File): File? {
        val ffmpeg = DesktopBinaryFinder.findFfmpeg() ?: return null
        val out = File(input.parentFile, "${input.nameWithoutExtension}_pcm.wav")
        val ok = runCatching {
            val proc = ProcessBuilder(
                ffmpeg, "-y", "-v", "error",
                "-i", input.absolutePath,
                "-ac", "1", "-ar", "24000",
                out.absolutePath,
            ).redirectErrorStream(true).start()
            proc.inputStream.readBytes()
            proc.waitFor() == 0 && out.exists()
        }.getOrDefault(false)
        return if (ok) out else null
    }
}

class MediaMetadataRetriever : AutoCloseable {
    private var path: String? = null
    private var headers: Map<String, String> = emptyMap()
    private var cachedMeta: Map<Int, String>? = null

    fun setDataSource(path: String?) {
        this.path = path
        this.cachedMeta = null
    }

    fun setDataSource(uri: String, headers: Map<String, String>) {
        this.path = uri
        this.headers = headers
        this.cachedMeta = null
    }

    fun setDataSource(context: Context, uri: Uri) {
        this.path = android.content.ContentResolver.resolveFile(uri)?.absolutePath ?: uri.path ?: uri.toString()
        this.cachedMeta = null
    }

    fun setDataSource(fd: FileDescriptor) {}

    private fun probeMeta(): Map<Int, String> {
        cachedMeta?.let { return it }
        val p = path ?: return emptyMap()
        val ffprobe = DesktopBinaryFinder.findFfprobe() ?: run {
            DesktopBinaryFinder.ensureFfmpeg()
            DesktopBinaryFinder.findFfprobe()
        } ?: return emptyMap()
        val map = HashMap<Int, String>()
        runCatching {
            val cmd = mutableListOf(
                ffprobe, "-v", "error",
                "-show_entries", "format=duration:format_tags=title,artist,album,album_artist,TITLE,ARTIST,ALBUM,ALBUM_ARTIST",
                "-of", "json",
            )
            if (headers.isNotEmpty() && (p.startsWith("http://") || p.startsWith("https://"))) {
                val hdrStr = headers.entries.joinToString("\r\n") { "${it.key}: ${it.value}" } + "\r\n"
                cmd.addAll(listOf("-headers", hdrStr))
            }
            cmd.add(p)
            val proc = ProcessBuilder(cmd).start()
            val text = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            val fmt = org.json.JSONObject(text).optJSONObject("format") ?: return@runCatching
            fmt.optString("duration").toDoubleOrNull()?.let { sec ->
                if (sec > 0) map[METADATA_KEY_DURATION] = (sec * 1000.0).toLong().toString()
            }
            val tags = fmt.optJSONObject("tags")
            if (tags != null) {
                fun findTag(vararg names: String): String? {
                    for (k in tags.keys()) {
                        if (names.any { it.equals(k, ignoreCase = true) }) {
                            val v = tags.optString(k).trim()
                            if (v.isNotEmpty()) return v
                        }
                    }
                    return null
                }
                findTag("title")?.let { map[METADATA_KEY_TITLE] = it }
                findTag("artist")?.let { map[METADATA_KEY_ARTIST] = it }
                findTag("album")?.let { map[METADATA_KEY_ALBUM] = it }
                findTag("album_artist", "albumartist")?.let { map[METADATA_KEY_ALBUMARTIST] = it }
            }
        }
        cachedMeta = map
        return map
    }

    fun extractMetadata(keyCode: Int): String? {
        return probeMeta()[keyCode]
    }

    val embeddedPicture: ByteArray?
        get() {
            val p = path ?: return null
            val ffmpeg = DesktopBinaryFinder.ensureFfmpeg() ?: return null
            return runCatching {
                val proc = ProcessBuilder(
                    ffmpeg, "-v", "error",
                    "-i", p,
                    "-an", "-vcodec", "mjpeg", "-vframes", "1",
                    "-f", "image2pipe", "-",
                ).start()
                val bytes = proc.inputStream.readBytes()
                proc.waitFor()
                bytes.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

    fun getFrameAtTime(timeUs: Long, option: Int): Bitmap? {
        return getScaledFrameAtTime(timeUs, option, 320, 180)
    }

    fun getScaledFrameAtTime(timeUs: Long, option: Int, dstWidth: Int, dstHeight: Int): Bitmap? {
        val p = path ?: return null
        val ffmpeg = DesktopBinaryFinder.ensureFfmpeg() ?: return null
        val sec = (timeUs / 1_000_000.0).coerceAtLeast(0.0)
        return runCatching {
            val cmd = mutableListOf(
                ffmpeg, "-v", "error",
                "-ss", "%.3f".format(java.util.Locale.US, sec),
            )
            if (headers.isNotEmpty() && (p.startsWith("http://") || p.startsWith("https://"))) {
                val hdrStr = headers.entries.joinToString("\r\n") { "${it.key}: ${it.value}" } + "\r\n"
                cmd.addAll(listOf("-headers", hdrStr))
            }
            cmd.addAll(
                listOf(
                    "-i", p,
                    "-vframes", "1",
                    "-vf", "scale=${dstWidth.coerceAtLeast(64)}:-1",
                    "-f", "image2pipe", "-vcodec", "png", "-",
                ),
            )
            val proc = ProcessBuilder(cmd).start()
            val bytes = proc.inputStream.readBytes()
            proc.waitFor()
            if (bytes.isNotEmpty()) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
        }.getOrNull()
    }

    fun release() {}
    override fun close() = release()

    companion object {
        const val OPTION_PREVIOUS_SYNC = 0
        const val OPTION_NEXT_SYNC = 1
        const val OPTION_CLOSEST_SYNC = 2
        const val OPTION_CLOSEST = 3

        const val METADATA_KEY_ALBUM = 1
        const val METADATA_KEY_ARTIST = 2
        const val METADATA_KEY_TITLE = 7
        const val METADATA_KEY_DURATION = 9
        const val METADATA_KEY_ALBUMARTIST = 13
    }
}

class ExifInterface(inputStream: InputStream) {
    fun getAttributeInt(tag: String, defaultValue: Int): Int = defaultValue

    companion object {
        const val TAG_ORIENTATION = "Orientation"
        const val ORIENTATION_NORMAL = 1
        const val ORIENTATION_ROTATE_90 = 6
        const val ORIENTATION_ROTATE_180 = 3
        const val ORIENTATION_ROTATE_270 = 8
    }
}

class MediaRecorder {
    object AudioSource {
        const val DEFAULT = 0
        const val MIC = 1
        const val VOICE_RECOGNITION = 6
    }
}

class AudioFormat(
    val sampleRate: Int = 16_000,
    val encoding: Int = ENCODING_PCM_16BIT,
    val channelMask: Int = CHANNEL_IN_MONO,
) {
    class Builder {
        private var sampleRate = 16_000
        private var encoding = ENCODING_PCM_16BIT
        private var channelMask = CHANNEL_IN_MONO
        fun setEncoding(encoding: Int): Builder = apply { this.encoding = encoding }
        fun setSampleRate(sampleRate: Int): Builder = apply { this.sampleRate = sampleRate }
        fun setChannelMask(channelMask: Int): Builder = apply { this.channelMask = channelMask }
        fun build(): AudioFormat = AudioFormat(sampleRate, encoding, channelMask)
    }

    companion object {
        const val ENCODING_PCM_16BIT = 2
        const val ENCODING_PCM_FLOAT = 4
        const val CHANNEL_IN_MONO = 16
        const val CHANNEL_OUT_MONO = 4
        const val CHANNEL_OUT_STEREO = 12
    }
}

class AudioPlaybackCaptureConfiguration private constructor() {
    class Builder(projection: MediaProjection) {
        fun addMatchingUid(uid: Int): Builder = this
        fun excludeUid(uid: Int): Builder = this
        fun build(): AudioPlaybackCaptureConfiguration = AudioPlaybackCaptureConfiguration()
    }
}

class AudioRecord private constructor(
    private val line: javax.sound.sampled.TargetDataLine?,
    val state: Int,
) {
    private var byteBuf = ByteArray(0)

    fun startRecording() {
        runCatching { line?.start() }
    }

    fun stop() {
        runCatching { line?.stop() }
    }

    fun release() {
        runCatching { line?.stop() }
        runCatching { line?.close() }
    }

    fun read(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        val l = line ?: return -1
        if (sizeInShorts <= 0) return 0
        val needBytes = sizeInShorts * 2
        if (byteBuf.size < needBytes) byteBuf = ByteArray(needBytes)
        val bytesRead = runCatching { l.read(byteBuf, 0, needBytes) }.getOrDefault(-1)
        if (bytesRead <= 0) return bytesRead
        val shortsRead = bytesRead / 2
        for (i in 0 until shortsRead) {
            val lo = byteBuf[i * 2].toInt() and 0xFF
            val hi = byteBuf[i * 2 + 1].toInt()
            audioData[offsetInShorts + i] = ((hi shl 8) or lo).toShort()
        }
        return shortsRead
    }

    class Builder {
        private var audioSource: Int = -1
        private var format: AudioFormat = AudioFormat()
        private var bufferSizeInBytes: Int = 8192
        private var isPlaybackCapture: Boolean = false

        fun setAudioSource(source: Int): Builder = apply { audioSource = source }
        fun setAudioFormat(format: AudioFormat): Builder = apply { this.format = format }
        fun setBufferSizeInBytes(bufferSizeInBytes: Int): Builder = apply { this.bufferSizeInBytes = bufferSizeInBytes }
        fun setAudioPlaybackCaptureConfig(config: AudioPlaybackCaptureConfiguration): Builder = apply { isPlaybackCapture = true }

        fun build(): AudioRecord {
            if (isPlaybackCapture || audioSource < 0) {
                return AudioRecord(null, STATE_UNINITIALIZED)
            }
            val jFmt = javax.sound.sampled.AudioFormat(
                format.sampleRate.toFloat(),
                16,
                1,
                true,
                false,
            )
            val info = javax.sound.sampled.DataLine.Info(javax.sound.sampled.TargetDataLine::class.java, jFmt)
            val line = runCatching {
                val tdl = AudioSystem.getLine(info) as javax.sound.sampled.TargetDataLine
                tdl.open(jFmt, bufferSizeInBytes.coerceAtLeast(4096))
                tdl
            }.getOrNull()
            return if (line != null) AudioRecord(line, STATE_INITIALIZED) else AudioRecord(null, STATE_UNINITIALIZED)
        }
    }

    companion object {
        const val STATE_UNINITIALIZED = 0
        const val STATE_INITIALIZED = 1
        @JvmStatic
        fun getMinBufferSize(sampleRateInHz: Int, channelConfig: Int, audioFormat: Int): Int =
            (sampleRateInHz / 4).coerceAtLeast(4096)
    }
}

class MediaFormat {
    private val map = HashMap<String, Any>()
    fun getString(name: String): String? = map[name] as? String
    fun getInteger(name: String): Int = (map[name] as? Number)?.toInt() ?: 0
    fun getLong(name: String): Long = (map[name] as? Number)?.toLong() ?: 0L
    fun containsKey(name: String): Boolean = map.containsKey(name)

    companion object {
        const val KEY_MIME = "mime"
        const val KEY_SAMPLE_RATE = "sample-rate"
        const val KEY_CHANNEL_COUNT = "channel-count"
        const val KEY_DURATION = "durationUs"
        const val KEY_PCM_ENCODING = "pcm-encoding"
    }
}

class MediaExtractor {
    val trackCount: Int = 0
    val sampleTime: Long = -1L
    fun setDataSource(path: String, headers: Map<String, String>?) {}
    fun setDataSource(context: Context, uri: Uri, headers: Map<String, String>?) {}
    fun getTrackFormat(index: Int): MediaFormat = MediaFormat()
    fun selectTrack(index: Int) {}
    fun seekTo(timeUs: Long, mode: Int) {}
    fun readSampleData(byteBuf: ByteBuffer, offset: Int): Int = -1
    fun advance(): Boolean = false
    fun release() {}

    companion object {
        const val SEEK_TO_PREVIOUS_SYNC = 0
    }
}

class MediaCodecList(kind: Int) {
    fun findDecoderForFormat(format: MediaFormat): String? = null
    companion object {
        const val REGULAR_CODECS = 0
    }
}

class MediaCodec {
    class BufferInfo {
        var offset: Int = 0
        var size: Int = 0
        var presentationTimeUs: Long = 0L
        var flags: Int = 0
    }

    val outputFormat: MediaFormat = MediaFormat()
    fun configure(format: MediaFormat?, surface: Surface?, crypto: Any?, flags: Int) {}
    fun start() {}
    fun stop() {}
    fun release() {}
    fun dequeueInputBuffer(timeoutUs: Long): Int = -1
    fun getInputBuffer(index: Int): ByteBuffer? = null
    fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {}
    fun dequeueOutputBuffer(info: BufferInfo, timeoutUs: Long): Int = -1
    fun getOutputBuffer(index: Int): ByteBuffer? = null
    fun releaseOutputBuffer(index: Int, render: Boolean) {}

    companion object {
        const val BUFFER_FLAG_END_OF_STREAM = 4
        const val INFO_OUTPUT_FORMAT_CHANGED = -2
        @JvmStatic
        fun createDecoderByType(type: String): MediaCodec = MediaCodec()
        @JvmStatic
        fun createByCodecName(name: String): MediaCodec = MediaCodec()
    }
}

class MediaScannerConnection {
    fun interface OnScanCompletedListener {
        fun onScanCompleted(path: String, uri: Uri?)
    }

    companion object {
        @JvmStatic
        fun scanFile(context: Context, paths: Array<String>, mimeTypes: Array<String>?, callback: OnScanCompletedListener?) {
            paths.forEach { path ->
                callback?.onScanCompleted(path, Uri.fromFile(java.io.File(path)))
            }
        }
    }
}
