package com.voxmusic.app.music

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.voxmusic.app.meta.DiscoverItem
import com.voxmusic.app.meta.PlatformSource
import com.voxmusic.app.net.musicHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** 听音识歌识别出的单曲信息。 */
data class RecognizedSong(
    val key: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val year: Int? = null,
    val genre: String = "",
    val coverUrl: String? = null,
    val appleMusicUrl: String? = null,
    val lyricSnippet: String? = null,
    val shazamUrl: String? = null,
    val recognizedAtMs: Long = System.currentTimeMillis(),
) {
    fun subtitleLine(): String = buildList {
        artist.takeIf { it.isNotBlank() }?.let { add(it) }
        album.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }?.let { add(it) }
        year?.let { add(it.toString()) }
    }.joinToString(" · ")

    fun toDiscoverItem(): DiscoverItem {
        val cleanId = key.ifBlank { "${title.trim()}|${artist.trim()}" }
        val platforms = buildList {
            if (!appleMusicUrl.isNullOrBlank()) add(PlatformSource("Apple Music", appleMusicUrl))
            if (!shazamUrl.isNullOrBlank()) add(PlatformSource("Shazam", shazamUrl))
        }
        return DiscoverItem(
            id = "shazam:$cleanId",
            kind = "music",
            title = title,
            year = year,
            overview = lyricSnippet.orEmpty(),
            posterUrl = coverUrl,
            backdropUrl = coverUrl,
            genres = listOfNotNull(genre.takeIf { it.isNotBlank() }),
            platforms = platforms,
            artist = artist,
            album = album,
            appleUrl = appleMusicUrl,
        )
    }
}

enum class SongListenPhase {
    LISTENING,
    MATCHING,
    LOW_VOLUME,
}

sealed interface SongRecognitionOutcome {
    data class Matched(val song: RecognizedSong) : SongRecognitionOutcome
    data class NoMatch(val message: String) : SongRecognitionOutcome
    data class Error(val message: String) : SongRecognitionOutcome
}

internal data class ShazamQueryResponse(
    val song: RecognizedSong?,
    val retryMs: Long?,
)

/**
 * 听音识歌引擎：
 * - 通过麦克风采集 16 kHz 单声道 PCM 音频并实时计算音量电平（用于声波动画）
 * - 使用纯 Kotlin [ShazamSignatureGenerator] 增量提取声纹，在 3.5s / 6.5s / 10s / 13s 渐进发起识别
 * - 零 API Key，走应用全局代理 [musicHttp]，识别到结果立刻停止录音并返回。
 */
object SongRecognizer {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val USER_AGENTS = arrayOf(
        "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8 Build/AP1A.240405.002)",
        "Dalvik/2.1.0 (Linux; U; Android 13; SM-S918B Build/TP1A.220624.014)",
        "Dalvik/2.1.0 (Linux; U; Android 14; 23116PN5BC Build/UKQ1.230804.001)",
        "Dalvik/2.1.0 (Linux; U; Android 12; Pixel 6 Build/SQ3A.220705.004)",
    )

    private val PROBE_CHECKPOINTS_MS = longArrayOf(3_600L, 6_600L, 9_800L, 12_400L)
    private const val MAX_LISTEN_MS = 13_500L
    private const val SILENCE_RMS_THRESHOLD = 45.0

    /**
     * 使用麦克风实时录音并渐进识曲。需调用方确保已授予 RECORD_AUDIO 权限。
     *
     * @param onProgress 实时回调：已聆听时长（ms）、归一化音量（0f..1f）、当前阶段
     */
    @SuppressLint("MissingPermission")
    suspend fun recognizeFromMicrophone(
        client: OkHttpClient = musicHttp,
        onProgress: (elapsedMs: Long, amplitude: Float, phase: SongListenPhase) -> Unit,
    ): SongRecognitionOutcome = withContext(Dispatchers.IO) {
        val sampleRate = ShazamSignatureGenerator.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            return@withContext SongRecognitionOutcome.Error("当前设备不支持 16 kHz 麦克风录音")
        }
        val bufBytes = max(minBuf * 2, sampleRate * 2 / 2)
        val recorder = createRecorder(sampleRate, bufBytes)
            ?: return@withContext SongRecognitionOutcome.Error("无法打开麦克风，请检查录音权限或关闭其他占用麦克风的应用")

