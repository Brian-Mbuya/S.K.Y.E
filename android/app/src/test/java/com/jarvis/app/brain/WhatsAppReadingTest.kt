package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Monday 28 September 2026, the day the group chat nearly cost him (2026-09-28): the
 * messages as they were written, and what Jarvis must make of each.
 */
class WhatsAppReadingTest {
    private fun real(code: String, weekday: Int, start: String, end: String, venue: String) = CachedSlot("id-$code-$weekday", "c-$code", code, code, weekday, start, end, venue, "Africa/Nairobi")

    /** His week: Mon 434, Tue 472, Wed 435 + 464, Fri 451. */
    private val week =
        listOf(
            real("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            real("COSC 472", 1, "07:00", "10:00", "BSR401"),
            real("COSC 435", 2, "13:00", "16:00", "BSL303"),
            real("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            real("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )
    private val courses = setOf("COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 473", "COSC 482")
    private val sunday = LocalDate.of(2026, 9, 27)
    private val monday = LocalDate.of(2026, 9, 28)

    private fun read(text: String, on: LocalDate, title: String = "EB1/CS/23: Osborne", recent: List<String> = emptyList()) =
        MessageIntel.read(title, text, week, on, myUnits = courses, recent = recent)

    // --- Osborne, Sunday 19:27: "hello, tomorrow's classes" --------------------------------------

    private val osborne = "hello, tomorrow’s classes:\n\n10:00 AM – 1:00 PMCOSC 435\nS303\n\n1:00 PM – 4:00 PMCOSC 434\nSRPR 403"

    @Test
    fun `a range starts at its first time, so the list proposes 435 at 10 and leaves 434 alone`() {
        val notices = read(osborne, sunday)
        val changes = notices.mapNotNull { it.change }
        // It was: "Extra COSC 435 Monday at 13:00" and COSC 434 moved to 16:00. Both wrong.
        val extra = changes.single()
        assertEquals(ScheduleChange.Kind.EXTRA, extra.kind)
        assertEquals("COSC 435", extra.unit)
        assertEquals(monday, extra.date)
        assertEquals(LocalTime.of(10, 0), extra.time)
        assertEquals(LocalTime.of(13, 0), extra.end)
        assertEquals("S303", extra.venue)
        val note = notices.single { it.kind == MessageIntel.Kind.LISTING }.title
        assertTrue(note, note.contains("COSC 434 at 13:00 is on your timetable"))
    }

    @Test
    fun `the same list survives whatever WhatsApp's notification did to its spaces`() {
        for (variant in listOf(
            "hello, tomorrow's classes:  10:00 AM – 1:00 PM‎COSC 435‎S303  1:00 PM – 4:00 PM‎COSC 434‎SRPR 403",
            "hello, tomorrow's classes: 10:00 AM – 1:00 PM COSC 435S303 1:00 PM – 4:00 PM COSC 434SRPR 403",
            "Tomorrow's classes\n10-1pm COSC 435 S303\n1-4pm COSC 434 SRPR 403",
            "Tomorrow classes\n10:00 - 13:00 COSC 435 S303\n13:00 to 16:00 COSC 434 SRPR 403",
        )) {
            val entries = ClassListing.entries(variant)
            assertEquals(variant, listOf("COSC 435", "COSC 434"), entries.map { it.unit })
            assertEquals(variant, listOf(LocalTime.of(10, 0), LocalTime.of(13, 0)), entries.map { it.time })
            assertEquals(variant, listOf(LocalTime.of(13, 0), LocalTime.of(16, 0)), entries.map { it.end })
            assertEquals(variant, "S303", entries.first().venue)
        }
        // A date is not a range of times, and ten amazing ideas are not ten o'clock.
        assertTrue(ClassListing.entries("COSC 434 on 28-09, ten amazing ideas").isEmpty())
    }

    @Test
    fun `an extra class keeps the end it was given`() {
        val c = read(osborne, sunday).mapNotNull { it.change }.single()
        assertEquals("Extra COSC 435 tomorrow at 10:00–13:00 in S303?", c.headline(sunday))
    }

    // --- Silvia, Monday 10:50: "No 1pm class cosc 434" -----------------------------------------

    @Test
    fun `no 1pm class is a cancellation, and the group work is still a task`() {
        val notices = read("No 1pm class  cosc 434\nYou've been asked to work on the group work assigned", monday, title = "EB1/CS/23: Silvia")
        val off = notices.first()
        assertEquals("the cancellation leads: $notices", MessageIntel.Kind.CANCELLED, off.kind)
        assertEquals("COSC 434", off.unit)
        assertTrue(notices.any { it.kind == MessageIntel.Kind.GROUP_WORK })
        val change = ClassChanges.detect("EB1/CS/23: Silvia", "No 1pm class  cosc 434", week, monday)!!
        assertEquals(monday, change.date)
        // Five ways it gets said.
        for (said in listOf("There will be no class for COSC 434 today", "no cosc434 class today", "We won't have class cosc 434 today", "COSC 434 lecture is off today", "hakuna class cosc 434 leo")) {
            assertEquals(said, ScheduleChange.Kind.CANCELLED, ClassChanges.detect("g", said, week, monday)?.kind)
        }
        // Not a cancellation: no class word, or someone else's plan.
        assertNull(ClassChanges.detect("g", "COSC 434 we won't have time to finish the slides", week, monday)?.takeIf { it.kind == ScheduleChange.Kind.CANCELLED })
    }

    @Test
    fun `a message that names no unit is read in its context`() {
        // "No 1pm class" on a Monday is his 13:00 COSC 434, the only class at one.
        val byTime = ClassChanges.detect("EB1/CS/23: Silvia", "No 1pm class today guys", week, monday)!!
        assertEquals("COSC 434", byTime.unit)
        assertEquals(ScheduleChange.Kind.CANCELLED, byTime.kind)
        assertEquals(0.6, byTime.confidence, 0.001)
        // "The class is cancelled" after a line about COSC 435: that one.
        val byConversation = ClassChanges.detect("EB1/CS/23: Silvia", "The class is cancelled", week, monday, recent = listOf("COSC 435 lecturer is travelling", "morning all"))!!
        assertEquals("COSC 435", byConversation.unit)
        // Nothing to go on: nothing made up.
        assertNull(ClassChanges.detect("EB1/CS/23: Silvia", "The class is cancelled", week, monday))
    }

    // --- the group-work chat ------------------------------------------------------------------

    @Test
    fun `a meeting link in a group-work chat is a group meeting, not a class`() {
        val n = read("Join here at 8pm https://meet.google.com/abc-defg-hij", sunday, title = "COSC 434 GROUP WORK ✅: Osborne").single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertTrue(n.title, n.title.startsWith("COSC 434 group meeting (online)"))
        assertFalse(n.title.contains("online class"))
        // Said as a class, it is one.
        val cls = read("COSC 434 online class at 8am https://meet.google.com/abc-defg-hij", sunday).single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertTrue(cls.title, cls.title.startsWith("COSC 434 online class"))
    }

    @Test
    fun `WhatsApp's labels are never taken for a sender`() {
        val reply = MessageReader.line("COSC 434 GROUP WORK ✅", "sawa", 0, conversationTitle = "COSC 434 GROUP WORK ✅", isGroup = true, sender = "↳ You got a reply")
        assertNull(reply.sender)
        val all = MessageReader.line("COSC 434 GROUP WORK ✅", "Proposing a physical meeting", 0, conversationTitle = "COSC 434 GROUP WORK ✅", isGroup = true, sender = "Mentioned all")
        assertNull(all.sender)
        assertNotNull(MessageReader.line("EB1/CS/23", "hi", 0, conversationTitle = "EB1/CS/23", isGroup = true, sender = "Osborne").sender)
    }

    // --- what it lands on ------------------------------------------------------------------

    @Test
    fun `an extra class on top of another is said to clash, and a class said twice is one row`() {
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        // Last night's misread: 435 at 13:00 on Monday, on top of 434.
        val wrong = ScheduleChange(ScheduleChange.Kind.EXTRA, "COSC 435", monday, LocalTime.of(13, 0), "S303", "EB1/CS/23: Osborne", "x", 0.75)
        val r = Consequence.assess(wrong, week, emptyList(), monday.atTime(8, 0).atZone(zone))
        assertTrue(r.why.toString(), r.why.contains("clashes with COSC 434 at 13:00"))
        // Read right, it ends as 434 begins: no clash.
        val right = wrong.copy(time = LocalTime.of(10, 0), end = LocalTime.of(13, 0))
        assertFalse(Consequence.assess(right, week, emptyList(), monday.atTime(8, 0).atZone(zone)).why.any { it.startsWith("clashes") })

        val at = { h: Int -> monday.atTime(h, 0).atZone(zone) }
        val c434 = com.jarvis.app.ui.Commitment(com.jarvis.app.ui.Commitment.Kind.CLASS, "COSC 434", at(13), at(16), "SRP R403")
        val c435 = com.jarvis.app.ui.Commitment(com.jarvis.app.ui.Commitment.Kind.CLASS, "COSC 435", at(13), at(15), "BSL303")
        val clashes = com.jarvis.app.ui.Headlines.clashes(listOf(c434, c435))
        assertEquals("COSC 435 at 13:00", clashes[c434])
        assertEquals(1, com.jarvis.app.ui.Headlines.distinctClasses(listOf(c434, c434.copy(venue = "SRPR 403"))).size)
    }
}
