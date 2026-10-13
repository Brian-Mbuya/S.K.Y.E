package com.jarvis.app.brain

import com.jarvis.app.ai.Advisor
import com.jarvis.app.sensors.RoutineItem
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2026-10-13, Brian: "today i was hillside and didn't i say hillside and library were for studying so why did it say
 * that i was free". He reached Hillside at 16:53; the planned revision was 10:00–12:00, so nothing held the
 * afternoon and HOME said FREE. At either study place he is studying, whatever the plan said.
 */
class StudyPlaceTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 13, 16, 55, 0, 0, zone) // Tuesday
    private fun at(h: Int, m: Int = 0) = now.withHour(h).withMinute(m)

    private fun day(place: String): JarvisContext {
        val items = listOf(RoutineItem("revision", "Revision — COSC 428", at(10), at(12), null), RoutineItem("sleep", "Sleep", at(23, 45), null, null))
        return Fixtures.context(now, place = place, routineToday = items, bedtime = LocalTime.of(23, 45))
    }

    @Test
    fun `at Hillside after the planned revision - studying, not free`() {
        val hillside = day("HILLSIDE")
        assertEquals(RoutineState.STUDYING, hillside.state)
        assertNull("no FREE chip at Hillside", DayOptimizer.freeLine(Advisor.freeWindows(hillside), now))
        val library = day("LIBRARY")
        assertEquals(RoutineState.STUDYING, library.state)
        assertNull(DayOptimizer.freeLine(Advisor.freeWindows(library), now))
        // The same hour at home is free.
        assertNotNull(DayOptimizer.freeLine(Advisor.freeWindows(day("HOME")), now))
    }

    @Test
    fun `the situation says what holds him - studying at Hillside`() {
        val s = SituationReader.read(now, "HILLSIDE", "spot", now.minusMinutes(2).toInstant().toEpochMilli(), emptyList(), emptyList(), null, gymLive = false)
        assertEquals("studying at Hillside", s.occupiedBy)
        val lib = SituationReader.read(now, "LIBRARY", "spot", now.minusMinutes(2).toInstant().toEpochMilli(), emptyList(), emptyList(), null, gymLive = false)
        assertEquals("studying at the library", lib.occupiedBy)
        // A stale reading says nothing about now.
        val stale = SituationReader.read(now, "HILLSIDE", "spot", now.minusHours(3).toInstant().toEpochMilli(), emptyList(), emptyList(), null, gymLive = false)
        assertNull(stale.occupiedBy)
    }

    @Test
    fun `a sitting at Hillside is logged at Hillside, not the library`() {
        fun change(place: String, h: Int, m: Int) = com.jarvis.app.data.local.EventRow(at = at(h, m).toInstant().toEpochMilli(), type = EventType.PLACE_CHANGED, refId = place, context = null, outcome = null)
        val events = listOf(change("HOME", 8, 0), change("HILLSIDE", 16, 53), change("HOME", 18, 32))
        val study = Sessions.study(SessionInputs(at(19, 0).toInstant().toEpochMilli(), zone, events, emptyList(), emptyList())).single { it.kind == SessionKind.STUDY }
        assertEquals("HILLSIDE", study.place)
        assertEquals("at Hillside 1 h 39 min", study.why.first())
    }
}
