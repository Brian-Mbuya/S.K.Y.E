package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His real chats, replayed (EB1/CS/23 and COSC 434 GROUP WORK, 23–30 Sep 2026), each line as the
 * listener hands it over — sender, words, the time it came. Brian, 2026-10-01: "make sure whatsapp
 * reader is top tier coz i really don't want to open whatsapp ever coz i need to check for
 * assignments or tasks". Every assertion here is something that reached him only by opening WhatsApp.
 */
class ChatReplayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val sunday = LocalDate.of(2026, 9, 27)
    private val monday = LocalDate.of(2026, 9, 28)
    private val wednesday = LocalDate.of(2026, 9, 30)

    private val units = setOf("COSC 482", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428")
    private val him = setOf("brian", "mbuya")

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) =
        CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    private val slots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"),
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )

    private fun at(d: LocalDate, h: Int, m: Int, s: Int = 0): ZonedDateTime = d.atTime(h, m, s).atZone(zone)

    private val group434 = "COSC 434 GROUP WORK ✅"
    private val eb1 = "EB1/CS/23"

    private fun line(convo: String, sender: String, text: String, whenAt: ZonedDateTime, group: Boolean = true) =
        MessageReader.Line(convo, sender, text, whenAt.toInstant().toEpochMilli(), group)

    // --- times, as the chat writes them ----------------------------------------------------------

    @Test
    fun `a bare hour is the next such time in waking hours`() {
        fun c(text: String, d: LocalDate, h: Int, m: Int) = ChatRead.clock(text, LocalDateTime.of(d, LocalTime.of(h, m)))
        assertEquals(LocalTime.of(19, 0), c("Reminder we are meeting briefly at 7", monday, 18, 53))
        assertEquals(LocalTime.of(13, 0), c("meet.google.com/ovn-qbcy-yps\n\nFrom 1", monday, 12, 59))
        assertEquals("Silvia's \"4:15\" in the afternoon is 16:15, not 04:15", LocalTime.of(16, 15), c("4:15", wednesday, 15, 46))
        assertEquals(LocalTime.of(10, 15), c("Class starts at 10:15", LocalDate.of(2026, 9, 25), 10, 0))
        assertEquals(LocalTime.of(21, 0), c("9pm it is", wednesday, 10, 16))
        assertEquals(LocalTime.of(11, 0), c("If possible during the day\nAround 11am?", wednesday, 22, 13))
        assertNull(c("Group 5&10..... .NET", sunday, 19, 47))
        assertNull(c("Write notes on the same architecture NOT MORE THAT 5 PAGES", sunday, 19, 47))
    }

    // --- meetings agreed across lines ------------------------------------------------------------

    @Test
    fun `the 11am meeting agreed over four lines lands on Thursday`() {
        val proposed = line(group434, "Osborne", "Hi guys\nLet's have the meeting kesho", at(wednesday, 22, 13, 5))
        val timed = line(group434, "Osborne", "If possible during the day\nAround 11am?", at(wednesday, 22, 13, 40))
        val yes = line(group434, "Levi", "That will be cool", at(wednesday, 22, 25))
        val confirm = line(group434, "Osborne", "Alright\nI'll see you all then", at(wednesday, 22, 46))

        assertNull("proposed and timed, but nobody has said yes", ChatRead.meeting(timed, listOf(proposed), units, at(wednesday, 22, 13, 40)))
        val m = ChatRead.meeting(yes, listOf(proposed, timed), units, at(wednesday, 22, 25))
        assertNotNull(m)
        assertEquals("COSC 434 group meeting", m!!.title)
        assertEquals(LocalDateTime.of(2026, 10, 1, 11, 0), m.at)
        assertFalse(m.online)
        assertNotNull("the proposer standing by it reads the same meeting", ChatRead.meeting(confirm, listOf(proposed, timed, yes), units, at(wednesday, 22, 46)))
    }

    @Test
    fun `the online meeting with its link is kept when its time arrives, not after it started`() {
        val proposed = line(group434, "Osborne", "Let's meet online y'all", at(monday, 12, 59, 5))
        val ok = line(group434, "shiko", "Okay 👌🏽", at(monday, 12, 59, 20))
        val link = line(group434, "Osborne", "meet.google.com/ovn-qbcy-yps\n\nFrom 1", at(monday, 12, 59, 40))
        val m = ChatRead.meeting(link, listOf(proposed, ok), units, at(monday, 12, 59, 40))!!
        assertEquals("COSC 434 group meeting (online)", m.title)
        assertEquals(LocalDateTime.of(2026, 9, 28, 13, 0), m.at)
        assertEquals("meet.google.com/ovn-qbcy-yps", m.link)
        val started = line(group434, "Osborne", "It's time", at(monday, 13, 2, 10))
        assertNull("a meeting already under way is not added", ChatRead.meeting(started, listOf(proposed, ok, link), units, at(monday, 13, 2, 10)))
    }

    @Test
    fun `a meeting announced with its time is kept at once`() {
        val m = ChatRead.meeting(line(group434, "Osborne", "Reminder we are meeting briefly at 7\n@⁨all⁩", at(monday, 18, 53)), emptyList(), units, at(monday, 18, 53))!!
        assertEquals(LocalDateTime.of(2026, 9, 28, 19, 0), m.at)
    }

    @Test
    fun `a question about meeting, or a direct chat, is not a meeting`() {
        val ask = line(group434, "Osborne", "Can we meet tomorrow at a dedicated time to discuss?\nIt could be an online session", at(sunday, 21, 9))
        assertNull(ChatRead.meeting(ask, emptyList(), units, at(sunday, 21, 9)))
        val direct = line("Osborne", "Osborne", "Reminder we are meeting briefly at 7", at(monday, 18, 53), group = false)
        assertNull(ChatRead.meeting(direct, emptyList(), units, at(monday, 18, 53)))
    }

    // --- a job for him -----------------------------------------------------------------------------

    @Test
    fun `a request that names him is his task, and thanks are not`() {
        val ask = line(group434, "Osborne", "@⁨Brian⁩ kindly help set up the repo and add us as collaborators in the meantime 🙏🏽", at(monday, 22, 2))
        assertTrue("WhatsApp's @⁨Brian⁩ mention names him", MessageReader.addressesHim(ask.text, him))
        assertEquals("Help set up the repo and add us as collaborators in the meantime — Osborne", ChatRead.requestForHim(ask, him))
        val thanks = line(group434, "Msoo", "Thanks @⁨Brian⁩ nimeona on my side iko sawa", at(wednesday, 21, 17))
        assertNull(ChatRead.requestForHim(thanks, him))
        assertNull(ChatRead.requestForHim(line(group434, "Osborne", "Kindly set up the repo", at(monday, 22, 2)), him))
    }

    @Test
    fun `thanks, or someone saying what they did, is not a job for him`() {
        // As it was kept before WhatsApp's labels were read right: the sender left in the words. The
        // catch-up on 1 Oct made "For you: Msoo Thanks nimeona…" out of it.
        val kept = line(group434, "📣 Mentioned you", "~ Msoo🔥🦋🦋 ✨: Thanks @⁨Brian⁩ nimeona on my side iko sawa but nilikua naulizaa inameasure aje time if I create a ticket", at(wednesday, 21, 17))
        assertNull(ChatRead.requestForHim(kept, him))
        assertNull("what they did is not an order to him", ChatRead.requestForHim(line(group434, "Praise", "@⁨Brian⁩ I created the ticket and added the docs", at(wednesday, 21, 20)), him))
        assertNotNull("an order straight after his name is", ChatRead.requestForHim(line(group434, "Osborne", "@⁨Brian⁩ add us as collaborators", at(monday, 22, 2)), him))
    }

    @Test
    fun `a club's online session rings at its own time, and one with no time adds nothing`() {
        val title = "GDG Chuka Main: ~ Emmaculate"
        val first =
            MessageIntel.read(
                title, "📷 Google meet -https://meet.google.com/ovv-bvdm-zuc , if you rspved this is the link to tonight's session.\nData 101 : Foundations of Data Science.\nSession starts 7.30pm ,",
                slots, wednesday, myUnits = units,
            )
        val session = first.single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        // A talk, not a class — and by its own name since 2026-10-08, not "Online session".
        assertEquals("Data 101 (online) at 19:30", session.title)
        assertEquals(LocalDateTime.of(2026, 9, 30, 19, 30), session.at)
        val later =
            MessageIntel.read(
                title, "🔗 Meet | Google meet -https://meet.google.com/ovv-bvdm-zuc , if you rspved this is the link to tonight's session.\nData 101 : Foundations of Data Science.\n14 minutes to go ensure you join!",
                slots, wednesday, myUnits = units,
            )
        assertTrue("no \"Online class at 08:00\" from a day with no clock", later.none { it.kind == MessageIntel.Kind.ONLINE_CLASS })
    }

    // --- when coursework is due ------------------------------------------------------------------------

    @Test
    fun `the COSC 434 brief dates the project to the first class of next week`() {
        val brief =
            line(
                group434, "Osborne",
                "Cosc434 we will be working in the previous groups and present each week starting next week\n\n\n Task \nFind a real world problem \n" +
                    "Solve using the architecture designated for your specific group \nWrite notes on the same architecture NOT MORE THAT 5 PAGES\n\n" +
                    "Group 1........javabeans\nGroup 5&10..... .NET\n\nNOTE....presentations start next week",
                at(sunday, 19, 47),
            )
        val due = ChatRead.due(brief, emptyList(), units, slots, at(sunday, 19, 47))!!
        assertEquals("COSC 434", due.unit)
        assertEquals("group project", due.work)
        assertEquals("his Monday 13:00 COSC 434, the week after", LocalDateTime.of(2026, 10, 5, 13, 0), due.at)
        assertTrue(due.final)
    }

    @Test
    fun `a timeline set in the thread is the group's deadline tonight, and a counter-question is not`() {
        val ask = line(group434, "Osborn Nyakaru", "Yesssir!\nLet's set timelines of when this should be done", at(wednesday, 10, 16, 5))
        val nine = line(group434, "Osborn Nyakaru", "9pm it is", at(wednesday, 10, 16, 30))
        val d = ChatRead.due(nine, listOf(ask), units, slots, at(wednesday, 10, 16, 30))!!
        assertEquals(LocalDateTime.of(2026, 9, 30, 21, 0), d.at)
        assertFalse("the group's own deadline, not the project's due date", d.final)
        val eight = line(group434, "Osborn Nyakaru", "Can we do 8pm?\n9pm is a bit tricky for me", at(wednesday, 10, 17))
        assertNull(ChatRead.due(eight, listOf(ask, nine), units, slots, at(wednesday, 10, 17)))
    }

    @Test
    fun `an assignment said due on a day lands on that day`() {
        val d = ChatRead.due(line(eb1, "Silvia", "COSC 464 assignment due Friday 5pm", at(wednesday, 12, 0)), emptyList(), units, slots, at(wednesday, 12, 0))!!
        assertEquals("COSC 464", d.unit)
        assertEquals("assignment", d.work)
        assertEquals(LocalDateTime.of(2026, 10, 2, 17, 0), d.at)
    }

    // --- what was posted -----------------------------------------------------------------------------

    @Test
    fun `files and notes posted for a unit are said, and a work file is flagged`() {
        val outline = ChatRead.posted(line(eb1, "Silvia", "📄 COURSE OUTLINE COSC 464.doc", at(wednesday, 17, 8)), units)!!
        assertEquals("COSC 464", outline.unit)
        assertEquals("course outline", outline.what)
        assertFalse(outline.mayBeWork)
        val activity = ChatRead.posted(line(eb1, "Silvia", "📄 Activity File for COSC 461-COSC 464.docx (1 page)", at(wednesday, 17, 8)), units)!!
        assertEquals("his unit, not the other one on the file", "COSC 464", activity.unit)
        assertEquals("activity file", activity.what)
        assertTrue(activity.mayBeWork)
        assertEquals("COSC 464: activity file posted — may be work to do", activity.line(eb1))
        assertEquals("COSC 428", ChatRead.posted(line(eb1, "Osborne", "COSC 428 notes", at(wednesday, 10, 2)), units)!!.unit)
        assertEquals("COSC 451", ChatRead.posted(line(eb1, "Osborn Nyakaru", "Additional COSC 451 notes", at(wednesday, 10, 12)), units)!!.unit)
        assertNull(ChatRead.posted(line(eb1, "Osborn Nyakaru", "📷 Sent 7 photos", at(wednesday, 10, 11)), units))
    }

    // --- who said it ---------------------------------------------------------------------------------------

    @Test
    fun `a reply to him is from the person, not from WhatsApp's label`() {
        val reply = MessageReader.line("$group434: ⤷ You got a reply", "Osborne: So you've basically finished the work?", at(sunday, 19, 50).toInstant().toEpochMilli())
        assertEquals("Osborne", reply.sender)
        assertEquals("So you've basically finished the work?", reply.text)
        val mention = MessageReader.line("$group434: 📣 Mentioned you", "Osborne: @⁨Brian⁩ kindly help set up the repo", at(monday, 22, 2).toInstant().toEpochMilli())
        assertEquals("Osborne", mention.sender)
        assertTrue(ChatRead.requestForHim(mention, him)!!.startsWith("Help set up the repo"))
    }
}
