package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Never a block over a class (2026-11-03, Brian: "Alarm for gym went off when I was in class … and gym goes on when am in
 * class"). Fri 30 Oct: Gym — Push at 10:15 while a class ran.
 */
class GymOffClassTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 10, 30, h, m, 0, 0, zone)

    private fun item(key: String, sh: Int, sm: Int, eh: Int, em: Int) =
        RoutineItem(key, key, at(sh, sm), at(eh, em), place = null)

    @Test
    fun `an announced class over the gym moves the gym to the next free hour, and says why`() {
        val gym = item("gym", 10, 15, 11, 15)
        val announced = at(10, 0) to at(13, 0)
        val (out, moves) = AdaptivePlan.replan(listOf(gym), listOf(announced), now = at(8, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        val moved = out.single { it.key == "gym" }
        assertEquals(at(13, 0), moved.start)
        assertEquals(at(14, 0), moved.end)
        assertTrue(moved.note!!, moved.note!!.contains("class at 10:00"))
        assertEquals(1, moves.size)
    }

    @Test
    fun `the moved gym never lands on the next class either`() {
        val gym = item("gym", 10, 15, 11, 15)
        val classes = listOf(at(10, 0) to at(13, 0), at(13, 0) to at(16, 0))
        val (out, _) = AdaptivePlan.replan(listOf(gym), classes, now = at(8, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        val moved = out.single { it.key == "gym" }
        assertTrue(classes.none { (s, e) -> moved.start.isBefore(e) && moved.end!!.isAfter(s) })
    }

    @Test
    fun `a taken gym over a class moves too, and off the day when nothing is free`() {
        val pick = item("pick:gym:gym", 16, 0, 17, 0)
        val (out, _) = AdaptivePlan.replan(listOf(pick), listOf(at(16, 0) to at(19, 0)), now = at(9, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        assertEquals(at(19, 0), out.single().start)
        val (none, moves) = AdaptivePlan.replan(listOf(pick), listOf(at(16, 0) to at(21, 30)), now = at(9, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        assertTrue(none.toString(), none.isEmpty())
        assertTrue(moves.single().reason.contains("off today"))
    }

    @Test
    fun `a class announced on the gym's slot after the first class sends the planner to the next free hour`() {
        // On the phone (debug copy, 2026-11-03): 451 07–09, gym 09:15; then 428 announced 09–12 took the gym off the day.
        val tuesday = java.time.LocalDate.of(2026, 11, 3)
        fun slot(code: String, start: String, end: String) = com.jarvis.app.data.local.CachedSlot(code, code, code, code, 1, start, end, null, zone.id)
        val routine = com.jarvis.app.sensors.Routine(enabled = true, gymDays = java.time.DayOfWeek.entries.toSet(), gymStart = LocalTime.of(14, 0), gymMinutes = 60)
        val classes = listOf(slot("COSC 451", "07:00", "09:00"), slot("COSC 428", "09:00", "12:00"), slot("COSC 472", "14:00", "17:00"))
        assertEquals(LocalTime.of(12, 15) to LocalTime.of(13, 15), com.jarvis.app.sensors.RoutinePlanner.gymWindow(routine, classes, tuesday, zone))
    }

    @Test
    fun `a block clear of every class is left exactly where it was`() {
        val gym = item("gym", 17, 0, 18, 0)
        val (out, moves) = AdaptivePlan.replan(listOf(gym), listOf(at(10, 0) to at(13, 0)), now = at(8, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        assertEquals(gym, out.single())
        assertFalse(moves.isNotEmpty())
    }
}
