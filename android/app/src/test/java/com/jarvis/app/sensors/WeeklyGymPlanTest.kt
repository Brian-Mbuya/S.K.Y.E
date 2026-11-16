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
 * The week he asked for on 2026-11-15: "just give me the normal gym workout for a week — this is
 * the only thing you load in it." A standard four-day upper/lower rotation, loaded once, that
 * never overwrites a plan he set and never lands on a class or a protected day.
 */
class WeeklyGymPlanTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 11, 16)
    private val tuesday = LocalDate.of(2026, 11, 17)
    private val thursday = LocalDate.of(2026, 11, 19)
    private val friday = LocalDate.of(2026, 11, 20)
    private val saturday = LocalDate.of(2026, 11, 21)

    /** His routine as the phone holds it: on, gym paused (2026-10-01), Friday protected (2026-10-07), Saturday hours 9–13. */
    private val bare =
        Routine(enabled = true)
            .let { RoutineSeeds.stated20261007(it) ?: it }
            .let { RoutineSeeds.stated(it.copy(gymOpen = emptyMap())) ?: it }

    private val seeded = RoutineSeeds.stated20261115(bare)!!

    @Test
    fun `the plan loads once - four days, four workouts, each half twice`() {
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY), seeded.gymDays)
        assertEquals(listOf("Upper A", "Lower A", "Upper B", "Lower B"), seeded.gymCycle.map { it.name })
        assertEquals(2, seeded.gymCycle.count { it.name.startsWith("Upper") })
        assertEquals(2, seeded.gymCycle.count { it.name.startsWith("Lower") })
        // Every exercise carries sets × reps, so the card's steps say what to do.
        seeded.gymCycle.forEach { w -> w.exercises.forEach { e -> assertTrue("$e has a target", w.targets[e]?.isNotBlank() == true) } }
        assertEquals(70, seeded.gymMinutes)
        assertEquals(LocalTime.of(17, 0), seeded.gymStart)
    }

    @Test
    fun `a plan he set himself is never touched`() {
        val his = bare.copy(gymCycle = listOf(Workout("Push", listOf("Bench press"))))
        assertNull(RoutineSeeds.stated20261115(his))
        val split = bare.copy(gymSplit = mapOf(DayOfWeek.MONDAY to Workout("Push", listOf("Bench press"))))
        assertNull(RoutineSeeds.stated20261115(split))
        assertNull(RoutineSeeds.stated20261115(Routine()))
    }

    @Test
    fun `skye's old push pull legs proposal is replaced, its 06 00 hour with it`() {
        val old = bare.copy(gymDays = Routine.jarvisPlan().gymDays, gymCycle = Routine.jarvisPlan().gymCycle, gymStart = LocalTime.of(6, 0), gymMinutes = 60)
        val out = RoutineSeeds.stated20261115(old)!!
        assertEquals(listOf("Upper A", "Lower A", "Upper B", "Lower B"), out.gymCycle.map { it.name })
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY), out.gymDays)
        assertEquals(LocalTime.of(17, 0), out.gymStart)
        assertEquals(60, out.gymMinutes)
    }

    @Test
    fun `his own hours and days stand - only the workouts are filled in`() {
        val evenings = bare.copy(gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), gymStart = LocalTime.of(18, 0), gymMinutes = 45)
        val out = RoutineSeeds.stated20261115(evenings)!!
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), out.gymDays)
        assertEquals(LocalTime.of(18, 0), out.gymStart)
        assertEquals(45, out.gymMinutes)
        assertEquals(4, out.gymCycle.size)
    }

    @Test
    fun `friday stays his no-gym day`() {
        assertTrue(DayOfWeek.FRIDAY !in seeded.gymDays)
        assertNull(RoutinePlanner.gymWindow(seeded, emptyList(), friday, zone))
    }

    @Test
    fun `the json round-trips - the plan survives a save`() {
        val back = Routine.fromJson(seeded.toJson())
        assertEquals(seeded.gymDays, back.gymDays)
        assertEquals(seeded.gymCycle.map { it.name }, back.gymCycle.map { it.name })
        assertEquals(seeded.gymCycle.flatMap { it.exercises }, back.gymCycle.flatMap { it.exercises })
        assertEquals(seeded.gymCycle.first().targets, back.gymCycle.first().targets)
    }

    @Test
    fun `a free monday trains at seventeen - saturday moves into the gym's own hours`() {
        assertEquals(LocalTime.of(17, 0), RoutinePlanner.gymWindow(seeded, emptyList(), monday, zone)?.first)
        // Saturday's stated hours are 9–13: a 17:00 start would fall after closing, so the
        // session moves inside them instead of dropping off the day.
        val sat = RoutinePlanner.gymWindow(seeded, emptyList(), saturday, zone)!!
        assertTrue(sat.first >= LocalTime.of(9, 0))
        assertTrue(sat.second <= LocalTime.of(13, 0))
    }

    @Test
    fun `a class over the slot moves the gym, never the class`() {
        // A 16:00–18:00 class sits on the 17:00 start: the gym goes after it, clear of the class.
        val cls = CachedSlot("s", "c", "COSC 464", "Crypto", monday.dayOfWeek.value - 1, "16:00", "18:00", "BSR401", "Africa/Nairobi")
        val moved = RoutinePlanner.gymWindow(seeded, listOf(cls), monday, zone)!!
        assertTrue(moved.first >= LocalTime.of(18, 15))
        assertTrue(moved.second <= LocalTime.of(20, 0))
    }

    @Test
    fun `a missed monday carries upper a to tuesday`() {
        // Monday not done: Tuesday shows Upper A (carried), not its scheduled Lower A.
        val tue = RoutinePlanner.workoutOn(seeded, tuesday, doneDates = emptySet(), today = tuesday)!!
        assertEquals("Upper A", tue.first.name)
        assertTrue("marked as carried", tue.second)
        // Monday done: Tuesday is Lower A as scheduled, Thursday Upper B.
        val onTrack = RoutinePlanner.workoutOn(seeded, tuesday, doneDates = setOf(monday), today = tuesday)!!
        assertEquals("Lower A", onTrack.first.name)
        assertEquals("Upper B", RoutinePlanner.workoutOn(seeded, thursday, doneDates = setOf(monday, tuesday), today = thursday)!!.first.name)
    }
}
