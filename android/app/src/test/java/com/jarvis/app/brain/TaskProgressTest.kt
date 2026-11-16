package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** TASKS' progress and wins (2026-11-15): only wins count, nothing is ever taken away. */
class TaskProgressTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val sunday = LocalDate.of(2026, 11, 15)
    private fun e(type: String, h: Int, outcome: String? = null, ctx: String? = null, day: LocalDate = sunday) =
        EventRow(at = day.atTime(h, 0).atZone(zone).toInstant().toEpochMilli(), type = type, refId = "x", context = ctx, outcome = outcome)

    @Test
    fun `a deadline outranks a task, and skips and misses earn nothing and cost nothing`() {
        val events =
            listOf(
                e(EventType.TASK_COMPLETED, 9, "completed", """{"what":"coursework","unit":"COSC 434"}"""),
                e(EventType.TASK_COMPLETED, 10, "completed"),
                e(EventType.GYM_COMPLETED, 17),
                e(EventType.BLOCK_JUDGED, 20, "seen"),
                e(EventType.BLOCK_JUDGED, 21, "not_seen"),
                e(EventType.TASK_SKIPPED, 11, "not today"),
                e(EventType.TASK_MISSED, 12),
            )
        val wins = TaskProgress.winsOf(events, sunday, zone)
        assertEquals("deadlines", wins.first().label)
        assertEquals(TaskProgress.COURSEWORK + TaskProgress.TASK + TaskProgress.GYM + TaskProgress.BLOCK, wins.sumOf { it.points })
        assertTrue(wins.all { it.points > 0 })
    }

    @Test
    fun `the day is cleared only with nothing open and something done, and the bonus counts once`() {
        val events = listOf(e(EventType.TASK_COMPLETED, 9, "completed"))
        val open = TaskProgress.compute(events, sunday, zone, openToday = 1, banked = 0)
        assertFalse(open.cleared)
        assertEquals(TaskProgress.TASK, open.todayPoints)
        val done = TaskProgress.compute(events, sunday, zone, openToday = 0, banked = 0)
        assertTrue(done.cleared)
        assertEquals(TaskProgress.TASK + TaskProgress.DAY_CLEARED, done.todayPoints)
        // An empty day with nothing on it is not "cleared": no reward for doing nothing.
        assertFalse(TaskProgress.compute(emptyList(), sunday, zone, openToday = 0, banked = 0).cleared)
    }

    @Test
    fun `the week is seven days ending today, a quiet day simply dim`() {
        val events = listOf(e(EventType.CHORE_DONE, 9, day = sunday.minusDays(3)), e(EventType.TASK_COMPLETED, 9, "completed"))
        val ui = TaskProgress.compute(events, sunday, zone, openToday = 2, banked = 0)
        assertEquals(7, ui.week.size)
        assertEquals(sunday, ui.week.last().date)
        assertEquals(1, ui.week[3].wins)
        assertEquals(0, ui.week[0].points)
    }

    @Test
    fun `levels widen as they climb and never go down`() {
        assertEquals(1, TaskProgress.levelOf(0))
        assertEquals(1, TaskProgress.levelOf(49))
        assertEquals(2, TaskProgress.levelOf(50))
        assertEquals(3, TaskProgress.levelOf(150))
        assertEquals(50, TaskProgress.toNext(100))
        var last = 0
        for (t in 0..5000 step 7) {
            val l = TaskProgress.levelOf(t)
            assertTrue(l >= last)
            last = l
        }
        assertEquals("APEX", TaskProgress.rankOf(99))
        assertEquals("BOOT", TaskProgress.rankOf(1))
    }
}
