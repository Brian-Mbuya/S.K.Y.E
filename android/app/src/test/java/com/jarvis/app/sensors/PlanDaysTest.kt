package com.jarvis.app.sensors

import com.jarvis.app.brain.MeetingLength
import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Milestone 2 of the repair notes (2026-10-07): day types and protected days, scenarios C, D, E, F. */
class PlanDaysTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val friday = LocalDate.of(2026, 10, 9)
    private val saturday = LocalDate.of(2026, 10, 10)
    private val sunday = LocalDate.of(2026, 10, 11)
    private val monday = LocalDate.of(2026, 10, 12)
    private val church = WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(13, 0), "CHURCH")
    private val routine =
        Routine(enabled = true, gymDays = DayOfWeek.entries.toSet(), gymStart = LocalTime.of(6, 0), gymMinutes = 60, revisionMinutes = 120, sleepHours = 6.0, weekly = listOf(church))
            .let { RoutineSeeds.stated20261007(it)!! }
    private val cosc451 = CachedSlot("f", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi")

    @Test
    fun `C - a fully free Monday is no 05 00 start, and nothing to revise for leaves the day free`() {
        val wake = RoutinePlanner.wakeTime(routine.copy(gymDays = emptySet()), emptyList(), monday, zone, usual = LocalTime.of(8, 30))
        assertEquals(LocalTime.of(8, 30), wake)
        val day = RoutinePlanner.day(routine.copy(gymDays = emptySet()), emptyList(), monday, zone, usualWake = LocalTime.of(8, 30))
        assertTrue(day.none { it.key == "revision" })
    }

    @Test
    fun `D - Friday has no gym, and no early wake unless a class makes one`() {
        assertNull(RoutinePlanner.gymWindow(routine, emptyList(), friday, zone))
        assertEquals(LocalTime.of(7, 0), RoutinePlanner.wakeTime(routine.copy(gymDays = emptySet()), emptyList(), friday, zone, usual = LocalTime.of(5, 30)))
        // A 07:00 class on Friday still wins: up at 05:45.
        assertEquals(LocalTime.of(5, 45), RoutinePlanner.wakeTime(routine.copy(gymDays = emptySet()), listOf(cosc451), friday, zone))
    }

    @Test
    fun `D2 - an evening block never sets the morning - Rotaract at 19 00 was "up at 17 45", a 14 h 45 sleep`() {
        val rotaract = WeeklyBlock("Rotaract", DayOfWeek.WEDNESDAY, LocalTime.of(19, 0), LocalTime.of(21, 0), null)
        val wednesday = monday.plusDays(2)
        val r = routine.copy(gymDays = emptySet(), weekly = listOf(church, rotaract))
        assertNull(RoutinePlanner.wakeTime(r, emptyList(), wednesday, zone))
        assertEquals(LocalTime.of(8, 0), RoutinePlanner.wakeTime(r, emptyList(), wednesday, zone, usual = LocalTime.of(8, 0)))
        // A morning commitment still does.
        assertEquals(LocalTime.of(8, 45), RoutinePlanner.wakeTime(r.copy(weekly = listOf(WeeklyBlock("Club", DayOfWeek.WEDNESDAY, LocalTime.of(10, 0), LocalTime.of(11, 0), null))), emptyList(), wednesday, zone))
    }

    @Test
    fun `E - Saturday is no 05 00 wake and no revision at night`() {
        assertEquals(LocalTime.of(7, 0), RoutinePlanner.wakeTime(routine.copy(gymDays = emptySet()), emptyList(), saturday, zone, usual = LocalTime.of(5, 0)))
        val w = RoutinePlanner.revisionWindow(routine, emptyList(), saturday, zone, taken = listOf(LocalTime.of(9, 0) to LocalTime.of(17, 0)))
        // 17:00–18:00 is the only daytime left and it is an hour: the evening is his.
        assertTrue("got $w", w == null || w.second <= LocalTime.of(18, 0))
    }

    @Test
    fun `F - Sunday respects church, and revision does not start as church ends`() {
        val w = RoutinePlanner.revisionWindow(routine, emptyList(), sunday, zone, taken = listOf(LocalTime.of(9, 0) to LocalTime.of(10, 0)))!!
        assertTrue("revision at ${w.first}", w.first >= LocalTime.of(13, 30))
        assertEquals(LocalTime.of(7, 0), RoutinePlanner.wakeTime(routine.copy(gymDays = emptySet()), emptyList(), sunday, zone, usual = LocalTime.of(5, 0)))
    }

    @Test
    fun `the best slot, not the first - a whole sitting in the afternoon beats a late long evening`() {
        // Free 14:00–16:00 (two hours) and 19:00–21:00 (two hours): the afternoon.
        val w = RoutinePlanner.revisionWindow(routine, emptyList(), monday, zone, taken = listOf(LocalTime.of(9, 0) to LocalTime.of(14, 0), LocalTime.of(16, 0) to LocalTime.of(19, 0)))!!
        assertEquals(LocalTime.of(14, 0), w.first)
    }

    @Test
    fun `his day rules round-trip through the routine json`() {
        val back = Routine.fromJson(routine.toJson())
        assertEquals(routine.dayRules, back.dayRules)
        assertEquals(LocalTime.of(18, 0), back.dayRules[DayOfWeek.SATURDAY]?.studyUntil)
        assertTrue(back.dayRules[DayOfWeek.FRIDAY]!!.noGym)
    }

    @Test
    fun `a meeting holds its real length, not a quarter of an hour`() {
        assertEquals(90L, MeetingLength.minutes("Group meeting (online) at 20:00 · https://meet.google.com/abc-defg-hij"))
        assertEquals(90L, MeetingLength.minutes("GDG online session at 20:30"))
        assertEquals(120L, MeetingLength.minutes("Rotaract 7-9pm"))
        assertEquals(90L, MeetingLength.minutes("Talk 8:30 to 10pm"))
        assertEquals(15L, MeetingLength.minutes("call Michelle"))
    }
}
