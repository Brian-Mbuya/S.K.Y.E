package com.jarvis.app.sensors

import java.time.DayOfWeek
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-09, Brian: "cancelled tasks but they still repeat, cancelling but it doesn't work". */
class RoutineStopTest {
    private val routine =
        Routine(
            enabled = true,
            chores = listOf(Chore("Movie", everyDays = 7, minutes = 60), Chore("Laundry")),
            weekly = listOf(WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(13, 0)), WeeklyBlock("Rotaract", DayOfWeek.WEDNESDAY, LocalTime.of(19, 0), LocalTime.of(21, 0))),
            breakfastAfterWakeMinutes = 45,
            supperPrep = LocalTime.of(19, 0),
            revisionMinutes = 120,
        )

    @Test
    fun `stop movie stops the weekly Movie chore - it was "no habit called movie" and came back`() {
        val (kept, gone) = RoutineStop.stop(routine, "movie")
        assertEquals(listOf("Movie"), gone)
        assertEquals(listOf("Laundry"), kept.chores.map { it.name })
    }

    @Test
    fun `meals, weekly blocks and revision can be stopped by name`() {
        assertNull(RoutineStop.stop(routine, "breakfast").first.breakfastAfterWakeMinutes)
        assertNull(RoutineStop.stop(routine, "supper").first.supperPrep)
        assertEquals(listOf("Church"), RoutineStop.stop(routine, "rotaract").first.weekly.map { it.name })
        assertNull(RoutineStop.stop(routine, "revision").first.revisionMinutes)
        // Nothing by that name, or a word too short to mean anything: nothing stops.
        assertTrue(RoutineStop.stop(routine, "football").second.isEmpty())
        assertTrue(RoutineStop.stop(routine, "a").second.isEmpty())
    }
}
