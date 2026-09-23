package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wednesday 23 September 2026, as the phone saw it — the real notifications,
 * word for word (Brian: "Silvia was confirming the class not asking a
 * question", "the rotaract update wasn't detected").
 */
class MessageReaderTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun wed(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 23, h, m, 0, 0, zone)

    // His real Wednesday: COSC 435 13:00 BSL303, COSC 464 16:00 SRP B01A; Tuesday COSC 472 at 07:00.
    private val slots =
        listOf(
            CachedSlot("w1", "c435", "COSC 435", "", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
            CachedSlot("w2", "c464", "COSC 464", "", 2, "16:00", "19:00", "SRP B01A", "Africa/Nairobi"),
            CachedSlot("t1", "c472", "COSC 472", "", 1, "07:00", "10:00", "SRP R403", "Africa/Nairobi"),
            CachedSlot("f1", "c451", "COSC 451", "", 4, "07:00", "10:00", "SRP B01A", "Africa/Nairobi"),
        )
    private val units = setOf("COSC 435", "COSC 464", "COSC 472", "COSC 451", "COSC 434", "COSC 473", "COSC 482")

    private val rotaract =
        "~ Mel: 📷 First things first the lightskin girl in the poster is me‼️😌😂🥳 @⁨all⁩ \n" +
            "Mid-week plot sorted! 🥳\nThis Wednesday which is tomorrow we are not just fellowshipping,we are vibing!\n" +
            "Fun games, socializing na learning mob!\n📍 BSR 302\n⏱️7:00 PM\nKuja na mbogi Yako,turn up and vibe up ur week! Hakuna kuboeka rotaract\n\n\n" +
            "#CreateLastingImpact #RACChukaUni\n#More than a club\n#District 9216\n#Unite for good \n#Service above self"

    // --- the notification as a conversation line ---------------------------------------------

    @Test
    fun `a group title splits into the conversation and who said it`() {
        val silvia = MessageReader.line("EB1/CS/23: Silvia", "4pm class iko", 0)
        assertEquals("EB1/CS/23", silvia.convoTitle)
        assertEquals("Silvia", silvia.sender)
        assertTrue(silvia.group)
        // "(2 messages)" and the "~" WhatsApp puts before people not in his contacts.
        val mel = MessageReader.line("The ROTARACT club of Chuka University  (2 messages): ~ Mel", "It's today guys😌😌", 0)
        assertEquals("The ROTARACT club of Chuka University", mel.convoTitle)
        assertEquals("Mel", mel.sender)
        // "Mentioned all" is not a person; the sender is inside the text.
        val poster = MessageReader.line("The ROTARACT club of Chuka University : Mentioned all", rotaract, 0)
        assertEquals("Mel", poster.sender)
        assertTrue(poster.text, poster.text.startsWith("📷 First things first"))
        // A direct chat is the person; "Reminder: pay rent" there is the message itself.
        val abel = MessageReader.line("abel", "Aight thanks brev I owe you a coffee", 0)
        assertFalse(abel.group)
        assertEquals("abel", abel.sender)
        assertEquals("Reminder: pay rent", MessageReader.line("Mum", "Reminder: pay rent", 0).text)
        // MessagingStyle, when WhatsApp gives it, wins.
        val styled = MessageReader.line("EB1/CS/23: Silvia", "4pm class iko", 0, conversationTitle = "EB1/CS/23", isGroup = true, sender = "Silvia")
        assertEquals("eb1/cs/23", styled.convo)
    }

    @Test
    fun `photos, system lines and bundle promotions are noise`() {
        assertTrue(MessageReader.isNoise(MessageReader.line("COSC 434 GROUP WORK ✅: Osborne", "📷 Sent a photo", 0)))
        assertTrue(MessageReader.isNoise(MessageReader.line("GDG Chuka Main: ~ Mark Otwane", "Mentioned your group privately in a status", 0)))
        assertTrue(MessageReader.isNoise(MessageReader.line("", "Messages is doing work in the background", 0)))
        assertTrue(MessageReader.isNoise(MessageReader.line("SAF_Balance", "Dear customer, your  Try n Buy data bundle balance is below 2MB. Simply dial *544# to Buy or Okoa Data and Browse bila waas!", 0)))
        assertFalse(MessageReader.isNoise(MessageReader.line("EB1/CS/23: Silvia", "4pm class iko", 0)))
    }

    // --- "4pm class iko" -------------------------------------------------------------------

    @Test
    fun `iko is a confirmation of his 16-00, not a question to answer`() {
        val line = MessageReader.line("EB1/CS/23: Silvia", "4pm class iko", wed(15, 22).toInstant().toEpochMilli())
        assertFalse(MessageReader.isQuestion(line.text))
        val r = MessageReader.confirmation(line, slots, units, wed(15, 22))!!
        assertEquals(MessageReader.Kind.CONFIRM, r.kind)
        assertEquals("Silvia: COSC 464 at 16:00 is on", r.summary)
        assertEquals("class:COSC 464:2026-09-23", r.ref)
    }

    @Test
    fun `a question, a cancellation, or nothing of his is not a confirmation`() {
        val at = wed(15, 22)
        fun read(text: String) = MessageReader.confirmation(MessageReader.line("EB1/CS/23: Silvia", text, 0), slots, units, at)
        assertNull(read("4pm class iko?"))
        assertNull(read("4pm class haiko"))
        assertNull(read("hakuna class leo"))
        assertNull(read("iko"))
        // A 10am class he does not have today.
        assertNull(read("10am class iko"))
    }

    @Test
    fun `a bare class iko reads the unit the conversation was just about`() {
        val at = wed(14, 0)
        val before = listOf(MessageReader.Line("EB1/CS/23", "Silvia", "COSC 464 SRP B01A later", at.minusMinutes(30).toInstant().toEpochMilli(), true))
        val r = MessageReader.confirmation(MessageReader.line("EB1/CS/23: Silvia", "Class iko", 0), slots, units, at, before)!!
        assertEquals("class:COSC 464:2026-09-23", r.ref)
        // Tomorrow's by the unit: Friday's COSC 451 from Thursday.
        val thu = ZonedDateTime.of(2026, 9, 24, 20, 0, 0, 0, zone)
        val friday = MessageReader.confirmation(MessageReader.line("EB1/CS/23: Kelvin", "COSC 451 tomorrow 7am is on as usual", 0), slots, units, thu)!!
        assertEquals("class:COSC 451:2026-09-25", friday.ref)
        assertEquals("Kelvin: COSC 451 tomorrow at 07:00 is on", friday.summary)
    }

    // --- the Rotaract post -----------------------------------------------------------------

    @Test
    fun `the Rotaract poster is tonight's event in BSR 302, not tomorrow's`() {
        val line = MessageReader.line("The ROTARACT club of Chuka University : Mentioned all", rotaract, wed(15, 56).toInstant().toEpochMilli())
        val r = MessageReader.event(line, units, wed(15, 56))!!
        assertEquals(MessageReader.Kind.EVENT, r.kind)
        val e = r.event!!
        assertEquals(ScheduleChange.Kind.EVENT, e.kind)
        assertEquals("Rotaract", e.unit)
        assertEquals(LocalDate.of(2026, 9, 23), e.date)
        assertEquals("19:00", e.time.toString())
        assertEquals("BSR 302", e.venue)
        assertEquals("Rotaract · today 19:00 · BSR 302", r.summary)
        assertEquals("Add Rotaract, Wednesday 19:00 at BSR 302?", e.headline)
    }

    @Test
    fun `it's today moves an announcement, and class talk is not an event`() {
        val followUp = MessageReader.line("The ROTARACT club of Chuka University  (2 messages): ~ Mel", "It's today guys😌😌", 0)
        assertEquals(LocalDate.of(2026, 9, 23), MessageReader.dayFollowUp(followUp, LocalDate.of(2026, 9, 23)))
        assertNull(MessageReader.dayFollowUp(MessageReader.line("EB1/CS/23: Silvia", "4pm class iko", 0), LocalDate.of(2026, 9, 23)))
        // A unit of his is the timetable's business (ClassChanges), not an event.
        assertNull(MessageReader.event(MessageReader.line("EB1/CS/23: Silvia", "COSC 464 at 4pm in SRP B01A", 0), units, wed(12, 0)))
        // Group work with no time is a task elsewhere, not an event.
        assertNull(MessageReader.event(MessageReader.line("COSC 434 GROUP WORK ✅: Osborne", "We need to start working on the COSC 434 project", 0), units, wed(15, 6)))
        // A club meeting with a weekday and a room is.
        val gdg = MessageReader.event(MessageReader.line("GDG Chuka Main: Mark", "Friday 2pm workshop in LH 2, bring laptops", 0), units, wed(12, 0))
        assertNotNull(gdg)
        assertEquals(LocalDate.of(2026, 9, 25), gdg!!.event!!.date)
    }

    @Test
    fun `group names shorten to what people call them`() {
        assertEquals("Rotaract", MessageReader.shortName("The ROTARACT club of Chuka University"))
        assertEquals("GDG Chuka Main", MessageReader.shortName("GDG Chuka Main"))
        assertEquals("Christian Union", MessageReader.shortName("Christian Union - Chuka"))
    }

    // --- questions --------------------------------------------------------------------------

    @Test
    fun `questions by punctuation or first word, and only his to answer when they name him`() {
        assertTrue(MessageReader.isQuestion("kuna class kesho?"))
        assertTrue(MessageReader.isQuestion("Is there class tomorrow"))
        assertFalse(MessageReader.isQuestion("4pm class iko"))
        assertFalse(MessageReader.isQuestion("We need to start working on the COSC 434 project"))
        assertTrue(MessageReader.addressesHim("@Brian are you coming?", setOf("brian")))
        assertFalse(MessageReader.addressesHim("Brianna are you coming?", setOf("brian")))
    }

    @Test
    fun `what the rules cannot place but that says something is worth the model`() {
        assertTrue(MessageReader.hasSignal(MessageReader.line("EB1/CS/23: Silvia", "the 2pm one moved to the new lab", 0)))
        assertFalse(MessageReader.hasSignal(MessageReader.line("abel", "Aight thanks brev I owe you a coffee", 0)))
    }
}
