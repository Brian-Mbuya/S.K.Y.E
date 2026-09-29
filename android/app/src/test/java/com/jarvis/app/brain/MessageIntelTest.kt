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

    // --- 2026-09-23: Brian's real week and his class group's real messages -------------------

    private fun real(code: String, weekday: Int, start: String, end: String, venue: String) = CachedSlot("id-$code-$weekday", "c-$code", code, code, weekday, start, end, venue, "Africa/Nairobi")

    /** The live timetable on the Dell: Mon 434, Tue 472, Wed 435 + 464, Fri 451. */
    private val week =
        listOf(
            real("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            real("COSC 472", 1, "07:00", "10:00", "BSR401"),
            real("COSC 435", 2, "13:00", "16:00", "BSL303"),
            real("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            real("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )

    /** His courses — COSC 473 and 482 have no slot, COSC 428 is not his. */
    private val courses = setOf("COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 473", "COSC 482")

    private fun readReal(text: String, title: String = "EB1/CS/23", on: LocalDate = today, link: String? = null) =
        MessageIntel.read(title, text, week, on, myUnits = courses, recentLink = link)

    @Test
    fun `Silvia's listing is checked line by line and creates nothing`() {
        // Sent Tue 22 Sep 17:17 about Wednesday. It became one reminder titled
        // "classes . COSC 428 SRPR 604 4:00 PM COSC SRP B01A" at 10:00.
        val notices = readReal("Tomorrow classes\n\n10:00 AM. COSC 428 SRPR 604\n4:00 PM  COSC 464 SRP B01A")
        assertTrue("nothing is created: $notices", notices.none { it.action != MessageIntel.Action.NOTE })
        val note = notices.single().title
        assertTrue(note, note.contains("COSC 464 at 16:00 is on your timetable"))
        assertTrue(note, note.contains("COSC 428 isn't one of your units"))
    }

    @Test
    fun `a listing that moves one of his classes proposes the move`() {
        val notices = readReal("Tomorrow classes\n10:00 AM COSC 435 BSL303\n4:00 PM COSC 464 SRP B01A")
        val moved = notices.single { it.action == MessageIntel.Action.SCHEDULE_CHANGE }
        assertEquals("COSC 435", moved.unit)
        assertEquals(ScheduleChange.Kind.MOVED, moved.change!!.kind)
        assertEquals(LocalDate.of(2026, 9, 23), moved.change!!.date)
        assertEquals(java.time.LocalTime.of(10, 0), moved.change!!.time)
    }

    @Test
    fun `a listing that cancels is left to the change detector`() {
        // "classes" + a time, but it says cancelled: never "on your timetable".
        val notices = readReal("Tomorrow classes: COSC 435 at 1pm is cancelled")
        assertTrue(notices.toString(), notices.none { it.kind == MessageIntel.Kind.LISTING })
        assertTrue(notices.toString(), notices.any { it.kind == MessageIntel.Kind.CANCELLED })
    }

    @Test
    fun `an online class rings ten minutes early and carries the link`() {
        val n = readReal("COSC 472 online class tomorrow at 9am https://meet.google.com/awn-qxpj-dbs").single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertEquals(MessageIntel.ONLINE_LEAD_MINUTES, n.leadMinutes)
        assertEquals("https://meet.google.com/awn-qxpj-dbs", n.link)
        assertEquals("COSC 472 online class at 09:00", n.title)
    }

    @Test
    fun `the link, then 'we start at exactly 11am', is one online class`() {
        // Silvia forwarded the Meet link at 10:56, then at 10:57:
        val n = readReal("@all Mwanze kujoin we start at exactly 11am\nThe class is only an hr", link = "https://meet.google.com/awn-qxpj-dbs")
            .single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertEquals("https://meet.google.com/awn-qxpj-dbs", n.link)
        assertEquals(java.time.LocalTime.of(11, 0), n.at!!.toLocalTime())
        assertTrue(n.title, n.title.startsWith("Online class at 11:00"))
    }

    @Test
    fun `a bare meeting link is remembered, not turned into a task`() {
        assertTrue(readReal("https://meet.google.com/awn-qxpj-dbs").isEmpty())
    }

    @Test
    fun `a unit with no slot is still his`() {
        // COSC 473 is a course with no timetable slot; its CAT is still his.
        val n = readReal("COSC 473 CAT 1 on Friday at 2pm").firstOrNull { it.kind == MessageIntel.Kind.CAT }
        assertNotNull(n)
        assertEquals("COSC 473", n!!.unit)
    }

    @Test
    fun `respond by 4pm rings half an hour before`() {
        val n = readReal("Respond by 4pm @all").firstOrNull { it.kind == MessageIntel.Kind.DEADLINE }
        assertNotNull(n)
        assertEquals(MessageIntel.DEADLINE_LEAD_MINUTES, n!!.leadMinutes)
        assertEquals("Respond in the group by 16:00", n.title)
    }

    @Test
    fun `a pasted listing is recognised as pasted`() {
        assertTrue(com.jarvis.app.capture.CaptureViewModel.looksPasted("Tomorrow classes\n\n10:00 AM. COSC 428 SRPR 604\n4:00 PM  COSC 464 SRP B01A"))
        assertTrue(com.jarvis.app.capture.CaptureViewModel.looksPasted("Tomorrow classes 10:00 AM COSC 428 SRPR 604, 4:00 PM COSC 464 SRP B01A"))
        // What he types for himself is not.
        assertTrue(!com.jarvis.app.capture.CaptureViewModel.looksPasted("remind me at 5pm and 6pm to call mum"))
        assertTrue(!com.jarvis.app.capture.CaptureViewModel.looksPasted("revise COSC 451 and COSC 464 tonight"))
    }

    @Test
    fun `chit-chat with no unit and no event is silent`() {
        assertTrue(read("Good morning everyone, how was the weekend?").isEmpty())
    }

    @Test
    fun `a take-home CAT with no date is CAT 1 (individual), undated — coursework, not a test today`() {
        // The class rep's words of 28 Sep, as posted.
        val text =
            "And finally for cosc 435\n\nCat1(INDIVIDUAL)\n\nChoose a systeminterface(erp, systems, websites ....etc)\n" +
                "see what issues you can find or adjustments... how to improve them...and create a prototype of the same"
        val n = read(text).firstOrNull { it.kind == MessageIntel.Kind.CAT }
        assertNotNull(n)
        assertEquals("COSC 435", n!!.unit)
        assertEquals("COSC 435 — CAT 1 (individual)", n.title)
        assertEquals(null, n.at)
        assertTrue("the title reads as coursework", CourseworkBook.isCoursework(n.title))
    }
}
