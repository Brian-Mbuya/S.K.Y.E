package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jarvis reads the class group and turns what matters into the right notice (2026-09-22). */
class MessageIntelTest {
    private val today = LocalDate.of(2026, 9, 22) // a Tuesday

    private fun slot(code: String, weekday: Int) = CachedSlot("id-$code", "c-$code", code, code, weekday, "10:00", "13:00", "LH", "Africa/Nairobi")

    private val slots =
        listOf(slot("COSC 434", 0), slot("COSC 435", 2), slot("COSC 464", 2), slot("COSC 428", 1), slot("COSC 472", 1))

    private fun read(text: String) = MessageIntel.read("CS Year 4", text, slots, today)

    @Test
    fun `an online class becomes a reminder at its time, for that unit`() {
        val n = read("Tomorrow we only have cosc 435 online class starting at 11am").firstOrNull { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertNotNull("online class detected", n)
        assertEquals("COSC 435", n!!.unit)
        assertEquals(MessageIntel.Action.REMINDER, n.action)
        assertNotNull("a time was pulled", n.at)
    }

    @Test
    fun `group work becomes a task`() {
        val n = read("Cosc434 we will be working in the previous groups and present each week starting next week").firstOrNull { it.kind == MessageIntel.Kind.GROUP_WORK }
        assertNotNull(n)
        assertEquals("COSC 434", n!!.unit)
        assertEquals(MessageIntel.Action.TASK, n.action)
        assertTrue(n.title, n.title.contains("present"))
    }

    @Test
    fun `an assignment with marks and a page limit becomes a task carrying the detail`() {
        val n = read("COSC 434 assignment: find a real world problem, write notes not more than 5 pages, worth 30 marks").firstOrNull { it.kind == MessageIntel.Kind.ASSIGNMENT }
        assertNotNull(n)
        assertEquals(MessageIntel.Action.TASK, n!!.action)
        assertTrue(n.title, n.title.contains("30 marks"))
        assertTrue(n.title, n.title.contains("5 pages"))
    }

    @Test
    fun `a CAT becomes an assessment`() {
        val n = read("Heads up: COSC 464 CAT 2 this Friday at 2pm").firstOrNull { it.kind == MessageIntel.Kind.CAT }
        assertNotNull(n)
        assertEquals(MessageIntel.Action.ASSESSMENT, n!!.action)
        assertEquals("COSC 464", n.unit)
    }

    @Test
    fun `a form deadline becomes a reminder`() {
        val n = read("Form will be closed at 5:45pm so submit your details").firstOrNull { it.kind == MessageIntel.Kind.DEADLINE }
        assertNotNull(n)
        assertEquals(MessageIntel.Action.REMINDER, n!!.action)
    }

    @Test
    fun `a plain timetable listing of normal classes creates nothing`() {
        // Tomorrow's usual classes, no change word — Jarvis must not invent a proposal.
        val notices = read("Tomorrow classes 10:00 AM COSC 428 SRPR 604, 4:00 PM COSC 464 SRP B01A")
        assertTrue("a listing is not an event: $notices", notices.none { it.action == MessageIntel.Action.SCHEDULE_CHANGE })
    }

    @Test
    fun `chit-chat with no unit and no event is silent`() {
        assertTrue(read("Good morning everyone, how was the weekend?").isEmpty())
    }
}
