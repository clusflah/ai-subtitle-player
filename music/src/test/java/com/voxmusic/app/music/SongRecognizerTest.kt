package com.voxmusic.app.music

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.sin

class SongRecognizerTest {

    @Test
    fun fft2048DetectsExactFrequencyBin() {
        val n = 2048
        val binTarget = 128 // 128 * 16000 / 2048 = 1000 Hz
        val real = DoubleArray(n) { i -> sin(2.0 * PI * binTarget * i / n) }
        val imag = DoubleArray(n)
        ShazamSignatureGenerator.fft2048(real, imag)

        var maxBin = 0
        var maxPower = -1.0
        for (k in 0..n / 2) {
            val p = real[k] * real[k] + imag[k] * imag[k]
            if (p > maxPower) {
                maxPower = p
                maxBin = k
            }
        }
        assertEquals(binTarget, maxBin)
        assertTrue(maxPower > 1_000_000.0)
    }

    @Test
    fun signatureHeaderCrc32AndIncrementalParityAreValid() {
        // 构造一段含多频段音符变化的 4 秒 16kHz PCM 信号，确保 4 个频段都有稳定峰值
        val sampleRate = ShazamSignatureGenerator.SAMPLE_RATE
        val totalSamples = sampleRate * 4
        val pcm = ShortArray(totalSamples) { i ->
            val t = i.toDouble() / sampleRate
            // 每 0.4 秒跳变一组和弦频率，形成清晰的时频局部峰值
            val step = (t / 0.4).toInt()
            val f1 = 320.0 + (step % 3) * 65.0
            val f2 = 720.0 + (step % 4) * 140.0
            val f3 = 1800.0 + (step % 3) * 320.0
            val f4 = 4100.0 + (step % 2) * 450.0
            val env = sin(PI * ((t % 0.4) / 0.4))
            val v = env * (
                0.35 * sin(2.0 * PI * f1 * t) +
                    0.30 * sin(2.0 * PI * f2 * t) +
                    0.20 * sin(2.0 * PI * f3 * t) +
                    0.15 * sin(2.0 * PI * f4 * t)
                )
            (v * 26000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        val oneShot = ShazamSignatureGenerator.fromPcm16k(pcm)
        assertTrue("Expected peaks > 0, got ${oneShot.peakCount}", oneShot.peakCount > 0)
        assertTrue(oneShot.uri.startsWith("data:audio/vnd.shazam.sig;base64,"))
        assertEquals(4000, oneShot.sampleMs)

        // 增量按 1024 采样喂入，结果必须与一次性输入完全一致
        val streaming = ShazamSignatureGenerator()
        var off = 0
        while (off < pcm.size) {
            val len = minOf(1024, pcm.size - off)
            streaming.feedInput(pcm, off, len)
            off += len
        }
        val streamed = streaming.buildSignature()
        assertArrayEquals(oneShot.rawBytes, streamed.rawBytes)
        assertEquals(oneShot.uri, streamed.uri)

        // 校验 48 字节头部、魔数、长度、CRC-32 与 TLV 块
        val raw = oneShot.rawBytes
        assertTrue(raw.size > 56)
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xcafe2580.toInt(), buf.getInt(0))
        val storedCrc = buf.getInt(4)
        val sizeMinusHeader = buf.getInt(8)
        assertEquals(raw.size - 48, sizeMinusHeader)
        assertEquals(0x94119c00.toInt(), buf.getInt(12))
        assertEquals(3 shl 27, buf.getInt(28))
        assertEquals(0x40000000, buf.getInt(48))
        assertEquals(raw.size - 48, buf.getInt(52))

        val crc = CRC32()
        crc.update(raw, 8, raw.size - 8)
        assertEquals(crc.value.toInt(), storedCrc)
    }

    @Test
    fun parseShazamResponseExtractsTrackMetadataAndAppleUrl() {
        val json = """
            {
              "matches": [{ "id": "401001", "offset": 38.4 }],
              "track": {
                "key": "401001",
                "title": "晴天",
                "subtitle": "周杰伦",
                "url": "https://www.shazam.com/track/401001",
                "images": {
                  "coverarthq": "https://is1-ssl.mzstatic.com/image/cover_hq.jpg",
                  "coverart": "https://is1-ssl.mzstatic.com/image/cover.jpg"
                },
                "genres": { "primary": "Mandopop" },
                "hub": {
                  "options": [
                    {
                      "caption": "OPEN IN",
                      "actions": [
                        {
                          "name": "hub:applemusic:deeplink",
                          "type": "applemusicopen",
                          "uri": "https://music.apple.com/cn/album/qing-tian/535869583?i=535869590"
                        }
                      ]
                    }
                  ]
                },
                "sections": [
                  {
                    "type": "SONG",
                    "metadata": [
                      { "title": "专辑", "text": "叶惠美" },
                      { "title": "发行时间", "text": "2003" }
                    ]
                  },
                  {
                    "type": "LYRICS",
                    "text": ["故事的小黄花", "从出生那年就飘着"]
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = SongRecognizer.parseShazamResponse(json)
        val song = parsed.song
        assertNotNull(song)
        assertEquals("401001", song!!.key)
        assertEquals("晴天", song.title)
        assertEquals("周杰伦", song.artist)
        assertEquals("叶惠美", song.album)
        assertEquals(2003, song.year)
        assertEquals("Mandopop", song.genre)
        assertEquals("https://is1-ssl.mzstatic.com/image/cover_hq.jpg", song.coverUrl)
        assertEquals("https://music.apple.com/cn/album/qing-tian/535869583?i=535869590", song.appleMusicUrl)
        assertEquals("故事的小黄花\n从出生那年就飘着", song.lyricSnippet)

        val discover = song.toDiscoverItem()
        assertEquals("晴天", discover.title)
        assertEquals("周杰伦", discover.artist)
        assertEquals("叶惠美", discover.album)
        assertEquals(song.appleMusicUrl, discover.appleUrl)
    }

    @Test
    fun parseShazamNoMatchExtractsRetryMs() {
        val json = """{ "matches": [], "retryms": 2800 }"""
        val parsed = SongRecognizer.parseShazamResponse(json)
        assertNull(parsed.song)
        assertEquals(2800L, parsed.retryMs)
    }

    @Test
    fun historyJsonRoundTripPreservesFields() {
        val list = listOf(
            RecognizedSong(
                key = "k1",
                title = "Blinding Lights",
                artist = "The Weeknd",
                album = "After Hours",
                year = 2020,
                genre = "R&B/Soul",
                coverUrl = "https://example.com/1.jpg",
                appleMusicUrl = "https://music.apple.com/song/1",
                lyricSnippet = "I said, ooh, I'm blinded by the lights",
                shazamUrl = "https://www.shazam.com/track/1",
                recognizedAtMs = 1700000000000L,
            ),
        )
        val encoded = SongRecognitionHistoryStore.encodeJson(list)
        val decoded = SongRecognitionHistoryStore.parseJson(encoded)
        assertEquals(list, decoded)
    }
}
