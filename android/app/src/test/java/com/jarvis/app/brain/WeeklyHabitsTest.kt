package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineSeeds
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A weekly block learns when he really gets there, and only proposes it (2026-09-28). */
class WeeklyHabitsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 5, 12, 0, 0, 0, zone) // a Monday
    private val routine = Routine(enabled = true, weekly = RoutineSeeds.STATED)

    private fun arrive(weeksAgo: Long, h: Int, m: Int) =
        EventRow(at = now.toLocalDate().minusDays(1).minusWeeks(weeksAgo).atTime(h, m).atZone(zone).toInstant().toEpochMilli(), type = EventType.PLACE_CHANGED, refId = "CHURCH", context = null, outcome = null)

    @Test
    fun `four late sundays propose church at when he gets there, with the evidence`() {
        val late = listOf(arrive(0, 10, 20), arrive(1, 10, 25), arrive(2, 10, 15), arrive(3, 10, 22))
        val p = WeeklyHabits.proposals(routine, late, now).single()
        assertEquals("Church at 10:20?", p.title)
        assertEquals(4, p.samples)
        assertTrue(p.reason, p.reason.contains("the last 4 Sundays, not 10:00"))
        // Accepting moves it and keeps its length.
        val moved = RhythmAnalytics.apply(routine, "weekly", p.value).weekly.single { it.name == "Church" }
        assertEquals(LocalTime.of(10, 20) to LocalTime.of(13, 20), moved.start to moved.end)
    }

    @Test
    fun `three sundays are not a habit, and on time is nothing to say`() {
        assertTrue(WeeklyHabits.proposals(routine, listOf(arrive(0, 10, 20), arrive(1, 10, 25), arrive(2, 10, 15)), now).isEmpty())
        assertTrue(WeeklyHabits.proposals(routine, (0L..4L).map { arrive(it, 9, 55) }, now).isEmpty())
        // Rotaract has no place named: nothing to learn from.
        assertTrue(WeeklyHabits.arrivals(routine.weekly.single { it.name == "Rotaract" }, emptyList(), now).isEmpty())
    }
}
