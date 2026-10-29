package com.jarvis.app.ui

import com.jarvis.app.capture.Checklists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskCardsTest {
    @Test
    fun timedTargetsCountSecondsAndRepsDoNot() {
        assertEquals(45, timedSeconds("3 × 45 s"))
        assertEquals(60, timedSeconds("60 sec"))
        assertEquals(120, timedSeconds("2 min"))
        assertNull(timedSeconds("4 × 8"))
    }

    @Test
    fun theFirstOpenItemIsTheCurrentStep() {
        val steps = checklistSteps(listOf(Checklists.Item("milk", true), Checklists.Item("bread", false), Checklists.Item("eggs", false)))
        assertEquals(listOf(false, true, false), steps.map { it.current })
        assertEquals(listOf(true, false, false), steps.map { it.done })
    }
}
