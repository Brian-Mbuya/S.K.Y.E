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
        // Tomorrow is tomorrow alone (2026-10-28: it had taken today's classes too); a weekday alone is that day.
        assertEquals(tue.plusDays(1)..tue.plusDays(1), NotGoing.days("not attending tomorrow", tue))
        assertEquals(tue.plusDays(1)..tue.plusDays(1), NotGoing.days("no classes tomorrow", tue))
        assertEquals(tue.plusDays(3)..tue.plusDays(3), NotGoing.days("no classes on Friday", tue))
        assertEquals(tue..tue.plusDays(1), NotGoing.days("no classes until tomorrow", tue))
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

    /** Brian, 2026-10-28: "told skye no classes tomorrow yet they aren't crossed off" — these need no model. */
    @Test
    fun `a plain no classes line is read without the model`() {
        listOf(
            "no classes tomorrow", "No classes this week", "there are no lectures tomorrow", "I have no class today",
            "skip my classes tomorrow", "cancel all my classes on Friday", "not going to class tomorrow",
            "I won't attend classes until Monday", "hakuna masomo kesho",
        ).forEach { assertTrue(it, NotGoing.plainly(it)) }
        listOf(
            "no class 428 tomorrow", "COSC 435 is off", "buy a class register", "what classes do I have tomorrow",
            "is there no class tomorrow?", "I'm tired",
        ).forEach { assertTrue(it, !NotGoing.plainly(it)) }
    }
}
