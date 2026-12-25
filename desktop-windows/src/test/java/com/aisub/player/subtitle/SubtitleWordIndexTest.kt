package com.aisub.player.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleWordIndexTest {

    @Test
    fun tokenizeSplitsEnglishAndChineseWordsPreservingOffsets() {
        val en = "Hello, world! Don't stop."
        val enSpans = SubtitleWordIndex.tokenize(en)
        assertEquals(en, enSpans.joinToString("") { it.text })
        val enWords = enSpans.filter { it.isWord }.map { it.text }
        assertTrue("Hello" in enWords)
        assertTrue("world" in enWords)
        assertTrue("stop" in enWords)
        assertFalse("," in enWords)

        val zh = "今天人工智能发展非常快。"
        val zhSpans = SubtitleWordIndex.tokenize(zh)
        assertEquals(zh, zhSpans.joinToString("") { it.text })
        val zhWords = zhSpans.filter { it.isWord }
        assertTrue(zhWords.size >= 2)
        assertTrue(zhWords.all { it.text.length <= 4 })
        assertFalse(zhSpans.last().isWord) // 句号不是词语
    }

    @Test
    fun buildParagraphsBreaksOnPauseGapAndSpeakerChange() {
        val cues = listOf(
            Cue(1, 0L, 2_000L, "Hello everyone", speaker = "s1"),
            Cue(2, 2_200L, 4_000L, "Welcome to the show", speaker = "s1"),
            // 超过 2.5s 停顿 -> 新段落
            Cue(3, 8_000L, 10_000L, "Today we talk about music", speaker = "s1"),
            // 说话人切换 -> 新段落
            Cue(4, 10_500L, 12_500L, "Thanks for having me", speaker = "s2"),
        )
        val paragraphs = SubtitleWordIndex.buildParagraphs(cues)
        assertEquals(3, paragraphs.size)
        assertEquals(listOf(1, 2), paragraphs[0].cues.map { it.id })
        assertEquals(listOf(3), paragraphs[1].cues.map { it.id })
        assertEquals(listOf(4), paragraphs[2].cues.map { it.id })
        assertEquals("s2", paragraphs[2].speaker)
    }

    @Test
    fun buildWordIndexAggregatesOccurrencesAndSupportsSortingAndFiltering() {
        val cues = listOf(
            Cue(1, 1_000L, 3_000L, "Music brings joy to life", "音乐给生活带来快乐"),
            Cue(2, 4_000L, 6_000L, "Great music inspires everyone", "好音乐鼓舞每个人"),
            Cue(3, 7_000L, 9_000L, "Listening to music every morning", "每天早晨听音乐"),
        )

        // 按频次排序：music / 音乐 出现 3 次应排在最前面
        val byFreq = SubtitleWordIndex.buildWordIndex(
            cues = cues,
            showOriginal = true,
            showTranslation = false,
            sort = WordIndexSort.FREQUENCY,
        )
        val musicEntry = byFreq.firstOrNull { it.normalized == "music" }
        assertTrue(musicEntry != null)
        assertEquals(3, musicEntry!!.count)
        assertEquals(listOf(1_000L, 4_000L, 7_000L), musicEntry.occurrences.map { it.cue.startMs })

        // 循环跳转多次出现
        assertEquals(0, SubtitleWordIndex.nextOccurrenceIndex(musicEntry, null))
        assertEquals(1, SubtitleWordIndex.nextOccurrenceIndex(musicEntry, 0))
        assertEquals(2, SubtitleWordIndex.nextOccurrenceIndex(musicEntry, 1))
        assertEquals(0, SubtitleWordIndex.nextOccurrenceIndex(musicEntry, 2))

        // 搜索过滤
        val filtered = SubtitleWordIndex.filterWordIndex(byFreq, "morn")
        assertEquals(1, filtered.size)
        assertEquals("morning", filtered[0].normalized)
        assertEquals(7_000L, filtered[0].firstStartMs)
    }
}
