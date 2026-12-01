package com.jarvis.app.brain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three messages Skye missed on 2026-11-19 (Brian's screenshots, reworded only where a phone number or a meeting code
 * would be kept). Each test fails on the code before this fix.
 */
class MissedMessages20261119Test {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 19)
    private fun ms(h: Int, m: Int) = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val units = setOf("COSC 482", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428")

    private val assignment =
        "Cosc 428\nGROUP PRACTICAL ASSIGNMENT\n\nVirtualisation, Containerisation and Web Application Deployment\n\n1. Assignment Overview\n\n" +
            "Working in groups, set up a virtualised development environment using Virtual Machines (VMs), Docker and an Ubuntu " +
            "distribution. Configure the environment and develop a simple web application using PHP and MySQL.\n\n2. Assignment Tasks\n\n" +
            "Task 1: Set Up the Development Environment\n\n• Install and configure Virtual Machines (VMs).\n• Install and set up Docker."

    @Test
    fun `the 428 group assignment is coursework even with no timetable or courses on the phone`() {
        // No slots and no courses: the state since the timetable came off (11-03). Before, intake skipped the reader entirely.
        val n = MessageIntel.read("EB1/CS/23", assignment, emptyList(), day).firstOrNull { it.action == MessageIntel.Action.TASK }
        assertNotNull("the assignment became a task", n)
        assertEquals("COSC 428", n!!.unit)
        assertTrue(n.title, n.title.startsWith("COSC 428"))
    }

    @Test
    fun `the 428 group assignment is coursework with his units known`() {
        val n = MessageIntel.read("EB1/CS/23", assignment, emptyList(), day, myUnits = units).firstOrNull { it.action == MessageIntel.Action.TASK }
        assertEquals("COSC 428", n?.unit)
    }

    @Test
    fun `a forwarded Google Meet invite with no time rings now with its link`() {
        val text = "To join the meeting on Google Meet, click this link: https://meet.google.com/abc-defg-hij\n\nOr open Meet and enter this code: abc-defg-hij"
        val sent = LocalDateTime.of(2026, 11, 19, 9, 49)
        val n = MessageIntel.read("Saif's group 4th year", text, emptyList(), day, sentAt = sent).firstOrNull()
        assertNotNull("the invite was read", n)
        assertEquals(MessageIntel.Action.REMINDER, n!!.action)
        assertEquals("https://meet.google.com/abc-defg-hij", n.link)
        // It rings at once: the start is held open INVITE_OPEN_MIN and the lead is the same, so the ring is the moment it came.
        assertEquals(sent, n.at!!.minusMinutes(n.leadMinutes))
        assertTrue(n.title, n.title.contains("Saif's group"))
    }

    @Test
    fun `a bare link with no invite words is still not an event`() {
        assertTrue(MessageIntel.read("Saif's group 4th year", "https://meet.google.com/abc-defg-hij", emptyList(), day, sentAt = LocalDateTime.of(2026, 11, 19, 9, 49)).none { it.action == MessageIntel.Action.REMINDER })
    }

    private val stacy =
        listOf(
            MessageReader.Line("Stacy", "You", "...we were supposed to start morning runs yesterday, weren't we?", ms(7, 5), false),
            MessageReader.Line("Stacy", "Stacy", "Mvuaaa", ms(7, 11), false),
            MessageReader.Line("Stacy", "You", "...u sure tungeenda ka mvua haingekuwa inanyesha?", ms(7, 43), false),
            MessageReader.Line("Stacy", "Stacy", "Tungejikaza", ms(7, 48), false),
            MessageReader.Line("Stacy", "You", "Tuiplanie then...", ms(7, 50), false),
            MessageReader.Line("Stacy", "You", "...kesho 5:30am?", ms(7, 51), false),
            MessageReader.Line("Stacy", "Stacy", "Kama hakutanyesha?", ms(7, 58), false),
            MessageReader.Line("Stacy", "You", "...wouldn't want the rain to make u wet before I do so yeah", ms(8, 2), false),
            MessageReader.Line("Stacy", "Stacy", "TF!??", ms(8, 3), false),
            MessageReader.Line("Stacy", "You", "...so that's a yes ama a no?", ms(8, 11), false),
        )

    @Test
    fun `her yes to his kesho 5 30 is a run tomorrow at 05 30 if it doesn't rain`() {
        val yes = MessageReader.Line("Stacy", "Stacy", "Yeah. If it dont rain we will run", ms(8, 14), false)
        val p = ChatRead.agreedInChat(yes, stacy, units, Instant.ofEpochMilli(ms(8, 14)).atZone(zone))
        assertNotNull(p)
        assertEquals(LocalDateTime.of(2026, 11, 20, 5, 30), p!!.at)
        assertEquals("Run with Stacy", p.title)
        assertEquals("if it doesn't rain", p.condition)
        assertTrue(p.agreed)
    }

    @Test
    fun `no plan before she says yes, and his own yeah is not hers`() {
        assertNull(ChatRead.agreedInChat(stacy[8], stacy.take(8), units, Instant.ofEpochMilli(ms(8, 3)).atZone(zone)))
        assertNull(ChatRead.agreedInChat(stacy[7], stacy.take(7), units, Instant.ofEpochMilli(ms(8, 2)).atZone(zone)))
    }

    @Test
    fun `without his own lines there is no clock, so nothing is made up`() {
        val yes = MessageReader.Line("Stacy", "Stacy", "Yeah. If it dont rain we will run", ms(8, 14), false)
        assertNull(ChatRead.agreedInChat(yes, stacy.filter { it.sender == "Stacy" }, units, Instant.ofEpochMilli(ms(8, 14)).atZone(zone)))
    }
}
