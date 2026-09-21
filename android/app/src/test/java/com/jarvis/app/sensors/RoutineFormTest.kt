package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The routine is only what he states: the form parses it, the JSON round-trips
 * it, and the planner lays it around the classes — nothing else appears.
 */
class RoutineFormTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 9, 21)
    private val slots = listOf(CachedSlot("m", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"))

    @Test
    fun `an unstated routine plans nothing at all`() {
        assertTrue(RoutinePlanner.day(Routine(), slots, monday, nairobi).isEmpty())
        assertNull(RoutinePlanner.wakeTime(Routine(), slots, monday, nairobi))
        assertNull(RoutinePlanner.bedtime(Routine(), slots, monday, nairobi))
    }

    @Test
    fun `the split and the chores parse from plain lines and format back`() {
        val split = RoutineForm.parseSplit("Push: bench press 4x8, incline dumbbell press 4x8, plank 3x45s\nPull: lat pulldown 4x8\nMon push, Thu push, Tue pull")
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY, DayOfWeek.TUESDAY), split.keys)
        assertEquals(listOf("Bench press", "Incline dumbbell press", "Plank"), split.getValue(DayOfWeek.MONDAY).exercises)
        assertEquals("4 × 8", split.getValue(DayOfWeek.MONDAY).targets["Bench press"])
        assertEquals("3 × 45 s", split.getValue(DayOfWeek.MONDAY).targets["Plank"])

        val chores = RoutineForm.parseChores("Laundry, every 7 days, Sat, 90 min\nclean the room, weekly, Sun\nDishes, daily, 15 min")
        assertEquals(Chore("Laundry", 7, DayOfWeek.SATURDAY, 90), chores[0])
        assertEquals(Chore("Clean the room", 7, DayOfWeek.SUNDAY, 60), chores[1])
        assertEquals(Chore("Dishes", 1, null, 15), chores[2])

        val routine = Routine(enabled = true, gymDays = split.keys, gymSplit = split, gymStart = LocalTime.of(6, 0), gymMinutes = 60, chores = chores, sleepHours = 7.5, bedtimeLatest = LocalTime.of(23, 0), wakeTarget = LocalTime.of(6, 30), revisionMinutes = 120)
        val back = Routine.fromJson(routine.toJson())
        assertEquals(routine, back)
        assertEquals(RoutineForm.formatChores(routine), RoutineForm.formatChores(back))
        assertTrue(RoutineForm.formatSplit(back).startsWith("Push: Bench press 4x8, Incline dumbbell press 4x8, Plank 3x45s"))
    }

    @Test
    fun `a stated day is laid around the class with a chore in the free time and revision named for the nearest CAT`() {
        val routine =
            Routine(
                enabled = true,
                wakeTarget = LocalTime.of(6, 30),
                gymDays = setOf(DayOfWeek.MONDAY),
                gymStart = LocalTime.of(6, 0),
                gymMinutes = 60,
                revisionMinutes = 120,
                sleepHours = 7.5,
                bedtimeLatest = LocalTime.of(23, 0),
                chores = listOf(Chore("Laundry", 7, DayOfWeek.MONDAY, 90)),
            )
        val day = RoutinePlanner.day(routine, slots, monday, nairobi, focus = "COSC 451 (CAT 1 in 12 days)")
        val byKey = day.associateBy { it.key }
        assertEquals(LocalTime.of(6, 0), byKey.getValue("gym").start.toLocalTime())
        assertEquals("Revision — COSC 451 (CAT 1 in 12 days)", byKey.getValue("revision").title)
        // Revision takes the longest free window, after the class (16:00–18:00); the laundry takes the morning.
        assertEquals(LocalTime.of(16, 0), byKey.getValue("revision").start.toLocalTime())
        assertEquals(LocalTime.of(9, 0), byKey.getValue("chore:Laundry").start.toLocalTime())
        assertEquals(LocalTime.of(10, 30), byKey.getValue("chore:Laundry").end?.toLocalTime())
        // Done last Thursday: not planned again on Monday.
        val done = RoutinePlanner.day(routine, slots, monday, nairobi, choreDoneOn = mapOf("Laundry" to monday.minusDays(4)))
        assertNull(done.firstOrNull { it.key == "chore:Laundry" })
        // Done ten days ago: due again.
        assertTrue(RoutinePlanner.day(routine, slots, monday, nairobi, choreDoneOn = mapOf("Laundry" to monday.minusDays(10))).any { it.key == "chore:Laundry" })
        // No breakfast, no supper, no wind-down were stated: none appear.
        assertEquals(setOf("gym", "revision", "chore:Laundry", "sleep"), byKey.keys)
    }
}
