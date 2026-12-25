package com.aisub.player.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aisub.player.AppSettings
import com.aisub.player.subtitle.Cue
import com.aisub.player.subtitle.Role
import com.aisub.player.subtitle.SubtitleWordEntry
import com.aisub.player.subtitle.SubtitleWordIndex
import com.aisub.player.subtitle.TranscriptParagraph
import com.aisub.player.subtitle.WordIndexSort

/** 字幕面板的三种浏览视图：全文连续文稿、词表词语索引、逐句列表。 */
enum class SubtitleSheetTab(val label: String) {
    TRANSCRIPT("全文"),
    WORD_INDEX("词表"),
    LIST("逐句"),
}

private const val TAG_WORD = "sub_word"
private const val TAG_CUE = "sub_cue"

/** 字幕面板顶部的视图切换与关键词搜索栏（全文 / 词表 / 逐句 共用）。 */
@Composable
fun SubtitleBrowserControls(
    tab: SubtitleSheetTab,
    onTabChange: (SubtitleSheetTab) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SubtitleSheetTab.entries.forEach { t ->
                FilterChip(
                    selected = tab == t,
                    onClick = { onTabChange(t) },
                    label = { Text(t.label, fontSize = 13.sp) },
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    when (tab) {
                        SubtitleSheetTab.TRANSCRIPT -> "搜索并定位全文里的词语…"
                        SubtitleSheetTab.WORD_INDEX -> "筛选词语，点击直接跳转视频位置…"
                        SubtitleSheetTab.LIST -> "搜索字幕内容…"
                    },
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = { Icon(AppIcons.Search, null, modifier = Modifier.size(18.dp)) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(AppIcons.Close, "清除", modifier = Modifier.size(18.dp))
                    }
                }
            } else null,
            textStyle = TextStyle(fontSize = 14.sp),
        )
    }
}

/**
 * 连续全文视图：
 * 把整部视频的字幕自动聚合成自然段，每个词语均可直接点击，点击后视频立即跳转到该词对应的字幕时间点；
 * 当前正在播放的句子会实时高亮并跟随滚动。
 */
