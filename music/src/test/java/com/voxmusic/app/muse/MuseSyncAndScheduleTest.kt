package com.voxmusic.app.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class MuseSyncAndScheduleTest {

    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun msOf(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDateTime.of(year, month, day, hour, minute), shanghai).toInstant().toEpochMilli()

    @Test
    fun normalizeBaseUrlAndPrompts() {
        assertEquals(
            "https://voxmusic.example.workers.dev",
            MuseSyncCodec.normalizeBaseUrl("  https://voxmusic.example.workers.dev/mcp/  ".removeSuffix("/")),
        )
        assertEquals(
            "https://voxmusic.example.workers.dev",
            MuseSyncCodec.normalizeBaseUrl("https://voxmusic.example.workers.dev/api/sync"),
        )
        assertEquals(
            "https://voxmusic.example.workers.dev/mcp",
            MuseSyncCodec.mcpEndpointUrl("https://voxmusic.example.workers.dev/"),
        )
        val prompt = MuseSyncCodec.museConnectorPrompt("https://voxmusic.example.workers.dev")
        assertTrue(prompt.contains("https://voxmusic.example.workers.dev/mcp"))
        assertTrue(prompt.contains("recommend_songs"))
        assertTrue(prompt.contains("save_music_schedule"))
    }

    @Test
    fun diffAndBaselineRoundTrip() {
        val rec1 = MuseRecommendation(
            id = "rec_1",
            title = "深夜爵士",
            mood = "放松",
            note = "适合雨夜独处",
            songs = listOf(MuseSong("Autumn Leaves", "Bill Evans", "Portrait in Jazz", "经典钢琴三重奏")),
            createdAt = 1000L,
            updatedAt = 2000L,
        )
        val sched1 = MuseSchedule(
            id = "sched_1",
            label = "早安音乐",
            time = "07:30",
            repeat = "workday",
            enabled = true,
            sourceType = "recommendation",
            recommendationId = "rec_1",
            sleepMinutes = 30,
            updatedAt = 2000L,
        )

        val baseline = MuseSyncCodec.toBaseline(listOf(rec1), listOf(sched1))
        val encoded = MuseSyncCodec.encodeBaseline(baseline)
        val decoded = MuseSyncCodec.decodeBaseline(encoded)
        assertNotNull(decoded)

        val noDiff = MuseSyncCodec.computeDiff(listOf(rec1), listOf(sched1), decoded!!)
        assertEquals(0, noDiff.totalChanges)

        val rec1Modified = rec1.copy(title = "深夜温暖爵士", updatedAt = 3000L)
        val diff2 = MuseSyncCodec.computeDiff(listOf(rec1Modified), emptyList(), decoded)
        assertEquals(1, diff2.recommendationUpserts.size)
        assertEquals("rec_1", diff2.recommendationUpserts[0].id)
        assertEquals(listOf("sched_1"), diff2.scheduleDeletes)
    }

    @Test
    fun parseSyncResponseWithRecommendationsSchedulesAndCommands() {
        val raw = """
            {
              "ok": true,
              "newSeq": 42,
              "serverTime": 1735000000000,
              "counts": { "recommendations": 1, "schedules": 1, "pendingCommands": 1 },
              "remoteChanges": [
                {
                  "seq": 41,
                  "entity": "recommendations",
                  "itemId": "rec_abc",
                  "op": "upsert",
                  "at": 1735000000000,
                  "payload": {
                    "id": "rec_abc",
                    "title": "冬日暖阳",
                    "mood": "治愈",
                    "note": "轻松舒缓",
                    "songs": [{"title": "晴天", "artist": "周杰伦", "reason": "温暖回忆"}],
                    "createdAt": 1735000000000,
                    "updatedAt": 1735000000000
                  }
                },
                {
                  "seq": 42,
                  "entity": "schedules",
                  "itemId": "sched_morning",
                  "op": "upsert",
                  "at": 1735000000000,
                  "payload": {
                    "id": "sched_morning",
                    "label": "晨间唤醒",
                    "time": "07:45",
                    "repeat": "daily",
                    "enabled": true,
                    "sourceType": "recommendation",
                    "recommendationId": "rec_abc",
                    "sleepMinutes": 25,
                    "volumePercent": 55,
                    "updatedAt": 1735000000000
                  }
                }
              ],
              "pendingCommands": [
                {
                  "id": "cmd_1",
                  "action": "play_recommendation",
                  "label": "冬日暖阳",
                  "sourceType": "recommendation",
                  "recommendationId": "rec_abc",
                  "createdAt": 1735000000000,
                  "expiresAt": 1735001800000
                }
              ]
            }
        """.trimIndent()

        val resp = MuseSyncCodec.parseSyncResponse(raw)
        assertEquals(42L, resp.newSeq)
        assertEquals(2, resp.remoteChanges.size)
        assertEquals(1, resp.pendingCommands.size)
        assertEquals("cmd_1", resp.pendingCommands[0].id)
        assertFalse(resp.pendingCommands[0].isExpired(1735000500000L))
        assertTrue(resp.pendingCommands[0].isExpired(1735001800000L))

        val rec = MuseRecommendation.fromJson(resp.remoteChanges[0].payload!!)
        assertNotNull(rec)
        assertEquals("冬日暖阳", rec!!.title)
        assertEquals(1, rec.songs.size)
        assertEquals("周杰伦", rec.songs[0].artist)

        val sched = MuseSchedule.fromJson(resp.remoteChanges[1].payload!!)
        assertNotNull(sched)
        assertEquals("07:45", sched!!.time)
        assertEquals(25, sched.sleepMinutes)
        assertEquals(55, sched.volumePercent)
    }

    @Test
    fun computeNextTriggerTimesAcrossRepeatModes() {
        // 2026-12-25 is a Friday
        val friEvening = msOf(2026, 12, 25, 20, 0)

        // 1. Workday at 07:30 from Friday 20:00 -> Monday 2026-12-28 07:30
        val workday = MuseSchedule(id = "w1", label = "工作日", time = "07:30", repeat = "workday")
        assertEquals(
            msOf(2026, 12, 28, 7, 30),
            MuseSyncCodec.computeNextTriggerAtMs(workday, friEvening, shanghai),
        )

        // 2. Restday at 09:00 from Friday 20:00 -> Saturday 2026-12-26 09:00
        val restday = MuseSchedule(id = "r1", label = "周末", time = "09:00", repeat = "restday")
        assertEquals(
            msOf(2026, 12, 26, 9, 0),
            MuseSyncCodec.computeNextTriggerAtMs(restday, friEvening, shanghai),
        )

        // 3. Daily at 22:30 from Friday 20:00 -> same day Friday 22:30
        val daily = MuseSchedule(id = "d1", label = "助眠", time = "22:30", repeat = "daily")
        assertEquals(
            msOf(2026, 12, 25, 22, 30),
            MuseSyncCodec.computeNextTriggerAtMs(daily, friEvening, shanghai),
        )

        // 4. Once without date at 07:30 from Friday 20:00 -> Saturday 07:30
        val onceNextDay = MuseSchedule(id = "o1", label = "明早", time = "07:30", repeat = "once", updatedAt = friEvening)
        assertEquals(
            msOf(2026, 12, 26, 7, 30),
            MuseSyncCodec.computeNextTriggerAtMs(onceNextDay, friEvening, shanghai),
        )

        // 5. Once with explicit past date -> null
        val oncePastDate = MuseSchedule(id = "o2", label = "过期", time = "07:30", date = "2026-12-25", repeat = "once")
        assertNull(MuseSyncCodec.computeNextTriggerAtMs(oncePastDate, friEvening, shanghai))

        // 6. Custom Sunday (0) at 10:00 from Friday 20:00 -> Sunday 2026-12-27 10:00
        val customSun = MuseSchedule(id = "c1", label = "周日", time = "10:00", repeat = "custom", days = listOf(0))
        assertEquals(
            msOf(2026, 12, 27, 10, 0),
            MuseSyncCodec.computeNextTriggerAtMs(customSun, friEvening, shanghai),
        )

        // 7. Disabled -> null
        assertNull(MuseSyncCodec.computeNextTriggerAtMs(daily.copy(enabled = false), friEvening, shanghai))
    }
}
