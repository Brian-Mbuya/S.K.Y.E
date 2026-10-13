package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Class-chat lines written to be hard (2026-10-12, Brian: "put him in tough situations"): a postponement in
 * Swahili, "from Friday to Monday", a move named by its old time, a lecturer who won't make it, a class held
 * online, a joke taken back. Each was misread or missed before.
 */
class HardMessagesTest {
    private fun real(code: String, weekday: Int, start: String, end: String, venue: String) = CachedSlot("id-$code-$weekday", "c-$code", code, code, weekday, start, end, venue, "Africa/Nairobi")

    private val week =
        listOf(
            real("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            real("COSC 472", 1, "07:00", "10:00", "BSR401"),
            real("COSC 435", 2, "13:00", "16:00", "BSL303"),
            real("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            real("COSC 428", 3, "08:00", "11:00", "S306"),
            real("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )
    private val mine = setOf("COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428", "COSC 482")
    private val monday = LocalDate.of(2026, 10, 12)

    private fun change(text: String) = ClassChanges.detect("EB1/CS/23: Rep", text, week, monday)

    @Test
    fun `postponed to a time is a move, in Swahili too`() {
        val c = change("Class ya 434 imeahirishwa hadi kesho saa nne")!!
        // 434 meets on Mondays: held on Tuesday at 10 is an extra one there, never "no class on Tuesday".
        assertEquals(ScheduleChange.Kind.EXTRA, c.kind)
        assertEquals(monday.plusDays(1), c.date)
        assertEquals(LocalTime.of(10, 0), c.time)
    }

    @Test
    fun `moved from one day to another lands on the second`() {
        val c = change("The 451 CAT has been moved from Friday to Wednesday 8am in LH2")!!
        assertEquals(ScheduleChange.Kind.ASSESSMENT, c.kind)
        assertEquals(LocalDate.of(2026, 10, 14), c.date)
    }

    @Test
    fun `a move named by the old time`() {
        val c = change("Tomorrow's 7am has been pushed to 9am same venue")!!
        assertEquals("COSC 472", c.unit)
        assertEquals(ScheduleChange.Kind.MOVED, c.kind)
        assertEquals(LocalTime.of(9, 0), c.time)
        assertEquals(0.6, c.confidence, 0.001)
    }

    @Test
    fun `the lecturer won't make it, on a day with one class`() {
        val c = change("Lecturer won't make it today, use the time for group work")!!
        assertEquals("COSC 434", c.unit)
        assertEquals(ScheduleChange.Kind.CANCELLED, c.kind)
        // Two classes on Wednesday: which one is not guessed.
        assertNull(ClassChanges.detect("g", "Lecturer won't make it today", week, LocalDate.of(2026, 10, 14)))
    }

    @Test
    fun `a class held online`() {
        val n = MessageIntel.read("EB1/CS/23: Rep", "COSC 428 lecturer says we meet online tomorrow at 8 via google meet", week, monday, myUnits = mine)
            .single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertEquals("COSC 428", n.unit)
        assertEquals(monday.plusDays(1).atTime(8, 0), n.at)
        assertTrue(n.title, n.title.startsWith("COSC 428 online class"))
    }

    @Test
    fun `a joke taken back is nothing`() {
        assertNull(change("No class tomorrow lol just kidding"))
        assertNull(change("COSC 461 class cancelled"))
    }

    @Test
    fun `a request in a chat with one person is his, named by her`() {
        val him = setOf("Brian", "Mbuya")
        val at = monday.atTime(7, 30).atZone(java.time.ZoneId.of("Africa/Nairobi")).toInstant().toEpochMilli()
        fun direct(who: String, text: String) = MessageReader.Line(who, null, text, at, group = false)
        // From his corpus: only "asked" before.
        assertEquals("Call Michelle at 7:50 — Michelle Easycoach", ChatRead.requestForHim(direct("Michelle Easycoach", "Can you call me at 7:50 please"), him))
        assertEquals("Send Faith the notes — Faith", ChatRead.requestForHim(direct("Faith", "can you send me the notes"), him))
        // A question that asks no deed, his own line, and a group line not naming him are not his tasks.
        assertNull(ChatRead.requestForHim(direct("Davis", "Can you believe this weather?"), him))
        assertNull(ChatRead.requestForHim(direct("You", "can you call me later"), him))
        assertNull(ChatRead.requestForHim(MessageReader.Line("EB1/CS/23", "Kevin", "can you send me the notes", at, group = true), him))
        // A long message is its ask, and who asked is never cut off (2026-10-13: "… node.js Can" was a task).
        val long = "Hi ... I'm finding out that we are supposed to run a set up file and there's also something about node.js. @Brian can you help me set it up?"
        val task = ChatRead.requestForHim(MessageReader.Line("COSC 434 GROUP WORK", "Davis", long, at, group = true), him)!!
        assertTrue(task, task.contains("help me set it up") && task.endsWith("— Davis") && !task.contains("finding out"))
    }

    @Test
    fun `an assignment extended to a date is one task with that date`() {
        val notices = MessageIntel.read("EB1/CS/23: Rep", "COSC 472 assignment deadline extended to 20th", week, monday, myUnits = mine)
        assertEquals(notices.toString(), 1, notices.size)
        assertEquals(LocalDate.of(2026, 10, 20), notices.single().at?.toLocalDate())
    }
}