        val sessionUuid = UUID.randomUUID().toString().uppercase()
        val generator = ShazamSignatureGenerator(maxTimeSeconds = 12.0)
        val chunk = ShortArray(1024) // ~64ms per read
        var nextProbeIdx = 0
        var earliestRetryAtMs = 0L
        var peakRmsObserved = 0.0
        var lastNetworkError: String? = null
        var anySuccessfulRequest = false
        val startedAt = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (currentCoroutineContext().isActive) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read < 0) {
                    return@withContext SongRecognitionOutcome.Error("麦克风读取中断（错误码 $read），请重试")
                }
                if (read == 0) continue

                generator.feedInput(chunk, 0, read)

                val rms = computeRms(chunk, read)
                if (rms > peakRmsObserved) peakRmsObserved = rms
                val normalizedAmp = rmsToNormalizedLevel(rms)
                val elapsedMs = System.currentTimeMillis() - startedAt
                val audioMs = generator.processedDurationMs.toLong()

                val isQuiet = elapsedMs > 2_200L && peakRmsObserved < SILENCE_RMS_THRESHOLD
                onProgress(
                    elapsedMs,
                    normalizedAmp,
                    if (isQuiet) SongListenPhase.LOW_VOLUME else SongListenPhase.LISTENING,
                )

                val shouldProbe = nextProbeIdx < PROBE_CHECKPOINTS_MS.size &&
                    audioMs >= PROBE_CHECKPOINTS_MS[nextProbeIdx] &&
                    elapsedMs >= earliestRetryAtMs

                if (shouldProbe) {
                    nextProbeIdx++
                    val sig = generator.buildSignature()
                    if (sig.peakCount >= 8) {
                        onProgress(elapsedMs, normalizedAmp, SongListenPhase.MATCHING)
                        val queryResult = runCatching {
                            queryShazam(sig, sessionUuid, client)
                        }
                        queryResult.onSuccess { resp ->
                            anySuccessfulRequest = true
                            lastNetworkError = null
                            if (resp.song != null) {
                                return@withContext SongRecognitionOutcome.Matched(resp.song)
                            }
                            if (resp.retryMs != null && resp.retryMs > 0L) {
                                earliestRetryAtMs = max(earliestRetryAtMs, (System.currentTimeMillis() - startedAt) + resp.retryMs.coerceAtMost(3_500L))
                            }
                        }.onFailure { e ->
                            if (e is CancellationException) throw e
                            lastNetworkError = describeNetworkError(e)
                        }
                    }
                }

                if (elapsedMs >= MAX_LISTEN_MS || audioMs >= 12_000L && nextProbeIdx >= PROBE_CHECKPOINTS_MS.size) {
                    break
                }
            }

            // 录音结束前如果还有未发送的新声纹且未被取消，再做最后一次比对
            if (currentCoroutineContext().isActive && generator.peakCount >= 6) {
                val elapsedMs = System.currentTimeMillis() - startedAt
                onProgress(elapsedMs, 0.15f, SongListenPhase.MATCHING)
                val sig = generator.buildSignature()
                val finalResult = runCatching { queryShazam(sig, sessionUuid, client) }
                finalResult.onSuccess { resp ->
                    anySuccessfulRequest = true
                    lastNetworkError = null
                    if (resp.song != null) {
                        return@withContext SongRecognitionOutcome.Matched(resp.song)
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    lastNetworkError = describeNetworkError(e)
                }
            }

            when {
                !anySuccessfulRequest && lastNetworkError != null ->
                    SongRecognitionOutcome.Error(lastNetworkError!!)
                peakRmsObserved < SILENCE_RMS_THRESHOLD ->
                    SongRecognitionOutcome.NoMatch("环境声音太小，请将手机靠近扬声器后再试")
                else ->
                    SongRecognitionOutcome.NoMatch("未能识别到这首歌，请靠近音源或减少周围杂音后重试")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SongRecognitionOutcome.Error(e.message?.takeIf { it.isNotBlank() } ?: "听音识歌过程发生异常")
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }

    /**
     * 对一段已有的 16 kHz 单声道 16-bit PCM 样本直接发起识曲（可用于单元测试或音频片段识别）。
     */
    fun recognizePcm16k(
        samples: ShortArray,
        client: OkHttpClient = musicHttp,
    ): SongRecognitionOutcome {
        val sig = ShazamSignatureGenerator.fromPcm16k(samples)
        if (sig.peakCount < 4) {
            return SongRecognitionOutcome.NoMatch("音频片段过短或声音太弱，无法提取有效声纹")
        }
        return runCatching {
            val resp = queryShazam(sig, UUID.randomUUID().toString().uppercase(), client)
            if (resp.song != null) {
                SongRecognitionOutcome.Matched(resp.song)
            } else {
                SongRecognitionOutcome.NoMatch("未匹配到对应歌曲")
            }
        }.getOrElse { e ->
            SongRecognitionOutcome.Error(describeNetworkError(e))
        }
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(sampleRate: Int, bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.DEFAULT,
        )
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        for (src in sources) {
            val rec = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            }.getOrNull()
            if (rec != null) {
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
                runCatching { rec.release() }
            }
        }
        return null
    }

    internal fun queryShazam(
        signature: ShazamSignature,
        sessionUuid: String = UUID.randomUUID().toString().uppercase(),
        client: OkHttpClient = musicHttp,
    ): ShazamQueryResponse {
        val reqUuid = UUID.randomUUID().toString().lowercase()
        val nowMs = System.currentTimeMillis()
        val url = "https://amp.shazam.com/discovery/v5/zh/CN/android/-/tag/$sessionUuid/$reqUuid" +
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3" +
            "&sharehub=true&video=v3"

        val tz = runCatching { TimeZone.getDefault().id }.getOrNull().orEmpty().ifBlank { "Asia/Shanghai" }
        val payload = JSONObject()
            .put(
                "geolocation",
                JSONObject()
                    .put("altitude", 300)
                    .put("latitude", 39.9042)
                    .put("longitude", 116.4074),
            )
            .put(
                "signature",
                JSONObject()
                    .put("samplems", signature.sampleMs)
                    .put("timestamp", nowMs)
                    .put("uri", signature.uri),
            )
            .put("timestamp", nowMs)
            .put("timezone", tz)

        val ua = USER_AGENTS[(abs(reqUuid.hashCode()) % USER_AGENTS.size)]
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", ua)
            .header("Content-Language", "zh_CN")
            .header("Accept", "application/json")
            .build()

        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("识曲服务响应异常（HTTP ${resp.code}）")
            }
            return parseShazamResponse(body)
        }
    }

    internal fun parseShazamResponse(rawJson: String): ShazamQueryResponse {
        if (rawJson.isBlank()) return ShazamQueryResponse(null, null)
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ShazamQueryResponse(null, null)
        val retryMs = root.optLong("retryms", 0L).takeIf { it > 0L }
        val matches = root.optJSONArray("matches")
        val track = root.optJSONObject("track")
        if (track == null || matches == null || matches.length() == 0) {
            return ShazamQueryResponse(null, retryMs)
        }

        val title = track.optString("title").trim()
        if (title.isEmpty()) return ShazamQueryResponse(null, retryMs)

        val artist = track.optString("subtitle").trim()
        val key = track.optString("key").trim().ifEmpty { "$title|$artist" }
        val images = track.optJSONObject("images")
        val coverUrl = images?.optString("coverarthq")?.trim()?.takeIf { it.isNotEmpty() }
            ?: images?.optString("coverart")?.trim()?.takeIf { it.isNotEmpty() }
            ?: images?.optString("background")?.trim()?.takeIf { it.isNotEmpty() }
        val genre = track.optJSONObject("genres")?.optString("primary")?.trim().orEmpty()
        val shazamUrl = track.optString("url").trim().takeIf { it.isNotEmpty() }

        var album = ""
        var year: Int? = null
        var lyricSnippet: String? = null
        val sections = track.optJSONArray("sections")
        if (sections != null) {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                when (sec.optString("type").uppercase()) {
                    "SONG" -> {
                        val meta = sec.optJSONArray("metadata") ?: continue
                        for (j in 0 until meta.length()) {
                            val m = meta.optJSONObject(j) ?: continue
                            val k = m.optString("title").trim()
                            val v = m.optString("text").trim()
                            if (v.isEmpty()) continue
                            if (album.isEmpty() && (k.equals("Album", true) || k.contains("专辑") || k.contains("專輯"))) {
                                album = v
                            } else if (year == null && (k.equals("Released", true) || k.contains("发行") || k.contains("發行") || k.contains("年份"))) {
                                year = Regex("(19|20)\\d{2}").find(v)?.value?.toIntOrNull()
                            }
                        }
                    }
                    "LYRICS" -> {
                        if (lyricSnippet == null) {
                            val lines = sec.optJSONArray("text") ?: continue
                            val collected = ArrayList<String>(4)
                            for (j in 0 until lines.length()) {
                                val line = lines.optString(j).trim()
                                if (line.isNotEmpty()) collected.add(line)
                                if (collected.size >= 4) break
                            }
                            if (collected.isNotEmpty()) lyricSnippet = collected.joinToString("\n")
                        }
                    }
                }
            }
        }

        val appleMusicUrl = extractAppleMusicUrl(track.optJSONObject("hub"))

        return ShazamQueryResponse(
            song = RecognizedSong(
                key = key,
                title = title,
                artist = artist,
                album = album,
                year = year,
                genre = genre,
                coverUrl = coverUrl,
                appleMusicUrl = appleMusicUrl,
                lyricSnippet = lyricSnippet,
                shazamUrl = shazamUrl,
            ),
            retryMs = retryMs,
        )
    }

    private fun extractAppleMusicUrl(hub: JSONObject?): String? {
        if (hub == null) return null
        val options = hub.optJSONArray("options")
        if (options != null) {
            for (i in 0 until options.length()) {
                val actions = options.optJSONObject(i)?.optJSONArray("actions") ?: continue
                for (j in 0 until actions.length()) {
                    val uri = actions.optJSONObject(j)?.optString("uri")?.trim().orEmpty()
                    if (uri.startsWith("https://music.apple.com", ignoreCase = true)) {
                        return uri
                    }
                }
            }
        }
        val actions = hub.optJSONArray("actions")
        if (actions != null) {
            for (i in 0 until actions.length()) {
                val a = actions.optJSONObject(i) ?: continue
                val uri = a.optString("uri").trim()
                if (uri.startsWith("https://music.apple.com", ignoreCase = true)) return uri
                if (a.optString("type").equals("applemusicplay", true)) {
                    val id = a.optString("id").trim()
                    if (id.isNotEmpty()) return "https://music.apple.com/song/$id"
                }
            }
        }
        return null
    }

    private fun computeRms(buf: ShortArray, len: Int): Double {
        if (len <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until len) {
            val s = buf[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / len)
    }

    internal fun rmsToNormalizedLevel(rms: Double): Float {
        if (rms <= 1.0) return 0f
        // 将 16-bit PCM RMS 映射到直观的 0..1 电平（约 -54 dBFS .. -6 dBFS）
        val db = 20.0 * log10(rms / 32768.0)
        return ((db + 54.0) / 48.0).toFloat().coerceIn(0f, 1f)
    }

    private fun describeNetworkError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("HTTP ") -> msg
            msg.contains("timeout", ignoreCase = true) -> "连接识曲服务超时，请检查网络或代理设置"
            msg.contains("Unable to resolve host", ignoreCase = true) -> "无法解析识曲服务器地址，请检查网络连接"
            msg.isNotBlank() -> "网络请求失败：$msg"
            else -> "无法连接到识曲服务，请检查网络后重试"
        }
    }
}

