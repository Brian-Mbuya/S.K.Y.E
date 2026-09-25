package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lock screen's picture (2026-09-25): today's classes, what comes next, the week's tests. */
class LockFaceTest {
    private fun slot(code: String, weekday: Int, start: String, venue: String) = CachedSlot("$code-$weekday", "c", code, code, weekday, start, start, venue, "Africa/Nairobi")

    private val week =
        listOf(
            slot("COSC 461", 0, "08:00", "SRP R403"),
            slot("COSC 434", 0, "14:00", "SRP B01A"),
            slot("COSC 464", 1, "16:00", "SRP B01A"),
            slot("COSC 472", 3, "10:00", "BSR 403"),
        )

    private val tuesday = LocalDate.of(2026, 10, 6)

    @Test
    fun `today, then the next class, then the week's tests`() {
        val cat = listOf(CachedAssessment("a1", "COSC 472", "CAT", null, "2026-10-08", "10:00", null))
        val face = LockFaces.model(week, emptyList(), cat, tuesday)
        assertEquals("TUE 06 OCT", face.day)
        assertEquals(listOf(FaceRow("", "16:00", "COSC 464", "SRP B01A")), face.today)
        assertEquals("the next day with a class, named", "THU 10:00 COSC 472 · BSR 403", face.next)
        assertEquals(listOf("CAT 472 · THU 10:00"), face.tests)
        assertFalse("the test is Thursday's, not today's", face.today.single().test)
    }

    @Test
    fun `a test today is marked on its class, and a room he accepted is the room shown`() {
        val cat = listOf(CachedAssessment("a1", "COSC 472", "CAT", null, "2026-10-08", "10:00", null))
        val venue = ScheduleChangeRow(unit = "COSC 472", kind = ScheduleChange.Kind.VENUE.name, date = "2026-10-08", time = null, venue = "SGT1", source = "CS 4th Years", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        val thursday = LockFaces.model(week, listOf(venue), cat, LocalDate.of(2026, 10, 8))
        assertEquals(FaceRow("", "10:00", "COSC 472", "SGT1", test = true), thursday.today.single())
        assertEquals("the week wraps to Monday", "MON 08:00 COSC 461 · SRP R403", thursday.next)
        assertEquals("tomorrow is said as tomorrow", "TOMORROW 16:00 COSC 464 · SRP B01A", LockFaces.model(week, emptyList(), emptyList(), LocalDate.of(2026, 10, 5)).next)
    }

    @Test
    fun `a day without classes says so, and no timetable has nothing next`() {
        val sunday = LockFaces.model(week, emptyList(), emptyList(), LocalDate.of(2026, 10, 11))
        assertTrue(sunday.today.isEmpty())
        assertEquals("TOMORROW 08:00 COSC 461 · SRP R403", sunday.next)
        assertNull(LockFaces.model(emptyList(), emptyList(), emptyList(), tuesday).next)
    }
}
