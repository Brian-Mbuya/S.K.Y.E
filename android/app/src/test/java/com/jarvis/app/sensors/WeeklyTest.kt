package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His week is not five copies of Monday (2026-09-28): church, Rotaract, the gym's Saturday hours. */
class WeeklyTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val saturday = LocalDate.of(2026, 10, 3)
    private val sunday = LocalDate.of(2026, 10, 4)
    private val wednesday = LocalDate.of(2026, 9, 30)
    private val slots = listOf(CachedSlot("w", "c", "COSC 435", "SE", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"))

    private val routine =
        Routine(
            enabled = true,
            gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            gymStart = LocalTime.of(6, 0),
            gymMinutes = 90,
            wakeTarget = LocalTime.of(9, 30),
            revisionMinutes = 120,
            weekly = RoutineSeeds.STATED,
            gymOpen = RoutineSeeds.GYM_OPEN,
        )

    @Test
    fun `he writes his week the way he says it`() {
        val parsed = RoutineForm.parseWeekly("Church, Sun, 10am-1pm, church\nRotaract, Wed, 7-9pm")
        assertEquals(RoutineSeeds.STATED, parsed)
        assertEquals(RoutineSeeds.GYM_OPEN, RoutineForm.parseGymOpen("Sat 9am-1pm"))
        assertEquals(LocalTime.of(19, 0) to LocalTime.of(21, 0), RoutineForm.span("19:00 to 21:00"))
        // And it survives being saved.
        val back = Routine.fromJson(routine.toJson())
        assertEquals(routine.weekly, back.weekly)
        assertEquals(routine.gymOpen, back.gymOpen)
        assertEquals(RoutineForm.parseWeekly(RoutineForm.formatWeekly(routine)), routine.weekly)
    }

    @Test
    fun `sunday is planned around church, and he is up in time for it`() {
        val day = RoutinePlanner.day(routine, slots, sunday, zone)
        val church = day.single { it.key == "weekly:Church" }
        assertEquals(LocalTime.of(10, 0), church.start.toLocalTime())
        assertEquals("CHURCH", church.place)
        // Nothing sits on top of it.
        val revision = day.firstOrNull { it.key == "revision" }
        if (revision != null) assertTrue(revision.toString(), !revision.start.toLocalTime().isBefore(LocalTime.of(13, 0)) || !revision.end!!.toLocalTime().isAfter(LocalTime.of(10, 0)))
        // Up with time to get there, not at the usual 09:30.
        assertTrue(RoutinePlanner.wakeTime(routine, slots, sunday, zone)!! <= LocalTime.of(8, 45))
    }

    @Test
    fun `the gym is never planned before it opens on a saturday`() {
        val gym = RoutinePlanner.gymWindow(routine, slots, saturday, zone)
        assertNotNull(gym)
        assertEquals(LocalTime.of(9, 0), gym!!.first)
        // A session that cannot fit its hours is not planned into them.
        assertNull(RoutinePlanner.gymWindow(routine.copy(gymMinutes = 300), slots, saturday, zone))
        // Another day keeps his own start.
        assertEquals(LocalTime.of(6, 0), RoutinePlanner.gymWindow(routine, slots, LocalDate.of(2026, 9, 28), zone)!!.first)
    }

    @Test
    fun `rotaract is wednesday evening's fixed thing`() {
        val day = RoutinePlanner.day(routine, slots, wednesday, zone)
        val rotaract = day.single { it.key == "weekly:Rotaract" }
        assertEquals(LocalTime.of(19, 0) to LocalTime.of(21, 0), rotaract.start.toLocalTime() to rotaract.end!!.toLocalTime())
    }

    @Test
    fun `the club's post of this week's rotaract is rotaract, not a clash with it`() {
        // 2026-10-14 on his phone: TODAY offered "Fellowship or Rotaract" — one evening, two names.
        val fellowship = CachedSlot("event:118", "", "Weekly Fellowship", "The ROTARACT club of Chuka University · Mel", 2, "19:00", "21:00", "BSR 302", "Africa/Nairobi")
        val day = RoutinePlanner.day(routine, slots + fellowship, wednesday, zone)
        assertTrue(day.toString(), day.none { it.key == "weekly:Rotaract" })
        // Another club's evening at the same hour is still his choice to make.
        val other = fellowship.copy(id = "event:119", courseCode = "Movie night", courseTitle = "Gamenights that are Kool · edd.")
        assertEquals(1, RoutinePlanner.day(routine, slots + other, wednesday, zone).count { it.key == "weekly:Rotaract" })
        // A Rotaract post for another day leaves Wednesday's block alone.
        assertEquals(1, RoutinePlanner.day(routine, slots + fellowship.copy(weekday = 3), wednesday, zone).count { it.key == "weekly:Rotaract" })
    }

    @Test
    fun `what he said is added once, only where missing, and only to a routine he keeps`() {
        assertNull(RoutineSeeds.stated(Routine()))
        val mine = Routine(enabled = true, weekly = listOf(WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(8, 0), LocalTime.of(10, 0))))
        val seeded = RoutineSeeds.stated(mine)!!
        assertEquals("his own church time stands", LocalTime.of(8, 0), seeded.weekly.single { it.name == "Church" }.start)
        assertTrue(seeded.weekly.any { it.name == "Rotaract" })
        assertNull("nothing left to add", RoutineSeeds.stated(seeded))
    }
}
