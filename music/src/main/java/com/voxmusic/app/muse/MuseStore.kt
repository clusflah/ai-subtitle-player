package com.voxmusic.app.muse

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * 本地持久化 Muse 推荐歌单、定时播歌任务与已消费的远程播控指令 ID。
 * 暴露 [recommendationsFlow] 与 [schedulesFlow] 供 Compose UI 实时响应后台同步更新。
 */
object MuseStore {
    private const val FILE = "voxmusic_muse_store"
    private const val KEY_RECS = "recommendations"
    private const val KEY_SCHEDS = "schedules"
    private const val KEY_CONSUMED_CMDS = "consumed_command_ids"
    private const val KEY_ACK_PENDING_CMDS = "ack_pending_command_ids"
    private const val MAX_CONSUMED_IDS = 120

    private val _recommendations = MutableStateFlow<List<MuseRecommendation>>(emptyList())
    val recommendationsFlow: StateFlow<List<MuseRecommendation>> = _recommendations.asStateFlow()

    private val _schedules = MutableStateFlow<List<MuseSchedule>>(emptyList())
    val schedulesFlow: StateFlow<List<MuseSchedule>> = _schedules.asStateFlow()

    @Volatile
    private var initialized = false

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    @Synchronized
    fun ensureInit(ctx: Context) {
        if (initialized) return
        _recommendations.value = readRecommendations(ctx)
        _schedules.value = readSchedules(ctx)
        initialized = true
    }

    @Synchronized
    fun recommendations(ctx: Context): List<MuseRecommendation> {
        ensureInit(ctx)
        return _recommendations.value
    }

    @Synchronized
    fun schedules(ctx: Context): List<MuseSchedule> {
        ensureInit(ctx)
        return _schedules.value
    }

    @Synchronized
    fun saveRecommendations(ctx: Context, list: List<MuseRecommendation>) {
        val sorted = list.sortedByDescending { it.updatedAt }.take(50)
        sp(ctx).edit().putString(KEY_RECS, JSONArray(sorted.map { it.toJson() }).toString()).commit()
        _recommendations.value = sorted
        initialized = true
    }

    @Synchronized
    fun upsertRecommendation(ctx: Context, rec: MuseRecommendation) {
        val cur = recommendations(ctx).filterNot { it.id == rec.id }
        saveRecommendations(ctx, listOf(rec) + cur)
    }

    @Synchronized
    fun deleteRecommendation(ctx: Context, id: String) {
        saveRecommendations(ctx, recommendations(ctx).filterNot { it.id == id })
    }

    @Synchronized
    fun markRecommendationPlayed(ctx: Context, id: String, atMs: Long = System.currentTimeMillis()) {
        val list = recommendations(ctx)
        if (list.none { it.id == id }) return
        saveRecommendations(ctx, list.map { if (it.id == id) it.copy(playedAt = atMs, updatedAt = atMs) else it })
    }

    @Synchronized
    fun saveSchedules(ctx: Context, list: List<MuseSchedule>) {
        val sorted = list.sortedWith(compareByDescending<MuseSchedule> { it.enabled }.thenBy { it.time })
        sp(ctx).edit().putString(KEY_SCHEDS, JSONArray(sorted.map { it.toJson() }).toString()).commit()
        _schedules.value = sorted
        initialized = true
    }

    @Synchronized
    fun upsertSchedule(ctx: Context, schedule: MuseSchedule) {
        val cur = schedules(ctx).filterNot { it.id == schedule.id }
        saveSchedules(ctx, listOf(schedule) + cur)
    }

    @Synchronized
    fun deleteSchedule(ctx: Context, id: String) {
        saveSchedules(ctx, schedules(ctx).filterNot { it.id == id })
    }

    @Synchronized
    fun findSchedule(ctx: Context, id: String): MuseSchedule? =
        schedules(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun findRecommendation(ctx: Context, id: String): MuseRecommendation? =
        recommendations(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun isCommandConsumed(ctx: Context, id: String): Boolean =
        id in readStringList(ctx, KEY_CONSUMED_CMDS)

    @Synchronized
    fun markCommandConsumed(ctx: Context, id: String) {
        val consumed = readStringList(ctx, KEY_CONSUMED_CMDS).filterNot { it == id }.toMutableList()
        consumed.add(0, id)
        val pendingAck = readStringList(ctx, KEY_ACK_PENDING_CMDS).filterNot { it == id }.toMutableList()
        pendingAck.add(0, id)
        sp(ctx).edit()
            .putString(KEY_CONSUMED_CMDS, JSONArray(consumed.take(MAX_CONSUMED_IDS)).toString())
            .putString(KEY_ACK_PENDING_CMDS, JSONArray(pendingAck.take(MAX_CONSUMED_IDS)).toString())
            .commit()
    }

    @Synchronized
    fun pendingAckCommandIds(ctx: Context): List<String> =
        readStringList(ctx, KEY_ACK_PENDING_CMDS)

    @Synchronized
    fun clearAckedCommandIds(ctx: Context, acked: Collection<String>) {
        if (acked.isEmpty()) return
        val set = acked.toSet()
        val remain = readStringList(ctx, KEY_ACK_PENDING_CMDS).filterNot { it in set }
        sp(ctx).edit().putString(KEY_ACK_PENDING_CMDS, JSONArray(remain).toString()).apply()
    }

    private fun readRecommendations(ctx: Context): List<MuseRecommendation> = runCatching {
        val arr = JSONArray(sp(ctx).getString(KEY_RECS, "[]"))
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(MuseRecommendation::fromJson) }
    }.getOrDefault(emptyList())

    private fun readSchedules(ctx: Context): List<MuseSchedule> = runCatching {
        val arr = JSONArray(sp(ctx).getString(KEY_SCHEDS, "[]"))
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(MuseSchedule::fromJson) }
    }.getOrDefault(emptyList())

    private fun readStringList(ctx: Context, key: String): List<String> = runCatching {
        val arr = JSONArray(sp(ctx).getString(key, "[]"))
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    }.getOrDefault(emptyList())
}
