package com.voxmusic.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.voxmusic.app.meta.DiscoverItem
import com.voxmusic.app.music.RecognizedSong
import com.voxmusic.app.music.SongListenPhase
import com.voxmusic.app.music.SongRecognitionHistoryStore
import com.voxmusic.app.music.SongRecognitionOutcome
import com.voxmusic.app.music.SongRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.sin

private sealed interface RecognitionUiState {
    data object NeedsPermission : RecognitionUiState
    data object Idle : RecognitionUiState
    data class Listening(
        val elapsedMs: Long = 0L,
        val amplitude: Float = 0f,
        val phase: SongListenPhase = SongListenPhase.LISTENING,
    ) : RecognitionUiState
    data class Matched(val song: RecognizedSong) : RecognitionUiState
    data class Failed(val message: String, val isError: Boolean = false) : RecognitionUiState
}

/**
 * 听音识歌底部面板：
 * - 自动申请麦克风权限并立刻进入聆听态（自动暂停当前播放避免扬声器干扰）
 * - 实时声波脉冲 + 音量动态响应，3.5s 起渐进比对声纹，命中即停
 * - 展示高清封面、歌名、歌手、专辑、发行年份与歌词片段，支持一键开播、查看歌曲详情与识曲历史管理
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongRecognitionSheet(
    onDismiss: () -> Unit,
    onPauseActivePlayback: () -> Unit,
    onPlayRecognized: (DiscoverItem) -> Unit,
    onOpenDetail: (DiscoverItem) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accent = LocalPlayerAccentColor.current
    val dark = isAppDarkTheme()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }
    var uiState by remember {
        mutableStateOf<RecognitionUiState>(if (hasMicPermission) RecognitionUiState.Idle else RecognitionUiState.NeedsPermission)
    }
    var history by remember { mutableStateOf(SongRecognitionHistoryStore.list(context)) }
    var listenJob by remember { mutableStateOf<Job?>(null) }

    fun stopListening(toIdle: Boolean = true) {
        listenJob?.cancel()
        listenJob = null
        if (toIdle && uiState is RecognitionUiState.Listening) {
            uiState = RecognitionUiState.Idle
        }
    }

    fun startListening() {
        if (!hasMicPermission) {
            uiState = RecognitionUiState.NeedsPermission
            return
        }
        listenJob?.cancel()
        onPauseActivePlayback()
        uiState = RecognitionUiState.Listening()
        listenJob = scope.launch {
            val outcome = try {
                SongRecognizer.recognizeFromMicrophone { elapsedMs, amplitude, phase ->
                    uiState = RecognitionUiState.Listening(elapsedMs, amplitude, phase)
                }
            } catch (_: CancellationException) {
                return@launch
            }
            listenJob = null
            when (outcome) {
                is SongRecognitionOutcome.Matched -> {
                    history = SongRecognitionHistoryStore.record(context, outcome.song)
                    uiState = RecognitionUiState.Matched(outcome.song)
                }
                is SongRecognitionOutcome.NoMatch -> {
                    uiState = RecognitionUiState.Failed(outcome.message, isError = false)
                }
                is SongRecognitionOutcome.Error -> {
                    uiState = RecognitionUiState.Failed(outcome.message, isError = true)
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            permissionDeniedOnce = false
            startListening()
        } else {
            permissionDeniedOnce = true
            uiState = RecognitionUiState.NeedsPermission
        }
    }

    // 打开面板时：已有权限立即开始聆听，未授权立即发起权限申请
    LaunchedEffect(Unit) {
        if (hasMicPermission) {
            startListening()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            listenJob?.cancel()
            listenJob = null
        }
    }

    AppSheet(
        onDismissRequest = {
            stopListening(toIdle = false)
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶部标题栏
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "听音识歌",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "聆听周围正在播放的旋律，快速识别歌名与专辑",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = {
                        stopListening(toIdle = false)
                        onDismiss()
                    },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        AppIcons.Close,
                        contentDescription = "关闭",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = uiState,
                transitionSpec = {
                    (fadeIn(tween(240)) + scaleIn(tween(240), initialScale = 0.96f)) togetherWith fadeOut(tween(180))
                },
                contentKey = { state ->
                    when (state) {
                        is RecognitionUiState.Listening -> "listening"
                        is RecognitionUiState.Matched -> "matched:${state.song.key}"
                        is RecognitionUiState.NeedsPermission -> "perm"
                        is RecognitionUiState.Idle -> "idle"
                        is RecognitionUiState.Failed -> "failed"
                    }
                },
                label = "songRecBody",
            ) { state ->
                when (state) {
                    is RecognitionUiState.Matched -> {
                        MatchedSongCard(
                            song = state.song,
                            accent = accent,
                            dark = dark,
                            onPlay = {
                                stopListening(toIdle = false)
                                onDismiss()
                                onPlayRecognized(state.song.toDiscoverItem())
                            },
                            onDetail = {
                                stopListening(toIdle = false)
                                onDismiss()
                                onOpenDetail(state.song.toDiscoverItem())
                            },
                            onListenAgain = { startListening() },
                        )
                    }

                    else -> {
                        val listening = state as? RecognitionUiState.Listening
                        val isListening = listening != null
                        val amp = listening?.amplitude ?: 0f
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AcousticSonarOrb(
                                isListening = isListening,
                                amplitude = amp,
                                accent = accent,
                                onClick = {
                                    when (state) {
                                        is RecognitionUiState.NeedsPermission ->
                                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        is RecognitionUiState.Listening -> stopListening(toIdle = true)
                                        else -> startListening()
                                    }
                                },
                            )

                            Spacer(Modifier.height(14.dp))

                            when (state) {
                                is RecognitionUiState.NeedsPermission -> {
                                    Text(
                                        text = "需要麦克风权限才能聆听周围歌曲",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                                            shape = RoundedCornerShape(50),
                                        ) {
                                            Icon(AppIcons.Mic, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("授予麦克风权限", fontSize = 13.sp)
                                        }
                                        if (permissionDeniedOnce) {
                                            OutlinedButton(
                                                onClick = {
                                                    runCatching {
                                                        val intent = Intent(
                                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                            Uri.fromParts("package", context.packageName, null),
                                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        context.startActivity(intent)
                                                    }
                                                },
                                                shape = RoundedCornerShape(50),
                                            ) {
                                                Text("系统设置", fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }

                                is RecognitionUiState.Listening -> {
                                    val secText = "%.1fs".format(state.elapsedMs / 1000f)
                                    val statusText = when (state.phase) {
                                        SongListenPhase.MATCHING -> "正在比对声纹… ($secText)"
                                        SongListenPhase.LOW_VOLUME -> "声音较小，请尽量靠近扬声器… ($secText)"
                                        SongListenPhase.LISTENING -> "正在聆听周围音乐… ($secText)"
                                    }
                                    Text(
                                        text = statusText,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "点击声波图标可停止 · 识别到结果后自动展示",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                is RecognitionUiState.Idle -> {
                                    Text(
                                        text = "点击上方图标开始听音识歌",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "将手机靠近正在外放音乐的音箱或设备即可识别",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                is RecognitionUiState.Failed -> {
                                    Text(
                                        text = state.message,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = { startListening() },
                                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                                        shape = RoundedCornerShape(50),
                                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                                    ) {
                                        Icon(AppIcons.Refresh, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("再试一次", fontSize = 13.5.sp)
                                    }
                                }

                                is RecognitionUiState.Matched -> {}
                            }
                        }
                    }
                }
            }

            // 识曲历史列表
            if (history.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        AppIcons.History,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "识曲历史",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            SongRecognitionHistoryStore.clear(context)
                            history = emptyList()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("清空", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    history.take(10).forEach { song ->
                        RecognizedHistoryRow(
                            song = song,
                            accent = accent,
                            onPlay = {
                                stopListening(toIdle = false)
                                onDismiss()
                                onPlayRecognized(song.toDiscoverItem())
                            },
                            onDetail = {
                                stopListening(toIdle = false)
                                onDismiss()
                                onOpenDetail(song.toDiscoverItem())
                            },
                            onRemove = {
                                history = SongRecognitionHistoryStore.remove(context, song.key)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AcousticSonarOrb(
    isListening: Boolean,
    amplitude: Float,
    accent: Color,
    onClick: () -> Unit,
) {
    val smoothAmp by animateFloatAsState(
        targetValue = if (isListening) amplitude.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(110),
        label = "recAmp",
    )
    val inf = rememberInfiniteTransition(label = "sonar")
    val wave1 by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2100, easing = LinearEasing), RepeatMode.Restart),
        label = "w1",
    )
    val wave2 by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2100, delayMillis = 700, easing = LinearEasing), RepeatMode.Restart),
        label = "w2",
    )
    val wave3 by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2100, delayMillis = 1400, easing = LinearEasing), RepeatMode.Restart),
        label = "w3",
    )
    val barPhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "bars",
    )
    val breath by inf.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breath",
    )

    Box(
        Modifier.size(164.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(164.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseR = size.minDimension * 0.27f
            val maxR = size.minDimension * 0.49f
            if (isListening) {
                val boost = 1f + smoothAmp * 0.18f
                for (p in floatArrayOf(wave1, wave2, wave3)) {
                    val r = (baseR + (maxR - baseR) * p) * boost
                    val alpha = ((1f - p) * (0.42f + smoothAmp * 0.35f)).coerceIn(0f, 0.78f)
                    drawCircle(
                        color = accent.copy(alpha = alpha),
                        radius = r.coerceAtMost(maxR),
                        center = center,
                        style = Stroke(width = (2.6f - p * 1.4f).dp.toPx()),
                    )
                }
                // 随音量实时鼓动的光晕
                drawCircle(
                    color = accent.copy(alpha = 0.14f + smoothAmp * 0.22f),
                    radius = baseR * (1.12f + smoothAmp * 0.28f),
                    center = center,
                )
            } else {
                drawCircle(
                    color = accent.copy(alpha = 0.12f),
                    radius = baseR * 1.24f,
                    center = center,
                )
            }
        }

        val orbScale = if (isListening) (breath + smoothAmp * 0.08f) else 1f
        val orbSize = (86.dp * orbScale).coerceIn(82.dp, 98.dp)
        Box(
            Modifier
                .size(orbSize)
                .shadow(if (isListening) 14.dp else 8.dp, CircleShape, ambientColor = accent, spotColor = accent)
                .tvFocusRing(CircleShape, color = accent)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            accent,
                            accent.copy(alpha = 0.82f),
                        ),
                    ),
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (isListening) {
                // 5 根随实时麦克风电平跳动的声波条
                Canvas(Modifier.size(40.dp)) {
                    val count = 5
                    val barW = size.width / (count * 2f - 1f)
                    val maxH = size.height * 0.88f
                    val minH = size.height * 0.22f
                    val profile = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                    for (i in 0 until count) {
                        val osc = 0.5f + 0.5f * sin(barPhase + i * 1.15f)
                        val level = (0.28f + smoothAmp * 0.72f) * profile[i] * (0.55f + 0.45f * osc)
                        val h = (minH + (maxH - minH) * level).coerceIn(minH, maxH)
                        val x = i * barW * 2f
                        val y = (size.height - h) / 2f
                        drawRoundRect(
                            color = Color.White,
                            topLeft = Offset(x, y),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }
            } else {
                Icon(
                    AppIcons.GraphicEq,
                    contentDescription = "听音识歌",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp),
                )
            }
        }
    }
}

@Composable
private fun MatchedSongCard(
    song: RecognizedSong,
    accent: Color,
    dark: Boolean,
    onPlay: () -> Unit,
    onDetail: () -> Unit,
    onListenAgain: () -> Unit,
) {
    val cardBg = if (dark) Color(0x1EFFFFFF) else Color(0x0D000000)
    val borderColor = if (dark) Color(0x28FFFFFF) else Color(0x18000000)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(cardBg)
            .border(1.dp, borderColor, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NetImage(
                url = song.coverUrl,
                modifier = Modifier
                    .size(84.dp)
                    .shadow(8.dp, RoundedCornerShape(14.dp))
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop,
                maxSize = 360,
                fallback = AppIcons.MusicNote,
            )
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "识别成功",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                    if (song.genre.isNotBlank()) {
                        Text(
                            text = song.genre,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = song.title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = song.subtitleLine()
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!song.lyricSnippet.isNullOrBlank()) {
            Text(
                text = song.lyricSnippet,
                fontSize = 12.sp,
                fontStyle = FontStyle.Italic,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (dark) Color(0x14FFFFFF) else Color(0x0A000000))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPlay,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(AppIcons.PlayArrow, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("立即播放", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            OutlinedButton(
                onClick = onDetail,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text("详情", fontSize = 13.sp, maxLines = 1)
            }
            IconButton(
                onClick = onListenAgain,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (dark) Color(0x1CFFFFFF) else Color(0x10000000)),
            ) {
                Icon(
                    AppIcons.Refresh,
                    contentDescription = "继续识曲",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun RecognizedHistoryRow(
    song: RecognizedSong,
    accent: Color,
    onPlay: () -> Unit,
    onDetail: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NetImage(
            url = song.coverUrl,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(9.dp)),
            contentScale = ContentScale.Crop,
            maxSize = 180,
            fallback = AppIcons.MusicNote,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = song.subtitleLine()
            if (sub.isNotBlank()) {
                Text(
                    text = sub,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onPlay, modifier = Modifier.size(32.dp)) {
            Icon(AppIcons.PlayArrow, contentDescription = "播放", tint = accent, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onDetail, modifier = Modifier.size(32.dp)) {
            Icon(
                AppIcons.Info,
                contentDescription = "详情",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
            Icon(
                AppIcons.Close,
                contentDescription = "删除记录",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
