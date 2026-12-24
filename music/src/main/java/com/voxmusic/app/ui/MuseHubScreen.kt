package com.voxmusic.app.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.voxmusic.app.MusicViewModel
import com.voxmusic.app.media.LIKED_PLAYLIST
import com.voxmusic.app.muse.MuseConfig
import com.voxmusic.app.muse.MusePlaybackLauncher
import com.voxmusic.app.muse.MuseRecommendation
import com.voxmusic.app.muse.MuseSchedule
import com.voxmusic.app.muse.MuseScheduleEngine
import com.voxmusic.app.muse.MuseStore
import com.voxmusic.app.muse.MuseSync
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Meta Muse 音乐中心：
 * - 「Muse 推荐」：展示 Muse 结合听歌品味推送的推荐歌单卡片，支持一键播放、点单曲起播、存为本地歌单或一键设为定时播歌；
 * - 「定时播歌」：管理 Muse 或本机创建的定时播歌任务（后台精确闹钟拉起播放器），支持开关、试播、新建与删除。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MuseHubScreen(
    vm: MusicViewModel,
    initialTab: Int = 0, // 0 = 推荐, 1 = 定时播歌
    onBack: () -> Unit,
    onJumpToPlayer: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recommendations by MuseStore.recommendationsFlow.collectAsStateWithLifecycle()
    val schedules by MuseStore.schedulesFlow.collectAsStateWithLifecycle()
    val uiState by vm.state.collectAsStateWithLifecycle()
    val syncing by MuseSync.syncing
    val configured = remember(MuseSync.version.intValue) { MuseConfig.configured(ctx) }

    var activeTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var creatingScheduleForRec by remember { mutableStateOf<MuseRecommendation?>(null) }
    var showCreateSchedule by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        MuseStore.ensureInit(ctx)
        if (MuseConfig.configured(ctx)) {
            MuseSync.onForeground(ctx)
        }
    }

    fun triggerBgSync() {
        if (MuseConfig.configured(ctx)) {
            scope.launch { MuseSync.syncNow(ctx, forceFullReplace = false) }
        }
    }

    DetailScaffold(
        title = "Muse 音乐中心",
        onBack = onBack,
        actions = {
            if (configured) {
                IconButton(
                    enabled = !syncing,
                    onClick = {
                        scope.launch {
                            val err = MuseSync.syncNow(ctx, forceFullReplace = false)
                            Toast.makeText(
                                ctx,
                                err ?: ("同步完成：" + MuseConfig.lastSummary(ctx)),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                ) {
                    if (syncing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Orange)
                    } else {
                        Icon(AppIcons.Refresh, "同步 Muse")
                    }
                }
            }
            IconButton(onClick = onOpenSettings) {
                Icon(AppIcons.Settings, "Muse 设置")
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            // 顶部切换胶囊
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    label = { Text("Muse 推荐 (${recommendations.size})", fontSize = 13.sp) },
                )
                FilterChip(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    label = { Text("定时播歌 (${schedules.count { it.enabled }})", fontSize = 13.sp) },
                )
                Spacer(Modifier.weight(1f))
                if (activeTab == 1) {
                    TextButton(onClick = {
                        creatingScheduleForRec = null
                        showCreateSchedule = true
                    }) {
                        Icon(AppIcons.Add, null, tint = Orange, modifier = Modifier.size(17.dp))
                        Text("新建定时", color = Orange, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (activeTab == 0) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (!configured) {
                        item(key = "muse_setup_banner") {
                            SurfaceCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("尚未接入 Meta Muse", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "在「设置 → Meta Muse 接入」填写你的 Cloudflare Workers 桥接地址和密钥后，就能让 Muse 根据你的听歌品味推荐歌曲、后台拉起播放和定时播歌。",
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Button(
                                        onClick = onOpenSettings,
                                        colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.White),
                                    ) { Text("去配置 Muse 接入") }
                                }
                            }
                        }
                    }

                    if (recommendations.isEmpty()) {
                        item(key = "muse_rec_empty") {
                            SurfaceCard(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.fillMaxWidth().padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(AppIcons.AutoAwesome, null, tint = Orange, modifier = Modifier.size(34.dp))
                                    Text("还没有 Muse 推荐歌单", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "在 Meta Muse 对话里说「根据我最近的听歌口味，帮我推荐 5 首适合今晚听的歌」，Muse 推送后会自动同步到这里。",
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        items(recommendations, key = { it.id }) { rec ->
                            MuseRecommendationCard(
                                rec = rec,
                                onPlayAll = {
                                    if (vm.playMuseRecommendation(rec, 0)) {
                                        onJumpToPlayer()
                                    } else {
                                        Toast.makeText(ctx, "推荐歌单为空", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onPlaySong = { idx ->
                                    if (vm.playMuseRecommendation(rec, idx)) {
                                        onJumpToPlayer()
                                    }
                                },
                                onSavePlaylist = {
                                    val saved = vm.saveMuseRecommendationAsPlaylist(rec)
                                    Toast.makeText(
                                        ctx,
                                        if (saved != null) "已保存歌单「${saved.name}」" else "保存失败",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                onSchedule = {
                                    creatingScheduleForRec = rec
                                    showCreateSchedule = true
                                },
                                onDelete = {
                                    MuseStore.deleteRecommendation(ctx, rec.id)
                                    triggerBgSync()
                                },
                            )
                        }
                    }
                }
            } else {
                val nextTrigger = remember(schedules) { MuseScheduleEngine.nextUpcomingTrigger(ctx) }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "schedule_header_status") {
                        SurfaceCard(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Orange.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(AppIcons.AccessTime, null, tint = Orange, modifier = Modifier.size(20.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (nextTrigger != null) {
                                            "下次后台拉起：" + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(nextTrigger.atMs))
                                        } else "当前没有待触发的定时播歌",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        nextTrigger?.label ?: "可在 Meta Muse 里说「明天 7:30 放轻快音乐」，或点右上角新建定时",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (schedules.isEmpty()) {
                        item(key = "schedule_empty") {
                            SurfaceCard(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.fillMaxWidth().padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(AppIcons.Timer, null, tint = Orange, modifier = Modifier.size(32.dp))
                                    Text("暂无定时播歌任务", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "到点后由系统精确闹钟唤醒 VoxMusic 后台服务自动开始播放音乐，支持设置睡眠自动停止与默认音量。",
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    OutlinedButton(onClick = {
                                        creatingScheduleForRec = null
                                        showCreateSchedule = true
                                    }) { Text("新建一个定时播歌") }
                                }
                            }
                        }
                    } else {
                        items(schedules, key = { it.id }) { sched ->
                            MuseScheduleCard(
                                schedule = sched,
                                onToggle = { on ->
                                    val updated = sched.copy(enabled = on, updatedAt = System.currentTimeMillis())
                                    MuseStore.upsertSchedule(ctx, updated)
                                    MuseScheduleEngine.reschedule(ctx)
                                    triggerBgSync()
                                },
                                onTestPlay = {
                                    val ok = MusePlaybackLauncher.launchSchedule(ctx, sched)
                                    if (ok) {
                                        Toast.makeText(ctx, "正在播放「${sched.label}」", Toast.LENGTH_SHORT).show()
                                        onJumpToPlayer()
                                    } else {
                                        Toast.makeText(ctx, "无法启动播放，请先登录音乐源或检查播放列表", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onDelete = {
                                    MuseStore.deleteSchedule(ctx, sched.id)
                                    MuseScheduleEngine.reschedule(ctx)
                                    triggerBgSync()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateSchedule) {
        CreateMuseScheduleDialog(
            initialRec = creatingScheduleForRec,
            recommendations = recommendations,
            playlistNames = uiState.playlists.map { it.name }.ifEmpty { listOf(LIKED_PLAYLIST) },
            onDismiss = {
                showCreateSchedule = false
                creatingScheduleForRec = null
            },
            onSave = { newSched ->
                showCreateSchedule = false
                creatingScheduleForRec = null
                MuseStore.upsertSchedule(ctx, newSched)
                MuseScheduleEngine.reschedule(ctx)
                triggerBgSync()
                activeTab = 1
                Toast.makeText(ctx, "已安排定时播歌：${newSched.time} ${newSched.label}", Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@Composable
private fun MuseRecommendationCard(
    rec: MuseRecommendation,
    onPlayAll: () -> Unit,
    onPlaySong: (Int) -> Unit,
    onSavePlaylist: () -> Unit,
    onSchedule: () -> Unit,
    onDelete: () -> Unit,
) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(rec.title, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (rec.mood.isNotBlank()) {
                            Text(
                                rec.mood,
                                fontSize = 10.5.sp,
                                color = Orange,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Orange.copy(alpha = 0.14f))
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        "${rec.songs.size} 首 · " +
                            SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(rec.updatedAt)),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(AppIcons.Delete, "删除推荐", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }

            if (rec.note.isNotBlank()) {
                Text(
                    rec.note,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rec.songs.forEachIndexed { idx, song ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onPlaySong(idx) }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            NetImage(
                                url = song.coverUrl,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                fallback = AppIcons.MusicNote,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(song.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "未知歌手" },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (song.reason.isNotBlank()) {
                                Text(
                                    "「${song.reason}」",
                                    fontSize = 11.5.sp,
                                    color = Orange.copy(alpha = 0.88f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Icon(AppIcons.PlayArrow, "播放", tint = Orange, modifier = Modifier.size(20.dp))
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPlayAll,
                    colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(AppIcons.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("一键播放", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onSchedule,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(AppIcons.AccessTime, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("定时放", fontSize = 12.sp)
                }
                TextButton(onClick = onSavePlaylist) {
                    Icon(AppIcons.PlaylistAdd, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("存歌单", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MuseScheduleCard(
    schedule: MuseSchedule,
    onToggle: (Boolean) -> Unit,
    onTestPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    schedule.time,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (schedule.enabled) Orange else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(schedule.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        schedule.repeatSummary(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = schedule.enabled, onCheckedChange = onToggle)
            }

            Text(
                schedule.sourceSummary(),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val extras = buildList {
                    schedule.sleepMinutes?.let { add("${it}分钟后停") }
                    schedule.volumePercent?.let { add("音量 ${it}%") }
                    if (schedule.shuffle) add("随机")
                }
                if (extras.isNotEmpty()) {
                    Text(
                        extras.joinToString(" · "),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                TextButton(onClick = onTestPlay) {
                    Icon(AppIcons.PlayArrow, null, tint = Orange, modifier = Modifier.size(16.dp))
                    Text("立即试播", color = Orange, fontSize = 12.sp)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(AppIcons.Delete, "删除定时", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateMuseScheduleDialog(
    initialRec: MuseRecommendation?,
    recommendations: List<MuseRecommendation>,
    playlistNames: List<String>,
    onDismiss: () -> Unit,
    onSave: (MuseSchedule) -> Unit,
) {
    var label by remember { mutableStateOf(initialRec?.title ?: "晨间音乐") }
    var time by remember { mutableStateOf("07:30") }
    var repeat by remember { mutableStateOf("daily") }
    var sourceType by remember {
        mutableStateOf(
            when {
                initialRec != null -> "recommendation"
                playlistNames.isNotEmpty() -> "playlist"
                else -> "resume"
            },
        )
    }
    var selectedRecId by remember { mutableStateOf(initialRec?.id ?: recommendations.firstOrNull()?.id.orEmpty()) }
    var selectedPlaylist by remember { mutableStateOf(playlistNames.firstOrNull() ?: LIKED_PLAYLIST) }
    var sleepMinutes by remember { mutableStateOf<Int?>(30) }
    var shuffle by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建定时播歌") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = time,
                    onValueChange = { time = it.trim(); errorText = null },
                    label = { Text("时间（24 小时制 HH:mm）") },
                    placeholder = { Text("07:30") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("重复频率", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("once" to "单次", "daily" to "每天", "workday" to "工作日", "restday" to "周末").forEach { (k, v) ->
                        FilterChip(selected = repeat == k, onClick = { repeat = k }, label = { Text(v, fontSize = 12.sp) })
                    }
                }
                Text("播放内容", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (recommendations.isNotEmpty()) {
                        FilterChip(
                            selected = sourceType == "recommendation",
                            onClick = { sourceType = "recommendation" },
                            label = { Text("Muse 推荐", fontSize = 12.sp) },
                        )
                    }
                    FilterChip(
                        selected = sourceType == "playlist",
                        onClick = { sourceType = "playlist" },
                        label = { Text("本地歌单", fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = sourceType == "resume",
                        onClick = { sourceType = "resume" },
                        label = { Text("续播上次", fontSize = 12.sp) },
                    )
                }
                if (sourceType == "recommendation" && recommendations.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        recommendations.take(4).forEach { r ->
                            FilterChip(
                                selected = selectedRecId == r.id,
                                onClick = { selectedRecId = r.id },
                                label = { Text(r.title, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                } else if (sourceType == "playlist") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        playlistNames.take(5).forEach { name ->
                            FilterChip(
                                selected = selectedPlaylist == name,
                                onClick = { selectedPlaylist = name },
                                label = { Text(name, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                Text("定时停止", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "不自动停", 15 to "15分钟", 30 to "30分钟", 60 to "60分钟").forEach { (mins, text) ->
                        FilterChip(selected = sleepMinutes == mins, onClick = { sleepMinutes = mins }, label = { Text(text, fontSize = 11.5.sp) })
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("随机播放", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(checked = shuffle, onCheckedChange = { shuffle = it })
                }
                errorText?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cleanTime = time.trim()
                if (!MuseSchedule.TIME_REGEX.matches(cleanTime)) {
                    errorText = "请按 24 小时制填写时间，例如 07:30 或 22:45"
                    return@TextButton
                }
                val rec = recommendations.firstOrNull { it.id == selectedRecId }
                val sched = MuseSchedule(
                    id = "sched_${UUID.randomUUID().toString().take(8)}",
                    label = label.trim().ifEmpty { "定时播歌" },
                    time = cleanTime,
                    repeat = repeat,
                    enabled = true,
                    sourceType = sourceType,
                    songs = if (sourceType == "recommendation") rec?.songs.orEmpty() else emptyList(),
                    recommendationId = if (sourceType == "recommendation") rec?.id.orEmpty() else "",
                    playlistName = if (sourceType == "playlist") selectedPlaylist else "",
                    sleepMinutes = sleepMinutes,
                    shuffle = shuffle,
                    updatedAt = System.currentTimeMillis(),
                )
                onSave(sched)
            }) { Text("保存", color = Orange, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 发现页顶部横向「Muse 为你推荐」快捷栏：Meta Muse 推送歌单后即刻展示，点卡片一键播放。 */
@Composable
internal fun MuseDiscoverRecommendationsSection(
    recommendations: List<MuseRecommendation>,
    onPlayRec: (MuseRecommendation) -> Unit,
    onOpenHub: () -> Unit,
) {
    val playerAccent = LocalPlayerAccentColor.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.AutoAwesome, null, tint = playerAccent, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                "Muse 为你推荐",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                "全部与定时 ›",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = playerAccent,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenHub)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(recommendations.take(8), key = { it.id }) { rec ->
                SurfaceCard(
                    Modifier
                        .width(216.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onPlayRec(rec) },
                ) {
                    Row(
                        Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            NetImage(
                                url = rec.songs.firstOrNull()?.coverUrl,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                                fallback = AppIcons.MusicNote,
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                rec.title,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                rec.songs.take(2).joinToString(" / ") { it.title }.ifBlank { "${rec.songs.size} 首推荐" },
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    if (rec.mood.isNotBlank()) append("${rec.mood} · ")
                                    append("${rec.songs.size} 首 · 点此播放")
                                },
                                fontSize = 10.5.sp,
                                color = playerAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
