package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A message that changes the timetable becomes a proposal; an accepted one bends the day. */
class ClassChangesTest {
    // Monday 21 September 2026.
    private val monday = LocalDate.of(2026, 9, 21)
    private val slots =
        listOf(
            CachedSlot("m", "c1", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"),
            CachedSlot("t", "c2", "COSC 472", "IS", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
            CachedSlot("w1", "c3", "COSC 435", "SE", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
        )

    private fun detect(text: String, title: String = "CS Year 4") = ClassChanges.detect(title, text, slots, monday)

    @Test
    fun `no class today is a cancellation of the next meeting of that unit`() {
        val c = detect("Guys COSC 434 no class today, Mbugua is not in")!!
        assertEquals(ScheduleChange.Kind.CANCELLED, c.kind)
        assertEquals("COSC 434", c.unit)
        assertEquals(monday, c.date)
        assertEquals("COSC 434 Monday: no class?", c.headline)
        // Said tomorrow about Tuesday's unit: Tuesday.
        assertEquals(monday.plusDays(1), detect("472 tomorrow cancelled")!!.date)
        // Nothing said about the day: the next day the unit meets — Wednesday for 435.
        assertEquals(monday.plusDays(2), detect("cosc 435 is cancelled, lecturer travelling")!!.date)
    }

    @Test
    fun `moved to a time is a move, a room is a venue, a make-up is an extra class`() {
        val moved = detect("COSC 434 has been moved to 2pm today, same room")!!
        assertEquals(ScheduleChange.Kind.MOVED, moved.kind)
        assertEquals(LocalTime.of(14, 0), moved.time)
        val venue = detect("Today's COSC 434 will be in SRP B01A instead")!!
        assertEquals(ScheduleChange.Kind.VENUE, venue.kind)
        assertEquals("SRP B01A", venue.venue)
        val extra = detect("Make-up class for COSC 472 on Saturday at 9am, BSR401")!!
        assertEquals(ScheduleChange.Kind.EXTRA, extra.kind)
        assertEquals(LocalTime.of(9, 0), extra.time)
        assertEquals(monday.plusDays(5), extra.date)
        val cat = detect("CAT 1 for COSC 435 on Wednesday at 2pm")!!
        assertEquals(ScheduleChange.Kind.ASSESSMENT, cat.kind)
    }

    @Test
    fun `chatter about a unit with no change in it is ignored, and so is an unknown unit`() {
        assertNull(detect("Anyone have the COSC 434 notes from last week?"))
        assertNull(detect("COSC 999 cancelled today"))
        assertNull(detect("Lunch anyone?"))
    }

    @Test
    fun `an accepted change bends the day and only that day`() {
        fun row(kind: ScheduleChange.Kind, unit: String, date: LocalDate, time: String? = null, venue: String? = null) =
            ScheduleChangeRow(id = 1, unit = unit, kind = kind.name, date = date.toString(), time = time, venue = venue, source = "x", excerpt = "x", confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        val cancelled = ClassChanges.apply(slots, monday, listOf(row(ScheduleChange.Kind.CANCELLED, "COSC 434", monday)))
        assertTrue(cancelled.none { it.courseCode == "COSC 434" })
        assertEquals(3, ClassChanges.apply(slots, monday.plusDays(7), listOf(row(ScheduleChange.Kind.CANCELLED, "COSC 434", monday))).size)
        val moved = ClassChanges.apply(slots, monday, listOf(row(ScheduleChange.Kind.MOVED, "COSC 434", monday, "14:00"))).first { it.courseCode == "COSC 434" }
        assertEquals("14:00" to "17:00", moved.startTime to moved.endTime)
        val extra = ClassChanges.apply(slots, monday.plusDays(5), listOf(row(ScheduleChange.Kind.EXTRA, "COSC 472", monday.plusDays(5), "09:00", "BSR401")))
        assertEquals(1, extra.count { it.weekday == 5 && it.courseCode == "COSC 472" })
    }
}
