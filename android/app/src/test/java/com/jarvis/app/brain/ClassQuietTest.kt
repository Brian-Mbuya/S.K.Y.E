package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nothing rings in class (2026-09-25): the windows, as he will live them. */
class ClassQuietTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val tuesday = LocalDate.of(2026, 10, 6)

    private fun at(h: Int, m: Int) = tuesday.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private val slots =
        listOf(
            CachedSlot("a", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", zone.id),
            CachedSlot("b", "c", "COSC 461", "Nets", 1, "08:00", "10:00", "SRP R403", zone.id),
            CachedSlot("c", "c", "COSC 472", "AI", 3, "10:00", "12:00", "SGT1", zone.id), // Thursday's
        )

    @Test
    fun `today's classes are the windows, in order, and only today's`() {
        val w = ClassQuiet.windows(slots, emptyList(), tuesday, zone)
        assertEquals(listOf(ClassQuiet.Window(at(8, 0), at(10, 0)), ClassQuiet.Window(at(16, 0), at(18, 0))), w)
        assertTrue(ClassQuiet.inClass(w, at(9, 59)))
        assertFalse("the end is out", ClassQuiet.inClass(w, at(10, 0)))
        assertFalse(ClassQuiet.inClass(w, at(12, 0)))
    }

    @Test
    fun `a cancelled class is no window and a moved one is where it went`() {
        val changes =
            listOf(
                ScheduleChangeRow(unit = "COSC 461", kind = ScheduleChange.Kind.CANCELLED.name, date = "2026-10-06", time = null, venue = null, source = "g", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0),
                ScheduleChangeRow(unit = "COSC 464", kind = ScheduleChange.Kind.MOVED.name, date = "2026-10-06", time = "14:00", venue = null, source = "g", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0),
            )
        assertEquals(listOf(ClassQuiet.Window(at(14, 0), at(16, 0))), ClassQuiet.windows(slots, changes, tuesday, zone))
    }

    @Test
    fun `a class he is skipping is no window`() {
        assertEquals(listOf(ClassQuiet.Window(at(16, 0), at(18, 0))), ClassQuiet.windows(slots, emptyList(), tuesday, zone, skipped = setOf("b")))
    }

    @Test
    fun `an event is not a class — it makes no silence window`() {
        val changes =
            listOf(
                ScheduleChangeRow(unit = "GDG", kind = ScheduleChange.Kind.EVENT.name, date = "2026-10-06", time = "13:00", venue = "Online", source = "cal", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0),
            )
        val w = ClassQuiet.windows(slots, changes, tuesday, zone)
        assertEquals(listOf(ClassQuiet.Window(at(8, 0), at(10, 0)), ClassQuiet.Window(at(16, 0), at(18, 0))), w)
        assertFalse("an event does not put the phone 'in class'", ClassQuiet.inClass(w, at(13, 30)))
    }

    @Test
    fun `a midnight event silences nothing — no 00_00 window eating late reminders`() {
        val changes =
            listOf(
                ScheduleChangeRow(unit = "PRACTICAL", kind = ScheduleChange.Kind.EVENT.name, date = "2026-10-06", time = "00:00", venue = "Engineering drawing room", source = "cal", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0),
            )
        val w = ClassQuiet.windows(slots, changes, tuesday, zone)
        assertFalse(ClassQuiet.inClass(w, at(0, 30)))
        assertFalse(ClassQuiet.inClass(w, at(1, 0)))
    }
}
