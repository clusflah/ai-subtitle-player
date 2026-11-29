package com.voxmusic.app.music

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 纯 Kotlin 实现的 Shazam 声纹（Signature）生成器（基于公开的 SongRec / Avery Wang 星座图算法）：
 * - 输入：16 kHz、单声道、16-bit 有符号 PCM 音频采样
 * - 流程：2048 点 Hanning 加窗 → 实数 FFT 功率谱 → 时频局部极大值扩散 → 4 频段峰值抛物线插值 → 二进制 CRC-32 封装
 * - 零原生库依赖，Android 各架构、JVM 单元测试与 Windows 桌面端完全通用。
 */
data class ShazamSignature(
    val uri: String,
    val sampleMs: Int,
    val peakCount: Int,
    val rawBytes: ByteArray,
)

class ShazamSignatureGenerator(
    private val maxTimeSeconds: Double = 12.0,
) {
    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FFT_SIZE = 2048
        private const val STEP_SIZE = 128
        private const val SPECTRUM_SIZE = FFT_SIZE / 2 + 1 // 1025
        private const val RING_HISTORY_SIZE = 256

        private const val MAGIC1 = 0xcafe2580.toInt()
        private const val MAGIC2 = 0x94119c00.toInt()
        private const val SAMPLE_RATE_ID_16000 = 3
        private const val FIXED_HEADER_VALUE = (15 shl 19) + 0x40000
        private const val OUTER_CHUNK_TYPE = 0x40000000
        private const val BAND_BASE_ID = 0x60030040

        private const val MIN_PEAK_POWER = 1.0 / 64.0
        private const val FFT_POWER_DIVISOR = (1 shl 17).toDouble()

        private val NEIGHBOR_FREQ_OFFSETS = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
        private val NEIGHBOR_TIME_OFFSETS = intArrayOf(
            -53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249,
        )
        private val SPREAD_TIME_OFFSETS = intArrayOf(-2, -4, -7)

        // np.hanning(2050)[1:-1]
        private val HANNING_WINDOW = DoubleArray(FFT_SIZE) { i ->
            0.5 * (1.0 - cos(2.0 * PI * (i + 1) / 2049.0))
        }

        // 2048 点基 2 Cooley-Tukey FFT 预计算表
        private val BIT_REVERSAL = IntArray(FFT_SIZE).also { table ->
            val bits = 11 // 2^11 = 2048
            for (i in 0 until FFT_SIZE) {
                var x = i
                var rev = 0
                for (b in 0 until bits) {
                    rev = (rev shl 1) or (x and 1)
                    x = x ushr 1
                }
                table[i] = rev
            }
        }

        private val COS_TABLE = DoubleArray(FFT_SIZE / 2) { k -> cos(-2.0 * PI * k / FFT_SIZE) }
        private val SIN_TABLE = DoubleArray(FFT_SIZE / 2) { k -> sin(-2.0 * PI * k / FFT_SIZE) }

        private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        /** 一次性为完整 16 kHz PCM 数组生成 Shazam 声纹。 */
        fun fromPcm16k(samples: ShortArray, maxTimeSeconds: Double = 12.0): ShazamSignature {
            val gen = ShazamSignatureGenerator(maxTimeSeconds)
            gen.feedInput(samples, 0, samples.size)
            return gen.buildSignature()
        }

        internal fun encodeBase64(data: ByteArray): String {
            if (data.isEmpty()) return ""
            val out = StringBuilder(((data.size + 2) / 3) * 4)
            var i = 0
            while (i < data.size) {
                val b0 = data[i].toInt() and 0xFF
                val has1 = i + 1 < data.size
                val has2 = i + 2 < data.size
                val b1 = if (has1) data[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) data[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
                out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
                out.append(if (has1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
                out.append(if (has2) BASE64_ALPHABET[triple and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }

        /** 原地 2048 点基 2 FFT（用于提取功率谱，也供单元测试验证）。 */
        internal fun fft2048(real: DoubleArray, imag: DoubleArray) {
            for (i in 0 until FFT_SIZE) {
                val j = BIT_REVERSAL[i]
                if (i < j) {
                    val tr = real[i]; real[i] = real[j]; real[j] = tr
                    val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
                }
            }
            var size = 2
            while (size <= FFT_SIZE) {
                val half = size ushr 1
                val tableStep = FFT_SIZE / size
                var start = 0
                while (start < FFT_SIZE) {
                    var k = 0
                    for (j in start until start + half) {
                        val wr = COS_TABLE[k]
                        val wi = SIN_TABLE[k]
                        val idx = j + half
                        val vr = real[idx] * wr - imag[idx] * wi
                        val vi = real[idx] * wi + imag[idx] * wr
                        real[idx] = real[j] - vr
                        imag[idx] = imag[j] - vi
                        real[j] += vr
                        imag[j] += vi
                        k += tableStep
                    }
                    start += size
                }
                size = size shl 1
            }
        }
    }

    private data class FrequencyPeak(
        val fftPassNumber: Int,
        val peakMagnitude: Int,
        val correctedFrequencyBin: Int,
    )

    private val ringSamples = ShortArray(FFT_SIZE)
    private var ringSamplesPos = 0

    private val pendingChunk = ShortArray(STEP_SIZE)
    private var pendingCount = 0

    private val fftOutputs = Array(RING_HISTORY_SIZE) { DoubleArray(SPECTRUM_SIZE) }
    private var fftPos = 0
    private var fftWritten = 0

    private val spreadFfts = Array(RING_HISTORY_SIZE) { DoubleArray(SPECTRUM_SIZE) }
    private var spreadPos = 0
    private var spreadWritten = 0

    private val fftReal = DoubleArray(FFT_SIZE)
    private val fftImag = DoubleArray(FFT_SIZE)

    private val bands = Array(4) { ArrayList<FrequencyPeak>(256) }
    private var samplesProcessed = 0
    private val maxSamples = (maxTimeSeconds * SAMPLE_RATE).toInt().coerceAtLeast(SAMPLE_RATE)

    val processedSampleCount: Int
        get() = samplesProcessed

    val processedDurationMs: Int
        get() = ((samplesProcessed.toLong() * 1000L) / SAMPLE_RATE).toInt()

    val peakCount: Int
        get() = bands.sumOf { it.size }

    /**
     * 增量喂入 16 kHz 单声道 16-bit PCM 样本；超过 [maxTimeSeconds] 后自动停止追加，避免超出 Shazam 单次指纹上限。
     */
    fun feedInput(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        if (length <= 0 || samplesProcessed >= maxSamples) return
        var idx = offset.coerceAtLeast(0)
        val end = min(samples.size, idx + length)
        while (idx < end && samplesProcessed < maxSamples) {
            val need = STEP_SIZE - pendingCount
            val avail = min(need, min(end - idx, maxSamples - samplesProcessed - pendingCount).coerceAtLeast(0))
            if (avail <= 0) break
            System.arraycopy(samples, idx, pendingChunk, pendingCount, avail)
            pendingCount += avail
            idx += avail
            if (pendingCount == STEP_SIZE) {
                processChunk(pendingChunk)
                pendingCount = 0
                samplesProcessed += STEP_SIZE
            }
        }
    }

    private fun processChunk(chunk: ShortArray) {
        doFft(chunk)
        doPeakSpreading()
        if (spreadWritten >= 46) {
            doPeakRecognition()
        }
    }

    private fun doFft(chunk: ShortArray) {
        System.arraycopy(chunk, 0, ringSamples, ringSamplesPos, STEP_SIZE)
        ringSamplesPos = (ringSamplesPos + STEP_SIZE) and (FFT_SIZE - 1)

        var r = ringSamplesPos
        for (i in 0 until FFT_SIZE) {
            fftReal[i] = ringSamples[r].toDouble() * HANNING_WINDOW[i]
            fftImag[i] = 0.0
            r = (r + 1) and (FFT_SIZE - 1)
        }
        fft2048(fftReal, fftImag)

        val dest = fftOutputs[fftPos]
        for (k in 0 until SPECTRUM_SIZE) {
            val re = fftReal[k]
            val im = fftImag[k]
            val power = (re * re + im * im) / FFT_POWER_DIVISOR
            dest[k] = if (power > 1e-10) power else 1e-10
        }
        fftPos = (fftPos + 1) and (RING_HISTORY_SIZE - 1)
        fftWritten++
    }

    private fun doPeakSpreading() {
        val newest = fftOutputs[(fftPos - 1) and (RING_HISTORY_SIZE - 1)]
        val spread = spreadFfts[spreadPos]

        // 频域 3-bin 极大值膨胀
        for (pos in 0 until SPECTRUM_SIZE) {
            var m = newest[pos]
            if (pos + 1 < SPECTRUM_SIZE && newest[pos + 1] > m) m = newest[pos + 1]
            if (pos + 2 < SPECTRUM_SIZE && newest[pos + 2] > m) m = newest[pos + 2]
            spread[pos] = m
        }

        // 先推进写指针，使 spreadPos 指向下一槽位（当前帧位于 spreadPos - 1）
        spreadPos = (spreadPos + 1) and (RING_HISTORY_SIZE - 1)
        spreadWritten++

        // 时域向回 [1, 3, 6] 帧（即相对递增后 spreadPos 的 [-2, -4, -7]）传播极大值
        for (offset in SPREAD_TIME_OFFSETS) {
            if (spreadWritten + offset < 0) continue
            val prev = spreadFfts[(spreadPos + offset) and (RING_HISTORY_SIZE - 1)]
            for (pos in 0 until SPECTRUM_SIZE) {
                if (spread[pos] > prev[pos]) prev[pos] = spread[pos]
            }
        }
    }

    private fun doPeakRecognition() {
        val fftMinus46 = fftOutputs[(fftPos - 46) and (RING_HISTORY_SIZE - 1)]
        val fftMinus49 = spreadFfts[(spreadPos - 49) and (RING_HISTORY_SIZE - 1)]

        for (bin in 10 until 1015) {
            val val46 = fftMinus46[bin]
            if (val46 < MIN_PEAK_POWER) continue
            if (val46 < fftMinus49[bin - 1]) continue

            var maxNeighbor = 0.0
            for (o in NEIGHBOR_FREQ_OFFSETS) {
                val n = fftMinus49[bin + o]
                if (n > maxNeighbor) maxNeighbor = n
            }
            if (val46 <= maxNeighbor) continue

            var maxAdjacent = maxNeighbor
            for (otherOffset in NEIGHBOR_TIME_OFFSETS) {
                val n = spreadFfts[(spreadPos + otherOffset) and (RING_HISTORY_SIZE - 1)][bin - 1]
                if (n > maxAdjacent) maxAdjacent = n
            }
            if (val46 <= maxAdjacent) continue

            val fftNumber = spreadWritten - 46
            val peakMag = max(MIN_PEAK_POWER, ln(val46)) * 1477.3 + 6144.0
            val peakMagBefore = max(MIN_PEAK_POWER, ln(fftMinus46[bin - 1])) * 1477.3 + 6144.0
            val peakMagAfter = max(MIN_PEAK_POWER, ln(fftMinus46[bin + 1])) * 1477.3 + 6144.0

            val variation1 = peakMag * 2.0 - peakMagBefore - peakMagAfter
            if (variation1 <= 0.0) continue
            val variation2 = (peakMagAfter - peakMagBefore) * 32.0 / variation1

            val correctedBin = bin * 64 + variation2.toInt()
            if (correctedBin < 0 || correctedBin > 0xFFFF) continue
            val peakMagInt = peakMag.toInt().coerceIn(0, 0xFFFF)

            // 频率映射：correctedBin * (16000 / 2 / 1024 / 64)
            val freqHz = correctedBin * (SAMPLE_RATE.toDouble() / 2.0 / 1024.0 / 64.0)
            val bandIdx = when {
                freqHz >= 250.0 && freqHz < 520.0 -> 0
                freqHz >= 520.0 && freqHz < 1450.0 -> 1
                freqHz >= 1450.0 && freqHz < 3500.0 -> 2
                freqHz >= 3500.0 && freqHz <= 5500.0 -> 3
                else -> -1
            }
            if (bandIdx >= 0) {
                bands[bandIdx].add(FrequencyPeak(fftNumber, peakMagInt, correctedBin))
            }
        }
    }

    /**
     * 非破坏性构建当前已累积音频对应的 Shazam 声纹，可在录音过程中多次调用实现渐进识别。
     */
    fun buildSignature(): ShazamSignature {
        val contentsOut = ByteArrayOutputStream(2048)
        for (bandIdx in bands.indices) {
            val peaks = bands[bandIdx]
            if (peaks.isEmpty()) continue
            val peaksOut = ByteArrayOutputStream(peaks.size * 6)
            var lastPass = 0
            for (p in peaks) {
                val delta = p.fftPassNumber - lastPass
                if (delta >= 255) {
                    peaksOut.write(0xFF)
                    writeUInt32LE(peaksOut, p.fftPassNumber)
                    lastPass = p.fftPassNumber
                }
                peaksOut.write((p.fftPassNumber - lastPass) and 0xFF)
                writeUInt16LE(peaksOut, p.peakMagnitude)
                writeUInt16LE(peaksOut, p.correctedFrequencyBin)
                lastPass = p.fftPassNumber
            }
            val peakBytes = peaksOut.toByteArray()
            writeUInt32LE(contentsOut, BAND_BASE_ID + bandIdx)
            writeUInt32LE(contentsOut, peakBytes.size)
            contentsOut.write(peakBytes)
            val pad = (4 - (peakBytes.size % 4)) % 4
            repeat(pad) { contentsOut.write(0) }
        }
        val contentsBytes = contentsOut.toByteArray()
        val totalSize = 48 + 8 + contentsBytes.size

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC1) // 0..3
        buf.putInt(0) // 4..7 crc32 placeholder
        buf.putInt(totalSize - 48) // 8..11 size_minus_header
        buf.putInt(MAGIC2) // 12..15
        buf.putInt(0); buf.putInt(0); buf.putInt(0) // 16..27 void1
        buf.putInt(SAMPLE_RATE_ID_16000 shl 27) // 28..31 shifted_sample_rate_id
        buf.putInt(0); buf.putInt(0) // 32..39 void2
        buf.putInt(samplesProcessed + (SAMPLE_RATE * 0.24).toInt()) // 40..43 number_samples_plus_divided_sample_rate
        buf.putInt(FIXED_HEADER_VALUE) // 44..47 fixed_value

        // Outer TLV chunk：0x40000000 后的长度字段与头部 size_minus_header 一致（即 totalSize - 48）
        buf.putInt(OUTER_CHUNK_TYPE) // 48..51
        buf.putInt(totalSize - 48) // 52..55
        buf.put(contentsBytes)

        val raw = buf.array()
        val crc = CRC32()
        crc.update(raw, 8, raw.size - 8)
        val crcVal = crc.value.toInt()
        raw[4] = (crcVal and 0xFF).toByte()
        raw[5] = ((crcVal ushr 8) and 0xFF).toByte()
        raw[6] = ((crcVal ushr 16) and 0xFF).toByte()
        raw[7] = ((crcVal ushr 24) and 0xFF).toByte()

        val uri = "data:audio/vnd.shazam.sig;base64,${encodeBase64(raw)}"
        return ShazamSignature(
            uri = uri,
            sampleMs = processedDurationMs.coerceAtLeast(1000),
            peakCount = peakCount,
            rawBytes = raw,
        )
    }

    private fun writeUInt16LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeUInt32LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
