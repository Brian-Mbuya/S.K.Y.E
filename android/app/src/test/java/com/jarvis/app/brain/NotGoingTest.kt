package com.jarvis.app.brain

import com.jarvis.app.ai.BarMind
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Typed lines (2026-10-20): the phone's model says what a line is (BarMind); the rules only read the exact fields, here
 * the days a "won't attend class" line covers. Whether a line IS that is the model's call, measured on the phone
 * (DeviceBrainTest.barSet), never decided here by its words.
 */
class NotGoingTest {
    private val tue = LocalDate.of(2026, 10, 20)
    private val sun = LocalDate.of(2026, 10, 25)

    @Test
    fun `the days a line covers, read exactly`() {
        assertEquals(tue..sun, NotGoing.days("I won't be going to any class until Sunday", tue))
        assertEquals(tue..sun, NotGoing.days("no classes for me by Sun", tue))
        assertEquals(tue..sun, NotGoing.days("skipping lectures this week", tue))
        assertEquals(tue..tue.plusDays(1), NotGoing.days("not attending tomorrow", tue))
        assertEquals(tue..tue, NotGoing.days("I'm not going to class", tue))
        // Until Monday: back on Monday.
        assertEquals(tue..sun, NotGoing.days("won't be in class until Monday", tue))
    }

    @Test
    fun `the model's word is one of its labels, and its instructions list them all`() {
        assertEquals("skip_classes", BarMind.label("skip_classes"))
        assertEquals("statement", BarMind.label(" Statement."))
        assertNull(BarMind.label("I think so"))
        assertTrue(BarMind.LABELS.all { BarMind.system().contains("$it =") })
    }
}
