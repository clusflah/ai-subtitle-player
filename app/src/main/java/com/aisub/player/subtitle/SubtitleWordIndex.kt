package com.aisub.player.subtitle

import java.text.BreakIterator
import java.util.Locale

/** 字幕全文或词语拆分后的单个片段；[isWord] 为 true 时表示可点击词语，false 为标点/空白分隔。 */
data class WordSpan(
    val text: String,
    val start: Int,
    val end: Int,
    val isWord: Boolean,
)

/** 连续全文视图中的一个自然段（按时间停顿、说话人切换或长度上限自动分段）。 */
data class TranscriptParagraph(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val speaker: String?,
    val cues: List<Cue>,
)

/** 某个词语在某句字幕中的一次出现记录。 */
data class CueWordOccurrence(
    val cue: Cue,
    val lineText: String,
    val matchStart: Int,
    val matchEnd: Int,
    val isTranslation: Boolean,
)

/** 词表索引中的单个词条（聚合该词在全片字幕中的所有出现位置）。 */
data class SubtitleWordEntry(
    val word: String,
    val normalized: String,
    val occurrences: List<CueWordOccurrence>,
) {
    val count: Int get() = occurrences.size
    val firstStartMs: Long get() = occurrences.firstOrNull()?.cue?.startMs ?: 0L
}

enum class WordIndexSort(val label: String) {
    CHRONOLOGICAL("按时间"),
    FREQUENCY("按频次"),
}

/**
 * 字幕全文分段与词语索引纯逻辑引擎（无 Android 依赖，Android 与 Windows 桌面版共用）：
 * - 使用 [BreakIterator] 拆分多语种词语（中/日/韩/英/数字），保留标点与空白以便连续阅读；
 * - 将逐句 [Cue] 聚合成自然段（全文文稿），任意点击词语即可跳到该句字幕时间点；
 * - 汇总全片字幕词语索引（词表），支持按出现时间或频次排序、关键词搜索与多次出现循环跳转。
 */
object SubtitleWordIndex {

    private const val PARAGRAPH_GAP_MS = 2_500L
    private const val PARAGRAPH_MAX_CUES = 6
    private const val PARAGRAPH_MAX_CHARS = 220

    private val EN_STOP_WORDS = setOf(
        "a", "an", "the", "to", "of", "in", "on", "at", "by", "for", "with", "from", "as",
        "is", "am", "are", "was", "were", "be", "been", "being",
        "it", "its", "this", "that", "these", "those",
        "and", "or", "but", "if", "so", "not", "no",
        "i", "me", "my", "you", "your", "he", "him", "his", "she", "her", "we", "us", "our", "they", "them", "their",
        "do", "does", "did", "have", "has", "had", "will", "would", "can", "could", "just",
    )

    private val CJK_STOP_WORDS = setOf(
        "的", "了", "在", "是", "我", "你", "他", "她", "它", "们",
        "有", "和", "就", "不", "人", "都", "一", "也", "很", "到",
        "说", "要", "去", "会", "着", "没", "看", "好", "这", "那",
        "啊", "呢", "吧", "吗", "哦", "嗯", "呀", "啦", "嘛", "呗",
        "把", "被", "让", "给", "从", "向", "对", "与", "及", "而",
        "还", "又", "再", "才", "只", "个", "里", "上", "下", "中",
    )

