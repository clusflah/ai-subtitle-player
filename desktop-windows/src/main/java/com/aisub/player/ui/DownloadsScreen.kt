package com.aisub.player.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aisub.player.MainViewModel
import com.aisub.player.media.DownloadSource
import com.aisub.player.media.DownloadStatus
import com.aisub.player.media.DownloadTask
import com.aisub.player.media.Downloads
import com.aisub.player.media.MediaEntry
import com.aisub.player.media.MediaLibrary
import com.aisub.player.media.formatSize
import com.aisub.player.remote.RemoteItem
import java.awt.Desktop
import java.io.File

private enum class DownloadFilter(val label: String) {
    ALL("全部"),
    ACTIVE("进行中"),
    COMPLETED("已完成"),
}

/**
 * Windows 桌面端下载管理页：查看进度/速度、暂停/继续、重试、打开/播放、定位文件夹、单个及批量删除。
 */
@Composable
fun DownloadsScreen(
    main: MainViewModel,
    onBack: () -> Unit,
    play: (List<MediaEntry>, Int) -> Unit,
    openImages: (List<RemoteItem>, Int) -> Unit,
    openManga: (MangaOpen) -> Unit,
    openLinkProgress: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Downloads.init(context) }

    val tasks by Downloads.tasks.collectAsStateWithLifecycle()
    val mainUi by main.state.collectAsStateWithLifecycle()
    val linkTask = mainUi.linkTask?.takeIf { !it.done }
    var newLinkDialog by remember { mutableStateOf(false) }
    val onNewLinkDownload: (() -> Unit)? = if (main.linkDownloader != null) ({ newLinkDialog = true }) else null

    var filter by remember { mutableStateOf(DownloadFilter.ALL) }
    var deletingTask by remember { mutableStateOf<DownloadTask?>(null) }
    var deleteLocalFile by remember { mutableStateOf(false) }
    var clearingCompleted by remember { mutableStateOf(false) }
    var clearCompletedFiles by remember { mutableStateOf(false) }
    var infoTask by remember { mutableStateOf<DownloadTask?>(null) }

    val activeTasks = remember(tasks) { tasks.filter { it.status != DownloadStatus.COMPLETED } }
    val completedTasks = remember(tasks) { tasks.filter { it.status == DownloadStatus.COMPLETED } }
    val runningTasks = remember(tasks) { tasks.filter { it.canPause } }
    val resumableTasks = remember(tasks) { tasks.filter { it.canResume && it.source == DownloadSource.REMOTE } }
    val totalSpeed = remember(tasks) { tasks.filter { it.status == DownloadStatus.DOWNLOADING }.sumOf { it.speedBytesPerSec } }

    val shown = remember(tasks, filter) {
        when (filter) {
            DownloadFilter.ALL -> tasks
            DownloadFilter.ACTIVE -> tasks.filter { it.status != DownloadStatus.COMPLETED }
            DownloadFilter.COMPLETED -> tasks.filter { it.status == DownloadStatus.COMPLETED }
        }
    }

    fun revealInExplorer(task: DownloadTask) {
        val file = task.localPath?.let { File(it) }
            ?: task.savedUri?.let { runCatching { Uri.parse(it).path?.let(::File) }.getOrNull() }
        if (file != null && file.exists()) {
            runCatching {
                ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
            }.onFailure {
                runCatching {
                    if (Desktop.isDesktopSupported() && file.parentFile?.exists() == true) {
                        Desktop.getDesktop().open(file.parentFile)
                    }
                }
            }
        } else {
            context.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        }
    }

    fun openCompleted(task: DownloadTask) {
        val uriStr = task.savedUri ?: task.localPath?.let { Uri.fromFile(File(it)).toString() }
        if (uriStr.isNullOrBlank() || !Downloads.fileExists(context, task)) {
            Toast.makeText(context, "本地文件不存在或已被移动", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse(uriStr)
        when {
            MediaEntry.isVideoName(task.name) || MediaEntry.isAudioName(task.name) -> {
                val entry = MediaLibrary.entryFor(context, uri).copy(
                    title = task.name,
                    isVideo = MediaEntry.isVideoName(task.name),
                    sizeBytes = task.totalBytes,
                )
                play(listOf(entry), 0)
            }
            MediaEntry.isImageName(task.name) -> {
                val img = RemoteItem(
                    name = task.name,
                    path = task.localPath ?: uriStr,
                    isDir = false,
                    size = task.totalBytes,
                    playUrl = uriStr,
                )
                openImages(listOf(img), 0)
            }
            com.aisub.player.manga.MangaArchive.isArchiveName(task.name) ||
                com.aisub.player.book.Ebooks.isTextName(task.name) -> {
                openManga(MangaOpen.Archive(task.name.substringBeforeLast('.').ifEmpty { task.name }, uriStr))
            }
            else -> {
                val file = task.localPath?.let { File(it) } ?: uri.path?.let { File(it) }
                runCatching {
                    if (file != null && file.exists() && Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(file)
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                }.onFailure {
                    Toast.makeText(context, "文件已保存：${task.localPath ?: uriStr}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun openSystemDownloadsFolder() {
        runCatching {
            context.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        }.onFailure {
            Toast.makeText(context, "文件保存在 Downloads/${Downloads.ROOT}", Toast.LENGTH_LONG).show()
        }
    }

    DetailScaffold(
        title = "下载管理",
        onBack = onBack,
        actions = {
            if (runningTasks.isNotEmpty()) {
                IconButton(onClick = { Downloads.pauseAll() }) {
                    Icon(AppIcons.Pause, "全部暂停")
                }
            } else if (resumableTasks.isNotEmpty()) {
                IconButton(onClick = { Downloads.resumeAll() }) {
                    Icon(AppIcons.PlayArrow, "全部继续")
                }
            }
            OverflowMenu(
                listOfNotNull(
                    MenuAction("全部暂停") { Downloads.pauseAll() }.takeIf { runningTasks.isNotEmpty() },
                    MenuAction("全部继续") { Downloads.resumeAll() }.takeIf { resumableTasks.isNotEmpty() },
                    MenuAction("清空已完成") {
                        clearCompletedFiles = false
                        clearingCompleted = true
                    }.takeIf { completedTasks.isNotEmpty() },
                    onNewLinkDownload?.let { MenuAction("从链接下载…", onClick = it) },
                    MenuAction("打开下载文件夹") { openSystemDownloadsFolder() },
                ),
            )
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PageGutter, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DownloadFilter.entries.forEach { tab ->
                    val count = when (tab) {
                        DownloadFilter.ALL -> tasks.size
                        DownloadFilter.ACTIVE -> activeTasks.size
                        DownloadFilter.COMPLETED -> completedTasks.size
                    }
                    FilterChip(
                        selected = filter == tab,
                        onClick = { filter = tab },
                        label = {
                            Text(if (count > 0) "${tab.label} $count" else tab.label)
                        },
                    )
                }
                Spacer(Modifier.weight(1f))
                if (totalSpeed > 0L) {
                    Text(
                        Downloads.formatSpeed(totalSpeed),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (shown.isEmpty() && linkTask == null) {
                val emptyMessage = when (filter) {
                    DownloadFilter.ALL -> "暂无下载任务\n在网盘、WebDAV 或文件详情页点击「下载」后，可在这里查看进度、暂停、继续或删除"
                    DownloadFilter.ACTIVE -> "没有进行中的下载任务"
                    DownloadFilter.COMPLETED -> "还没有已完成的下载"
                }
                EmptyState(
                    message = emptyMessage,
                    buttonText = if (filter == DownloadFilter.ALL && onNewLinkDownload != null) "从链接下载" else null,
                    icon = AppIcons.Download,
                    onButton = onNewLinkDownload ?: {},
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (linkTask != null && filter != DownloadFilter.COMPLETED) {
                        item(key = "active-link-task") {
                            ActiveLinkTaskCard(
                                title = linkTask.title ?: linkTask.url,
                                stageLabel = linkTask.progress.stage.label,
                                percent = linkTask.progress.percent,
                                error = linkTask.error,
                                onOpen = openLinkProgress,
                                onCancel = { main.cancelLink() },
                            )
                        }
                    }

                    items(shown, key = { it.id }) { task ->
                        DownloadTaskCard(
                            task = task,
                            onClick = {
                                when {
                                    task.canPlayOrOpen -> openCompleted(task)
                                    task.canPause -> Downloads.pause(task.id)
                                    task.canResume && task.source == DownloadSource.REMOTE -> Downloads.resume(task.id)
                                }
                            },
                            onPause = { Downloads.pause(task.id) },
                            onResume = { Downloads.resume(task.id) },
                            onOpen = { openCompleted(task) },
                            onReveal = { revealInExplorer(task) },
                            onInfo = { infoTask = task },
                            onDelete = {
                                deleteLocalFile = false
                                deletingTask = task
                            },
                        )
                    }
                }
            }
        }
    }

    deletingTask?.let { task ->
        val isCompleted = task.status == DownloadStatus.COMPLETED
        AppDialog(
            onDismissRequest = { deletingTask = null },
            title = { Text(if (isCompleted) "删除下载记录" else "删除下载任务") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (isCompleted) "确定移除「${task.name}」的下载记录？"
                        else "确定取消并删除「${task.name}」？未完成的临时数据将被清理。",
                    )
                    if (isCompleted && (!task.savedUri.isNullOrBlank() || !task.localPath.isNullOrBlank())) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { deleteLocalFile = !deleteLocalFile }
                                .padding(vertical = 4.dp),
                        ) {
                            Checkbox(checked = deleteLocalFile, onCheckedChange = { deleteLocalFile = it })
                            Spacer(Modifier.width(6.dp))
                            Text("同时删除本地文件", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val removeFile = isCompleted && deleteLocalFile
                        Downloads.delete(context, task.id, deleteFile = removeFile)
                        deletingTask = null
                        Toast.makeText(
                            context,
                            if (removeFile) "已删除记录和本地文件" else "已删除",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingTask = null }) { Text("取消") }
            },
        )
    }

    if (clearingCompleted) {
        AppDialog(
            onDismissRequest = { clearingCompleted = false },
            title = { Text("清空已完成（${completedTasks.size} 项）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("默认只清空下载列表中的记录，保留已保存到本地的文件。")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { clearCompletedFiles = !clearCompletedFiles }
                            .padding(vertical = 4.dp),
                    ) {
                        Checkbox(checked = clearCompletedFiles, onCheckedChange = { clearCompletedFiles = it })
                        Spacer(Modifier.width(6.dp))
                        Text("同时删除这些本地文件", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val removeFiles = clearCompletedFiles
                        Downloads.clearCompleted(context, deleteFiles = removeFiles)
                        clearingCompleted = false
                        Toast.makeText(
                            context,
                            if (removeFiles) "已清空记录并删除本地文件" else "已清空完成记录",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) { Text("确定", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { clearingCompleted = false }) { Text("取消") }
            },
        )
    }

    infoTask?.let { task ->
        AppDialog(
            onDismissRequest = { infoTask = null },
            title = { Text("下载详情") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("文件名：${task.name}", style = MaterialTheme.typography.bodyMedium)
                    Text("状态：${task.status.label}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (task.totalBytes > 0L) {
                        Text(
                            "大小：${formatSize(task.downloadedBytes)} / ${formatSize(task.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (task.downloadedBytes > 0L) {
                        Text(
                            "已下载：${formatSize(task.downloadedBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val location = when {
                        !task.localPath.isNullOrBlank() -> task.localPath
                        task.source == DownloadSource.LINK -> "Videos/${com.aisub.player.download.MovieSaver.FOLDER}"
                        task.relativeDir.isNotEmpty() -> "Downloads/${Downloads.ROOT}/${task.relativeDir}"
                        else -> "Downloads/${Downloads.ROOT}"
                    }
                    Text("保存位置：$location", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (task.sourceUrl.isNotBlank()) {
                        Text(
                            "来源：${task.sourceUrl}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!task.error.isNullOrBlank()) {
                        Text("错误信息：${task.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTask = null }) { Text("知道了") }
            },
        )
    }

    if (newLinkDialog) {
        TextInputDialog(
            title = "从链接下载",
            label = "视频网页链接（YouTube、B 站等）",
            confirm = "下载",
            onDismiss = { newLinkDialog = false },
            onConfirm = { text ->
                newLinkDialog = false
                val url = com.aisub.player.download.extractUrl(text)
                if (url != null) {
                    main.downloadLink(url)
                    openLinkProgress()
                } else {
                    Toast.makeText(context, "未识别到有效链接", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

@Composable
private fun ActiveLinkTaskCard(
    title: String,
    stageLabel: String,
    percent: Float?,
    error: String?,
    onOpen: () -> Unit,
    onCancel: () -> Unit,
) {
    SurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .tvFocusRing(MaterialTheme.shapes.large)
                .clickable(onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(AppIcons.Link, size = 38.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        error?.let { "链接下载失败：$it" }
                            ?: (stageLabel + (percent?.let { " ${(it * 100).toInt()}%" } ?: "…")),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(onClick = onCancel) { Text("取消") }
            }
            if (error == null) {
                if (percent != null) LinearProgressIndicator(progress = { percent.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit,
    onReveal: () -> Unit,
    onInfo: () -> Unit,
    onDelete: () -> Unit,
) {
    val icon = remember(task.name) {
        when {
            MediaEntry.isVideoName(task.name) -> AppIcons.Movie
            MediaEntry.isAudioName(task.name) -> AppIcons.MusicNote
            MediaEntry.isImageName(task.name) -> AppIcons.Image
            com.aisub.player.manga.MangaArchive.isArchiveName(task.name) -> AppIcons.MenuBook
            com.aisub.player.book.Ebooks.isTextName(task.name) -> AppIcons.Description
            else -> AppIcons.File
        }
    }

    val progress = task.progress
    val statusText = remember(task.status, task.downloadedBytes, task.totalBytes, task.speedBytesPerSec, task.error, task.relativeDir, task.source) {
        when (task.status) {
            DownloadStatus.QUEUED -> buildString {
                append("等待中")
                if (task.totalBytes > 0L) append(" · ${formatSize(task.totalBytes)}")
            }
            DownloadStatus.DOWNLOADING -> buildString {
                if (task.totalBytes > 0L) {
                    val pct = ((task.downloadedBytes * 100L) / task.totalBytes).coerceIn(0L, 100L)
                    append("${formatSize(task.downloadedBytes)} / ${formatSize(task.totalBytes)} ($pct%)")
                } else {
                    append("已下载 ${formatSize(task.downloadedBytes)}")
                }
                val speed = Downloads.formatSpeed(task.speedBytesPerSec)
                if (speed.isNotEmpty()) append(" · $speed")
            }
            DownloadStatus.PAUSED -> buildString {
                append("已暂停")
                if (task.totalBytes > 0L) {
                    val pct = ((task.downloadedBytes * 100L) / task.totalBytes).coerceIn(0L, 100L)
                    append(" · ${formatSize(task.downloadedBytes)} / ${formatSize(task.totalBytes)} ($pct%)")
                } else if (task.downloadedBytes > 0L) {
                    append(" · 已下载 ${formatSize(task.downloadedBytes)}")
                }
            }
            DownloadStatus.FAILED -> task.error ?: "下载失败"
            DownloadStatus.COMPLETED -> buildString {
                if (task.totalBytes > 0L) append(formatSize(task.totalBytes))
                else if (task.downloadedBytes > 0L) append(formatSize(task.downloadedBytes))
                else append("已完成")
                val tag = when {
                    task.source == DownloadSource.LINK -> "链接下载"
                    task.relativeDir.isNotEmpty() -> task.relativeDir
                    else -> "Downloads/${Downloads.ROOT}"
                }
                append(" · $tag")
            }
        }
    }

    SurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .tvFocusRing(MaterialTheme.shapes.large)
                .clickable(onClick = onClick)
                .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(icon, size = 40.dp, muted = task.status == DownloadStatus.PAUSED)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            task.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        when (task.status) {
                            DownloadStatus.COMPLETED -> StatusChip("已完成", StatusKind.OK)
                            DownloadStatus.FAILED -> StatusChip("失败", StatusKind.ERROR)
                            DownloadStatus.PAUSED -> StatusChip("已暂停", StatusKind.NEUTRAL)
                            else -> Unit
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (task.status) {
                            DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                            DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when {
                    task.canPause -> {
                        IconButton(onClick = onPause) {
                            Icon(AppIcons.Pause, "暂停", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    task.status == DownloadStatus.PAUSED && task.source == DownloadSource.REMOTE -> {
                        IconButton(onClick = onResume) {
                            Icon(AppIcons.PlayArrow, "继续下载", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    task.status == DownloadStatus.FAILED && task.source == DownloadSource.REMOTE -> {
                        IconButton(onClick = onResume) {
                            Icon(AppIcons.Refresh, "重试", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    task.canPlayOrOpen -> {
                        IconButton(onClick = onOpen) {
                            val openIcon = if (MediaEntry.isMediaName(task.name)) AppIcons.PlayArrow else AppIcons.OpenInNew
                            Icon(openIcon, "打开", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                OverflowMenu(
                    listOfNotNull(
                        MenuAction("暂停") { onPause() }.takeIf { task.canPause },
                        MenuAction("继续下载") { onResume() }.takeIf { task.status == DownloadStatus.PAUSED && task.source == DownloadSource.REMOTE },
                        MenuAction("重试") { onResume() }.takeIf { task.status == DownloadStatus.FAILED && task.source == DownloadSource.REMOTE },
                        MenuAction(if (MediaEntry.isMediaName(task.name)) "播放" else "打开") { onOpen() }.takeIf { task.canPlayOrOpen },
                        MenuAction("打开所在文件夹") { onReveal() }.takeIf { task.status == DownloadStatus.COMPLETED },
                        MenuAction("重新下载") { onResume() }.takeIf { task.status == DownloadStatus.COMPLETED && task.source == DownloadSource.REMOTE },
                        MenuAction("查看详情") { onInfo() },
                        MenuAction("删除") { onDelete() },
                    ),
                )
            }

            if (task.status != DownloadStatus.COMPLETED) {
                Spacer(Modifier.height(8.dp))
                val barModifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 10.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                when {
                    task.status == DownloadStatus.DOWNLOADING && progress == null -> {
                        LinearProgressIndicator(modifier = barModifier)
                    }
                    task.status == DownloadStatus.QUEUED && progress == null -> {
                        LinearProgressIndicator(progress = { 0f }, modifier = barModifier)
                    }
                    else -> {
                        LinearProgressIndicator(
                            progress = { (progress ?: 0f).coerceIn(0f, 1f) },
                            modifier = barModifier,
                            color = when (task.status) {
                                DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                                DownloadStatus.PAUSED -> MaterialTheme.colorScheme.outline
                                else -> MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                }
            }
        }
    }
}