/** 听音识歌历史记录持久化（最多保留 30 首最近识别歌曲）。 */
object SongRecognitionHistoryStore {
    private const val PREFS = "voxmusic_song_recognition"
    private const val KEY_HISTORY = "history_json"
    private const val MAX_ITEMS = 30

    fun list(context: Context): List<RecognizedSong> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null)
            .orEmpty()
        return parseJson(raw)
    }

    fun record(context: Context, song: RecognizedSong): List<RecognizedSong> {
        val current = list(context)
        val merged = (listOf(song.copy(recognizedAtMs = System.currentTimeMillis())) +
            current.filterNot { it.key == song.key || (it.title.equals(song.title, true) && it.artist.equals(song.artist, true)) })
            .take(MAX_ITEMS)
        save(context, merged)
        return merged
    }

    fun remove(context: Context, key: String): List<RecognizedSong> {
        val updated = list(context).filterNot { it.key == key }
        save(context, updated)
        return updated
    }

    fun clear(context: Context) {
        save(context, emptyList())
    }

    private fun save(context: Context, list: List<RecognizedSong>) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, encodeJson(list))
            .apply()
    }

    internal fun encodeJson(items: List<RecognizedSong>): String {
        val arr = JSONArray()
        items.forEach { s ->
            arr.put(
                JSONObject()
                    .put("key", s.key)
                    .put("title", s.title)
                    .put("artist", s.artist)
                    .put("album", s.album)
                    .put("year", s.year ?: JSONObject.NULL)
                    .put("genre", s.genre)
                    .put("coverUrl", s.coverUrl ?: JSONObject.NULL)
                    .put("appleMusicUrl", s.appleMusicUrl ?: JSONObject.NULL)
                    .put("lyricSnippet", s.lyricSnippet ?: JSONObject.NULL)
                    .put("shazamUrl", s.shazamUrl ?: JSONObject.NULL)
                    .put("recognizedAtMs", s.recognizedAtMs),
            )
        }
        return arr.toString()
    }

    internal fun parseJson(raw: String): List<RecognizedSong> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RecognizedSong>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            if (title.isEmpty()) continue
            out.add(
                RecognizedSong(
                    key = o.optString("key").ifBlank { "$title|${o.optString("artist")}" },
                    title = title,
                    artist = o.optString("artist").trim(),
                    album = o.optString("album").trim(),
                    year = if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 },
                    genre = o.optString("genre").trim(),
                    coverUrl = o.optString("coverUrl").takeIf { !o.isNull("coverUrl") && it.isNotBlank() },
                    appleMusicUrl = o.optString("appleMusicUrl").takeIf { !o.isNull("appleMusicUrl") && it.isNotBlank() },
                    lyricSnippet = o.optString("lyricSnippet").takeIf { !o.isNull("lyricSnippet") && it.isNotBlank() },
                    shazamUrl = o.optString("shazamUrl").takeIf { !o.isNull("shazamUrl") && it.isNotBlank() },
                    recognizedAtMs = o.optLong("recognizedAtMs", 0L),
                ),
            )
        }
        return out
    }
}
