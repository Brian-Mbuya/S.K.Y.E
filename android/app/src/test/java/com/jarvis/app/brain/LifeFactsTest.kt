package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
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
}
