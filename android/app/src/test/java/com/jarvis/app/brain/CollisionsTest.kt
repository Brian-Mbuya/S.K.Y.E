package com.jarvis.app.brain

import com.jarvis.app.ui.Commitment
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The consequence pass: two commitments that cannot both happen are said; everything that can move is left alone. */
class CollisionsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val thursday = LocalDate.of(2026, 11, 12)
    private val now: ZonedDateTime = thursday.atTime(9, 0).atZone(zone)

    private fun at(day: Int, h: Int, m: Int = 0): ZonedDateTime = thursday.plusDays(day.toLong()).atTime(h, m).atZone(zone)

    private fun event(title: String, start: ZonedDateTime, end: ZonedDateTime, venue: String? = null, key: String? = "calendar:1") =
        Commitment(Commitment.Kind.EVENT, title, start, end, venue, key = key)

    private fun cls(title: String, start: ZonedDateTime, end: ZonedDateTime, venue: String? = null) = Commitment(Commitment.Kind.CLASS, title, start, end, venue)

    private fun deadline(title: String, at: ZonedDateTime) = Commitment(Commitment.Kind.DEADLINE, title, at, null, null)

    // What was on his phone on Thu 12 Nov 2026: a full Saturday away, a night out as it ends, a CAT on Sunday.
    private val saturday =
        listOf(
            event("DevFest Nairobi 2026", at(2, 8), at(2, 18), "The Sarit Expo Centre, Nairobi"),
            cls("Mitini Lounge", at(2, 18), at(2, 20)),
            deadline("COSC 434 CAT", at(3, 23, 59)),
        )

    @Test
    fun `his Saturday - the CAT's eve is full, and that is the one thing said`() {
        val all = Collisions.find(saturday, now)
        assertEquals(listOf(Collisions.Kind.PREP, Collisions.Kind.TIGHT), all.map { it.kind })
        val worst = Collisions.worst(saturday, now)!!
        assertEquals(Collisions.Kind.PREP, worst.kind)
        assertTrue(worst.title, worst.title.startsWith("COSC 434 CAT"))
        assertTrue(worst.detail, worst.detail.contains("Sat 14 Nov has 12 h booked"))
        assertTrue(worst.detail, worst.detail.contains("Today and Friday are the days to prepare."))
    }

    @Test
    fun `one ending as the next starts somewhere else is no time to get there`() {
        val tight = Collisions.find(saturday, now).single { it.kind == Collisions.Kind.TIGHT }
        assertTrue(tight.detail, tight.detail.contains("ends 18:00 at The Sarit Expo Centre, Nairobi"))
        assertTrue(tight.detail, tight.detail.contains("Mitini Lounge starts 18:00"))
    }

    @Test
    fun `two fixed things at once overlap, and a class makes it weigh more`() {
        val day = listOf(cls("COSC 472", at(1, 10), at(1, 13), "BSR401"), event("GDG Core Team", at(1, 12), at(1, 14), "S203"))
        val c = Collisions.find(day, now).single()
        assertEquals(Collisions.Kind.OVERLAP, c.kind)
        assertEquals(3, c.weight)
        assertTrue(c.detail, c.detail.contains("COSC 472 10:00–13:00, GDG Core Team 12:00–14:00"))
    }

    @Test
    fun `one session heard in two groups is not a clash with itself`() {
        val twice = listOf(event("Frontend Dev with AI Session", at(0, 20, 30), at(0, 22, 30)), cls("Frontend Dev with AI Session!", at(0, 20, 30), at(0, 22, 30)))
        assertTrue(Collisions.find(twice, now).isEmpty())
    }

    @Test
    fun `what can move never collides - a meal, the gym, a reminder, an all-day event`() {
        val day =
            listOf(
                cls("COSC 434", at(0, 13), at(0, 16)),
                Commitment(Commitment.Kind.ROUTINE, "Gym", at(0, 14), at(0, 15, 15), null, key = "gym"),
                Commitment(Commitment.Kind.REMINDER, "Call home", at(0, 14), null, null),
                Commitment(Commitment.Kind.EVENT, "Mashujaa Day", at(0, 0), at(1, 0), null, allDay = true),
            )
        assertTrue(Collisions.find(day, now).isEmpty())
    }

    @Test
    fun `back to back in the same room, or online, is fine`() {
        val same = listOf(cls("COSC 428", at(0, 10), at(0, 13), "SRP B01C"), cls("COSC 435", at(0, 13), at(0, 16), "srp b01c"))
        assertTrue(Collisions.find(same, now).isEmpty())
        val online = listOf(event("Standup", at(0, 10), at(0, 11), "Hall 6"), event("AI session", at(0, 11), at(0, 12), "https://gdg.community.dev/j/x"))
        assertTrue(Collisions.find(online, now).isEmpty())
        // Two classes with no room said: nothing is known to be apart.
        val unknown = listOf(cls("COSC 451", at(0, 10), at(0, 12)), cls("COSC 434", at(0, 12), at(0, 14)))
        assertTrue(Collisions.find(unknown, now).isEmpty())
    }

    @Test
    fun `five minutes over is not an overlap`() {
        val day = listOf(cls("COSC 472", at(0, 10), at(0, 13, 5), "BSR401"), cls("COSC 435", at(0, 13), at(0, 16), "BSR401"))
        assertTrue(Collisions.find(day, now).isEmpty())
    }

    @Test
    fun `a deadline with an open eve, and one four days out, say nothing`() {
        assertTrue(Collisions.find(listOf(event("Club meeting", at(2, 14), at(2, 16)), deadline("COSC 434 CAT", at(3, 23, 59))), now).isEmpty())
        val far = listOf(event("Trip", at(4, 8), at(4, 20), "Meru"), deadline("COSC 472 CAT", at(5, 9)))
        assertTrue(Collisions.find(far, now).isEmpty())
    }

    @Test
    fun `a deadline tomorrow after a full today is too late to plan around, so it is not said`() {
        val day = listOf(event("Hackathon", at(0, 10), at(0, 20), "ART102"), deadline("COSC 451 CAT", at(1, 8)))
        assertFalse(Collisions.find(day, now).any { it.kind == Collisions.Kind.PREP })
    }

    @Test
    fun `no open day before a full eve is said plainly`() {
        val week =
            listOf(
                event("Hackathon", at(0, 10), at(0, 20), "ART102"),
                event("Hackathon day 2", at(1, 10), at(1, 20), "ART102"),
                event("DevFest", at(2, 8), at(2, 18), "Nairobi"),
                deadline("COSC 434 CAT", at(3, 9)),
            )
        val prep = Collisions.find(week, now).single { it.kind == Collisions.Kind.PREP }
        assertTrue(prep.detail, prep.detail.endsWith("There is no open day before it."))
    }

    @Test
    fun `noted once, it stays quiet until the day changes`() {
        val first = Collisions.worst(saturday, now)!!
        val next = Collisions.worst(saturday, now, noted = setOf(first.id))
        assertNotNull(next)
        assertEquals(Collisions.Kind.TIGHT, next!!.kind)
        assertNull(Collisions.worst(saturday, now, noted = setOf(first.id, next.id)))
        // The eve changes (he drops the night out): the same CAT asks again, with the new day.
        val changed = saturday.filterNot { it.title == "Mitini Lounge" }
        assertNotNull(Collisions.worst(changed, now, noted = setOf(first.id)))
    }

    @Test
    fun `overlapping things do not book the same hour twice`() {
        val (minutes, _) = Collisions.booked(listOf(event("A", at(2, 8), at(2, 12)), event("B", at(2, 10), at(2, 14))), thursday.plusDays(2))
        assertEquals(6 * 60L, minutes)
    }
}