@Composable
fun SubtitleTranscriptView(
    cues: List<Cue>,
    current: Cue?,
    settings: AppSettings,
    roles: List<Role>,
    query: String,
    onSeekWord: (Cue, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val paragraphs = remember(cues) { SubtitleWordIndex.buildParagraphs(cues) }
    val cleanQuery = remember(query) { query.trim() }
    val filteredParagraphs = remember(paragraphs, cleanQuery, settings.showOriginal, settings.showTranslation) {
        if (cleanQuery.isEmpty()) paragraphs
        else paragraphs.filter { p ->
            p.cues.any { c ->
                SubtitleWordIndex.displayLinesOf(c, settings.showOriginal, settings.showTranslation)
                    .any { (line, _) -> line.contains(cleanQuery, ignoreCase = true) }
            }
        }
    }
    val cueById = remember(cues) { cues.associateBy { it.id } }
    val roleMap = remember(roles) { roles.associate { it.id to it.name } }
    val listState = rememberLazyListState()
    var lastTappedCueId by remember { mutableIntStateOf(-1) }
    var lastTappedWord by remember { mutableStateOf("") }

    LaunchedEffect(current?.id, settings.followPlayback, cleanQuery) {
        if (!settings.followPlayback || cleanQuery.isNotEmpty() || current == null) return@LaunchedEffect
        val idx = filteredParagraphs.indexOfFirst { p -> p.cues.any { it.id == current.id } }
        if (idx >= 0) listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
    }

    if (filteredParagraphs.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                if (cleanQuery.isNotEmpty()) "没有找到包含「$cleanQuery」的字幕段落" else "暂无可展示的字幕全文",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "transcript_tip") {
            Text(
                "点击文稿中的任意词语，视频会直接跳转到该句字幕所在位置",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(filteredParagraphs, key = { it.id }) { para ->
            TranscriptParagraphCard(
                paragraph = para,
                currentCueId = current?.id,
                lastTappedCueId = lastTappedCueId,
                lastTappedWord = lastTappedWord,
                showOriginal = settings.showOriginal,
                showTranslation = settings.showTranslation,
                speakerName = para.speaker?.let { roleMap[it] },
                query = cleanQuery,
                cueById = cueById,
                onWordClick = { cue, word ->
                    lastTappedCueId = cue.id
                    lastTappedWord = word
                    onSeekWord(cue, word)
                },
            )
        }
    }
}

@Composable
private fun TranscriptParagraphCard(
    paragraph: TranscriptParagraph,
    currentCueId: Int?,
    lastTappedCueId: Int,
    lastTappedWord: String,
    showOriginal: Boolean,
    showTranslation: Boolean,
    speakerName: String?,
    query: String,
    cueById: Map<Int, Cue>,
    onWordClick: (Cue, String) -> Unit,
) {
    val hasActive = currentCueId != null && paragraph.cues.any { it.id == currentCueId }
    val hasOriginalTrack = remember(paragraph, showOriginal, showTranslation) {
        paragraph.cues.any { c ->
            SubtitleWordIndex.displayLinesOf(c, showOriginal, showTranslation).any { !it.second }
        }
    }
    val hasTranslationTrack = remember(paragraph, showOriginal, showTranslation) {
        paragraph.cues.any { c ->
            SubtitleWordIndex.displayLinesOf(c, showOriginal, showTranslation).any { it.second }
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (hasActive) Orange.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (hasActive) 1.dp else 0.5.dp,
            color = if (hasActive) Orange.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    formatSubtitleClock(paragraph.startMs),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hasActive) Orange else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (hasActive) Orange.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                        .clickable { onWordClick(paragraph.cues.first(), "") }
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
                if (!speakerName.isNullOrBlank()) {
                    Text(
                        speakerName,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (hasOriginalTrack) {
                ClickableParagraphTrack(
                    cues = paragraph.cues,
                    wantTranslation = false,
                    showOriginal = showOriginal,
                    showTranslation = showTranslation,
                    currentCueId = currentCueId,
                    lastTappedCueId = lastTappedCueId,
                    lastTappedWord = lastTappedWord,
                    query = query,
                    baseColor = MaterialTheme.colorScheme.onSurface,
                    cueById = cueById,
                    onWordClick = onWordClick,
                )
            }
            if (hasTranslationTrack) {
                ClickableParagraphTrack(
                    cues = paragraph.cues,
                    wantTranslation = true,
                    showOriginal = showOriginal,
                    showTranslation = showTranslation,
                    currentCueId = currentCueId,
                    lastTappedCueId = lastTappedCueId,
                    lastTappedWord = lastTappedWord,
                    query = query,
                    baseColor = if (hasOriginalTrack) Orange.copy(alpha = 0.92f) else MaterialTheme.colorScheme.onSurface,
                    cueById = cueById,
                    onWordClick = onWordClick,
                )
            }
        }
    }
}

@Composable
private fun ClickableParagraphTrack(
    cues: List<Cue>,
    wantTranslation: Boolean,
    showOriginal: Boolean,
    showTranslation: Boolean,
    currentCueId: Int?,
    lastTappedCueId: Int,
    lastTappedWord: String,
    query: String,
    baseColor: Color,
    cueById: Map<Int, Cue>,
    onWordClick: (Cue, String) -> Unit,
) {
    val annotated = remember(
        cues, wantTranslation, showOriginal, showTranslation, currentCueId, lastTappedCueId, lastTappedWord, query, baseColor,
    ) {
        buildParagraphAnnotatedString(
            cues = cues,
            wantTranslation = wantTranslation,
            showOriginal = showOriginal,
            showTranslation = showTranslation,
            currentCueId = currentCueId,
            lastTappedCueId = lastTappedCueId,
            lastTappedWord = lastTappedWord,
            query = query,
            baseColor = baseColor,
        )
    }
    if (annotated.isEmpty()) return

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = annotated,
        style = TextStyle(
            fontSize = 15.5.sp,
            lineHeight = 25.sp,
            color = baseColor,
        ),
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(annotated, cueById) {
                detectTapGestures { pos ->
                    val layout = layoutResult ?: return@detectTapGestures
                    val offset = layout.getOffsetForPosition(pos).coerceIn(0, (annotated.length - 1).coerceAtLeast(0))
                    val wordAnn = annotated.getStringAnnotations(TAG_WORD, offset, offset).firstOrNull()
                    if (wordAnn != null) {
                        val sep = wordAnn.item.indexOf('|')
                        val cueId = if (sep > 0) wordAnn.item.substring(0, sep).toIntOrNull() else null
                        val word = if (sep > 0) wordAnn.item.substring(sep + 1) else ""
                        cueId?.let { cueById[it] }?.let { onWordClick(it, word) }
                        return@detectTapGestures
                    }
                    val cueAnn = annotated.getStringAnnotations(TAG_CUE, offset, offset).firstOrNull()
                    val cueId = cueAnn?.item?.toIntOrNull()
                    cueId?.let { cueById[it] }?.let { onWordClick(it, "") }
                }
            },
    )
}

private fun buildParagraphAnnotatedString(
    cues: List<Cue>,
    wantTranslation: Boolean,
    showOriginal: Boolean,
    showTranslation: Boolean,
    currentCueId: Int?,
    lastTappedCueId: Int,
    lastTappedWord: String,
    query: String,
    baseColor: Color,
): AnnotatedString = buildAnnotatedString {
    var prevText = ""
    for (cue in cues) {
        val line = SubtitleWordIndex.displayLinesOf(cue, showOriginal, showTranslation)
            .firstOrNull { it.second == wantTranslation }
            ?.first
            ?.replace('\n', ' ')
            ?.trim()
            .orEmpty()
        if (line.isEmpty()) continue
        if (prevText.isNotEmpty()) {
            append(SubtitleWordIndex.joinCueTexts(prevText, line))
        }
        val isActiveCue = cue.id == currentCueId
        val cueStart = length
        val spans = SubtitleWordIndex.tokenize(line)
        for (sp in spans) {
            val sStart = length
            val isQueryMatch = query.isNotEmpty() && sp.text.contains(query, ignoreCase = true)
            val isJustTapped = sp.isWord && cue.id == lastTappedCueId &&
                lastTappedWord.isNotEmpty() && sp.text.equals(lastTappedWord, ignoreCase = true)
            val style = when {
                isQueryMatch -> SpanStyle(
                    color = Color.Black,
                    background = Color(0xFFFFD54F),
                    fontWeight = FontWeight.SemiBold,
                )
                isJustTapped -> SpanStyle(
                    color = Color.White,
                    background = Orange,
                    fontWeight = FontWeight.SemiBold,
                )
                isActiveCue -> SpanStyle(
                    color = Orange,
                    fontWeight = FontWeight.SemiBold,
                    background = Orange.copy(alpha = 0.14f),
                )
                sp.isWord -> SpanStyle(
                    color = baseColor,
                    textDecoration = TextDecoration.None,
                )
                else -> SpanStyle(color = baseColor.copy(alpha = 0.72f))
            }
            pushStyle(style)
            append(sp.text)
            pop()
            if (sp.isWord) {
                addStringAnnotation(TAG_WORD, "${cue.id}|${sp.text}", sStart, length)
            }
        }
        addStringAnnotation(TAG_CUE, cue.id.toString(), cueStart, length)
        prevText = line
    }
}

/**
 * 字幕词表索引视图：
 * 汇总全片字幕中的所有关键词/词语；点一下词语立即跳转到该词所在的字幕位置，
 * 若该词在视频中出现多次，顶部展开所有出现时间点与上下文片段，再点一次顺次循环跳转。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitleWordIndexView(
    cues: List<Cue>,
    current: Cue?,
    settings: AppSettings,
    query: String,
    onSeekWord: (Cue, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var sort by remember { mutableStateOf(WordIndexSort.CHRONOLOGICAL) }
    val cleanQuery = remember(query) { query.trim() }
    val allEntries = remember(cues, settings.showOriginal, settings.showTranslation, sort, cleanQuery.isNotEmpty()) {
        SubtitleWordIndex.buildWordIndex(
            cues = cues,
            showOriginal = settings.showOriginal,
            showTranslation = settings.showTranslation,
            sort = sort,
            includeStopWords = cleanQuery.isNotEmpty(),
        )
    }
    val visibleEntries = remember(allEntries, cleanQuery) {
        SubtitleWordIndex.filterWordIndex(allEntries, cleanQuery)
    }

    var selectedNorm by remember { mutableStateOf<String?>(null) }
    var selectedOccIndex by remember { mutableIntStateOf(0) }
    val selectedEntry = remember(visibleEntries, selectedNorm) {
        selectedNorm?.let { norm -> visibleEntries.firstOrNull { it.normalized == norm } }
    }

    val chunks = remember(visibleEntries) { visibleEntries.chunked(24) }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "共 ${visibleEntries.size} 个词 · 点击直接跳转",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            WordIndexSort.entries.forEach { s ->
                FilterChip(
                    selected = sort == s,
                    onClick = { sort = s },
                    label = { Text(s.label, fontSize = 12.sp) },
                )
            }
        }

        // 已选中词条的多次出现位置面板（方便查看上下文并逐处跳转）
        selectedEntry?.let { entry ->
            SelectedWordOccurrencesCard(
                entry = entry,
                activeOccIndex = selectedOccIndex.coerceIn(0, (entry.occurrences.size - 1).coerceAtLeast(0)),
                currentCueId = current?.id,
                onSelectOccurrence = { idx ->
                    selectedOccIndex = idx
                    entry.occurrences.getOrNull(idx)?.let { onSeekWord(it.cue, entry.word) }
                },
                onClose = { selectedNorm = null },
            )
        }

        if (visibleEntries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (cleanQuery.isNotEmpty()) "词表中没有匹配「$cleanQuery」的词语" else "暂无可提取的字幕词语",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
            return
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(chunks, key = { it.first().normalized }) { rowWords ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    for (entry in rowWords) {
                        val isSelected = entry.normalized == selectedNorm
                        val isCurrentPlaying = current != null && entry.occurrences.any { it.cue.id == current.id }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = when {
                                isSelected -> Orange
                                isCurrentPlaying -> Orange.copy(alpha = 0.16f)
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(
                                width = if (isSelected || isCurrentPlaying) 1.dp else 0.5.dp,
                                color = if (isSelected || isCurrentPlaying) Orange.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    val nextIdx = if (selectedNorm == entry.normalized) {
                                        SubtitleWordIndex.nextOccurrenceIndex(entry, selectedOccIndex)
                                    } else {
                                        0
                                    }
                                    selectedNorm = entry.normalized
                                    selectedOccIndex = nextIdx
                                    entry.occurrences.getOrNull(nextIdx)?.let { onSeekWord(it.cue, entry.word) }
                                },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    entry.word,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isSelected || isCurrentPlaying) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> Color.White
                                        isCurrentPlaying -> Orange
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                if (entry.count > 1) {
                                    Text(
                                        "×${entry.count}",
                                        fontSize = 11.sp,
                                        color = if (isSelected) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun SelectedWordOccurrencesCard(
    entry: SubtitleWordEntry,
    activeOccIndex: Int,
    currentCueId: Int?,
    onSelectOccurrence: (Int) -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, Orange.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "「${entry.word}」",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Orange,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "共 ${entry.count} 处 · 当前第 ${activeOccIndex + 1} 处",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(AppIcons.Close, "收起", modifier = Modifier.size(16.dp))
                }
            }

            if (entry.count > 1) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    entry.occurrences.forEachIndexed { idx, occ ->
                        val active = idx == activeOccIndex || occ.cue.id == currentCueId
                        Text(
                            formatSubtitleClock(occ.cue.startMs),
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) Orange else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { onSelectOccurrence(idx) }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Column(
                Modifier.fillMaxWidth().heightIn(max = 140.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val displaySlice = remember(entry, activeOccIndex) {
                    val start = (activeOccIndex - 1).coerceAtLeast(0)
                    val end = (start + 3).coerceAtMost(entry.occurrences.size)
                    start until end
                }
                for (idx in displaySlice) {
                    val occ = entry.occurrences[idx]
                    val isSelected = idx == activeOccIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) Orange.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable { onSelectOccurrence(idx) }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            formatSubtitleClock(occ.cue.startMs),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isSelected) Orange else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = buildHighlightedSnippet(occ.lineText, occ.matchStart, occ.matchEnd, MaterialTheme.colorScheme.onSurface),
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(AppIcons.PlayArrow, "跳转", tint = Orange, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

private fun buildHighlightedSnippet(
    line: String,
    matchStart: Int,
    matchEnd: Int,
    baseColor: Color,
): AnnotatedString = buildAnnotatedString {
    val clean = line.replace('\n', ' ')
    val s = matchStart.coerceIn(0, clean.length)
    val e = matchEnd.coerceIn(s, clean.length)
    pushStyle(SpanStyle(color = baseColor))
    append(clean.substring(0, s))
    pop()
    pushStyle(SpanStyle(color = Orange, fontWeight = FontWeight.Bold))
    append(clean.substring(s, e))
    pop()
    pushStyle(SpanStyle(color = baseColor))
    append(clean.substring(e))
    pop()
}

internal fun formatSubtitleClock(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return if (total >= 3600L) "%d:%02d:%02d".format(total / 3600L, total / 60L % 60L, total % 60L)
    else "%02d:%02d".format(total / 60L, total % 60L)
}
