package com.jarvis.app.sensors

import com.jarvis.app.ai.Advisor
import com.jarvis.app.brain.Fixtures
import com.jarvis.app.capture.Edits
import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-08, 02:00: still up, asked to wake at 05:45 on a Thursday with no class; and habits that move. */
class LateNightTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val routine = Routine(enabled = true, sleepHours = 6.0, breakfastAfterWakeMinutes = 45)
    private val cosc451 = CachedSlot("f", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi")

    @Test
    fun `awake at 02 00 before a free Thursday - the morning moves to give seven hours`() {
        val twoAm = ZonedDateTime.of(2026, 10, 8, 2, 0, 0, 0, zone) // Thursday
        val usual = RoutinePlanner.lateUsual(routine, listOf(cosc451), twoAm, emptyMap(), LocalTime.of(5, 45), awake = true)
        assertEquals(LocalTime.of(9, 0), usual)
        assertEquals(LocalTime.of(9, 0), RoutinePlanner.wakeTime(routine, listOf(cosc451), twoAm.toLocalDate(), zone, usual = usual))
        // Asleep (screen off for long): the plan stands.
        assertEquals(LocalTime.of(5, 45), RoutinePlanner.lateUsual(routine, listOf(cosc451), twoAm, emptyMap(), LocalTime.of(5, 45), awake = false))
    }

    @Test
    fun `the moved morning is that morning only - tonight's bedtime keeps his usual`() {
        // 2026-10-09 04:41: up late, the morning-after moved to 10:41 and leaked into Friday night's plan
        // as "tonight 04:41 → 10:41".
        val thursday = LocalDate.of(2026, 10, 8)
        val late = thursday to LocalTime.of(10, 41)
        val plan = PlanInputs(usualWake = LocalTime.of(7, 30), lateWake = late)
        assertEquals(LocalTime.of(10, 41), plan.usualOn(thursday))
        assertEquals(LocalTime.of(7, 30), plan.usualOn(thursday.plusDays(1)))
        val sleep = RoutinePlanner.day(routine, emptyList(), thursday, zone, usualWake = LocalTime.of(7, 30), lateWake = late).first { it.key == "sleep" }
        assertEquals(LocalTime.of(7, 30), sleep.end?.toLocalTime())
        assertEquals(LocalTime.of(0, 30), sleep.start.toLocalTime())
    }

    @Test
    fun `awake at 02 00 before Friday's 07 00 class - the class still sets the wake, a short night`() {
        val fri2am = ZonedDateTime.of(2026, 10, 9, 2, 0, 0, 0, zone)
        val usual = RoutinePlanner.lateUsual(routine, listOf(cosc451), fri2am, emptyMap(), LocalTime.of(5, 45), awake = true)
        assertEquals(LocalTime.of(5, 45), RoutinePlanner.wakeTime(routine, listOf(cosc451), fri2am.toLocalDate(), zone, usual = usual))
    }

    @Test
    fun `at 02 00 the answer to gym or revise is sleep`() {
        val twoAm = ZonedDateTime.of(2026, 10, 8, 2, 0, 0, 0, zone)
        val ranked = Advisor.choose(Fixtures.context(twoAm, place = "HOME", bedtime = LocalTime.of(23, 45), wake = LocalTime.of(8, 0)), "should I gym or revise")!!
        assertEquals("Neither — sleep", ranked.first().what)
    }

    @Test
    fun `a movie every night at 10pm is a habit that moves when 22 00 is taken`() {
        val e = Edits.parse("watch a movie every night at 10pm", LocalDate.of(2026, 10, 8)) as Edits.Edit.AddHabit
        assertEquals("Watch a movie", e.name)
        assertEquals(LocalTime.of(22, 0), e.at)
        assertTrue(e.days.isEmpty())
        val weekdays = Edits.parse("go for a run every weekday morning", LocalDate.of(2026, 10, 8))
        assertTrue(weekdays is Edits.Edit.AddHabit)
        val r = routine.copy(habits = listOf(Habit(e.name, e.days, e.at, 90)), weekly = listOf(WeeklyBlock("Rotaract", DayOfWeek.WEDNESDAY, LocalTime.of(21, 0), LocalTime.of(22, 30))))
        val thu = RoutinePlanner.day(r, emptyList(), LocalDate.of(2026, 10, 8), zone).first { it.key == "habit:watch_a_movie" }
        assertEquals(LocalTime.of(22, 0), thu.start.toLocalTime())
        // Wednesday 21:00–22:30 is Rotaract: the movie slides to when it is free.
        val wed = RoutinePlanner.day(r, emptyList(), LocalDate.of(2026, 10, 7), zone).firstOrNull { it.key == "habit:watch_a_movie" }
        assertTrue("got ${wed?.start}", wed == null || wed.start.toLocalTime() >= LocalTime.of(22, 30) || wed.end!!.toLocalTime() <= LocalTime.of(21, 0))
        assertEquals(r.habits, Routine.fromJson(r.toJson()).habits)
        assertEquals(Edits.Edit.StopHabit("movie"), Edits.parse("stop the movie", LocalDate.of(2026, 10, 8)))
    }
}