    /** 将一句字幕文本切分为保留原始字符偏移的词语/非词语片段列表。 */
    fun tokenize(text: String): List<WordSpan> {
        if (text.isEmpty()) return emptyList()
        val iterator = BreakIterator.getWordInstance(Locale.CHINA)
        iterator.setText(text)
        val out = ArrayList<WordSpan>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val raw = text.substring(start, end)
            if (raw.isNotEmpty()) {
                val hasLetterOrDigit = raw.any { it.isLetterOrDigit() }
                if (!hasLetterOrDigit) {
                    out += WordSpan(raw, start, end, isWord = false)
                } else if (isPureHanRun(raw) && raw.length > 4) {
                    // 非 ICU 环境（如桌面标准 JVM）可能把整段汉字当成一个大 token，拆成易点的 2~3 字短词块
                    splitLongCjkRun(raw, start, out)
                } else {
                    out += WordSpan(raw, start, end, isWord = true)
                }
            }
            start = end
            end = iterator.next()
        }
        return out
    }

    private fun isPureHanRun(s: String): Boolean =
        s.isNotEmpty() && s.all { ch ->
            val block = Character.UnicodeBlock.of(ch)
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
        }

    private fun splitLongCjkRun(run: String, baseOffset: Int, out: MutableList<WordSpan>) {
        var i = 0
        val n = run.length
        while (i < n) {
            val remain = n - i
            val step = if (remain == 3) 3 else minOf(2, remain)
            out += WordSpan(
                text = run.substring(i, i + step),
                start = baseOffset + i,
                end = baseOffset + i + step,
                isWord = true,
            )
            i += step
        }
    }

    /** 将按时间排序的字幕列表聚合成适合连续阅读的自然段。 */
    fun buildParagraphs(cues: List<Cue>): List<TranscriptParagraph> {
        if (cues.isEmpty()) return emptyList()
        val out = ArrayList<TranscriptParagraph>()
        var bucket = ArrayList<Cue>()
        var charCount = 0

        fun flush() {
            if (bucket.isEmpty()) return
            out += TranscriptParagraph(
                id = bucket.first().id,
                startMs = bucket.first().startMs,
                endMs = bucket.last().endMs,
                speaker = bucket.first().speaker,
                cues = bucket,
            )
            bucket = ArrayList()
            charCount = 0
        }

        for (cue in cues) {
            val prev = bucket.lastOrNull()
            val gap = if (prev != null) cue.startMs - prev.endMs else 0L
            val speakerChanged = prev != null && cue.speaker != prev.speaker
            val cueChars = maxOf(cue.text.length, cue.translation?.length ?: 0)
            if (prev != null && (
                    gap >= PARAGRAPH_GAP_MS ||
                        speakerChanged ||
                        bucket.size >= PARAGRAPH_MAX_CUES ||
                        charCount + cueChars > PARAGRAPH_MAX_CHARS
                    )
            ) {
                flush()
            }
            bucket += cue
            charCount += cueChars
        }
        flush()
        return out
    }

    /** 根据当前显示模式（原文/译文/双语）获取一条字幕中应展示并可点击的行列表：(文本, 是否译文)。 */
    fun displayLinesOf(cue: Cue, showOriginal: Boolean, showTranslation: Boolean): List<Pair<String, Boolean>> {
        val sameText = cue.translation != null && cue.translation == cue.text
        if (sameText) return listOf(cue.text to true)
        return buildList {
            if (showTranslation && !cue.translation.isNullOrBlank()) add(cue.translation to true)
            if (showOriginal || cue.translation.isNullOrBlank()) {
                if (cue.text.isNotBlank()) add(cue.text to false)
            }
        }.ifEmpty {
            val fallback = cue.translation?.takeIf { it.isNotBlank() } ?: cue.text.takeIf { it.isNotBlank() }
            if (fallback != null) listOf(fallback to !cue.translation.isNullOrBlank()) else emptyList()
        }
    }

    /**
     * 提取全片字幕词语索引：
     * - 过滤高频虚词/助词（仅对未输入搜索词时的默认词表），避免词表被「的 / the」淹没；
     * - 同一句字幕内同一词去重，保留首次匹配区间以便高亮预览。
     */
    fun buildWordIndex(
        cues: List<Cue>,
        showOriginal: Boolean,
        showTranslation: Boolean,
        sort: WordIndexSort = WordIndexSort.CHRONOLOGICAL,
        includeStopWords: Boolean = false,
    ): List<SubtitleWordEntry> {
        if (cues.isEmpty()) return emptyList()
        val occurrencesByNorm = LinkedHashMap<String, ArrayList<CueWordOccurrence>>()
        val casingCounts = HashMap<String, HashMap<String, Int>>()

        for (cue in cues) {
            val lines = displayLinesOf(cue, showOriginal, showTranslation)
            val seenInCue = HashSet<String>()
            for ((lineText, isTrans) in lines) {
                for (span in tokenize(lineText)) {
                    if (!span.isWord) continue
                    val raw = span.text.trim()
                    if (raw.isEmpty()) continue
                    val norm = raw.lowercase(Locale.ROOT)
                    if (!includeStopWords && isNoiseToken(norm)) continue
                    if (!seenInCue.add(norm)) continue
                    occurrencesByNorm.getOrPut(norm) { ArrayList() }.add(
                        CueWordOccurrence(
                            cue = cue,
                            lineText = lineText,
                            matchStart = span.start,
                            matchEnd = span.end,
                            isTranslation = isTrans,
                        ),
                    )
                    val counts = casingCounts.getOrPut(norm) { HashMap() }
                    counts[raw] = (counts[raw] ?: 0) + 1
                }
            }
        }

        val entries = occurrencesByNorm.map { (norm, occs) ->
            val bestDisplay = casingCounts[norm]?.maxByOrNull { it.value }?.key ?: norm
            SubtitleWordEntry(word = bestDisplay, normalized = norm, occurrences = occs)
        }

        return when (sort) {
            WordIndexSort.CHRONOLOGICAL -> entries.sortedBy { it.firstStartMs }
            WordIndexSort.FREQUENCY -> entries.sortedWith(
                compareByDescending<SubtitleWordEntry> { it.count }.thenBy { it.firstStartMs },
            )
        }
    }

    private fun isNoiseToken(norm: String): Boolean {
        if (norm in EN_STOP_WORDS || norm in CJK_STOP_WORDS) return true
        // 单个纯拉丁字母（如缩写残留 s / t）过滤；单个非停用汉字/数字保留（如「爱」「猫」「火」）
        if (norm.length == 1 && norm[0] in 'a'..'z') return true
        return false
    }

    /** 过滤词表（支持前缀与子串模糊匹配；若精确搜索词在停用词里也允许通过全文搜索命中）。 */
    fun filterWordIndex(entries: List<SubtitleWordEntry>, query: String): List<SubtitleWordEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return entries
        return entries.filter { it.normalized.contains(q) }
            .sortedWith(
                compareByDescending<SubtitleWordEntry> { it.normalized == q }
                    .thenByDescending { it.normalized.startsWith(q) }
                    .thenByDescending { it.count }
                    .thenBy { it.firstStartMs },
            )
    }

    /** 在某词条的多次出现中，根据上次选中的下标循环定位下一次出现下标。 */
    fun nextOccurrenceIndex(entry: SubtitleWordEntry, previousIndex: Int?): Int {
        if (entry.occurrences.isEmpty()) return 0
        if (previousIndex == null) return 0
        return (previousIndex + 1) % entry.occurrences.size
    }

    /** 对句子文本用自然空格/连接符拼接，中英文相邻无需硬塞多余空格。 */
    fun joinCueTexts(prev: String, next: String): String {
        if (prev.isEmpty()) return next
        if (next.isEmpty()) return prev
        val last = prev.last()
        val first = next.first()
        val needSpace = !last.isWhitespace() && !first.isWhitespace() &&
            !CueSplitter.isCjk(last) && !CueSplitter.isCjk(first)
        return if (needSpace) " " else ""
    }
}
