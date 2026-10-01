package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1 Oct 2026, 04:26: "NEEDS YOU · 7 decisions", and all seven were two Saturday events — a GDG career
 * talk at SGT 1 under four names, and Wecncode x Chuka University at BSL 003 under its own name and two
 * groups' (the rule reader names an event after the chat it was read in). One event is one question.
 */
class EventTwinsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val saturday = LocalDate.of(2026, 10, 3)
    private val now = LocalDate.of(2026, 10, 1).atTime(4, 30).atZone(zone)

    private fun row(id: Long, name: String, venue: String?, source: String, confidence: Double, status: String = ScheduleChangeRow.PROPOSED) =
        ScheduleChangeRow(
            id = id, unit = name, kind = ScheduleChange.Kind.EVENT.name, date = saturday.toString(), time = "11:00", venue = venue,
            source = source, excerpt = "", confidence = confidence, status = status, createdAt = id, decidedAt = null,
        )

    private val seven =
        listOf(
            row(1, "Career Talk", "SGT 1", "GDG on Campus Chuka · Ann · read by the Dell", 0.55),
            row(2, "Recruiter's Mind Talk", "SGT 1", "GDG on Campus Chuka · Ann · read by the Dell", 0.55),
            row(3, "GDG Career Talk", "SGT 1", "GDG Chuka Main · Ann · read by the Dell", 0.55),
            row(4, "Inside the Recruiter’s Mind", "SGT 1", "GDG Core Team 26/27 · Ann · read by the Dell", 0.55),
            row(5, "GDG Chuka Main", "Business Centre, BSL 003", "GDG Chuka Main · Kelvin", 0.75),
            row(6, "Wecncode x Chuka University ", "Business Centre, BSL 003", "GDG Chuka Main · Kelvin · read by the Dell", 0.7),
            row(7, "GDG Core Team 26/27", "Business Centre, BSL 003", "GDG Core Team 26/27 · Kelvin", 0.75),
        )

    @Test
    fun `seven cards are two events, each under its real name`() {
        val cards = Consequence.oneCardPerEvent(seven)
        assertEquals(listOf("Inside the Recruiter’s Mind", "Wecncode x Chuka University"), cards.map { it.unit.trim() })
    }

    @Test
    fun `a group's name standing in for the event is known for what it is`() {
        assertTrue(Consequence.namedForChat(seven[4]))
        assertTrue(Consequence.namedForChat(seven[6]))
        assertFalse(Consequence.namedForChat(seven[5]))
        assertEquals("GDG Chuka Main", Consequence.chatOf("GDG Chuka Main (3 messages): Kelvin"))
    }

    @Test
    fun `the same event posted again in another group is already heard`() {
        val repost = ScheduleChange(ScheduleChange.Kind.EVENT, "GDG Core Team 26/27", saturday, LocalTime.of(11, 0), "BSL 003", "GDG Core Team 26/27 · Kelvin", "", 0.75)
        val intake = Consequence.intake(repost, emptyList(), emptyList(), listOf(seven[5]), now)
        assertEquals(Consequence.Outcome.DUPLICATE, intake.outcome)
        assertFalse(intake.keep)
    }

    @Test
    fun `an event he ignored is not asked again under another name`() {
        val again = ScheduleChange(ScheduleChange.Kind.EVENT, "Career Talk", saturday, LocalTime.of(11, 0), "SGT 1", "GDG on Campus Chuka · Ann", "", 0.6)
        val ignored = seven[3].copy(status = ScheduleChangeRow.IGNORED)
        assertEquals(Consequence.Outcome.DUPLICATE, Consequence.intake(again, emptyList(), emptyList(), listOf(ignored), now).outcome)
    }

    @Test
    fun `two events at one hour in two rooms stay two`() {
        assertFalse(Consequence.sameEvent(seven[0], seven[4]))
        assertFalse("LT 2 is not LT 21", Consequence.sameEvent(row(8, "Talk", "LT 2", "A · B", 0.7), row(9, "Talk", "LT 21", "A · B", 0.7)))
        assertTrue("no room, a name in common", Consequence.sameEvent(row(10, "GDG Career Talk", null, "A · B", 0.6), seven[0]))
        assertFalse("no room, nothing in common", Consequence.sameEvent(row(11, "Hackathon", null, "A · B", 0.6), seven[0]))
        val sunday = row(12, "Career Talk", "SGT 1", "A · B", 0.6).copy(date = saturday.plusDays(1).toString())
        assertFalse("another day", Consequence.sameEvent(sunday, seven[0]))
        val noon = row(13, "Career Talk", "SGT 1", "A · B", 0.6).copy(time = "12:00")
        assertFalse("another hour", Consequence.sameEvent(noon, seven[0]))
    }
}
