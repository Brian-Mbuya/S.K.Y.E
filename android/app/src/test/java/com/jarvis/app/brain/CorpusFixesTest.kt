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
 * What replaying a week and a half of his notifications through the readers showed (2026-10-08,
 * [CorpusReplayTest]): each misread, in the shape it came in (words shortened, never his whole
 * messages), and how it reads now.
 */
class CorpusFixesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 9, 28)
    private val wednesday = LocalDate.of(2026, 9, 30)
    private val thursday = LocalDate.of(2026, 10, 1)
    private val units = setOf("COSC 482", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428")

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

    private fun at(d: LocalDate, h: Int, m: Int): ZonedDateTime = d.atTime(h, m).atZone(zone)

    private fun line(title: String, text: String, whenAt: ZonedDateTime) = MessageReader.line(title, text, whenAt.toInstant().toEpochMilli())

    // --- the class rep's bare lines ---------------------------------------------------------------

    @Test
    fun `the rep's bare line is the class at that time - an extra, a move, or it's on`() {
        val extra = ClassChanges.detect("EB1/CS/23: Silvia", "Cosc 451 tomorrow 7am", slots, monday)!!
        assertEquals(ScheduleChange.Kind.EXTRA, extra.kind)
        assertEquals(monday.plusDays(1), extra.date)
        assertEquals(LocalTime.of(7, 0), extra.time)
        val moved = ClassChanges.detect("EB1/CS/23: Silvia", "Cosc 428    8am", slots, wednesday)!!
        assertEquals(ScheduleChange.Kind.MOVED, moved.kind)
        assertEquals(wednesday, moved.date)
        assertEquals(LocalTime.of(8, 0), moved.time)
        // At the timetable's own time it changes nothing; it is a confirmation.
        assertNull(ClassChanges.detect("EB1/CS/23: Silvia", "Cosc 428 10am", slots, wednesday))
        assertNotNull(MessageReader.confirmation(line("EB1/CS/23: Silvia", "Cosc 428 10am", at(wednesday, 7, 0)), slots, units, at(wednesday, 7, 0)))
        // A file named for the unit is not the class.
        assertNull(MessageReader.confirmation(line("EB1/CS/23: Osborne", "COSC 451 notes", at(wednesday, 10, 12)), slots, units, at(wednesday, 10, 12)))
    }

    @Test
    fun `a room said first, then what it is for`() {
        val v = ClassChanges.detect("EB1/CS/23: Osborne", "S 207 for COSC 435 class!", slots, wednesday)!!
        assertEquals(ScheduleChange.Kind.VENUE, v.kind)
        assertEquals("S 207", v.venue)
    }

    @Test
    fun `a bare venue note belongs to the line right before it, not an older class line`() {
        val recent = listOf("📷 HAPPENING THIS SATURDAY ❗ Inside the Recruiter's Mind", "COSC 464 notes are up")
        assertNull(ClassChanges.detect("EB1/CS/23: Osborne", "Note: Venue will be SGT 1", slots, thursday, recent = recent))
        val v = ClassChanges.detect("EB1/CS/23: Osborne", "Note: Venue will be SGT 1", slots, thursday, recent = listOf("COSC 472 is on tomorrow"))
        assertEquals("COSC 472", v?.unit)
        assertEquals("SGT 1", v?.venue)
    }

    // --- group-work chats talk about their own meetings ------------------------------------------

    @Test
    fun `in a unit's group-work chat, the group's meeting is not the class`() {
        assertNull(ClassChanges.detect("COSC 434 GROUP WORK ✅: Osborne", "let's start at 11:20", slots, thursday))
        assertNull(ClassChanges.detect("COSC 434 GROUP WORK ✅: Osborne", "For those that were not in the meeting, here's a breakdown of what we discussed", slots, monday))
        // Said as the class, it still is.
        assertNotNull(ClassChanges.detect("COSC 434 GROUP WORK ✅: Osborne", "No class today, the lecturer is away", slots, monday))
    }

    @Test
    fun `a missed group call is noise, not group work`() {
        assertTrue(MessageReader.isNoise(line("2 missed voice calls", "Osborne & 6 others, COSC 434 GROUP WORK ✅", at(monday, 19, 8))))
    }

    @Test
    fun `a club's plan with submit and presentations is not a class assignment`() {
        val notices =
            MessageIntel.read(
                "GDG Core Team 26/27: Isaac", "TEAM ALERTS: TECH TRACKS KICKOFF TODAY!\nIf you haven't sent your 4-week plan, submit it urgently! Have your slides and presentations ready.",
                slots, monday, myUnits = units,
            )
        assertTrue(notices.none { it.kind == MessageIntel.Kind.ASSIGNMENT })
        // The one the old reader filed is recognised and taken back; real coursework never is.
        assertTrue(MessageIntel.misfiledAssignment("Class — assignment", "~ Isaac: TEAM ALERTS: TECH TRACKS KICKOFF TODAY! submit your plan, have your presentations ready"))
        assertFalse(MessageIntel.misfiledAssignment("Class — assignment", "The lecturer says submit the assignment by Friday"))
        assertFalse(MessageIntel.misfiledAssignment("COSC 434 — assignment", "submit your plan"))
    }

    @Test
    fun `a poster on Google Meet and a later poster with a tick are not an agreed meeting`() {
        val game = line("The ROTARACT club of Chuka University: Mel", "Joint GAME NIGHT!\n📅 Tuesday\n⏰ 6:00 PM\n💻 Virtual via Google Meet\nhttps://meet.google.com/aew-ievt-cpc", at(monday, 20, 56))
        val poster = line("The ROTARACT club of Chuka University: Mel", "WE'RE INSTALLING A WHOLE PRESIDENT!\nKindly DM me with your name if you will be attending the installation.\n1. Kereto\n2. Ian\n3. Mwariri\n4. Boniface\n5. Yvonne\nSigning for attendance ✅ Paying up ✅", at(monday, 22, 34))
        assertNull(ChatRead.meeting(poster, listOf(game), units, at(monday, 22, 34)))
    }

    // --- events by their own names, and online ones as online ------------------------------------

    @Test
    fun `an event goes by the name its post gives it`() {
        assertEquals("Inside the Recruiter’s Mind", MessageText.headline("📷 HAPPENING THIS SATURDAY ❗\nInside the Recruiter’s Mind: What Recruiters Really Look For\n\nJoin us for a practical career talk"))
        assertEquals("Cybersecurity & Networking Kickoff", MessageText.headline("📷 🛡️ TONIGHT: Cybersecurity & Networking Kickoff! Tune in online at 8:30 PM for our intro."))
        assertEquals("Tech Tracks Kickoff", MessageText.headline("🚨 GDG CHUKA: TECH TRACKS KICKOFF IS HERE! 🚀🔥\nTeam and members, the moment has arrived!"))
        assertEquals("Cyber Masterclass", MessageText.headline("📷 Have you always wanted to explore the world of Cybersecurity? 💭\n\nWe are back with our Cyber Masterclass , this Friday, come and decode the opportunities."))
        assertEquals("International Mentorship Series", MessageText.headline("📷 INTERNATIONAL MENTORSHIP SERIES 🔥\n\nA collabo of three Districts!"))
        assertEquals("Family meeting", MessageText.headline("Hi family, we are preparing for mum's makumbusho. We will have a family meeting on 11th Oct at 9:00am. Thanks and good night"))
        assertEquals("RYLA", MessageText.headline("📷 𝗥𝗬𝗟𝗔 𝗶𝘀 𝗰𝗼𝗺𝗶𝗻𝗴 𝘁𝗼 𝗠𝘁. 𝗞𝗲𝗻𝘆𝗮! ⛰️🔥"))
        // Hype, a venue line and a question are never the name.
        assertNull(MessageText.headline("Mid-week plot sorted! 🥳\n📍 BSR 302\nWho's coming?"))
        // 2026-10-12, his groups: a label line, reassurance, a dangling "is" and "Day 1 of" were the name.
        assertEquals("Adopt A Tree", MessageText.headline("📷 Kupanda miti kind of day - 10/10... at 10am!\nThis Mazingira Day our initiative is ADOPT A TREE 🌴\n\nMeeting point: Gate F\nTime: 10 am\nDestination: Mungoni Primary"))
        assertEquals("Career masterclass", MessageText.headline("📷 You build the projects but wonder how to land an internship! 💭\n\nWorry not!\n\nThis Saturday , join Wecncode on a career masterclass with our student developers.\n\nRSVP: Sat, 10th, Oct, 9PM EAT"))
        assertEquals("Backend Track Kickoff", MessageText.headline("📷 🚨 UPDATE: Backend Track Kickoff is TONIGHT!  Hi team! Just a quick reminder"))
        assertEquals("Build with Google AI", MessageText.headline("🎥 Day 1 of the Build with Google AI: Study Sprint Edition kicks off today! 🚀"))
    }

    @Test
    fun `an event held online is online, with no room to walk to`() {
        val l = line("CS TECHIES🥂: Isaac", "📷 🚀 TONIGHT: Backend Track Kickoff! Join us online at 8:30 PM for our intro, roadmap, and tool setup.", at(LocalDate.of(2026, 10, 6), 8, 18))
        val r = MessageReader.event(l, units, at(LocalDate.of(2026, 10, 6), 8, 18))!!
        assertEquals("Backend Track Kickoff", r.event!!.unit)
        assertEquals("Online", r.event!!.venue)
        assertEquals(LocalTime.of(20, 30), r.event!!.time)
    }

    @Test
    fun `a pinned venue is the place, not its label and the next sentence`() {
        val l = line("The ROTARACT club of Chuka University: Mel", "WEEKLY FELLOWSHIP ALERT\nThis Wednesday we dive into Rotary 101\n📍 Venue: BSR 302 Come learn, connect and grow\n⏰ 7:00 PM", at(wednesday, 1, 28))
        assertEquals("BSR 302", MessageReader.event(l, units, at(wednesday, 1, 28))?.event?.venue)
    }

    @Test
    fun `a club session online is named for itself, on its own day`() {
        val n =
            MessageIntel.read(
                "Wecncode x Chuka University Chapter: Ann", "📷 We are back with our Cyber Masterclass, this Thursday!\n\nThurs, 8th Oct, 8PM EAT\n\nRegister: https://us06web.zoom.us/meeting/register/abc",
                slots, LocalDate.of(2026, 10, 6), myUnits = units,
            ).single { it.kind == MessageIntel.Kind.ONLINE_CLASS }
        assertEquals("Cyber Masterclass (online) at 20:00", n.title)
        assertEquals(LocalDateTime.of(2026, 10, 8, 20, 0), n.at)
    }

    // --- asked of him in a long post ---------------------------------------------------------------

    @Test
    fun `in a long post, the ask is the line that names him`() {
        val post =
            "TEAM ALERTS: TECH TRACKS KICKOFF TODAY!\nHello team! Today we kick off our weekly tracks. I need everyone's A-game and commitment.\n" +
                "Tue: Backend & Cybersec (8:30 PM)\nWed: Frontend & AI/ML (8:30 PM)\nTrack Plans: kindly have your slides ready early.\n" +
                "Fullstack Support: sessions start later; @⁨Brian⁩ will support the backend and frontend tracks in the meantime."
        val ask = ChatRead.requestForHim(line("GDG Core Team 26/27: Isaac Kahura", post, at(LocalDate.of(2026, 10, 5), 7, 46)), setOf("brian", "mbuya"))
        assertNotNull(ask)
        assertTrue(ask!!, ask.contains("support the backend and frontend tracks"))
        assertFalse(ask, ask.contains("TECH TRACKS"))
    }

    @Test
    fun `a room typed in small letters is still the room`() {
        // 2026-10-12, his class chat: "Tomorrow 7am COSC 428 s306 4pm. COSC 464 SRP B01A" lost s306.
        val e = ClassListing.entries("Tomorrow  7am   COSC 428    s306 4pm.  COSC 464 SRP B01A")
        assertEquals(listOf("COSC 428", "COSC 464"), e.map { it.unit })
        assertEquals(listOf(LocalTime.of(7, 0), LocalTime.of(16, 0)), e.map { it.time })
        assertEquals(listOf("S306", "SRP B01A"), e.map { it.venue })
    }
}
