package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The day as it stands (roadmap M2, the canvas's `resolveDay`): a cancelled class is kept and marked, never silently
 * gone, and nothing that picks NOW or NEXT, rings or plans ever sees it as on.
 */
class ResolveDayTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    // Wednesday 21 October 2026: COSC 428 10:00, COSC 435 13:00, COSC 464 16:00.
    private val wednesday = LocalDate.of(2026, 10, 21)
    private val slots =
        listOf(
            CachedSlot("w428", "c1", "COSC 428", "OS", 2, "10:00", "13:00", "SRP B01C", "Africa/Nairobi"),
            CachedSlot("w435", "c2", "COSC 435", "SE", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
            CachedSlot("w464", "c3", "COSC 464", "CG", 2, "16:00", "19:00", "SRP B01A", "Africa/Nairobi"),
            CachedSlot("f451", "c4", "COSC 451", "AI", 4, "07:00", "10:00", "BSL303", "Africa/Nairobi"),
        )

    private fun change(id: Long, kind: ScheduleChange.Kind, unit: String, time: String? = null, venue: String? = null, source: String = "You", status: String = ScheduleChangeRow.ACCEPTED) =
        ScheduleChangeRow(id = id, unit = unit, kind = kind.name, date = wednesday.toString(), time = time, venue = venue, source = source, excerpt = "x", confidence = 1.0, status = status, createdAt = id, decidedAt = id)

    private fun at(h: Int, m: Int = 0): ZonedDateTime = wednesday.atTime(h, m).atZone(zone)

    @Test
    fun `a class cancelled at NOW is kept as cancelled, and NOW is the next one on`() {
        val off = listOf(change(5, ScheduleChange.Kind.CANCELLED, "COSC 428"))
        val day = ClassChanges.resolveDay(slots, wednesday, off)
        assertEquals(listOf("COSC 428", "COSC 435", "COSC 464"), day.map { it.slot.courseCode })
        val c428 = day.first()
        assertTrue(c428.cancelled)
        assertEquals(5L, c428.changeId)
        assertEquals("You", c428.source)
        // Friday's class is not Wednesday's day.
        assertFalse(day.any { it.slot.courseCode == "COSC 451" })
        // At 10:30 the class that is on is none; the next is COSC 435 — never the cancelled 428.
        val on = ScheduleEngine.today(ClassChanges.apply(slots, wednesday, off), at(10, 30))
        assertEquals(listOf("COSC 435", "COSC 464"), on.map { it.code })
        assertNull(on.firstOrNull { !it.start.isAfter(at(10, 30)) && it.end.isAfter(at(10, 30)) })
        // Undo: the same change no longer accepted, and 428 is on again everywhere.
        val undone = listOf(change(5, ScheduleChange.Kind.CANCELLED, "COSC 428", status = ScheduleChangeRow.IGNORED))
        assertTrue(ClassChanges.resolveDay(slots, wednesday, undone).none { it.cancelled })
        assertEquals("COSC 428", ScheduleEngine.today(ClassChanges.apply(slots, wednesday, undone), at(10, 30)).first().code)
    }

    @Test
    fun `a moved class starts when it was moved to, keeps its length, and says it moved`() {
        val moved = listOf(change(6, ScheduleChange.Kind.MOVED, "COSC 435", time = "14:00", source = "CS Year 4 · Kelvin"))
        val day = ClassChanges.resolveDay(slots, wednesday, moved)
        val c435 = day.single { it.slot.courseCode == "COSC 435" }
        assertEquals(ResolvedSlot.Status.MOVED, c435.status)
        assertEquals("14:00", c435.slot.startTime)
        assertEquals("17:00", c435.slot.endTime)
        assertEquals(6L, c435.changeId)
        assertEquals("CS Year 4 · Kelvin", c435.source)
        // In time order: the moved one still sits between 428 and 464.
        assertEquals(listOf("10:00", "14:00", "16:00"), day.map { it.slot.startTime })
        // A room change alone is on, at its new room; a room on a screen is online.
        val online = ClassChanges.resolveDay(slots, wednesday, listOf(change(7, ScheduleChange.Kind.VENUE, "COSC 464", venue = "Google Meet")))
        assertEquals(ResolvedSlot.Status.ONLINE, online.single { it.slot.courseCode == "COSC 464" }.status)
        assertEquals("Google Meet", online.single { it.slot.courseCode == "COSC 464" }.slot.venue)
    }

    @Test
    fun `the last class of the day cancelled leaves the day ending earlier, and the apply view agrees`() {
        val off = listOf(change(8, ScheduleChange.Kind.CANCELLED, "COSC 464"))
        val day = ClassChanges.resolveDay(slots, wednesday, off)
        assertTrue(day.last().cancelled)
        val on = ScheduleEngine.today(ClassChanges.apply(slots, wednesday, off), at(17))
        assertEquals("COSC 435", on.last().code)
        assertTrue(on.none { it.end.isAfter(at(17)) })
        // What apply returns is resolve less the cancelled, for every weekday.
        val applied = ClassChanges.apply(slots, wednesday, off).map { it.id }.toSet()
        assertEquals(setOf("w428", "w435", "f451"), applied)
        // A change nobody accepted bends nothing.
        val proposed = listOf(change(9, ScheduleChange.Kind.CANCELLED, "COSC 435", status = ScheduleChangeRow.PROPOSED))
        assertTrue(ClassChanges.resolveDay(slots, wednesday, proposed).none { it.cancelled })
    }

    @Test
    fun `an event said off is kept as cancelled, not dropped`() {
        val event = change(10, ScheduleChange.Kind.EVENT, "Rotaract", time = "19:00", source = "Rotaract Chuka")
        val off = change(11, ScheduleChange.Kind.CANCELLED, "Rotaract", source = "Rotaract Chuka").copy(createdAt = 20)
        val day = ClassChanges.resolveDay(slots, wednesday, listOf(event, off))
        val rotaract = day.single { it.slot.id == "event:10" }
        assertTrue(rotaract.cancelled)
        assertEquals(11L, rotaract.changeId)
        assertFalse(ClassChanges.apply(slots, wednesday, listOf(event, off)).any { it.id == "event:10" })
    }

    @Test
    fun `a countdown poster is never an event on the day`() {
        val junk = change(12, ScheduleChange.Kind.EVENT, "ONE More DAY TO GO", time = "04:00", source = "GDG Core Team 26/27 · Isaac Kahura")
        val real = change(13, ScheduleChange.Kind.EVENT, "GDG sync", time = "20:30", source = "GDG Core Team 26/27 · Isaac Kahura")
        val day = ClassChanges.resolveDay(slots, wednesday, listOf(junk, real))
        assertTrue(day.none { it.slot.id == "event:12" })
        assertTrue(day.any { it.slot.id == "event:13" })
        assertTrue(ClassChanges.countdown("3 days left!"))
        assertFalse(ClassChanges.countdown("Rotaract fellowship"))
    }

    @Test
    fun `a day named in undated coursework is worked out to confirm, never assumed`() {
        val cw = Coursework("COSC 435", "CAT/test Monday", "", null, null, false, "t1", null)
        // Thursday 22 October: the next Monday is the 26th.
        assertEquals(LocalDate.of(2026, 10, 26) to "Monday", CourseworkBook.inferredDay(cw, LocalDate.of(2026, 10, 22)))
        // On the Monday itself, that Monday.
        assertEquals(LocalDate.of(2026, 10, 26), CourseworkBook.inferredDay(cw, LocalDate.of(2026, 10, 26))!!.first)
        // A date already known is not guessed over; no day named, nothing to guess.
        assertNull(CourseworkBook.inferredDay(cw.copy(due = LocalDate.of(2026, 10, 30).atTime(23, 59)), LocalDate.of(2026, 10, 22)))
        assertNull(CourseworkBook.inferredDay(cw.copy(label = "assignment"), LocalDate.of(2026, 10, 22)))
    }
}
