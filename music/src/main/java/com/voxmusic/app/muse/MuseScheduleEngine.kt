package com.voxmusic.app.muse

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.media3.common.util.UnstableApi
import com.voxmusic.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/**
 * 定时播歌精确闹钟引擎（参照日迹 AlarmStore / AlarmEngine）：
 * - 汇总所有启用的 [MuseSchedule]，始终为最近的一次触发在系统里排好精确闹钟（AlarmManager.setAlarmClock）；
 * - `setAlarmClock` 在 Android 12+ 具备后台启动 mediaPlayback 前台服务的系统豁免权限，
 *   同时能穿透 Doze 省电休眠，确保锁屏或划掉 App 后到点依然能在后台拉起播放器放歌。
 */
@UnstableApi
object MuseScheduleEngine {
    const val ACTION_FIRE = "com.voxmusic.app.MUSE_SCHEDULE_FIRE"
    private const val PREFS = "voxmusic_muse_alarm_triggers"
    private const val KEY_TRIGGERS = "triggers"
    private const val REQ_FIRE = 7311
    private const val REQ_SHOW = 7312
    private const val STALE_MS = 5 * 60 * 1000L

    data class UpcomingTrigger(
        val scheduleId: String,
        val label: String,
        val atMs: Long,
    )

    fun canScheduleExactAlarms(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(true)
    }

    /** 列出当前最近一次即将触发的定时播歌（供设置页与 Muse 中心展示） */
    fun nextUpcomingTrigger(ctx: Context, nowMs: Long = System.currentTimeMillis()): UpcomingTrigger? {
        val zone = ZoneId.systemDefault()
        return MuseStore.schedules(ctx)
            .mapNotNull { s ->
                val at = MuseSyncCodec.computeNextTriggerAtMs(s, nowMs, zone) ?: return@mapNotNull null
                UpcomingTrigger(s.id, s.label, at)
            }
            .minByOrNull { it.atMs }
    }

    /** 根据当前所有定时任务重算触发队列并向 AlarmManager 排定最近一次闹钟 */
    @Synchronized
    fun reschedule(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = ctx.applicationContext
        val zone = ZoneId.systemDefault()
        val schedules = MuseStore.schedules(app)

        // 对已经过期的一次性定时自动关闭（保留记录方便用户再次打开）
        var mutated = false
        val cleaned = schedules.map { s ->
            if (s.enabled && s.repeat == "once") {
                val next = MuseSyncCodec.computeNextTriggerAtMs(s, nowMs, zone)
                if (next == null) {
                    mutated = true
                    s.copy(enabled = false, updatedAt = nowMs)
                } else s
            } else s
        }
        if (mutated) {
            MuseStore.saveSchedules(app, cleaned)
        }

        val upcoming = cleaned.mapNotNull { s ->
            val at = MuseSyncCodec.computeNextTriggerAtMs(s, nowMs, zone) ?: return@mapNotNull null
            UpcomingTrigger(s.id, s.label, at)
        }.sortedBy { it.atMs }

        val arr = JSONArray()
        for (u in upcoming) {
            arr.put(JSONObject().put("sid", u.scheduleId).put("label", u.label).put("at", u.atMs))
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TRIGGERS, arr.toString())
            .commit()

        armNext(app, upcoming.firstOrNull(), nowMs)
    }

    private fun armNext(app: Context, next: UpcomingTrigger?, nowMs: Long) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val fireIntent = Intent(app, MuseAlarmReceiver::class.java).setAction(ACTION_FIRE)
        val fire = PendingIntent.getBroadcast(
            app,
            REQ_FIRE,
            fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (next == null) {
            am.cancel(fire)
            return
        }
        val whenMs = maxOf(next.atMs, nowMs + 1_500L)
        val showIntent = Intent(app, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_PLAYER)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val show = PendingIntent.getActivity(
            app,
            REQ_SHOW,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(whenMs, show), fire)
        } catch (_: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, fire)
            } catch (_: Exception) {
                am.set(AlarmManager.RTC_WAKEUP, whenMs, fire)
            }
        }
    }

    /** 弹出当前已到点（宽容提前 3 秒 / 延迟 5 分钟内）的定时任务 ID 列表 */
    @Synchronized
    internal fun popDueScheduleIds(ctx: Context, nowMs: Long = System.currentTimeMillis()): List<String> {
        val app = ctx.applicationContext
        val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(sp.getString(KEY_TRIGGERS, "[]")) }.getOrDefault(JSONArray())
        val due = ArrayList<String>()
        val keep = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val at = o.optLong("at", 0L)
            val sid = o.optString("sid").trim()
            if (sid.isEmpty()) continue
            if (at <= nowMs + 3_000L) {
                if (at >= nowMs - STALE_MS) due += sid
            } else {
                keep.put(o)
            }
        }
        sp.edit().putString(KEY_TRIGGERS, keep.toString()).commit()
        return due.distinct()
    }
}

/** 定时播歌精确闹钟广播接收器：到点后在后台拉起 VoxMusic 播放器并重排下一次闹钟。 */
@UnstableApi
class MuseAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != MuseScheduleEngine.ACTION_FIRE) return
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val dueIds = MuseScheduleEngine.popDueScheduleIds(app, now)
        if (dueIds.isNotEmpty()) {
            // 若同一分钟有多个定时重合，取最后更新的那条作为本次播放队列，全部标记已触发
            val matched = dueIds.mapNotNull { MuseStore.findSchedule(app, it) }.filter { it.enabled }
            val chosen = matched.maxByOrNull { it.updatedAt }
            if (chosen != null) {
                for (s in matched) {
                    val updated = s.copy(
                        lastTriggeredAt = now,
                        enabled = if (s.repeat == "once") false else s.enabled,
                        updatedAt = now,
                    )
                    MuseStore.upsertSchedule(app, updated)
                }
                MusePlaybackLauncher.launchSchedule(app, chosen)
            }
        }
        MuseScheduleEngine.reschedule(app, now + 1_000L)
    }
}

/** 开机、App 升级、改系统时间/时区、精确闹钟权限变化后，自动重排所有 Muse 定时播歌任务与后台同步。 */
@UnstableApi
class MuseBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                MuseScheduleEngine.reschedule(app)
                MuseSync.schedule(app)
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}
