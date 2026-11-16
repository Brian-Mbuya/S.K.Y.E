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


/** The workout carries a missed day forward, and Jarvis's plan round-trips. */
class GymCycleTest {
    private val nairobi = java.time.ZoneId.of("Africa/Nairobi")
    // Monday 2026-09-21 .. Friday 2026-09-25.
    private fun d(day: Int) = java.time.LocalDate.of(2026, 9, day)

    @Test
    fun `done on time the rotation is push pull legs push pull`() {
        val r = Routine.jarvisPlan()
        // Each day, every earlier gym day this week was done: the rotation is on schedule.
        assertEquals("Push", RoutinePlanner.workoutOn(r, d(21), emptySet(), d(21))!!.first.name)
        assertEquals("Pull", RoutinePlanner.workoutOn(r, d(22), setOf(d(21)), d(22))!!.first.name)
        assertEquals("Legs + Core", RoutinePlanner.workoutOn(r, d(23), setOf(d(21), d(22)), d(23))!!.first.name)
        assertEquals("Push", RoutinePlanner.workoutOn(r, d(24), setOf(d(21), d(22), d(23)), d(24))!!.first.name)
        assertEquals("Pull", RoutinePlanner.workoutOn(r, d(25), setOf(d(21), d(22), d(23), d(24)), d(25))!!.first.name)
    }

    @Test
    fun `a missed Monday puts Push on Tuesday and shifts the rest`() {
        val r = Routine.jarvisPlan()
        // It is Tuesday; Monday was NOT done.
        val today = d(22)
        val done = emptySet<java.time.LocalDate>()
        val tue = RoutinePlanner.workoutOn(r, d(22), done, today)!!
        assertEquals("Push", tue.first.name)   // carried from Monday
        assertTrue(tue.second)                 // flagged as carried
        // Wednesday now shows Pull, Thursday Legs, Friday Push — everything slid one.
        assertEquals("Pull", RoutinePlanner.workoutOn(r, d(23), done, today)!!.first.name)
        assertEquals("Legs + Core", RoutinePlanner.workoutOn(r, d(24), done, today)!!.first.name)
        assertEquals("Push", RoutinePlanner.workoutOn(r, d(25), done, today)!!.first.name)
    }

    @Test
    fun `Monday done means Tuesday is Pull, on schedule`() {
        val r = Routine.jarvisPlan()
        val tue = RoutinePlanner.workoutOn(r, d(22), setOf(d(21)), d(22))!!
        assertEquals("Pull", tue.first.name)
        assertTrue(!tue.second)
    }

    @Test
    fun `Jarvis's plan round-trips through json with its cycle`() {
        val r = Routine.jarvisPlan()
        val back = Routine.fromJson(r.toJson())
        assertEquals(r.gymCycle.map { it.name }, back.gymCycle.map { it.name })
        assertEquals("4 × 8", back.gymCycle.first().targets["Bench press"])
        assertEquals(r.gymDays, back.gymDays)
        assertEquals(r.sleepHours, back.sleepHours)
    }

    // --- 2026-09-23: revision aims at what is still ahead of it, said from its own day -----

    private val wednesday = LocalDate.of(2026, 9, 23)
    private val wedSlots =
        listOf(
            CachedSlot("w1", "c1", "COSC 435", "UI", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
            CachedSlot("w2", "c2", "COSC 464", "Crypto", 2, "16:00", "19:00", "SRP B01A", "Africa/Nairobi"),
        )
    private val planOnly = Routine.jarvisPlan()

    @Test
    fun `revision says CAT tomorrow the day before and CAT today on the day`() {
        val cat = java.time.LocalDateTime.of(2026, 9, 24, 14, 0) to "COSC 451 CAT"
        val wed = RoutinePlanner.day(planOnly, wedSlots, wednesday, nairobi, assessments = listOf(cat)).first { it.key == "revision" }
        assertEquals("Revision — COSC 451 CAT (tomorrow)", wed.title)
        val thu = RoutinePlanner.day(planOnly, emptyList(), wednesday.plusDays(1), nairobi, assessments = listOf(cat)).first { it.key == "revision" }
        // Thursday's block runs before the 14:00 CAT, and says so from Thursday.
        assertEquals("Revision — COSC 451 CAT (today)", thu.title)
        assertTrue(thu.end!!.toLocalTime() <= java.time.LocalTime.of(14, 0))
    }

    @Test
    fun `revision is never planned on top of an online class`() {
        // The 09:00 "online class" reminder (fake, but the shape is real) held 09:00–10:10.
        val busy = listOf(LocalTime.of(9, 0) to LocalTime.of(10, 10))
        // With something to revise for: a day with no reason to revise plans none (repair notes M2).
        val block = RoutinePlanner.day(planOnly, wedSlots, wednesday, nairobi, focus = "COSC 451 CAT", busyExtra = busy).first { it.key == "revision" }
        assertTrue("${block.start}–${block.end}", !block.start.toLocalTime().isBefore(LocalTime.of(10, 10)) || !block.end!!.toLocalTime().isAfter(LocalTime.of(9, 0)))
    }

    @Test
    fun `no split of his - the normal week opens the gym with its exercises, Sunday rest`() {
        val r = Routine(enabled = true)
        // 2026-11-16 is a Monday.
        val mon = java.time.LocalDate.of(2026, 11, 16)
        assertEquals("Push", RoutinePlanner.workoutOn(r, mon, emptySet(), mon)!!.first.name)
        assertEquals("Legs + Core", RoutinePlanner.workoutOn(r, mon.plusDays(5), emptySet(), mon)!!.first.name)
        assertTrue(RoutinePlanner.workoutOn(r, mon, emptySet(), mon)!!.first.exercises.isNotEmpty())
        assertEquals(null, RoutinePlanner.workoutOn(r, mon.plusDays(6), emptySet(), mon))
    }
}
