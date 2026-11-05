package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineForm
import java.time.DayOfWeek
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a fact he tells Skye changes (2026-11-04: "gym closes at 7pm" in the bar became a deadline). */
class LifeFactsTest {
    private val sat = LocalTime.of(9, 0) to LocalTime.of(13, 0)
    private val routine = Routine(enabled = true, gymOpen = mapOf(DayOfWeek.SATURDAY to sat), breakfastAfterWakeMinutes = 45)

    @Test
    fun `gym closes at 7pm goes into How I Live, his Saturday stays`() {
        val c = LifeFacts.change(routine, "gym closes at 7pm")!!
        assertEquals(LocalTime.of(19, 0), c.routine.gymOpen[DayOfWeek.MONDAY]?.second)
        assertEquals(sat, c.routine.gymOpen[DayOfWeek.SATURDAY])
        assertTrue(c.said, c.said.contains("19:00") && c.said.contains("How I Live"))
    }

    @Test
    fun `I don't eat breakfast takes breakfast off his day`() {
        val c = LifeFacts.change(routine, "I don't eat breakfast")
        assertNotNull(c)
        assertNull(c!!.routine.breakfastAfterWakeMinutes)
    }

    @Test
    fun `a fact with no setting of its own changes nothing, the notebook keeps it`() {
        assertNull(LifeFacts.change(routine, "library opens at 8"))
        assertNull(LifeFacts.change(routine, "Rotaract is on Wednesdays"))
        assertNull(LifeFacts.change(routine, "gym is great"))
    }

    @Test
    fun `only a pasted message or a line about a class reaches the class-group reader`() {
        assertFalse(LifeFacts.forMessageReader("gym closes at 7pm", pasted = false))
        assertFalse(LifeFacts.forMessageReader("buy bread tomorrow", pasted = false))
        assertTrue(LifeFacts.forMessageReader("COSC 428 moved to 2pm", pasted = false))
        assertTrue(LifeFacts.forMessageReader("no class tomorrow", pasted = false))
        assertTrue(LifeFacts.forMessageReader("anything at all", pasted = true))
    }

    // 2026-11-05: he said when it closes; the bar saved 05:00 as when it opens.
    @Test
    fun `a closing time saves no opening hour and asks for it`() {
        val c = LifeFacts.change(routine, "gym closes at 7pm")!!
        assertEquals(RoutineForm.UNSAID, c.routine.gymOpen[DayOfWeek.MONDAY]?.first)
        assertFalse(c.said, c.said.contains("05:00"))
        assertTrue(c.said, c.said.contains("closes at 19:00") && c.said.contains("What time does it open?"))
    }

    @Test
    fun `a closing time keeps the opening he already gave`() {
        val six = Routine(enabled = true, gymOpen = mapOf(DayOfWeek.MONDAY to (LocalTime.of(6, 0) to LocalTime.of(20, 0))))
        val c = LifeFacts.change(six, "gym closes at 7pm on Monday")!!
        assertEquals(LocalTime.of(6, 0) to LocalTime.of(19, 0), c.routine.gymOpen[DayOfWeek.MONDAY])
        assertFalse(c.said, c.said.contains("What time"))
    }

    @Test
    fun `gym opens at 6 fills in the days with no opening, not his Saturday`() {
        val closed = LifeFacts.change(routine, "gym closes at 7pm")!!.routine
        val c = LifeFacts.change(closed, "gym opens at 6")!!
        assertEquals(LocalTime.of(6, 0) to LocalTime.of(19, 0), c.routine.gymOpen[DayOfWeek.TUESDAY])
        assertEquals(sat, c.routine.gymOpen[DayOfWeek.SATURDAY])
        // No closing known: nothing to attach it to, so the notebook keeps it.
        assertNull(LifeFacts.change(Routine(enabled = true), "gym opens at 6"))
    }

    @Test
    fun `saying both saves both and asks nothing`() {
        val c = LifeFacts.change(routine, "gym opens 6am, closes 7pm")!!
        assertEquals(LocalTime.of(6, 0) to LocalTime.of(19, 0), c.routine.gymOpen[DayOfWeek.WEDNESDAY])
        assertFalse(c.said, c.said.contains("What time"))
    }

    @Test
    fun `How I Live's form reads back what it shows`() {
        val r = Routine(gymOpen = mapOf(DayOfWeek.MONDAY to (RoutineForm.UNSAID to LocalTime.of(19, 0)), DayOfWeek.SATURDAY to sat))
        assertEquals("Mon closes 19:00; Sat 09:00-13:00", RoutineForm.formatGymOpen(r))
        assertEquals(r.gymOpen, RoutineForm.parseGymOpen(RoutineForm.formatGymOpen(r)))
    }

    @Test
    fun `the 05-00 already saved on his phone is taken back, his other hours stay`() {
        val r = Routine(gymOpen = mapOf(DayOfWeek.MONDAY to (LocalTime.of(5, 0) to LocalTime.of(19, 0)), DayOfWeek.SATURDAY to sat))
        val fixed = LifeFacts.withoutGuessedOpening(r)
        assertEquals(RoutineForm.UNSAID to LocalTime.of(19, 0), fixed.gymOpen[DayOfWeek.MONDAY])
        assertEquals(sat, fixed.gymOpen[DayOfWeek.SATURDAY])
    }
}
