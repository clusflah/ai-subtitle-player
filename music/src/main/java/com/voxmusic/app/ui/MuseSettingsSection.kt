package com.voxmusic.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.voxmusic.app.muse.MuseConfig
import com.voxmusic.app.muse.MuseScheduleEngine
import com.voxmusic.app.muse.MuseStore
import com.voxmusic.app.muse.MuseSync
import com.voxmusic.app.muse.MuseSyncCodec
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 → Meta Muse 接入：
 * 参照日迹 MuseSection 设计，配置 Cloudflare Workers + D1 桥接服务地址与访问密钥，
 * 支持测试连接、立即双向同步、全量推送、后台定时播歌权限检查，
 * 以及一键复制发给 Meta Muse 的 Custom Connector 绑定指令与每日定时荐歌指令。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun MuseSettingsSection(
    onOpenMuseHub: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncVer by MuseSync.version
    val syncing by MuseSync.syncing
    val recommendations by MuseStore.recommendationsFlow.collectAsStateWithLifecycle()
    val schedules by MuseStore.schedulesFlow.collectAsStateWithLifecycle()

    var url by remember { mutableStateOf(MuseConfig.url(ctx)) }
    var token by remember { mutableStateOf(MuseConfig.token(ctx)) }
    var autoSync by remember { mutableStateOf(MuseConfig.autoSync(ctx)) }
    var showToken by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var confirmFullPush by remember { mutableStateOf(false) }

    val lastAt = remember(syncVer) { MuseConfig.lastAt(ctx) }
    val lastErr = remember(syncVer) { MuseConfig.lastError(ctx) }
    val lastSummary = remember(syncVer) { MuseConfig.lastSummary(ctx) }
    val nextTrigger = remember(syncVer, schedules) { MuseScheduleEngine.nextUpcomingTrigger(ctx) }
    val exactAlarmOk = remember(syncVer) { MuseScheduleEngine.canScheduleExactAlarms(ctx) }
    val ignoringBattery = remember(syncVer) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            }.getOrDefault(false)
        } else true
    }

    fun toast(msg: String) {
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    fun saveSettings() {
        val oldUrl = MuseConfig.url(ctx)
        val cleanUrl = MuseSyncCodec.normalizeBaseUrl(url)
        url = cleanUrl
        MuseConfig.setUrl(ctx, cleanUrl)
        MuseConfig.setToken(ctx, token)
        MuseConfig.setAutoSync(ctx, autoSync)
        if (oldUrl.isNotBlank() && oldUrl != cleanUrl) {
            MuseSync.clearBaseline(ctx)
        }
        MuseSync.schedule(ctx)
        MuseSync.version.intValue++
    }

    fun copyText(label: String, content: String, feedback: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, content))
        toast(feedback)
    }

    SurfaceCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Meta Muse 接入（荐歌与定时播歌）",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Orange,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenMuseHub) {
                    Text(
                        "推荐(${recommendations.size}) · 定时(${schedules.count { it.enabled }}) ›",
                        fontSize = 12.sp,
                        color = Orange,
                    )
                }
            }

            Text(
                "通过你自己的 Cloudflare Workers + D1 桥接服务（项目 muse-bridge/ 目录），把 VoxMusic 接入 Meta Muse：" +
                    "Muse 可读取你的红心与听歌品味为你推荐歌曲、下发立即播放指令，并安排定时播歌任务；" +
                    "手机到点后通过系统精确闹钟自动在后台拉起播放器放歌（不上传任何流媒体 Cookie/账号密钥）。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Worker 服务地址") },
                placeholder = { Text("https://voxmusic-muse-bridge.xxx.workers.dev") },
                colors = appFieldColors(),
            )

            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim() },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                label = { Text("访问密钥（Bearer Token）") },
                placeholder = { Text("与 Cloudflare BRIDGE_TOKEN 一致") },
                colors = appFieldColors(),
                trailingIcon = {
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(if (showToken) "隐藏" else "显示", fontSize = 12.sp)
                    }
                },
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                TextButton(onClick = {
                    token = MuseConfig.generateToken()
                    showToken = true
                }) { Text("随机生成密钥", fontSize = 12.5.sp) }

                if (token.isNotBlank()) {
                    TextButton(onClick = {
                        copyText(
                            "Muse 访问密钥",
                            token,
                            "已复制密钥，可粘贴到 Cloudflare BRIDGE_TOKEN 与 Meta Muse 凭据框",
                        )
                    }) { Text("复制密钥", fontSize = 12.5.sp) }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("自动双向同步与后台定时拉起", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "前台与播放时每 25 秒拉取播控与推荐，后台每 15 分钟自动同步并排好系统精确闹钟",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoSync,
                    onCheckedChange = { on ->
                        autoSync = on
                        saveSettings()
                    },
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                OutlinedButton(
                    enabled = !testing && !syncing,
                    onClick = {
                        saveSettings()
                        testing = true
                        scope.launch {
                            val res = MuseSync.testConnection(url, token)
                            testing = false
                            res.fold(
                                onSuccess = { info ->
                                    toast("连接正常：云端有 ${info.recommendations} 组推荐 · ${info.schedules} 条定时（序号 ${info.latestSeq}）")
                                },
                                onFailure = { e ->
                                    toast(e.message ?: "连接失败")
                                },
                            )
                        }
                    },
                ) { Text(if (testing) "连接中…" else "保存并测试连接", fontSize = 12.5.sp) }

                OutlinedButton(
                    enabled = !testing && !syncing,
                    onClick = {
                        saveSettings()
                        scope.launch {
                            val err = MuseSync.syncNow(ctx, forceFullReplace = false)
                            if (err != null) toast(err)
                            else toast("双向同步完成：" + MuseConfig.lastSummary(ctx))
                        }
                    },
                ) { Text(if (syncing) "同步中…" else "立即双向同步", fontSize = 12.5.sp) }
            }

            TextButton(
                enabled = !testing && !syncing && url.isNotBlank() && token.isNotBlank(),
                onClick = {
                    saveSettings()
                    confirmFullPush = true
                },
            ) { Text("以本机数据全量覆盖云端并上传品味画像", fontSize = 12.5.sp) }

            val statusText = when {
                lastErr.isNotBlank() -> "⚠️ $lastErr"
                lastAt > 0 -> "上次同步：" +
                    SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(lastAt)) +
                    (if (lastSummary.isNotBlank()) "（$lastSummary）" else "")
                else -> "尚未同步过。部署 muse-bridge 后填好地址与密钥，点「立即双向同步」即可。密钥经 Android Keystore 加密保存。"
            }
            Text(
                statusText,
                fontSize = 12.sp,
                color = if (lastErr.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 后台准时拉起检查与下一次定时预告
            CardDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .clickable(onClick = onOpenMuseHub)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.AccessTime, null, tint = Orange, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    val triggerText = if (nextTrigger != null) {
                        val fmt = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(nextTrigger.atMs))
                        "下次定时播歌：$fmt · ${nextTrigger.label}"
                    } else {
                        "暂无已启用的定时播歌任务"
                    }
                    Text(triggerText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        buildString {
                            append(if (exactAlarmOk) "精确闹钟已就绪" else "需允许精确闹钟权限")
                            append(" · ")
                            append(if (ignoringBattery) "已豁免电池优化" else "建议允许后台无限制运行")
                        },
                        fontSize = 11.5.sp,
                        color = if (exactAlarmOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
                Icon(AppIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }

            if (!exactAlarmOk || !ignoringBattery) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    if (!exactAlarmOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        TextButton(onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                        .setData(Uri.parse("package:${ctx.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }) { Text("开启精确闹钟权限", fontSize = 12.sp, color = Orange) }
                    }
                    if (!ignoringBattery && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        TextButton(onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                        .setData(Uri.parse("package:${ctx.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        }) { Text("允许后台省电豁免", fontSize = 12.sp, color = Orange) }
                    }
                }
            }

            // Meta Muse 一键绑定与定时荐歌指令
            CardDivider()
            Text("在 Meta Muse 里接入", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "MCP 地址：" + MuseSyncCodec.mcpEndpointUrl(url) + "\n" +
                    "复制下方连接指令发给 Meta Muse，当 Muse 弹出安全凭据框（Secure Credentials）时粘贴上面的访问密钥即可绑定。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                OutlinedButton(onClick = {
                    saveSettings()
                    copyText(
                        "Meta Muse 连接指令",
                        MuseSyncCodec.museConnectorPrompt(url),
                        "已复制连接指令，请打开 Meta Muse 粘贴发送",
                    )
                }) { Text("复制 Muse 连接指令", fontSize = 12.5.sp) }

                OutlinedButton(onClick = {
                    copyText(
                        "Meta Muse 定时荐歌指令",
                        MuseSyncCodec.museAutoRecommendPrompt(),
                        "已复制每日定时荐歌与定时播歌任务指令，请发给 Meta Muse",
                    )
                }) { Text("复制每日定时荐歌指令", fontSize = 12.5.sp) }
            }
        }
    }

    if (confirmFullPush) {
        AlertDialog(
            onDismissRequest = { confirmFullPush = false },
            title = { Text("全量覆盖云端数据") },
            text = {
                Text("这会用当前手机里的 Muse 推荐、定时播歌任务和最新听歌品味画像替换云端 D1 数据。确定继续吗？")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmFullPush = false
                    scope.launch {
                        val err = MuseSync.syncNow(ctx, forceFullReplace = true)
                        toast(err ?: ("已完成：" + MuseConfig.lastSummary(ctx)))
                    }
                }) { Text("确定覆盖") }
            },
            dismissButton = {
                TextButton(onClick = { confirmFullPush = false }) { Text("取消") }
            },
        )
    }
}
