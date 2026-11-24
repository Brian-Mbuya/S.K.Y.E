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

    @Test
    fun `an event said off leaves the day, a new time moves it, and one event from two chats is one`() {
        // 2026-10-09: "Game" (Davis, 13:30) said off twice stayed on the day; the family meeting was on it twice.
        val day = LocalDate.of(2026, 10, 9)
        fun ev(id: Long, unit: String, time: String?, source: String, at: Long, kind: ScheduleChange.Kind = ScheduleChange.Kind.EVENT) =
            ScheduleChangeRow(id = id, unit = unit, kind = kind.name, date = day.toString(), time = time, venue = null, source = source, excerpt = unit, confidence = 0.6, status = ScheduleChangeRow.ACCEPTED, createdAt = at, decidedAt = at)
        val game = ev(38, "Game", "13:30", "Davis · Davis", 1)
        assertTrue(ClassChanges.apply(slots, day, listOf(game)).any { it.courseCode == "Game" })
        val off = ev(41, "Game", null, "You", 2, ScheduleChange.Kind.CANCELLED)
        assertTrue(ClassChanges.apply(slots, day, listOf(game, off)).none { it.courseCode == "Game" })
        val later = ev(42, "Game", "15:00", "Davis · Davis", 3, ScheduleChange.Kind.MOVED)
        assertEquals("15:00", ClassChanges.apply(slots, day, listOf(game, later)).single { it.courseCode == "Game" }.startTime)
        val family = listOf(ev(12, "Ruth Mulaya Meeting", "09:00", "Ruth Mulaya's family · Linet", 1), ev(13, "Family meeting", "09:00", "Ruth Mulaya's family · Mum", 2))
        assertEquals(1, ClassChanges.apply(slots, day, family).count { it.id.startsWith("event:") })
    }

    // --- 2026-09-25, Brian's EB1/CS/23 group, as it was written ------------------------------

    /** Friday 25 September: COSC 451 in the morning; COSC 472 meets on Tuesdays, so Friday's is an extra. */
    private val friday = LocalDate.of(2026, 9, 25)
    private val fridaySlots = slots + CachedSlot("f", "c4", "COSC 451", "AI", 4, "07:00", "10:00", "BSL 303", "Africa/Nairobi")

    private fun row(id: Long, kind: ScheduleChange.Kind, unit: String, date: LocalDate, time: String? = null, venue: String? = null) =
        ScheduleChangeRow(id = id, unit = unit, kind = kind.name, date = date.toString(), time = time, venue = venue, source = "EB1/CS/23", excerpt = "x", confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)

    @Test
    fun `a room is read whatever its building, and a new start with a room is a move`() {
        // Yesterday's list made today's 10:00 COSC 472 an extra class he accepted.
        val accepted = listOf(row(7, ScheduleChange.Kind.EXTRA, "COSC 472", friday, "10:00", "BSR 403"))
        val known = ClassChanges.withExtras(fridaySlots, accepted, friday)
        val venue = ClassChanges.detect("EB1/CS/23", "Cosc 472 venue will be SGT1 ....10AM", known, friday)!!
        assertEquals(ScheduleChange.Kind.VENUE, venue.kind)
        assertEquals("SGT1", venue.venue)
        assertEquals("today, the extra class — not Tuesday", friday, venue.date)
        assertEquals("COSC 472 today in SGT1?", venue.headline(friday))

        val moved = ClassChanges.detect("EB1/CS/23", "Cosc 451  lab 4 ....... from 7:20 am", known, friday)!!
        assertEquals(ScheduleChange.Kind.MOVED, moved.kind)
        assertEquals(LocalTime.of(7, 20), moved.time)
        assertEquals("LAB 4", moved.venue)

        // A room with a space or a dash; his own rooms in his own spelling; never a unit code or a time.
        assertEquals("SGT 1", ClassChanges.detect("g", "COSC 434 venue: sgt 1", slots, monday)!!.venue)
        assertEquals("LT 2", ClassChanges.detect("g", "COSC 434 will be in LT-2 today", slots, monday)!!.venue)
        assertEquals("SRP R403", ClassChanges.detect("g", "COSC 434 venue changed to srpr403", slots, monday)!!.venue)
        assertNull(ClassChanges.detect("g", "COSC 434 venue same as COSC 435 at 10am", slots, monday)?.venue)
    }

    @Test
    fun `a room said about an extra class moves the extra class`() {
        val accepted =
            listOf(
                row(7, ScheduleChange.Kind.EXTRA, "COSC 472", friday, "10:00", "BSR 403"),
                row(8, ScheduleChange.Kind.VENUE, "COSC 472", friday, "10:00", "SGT1"),
                row(9, ScheduleChange.Kind.MOVED, "COSC 451", friday, "07:20", "LAB 4"),
            )
        val day = ClassChanges.apply(fridaySlots, friday, accepted).filter { it.weekday == 4 }
        assertEquals("SGT1", day.single { it.courseCode == "COSC 472" }.venue)
        val lab = day.single { it.courseCode == "COSC 451" }
        assertEquals(Triple("07:20", "10:20", "LAB 4"), Triple(lab.startTime, lab.endTime, lab.venue))
        // Other days keep their own classes.
        assertEquals(1, ClassChanges.apply(fridaySlots, friday, accepted).count { it.weekday == 1 })
    }

    @Test
    fun `a change is as loud as its class is near`() {
        val zone = java.time.ZoneId.of("Africa/Nairobi")
        val venue = row(8, ScheduleChange.Kind.VENUE, "COSC 472", friday, "10:00", "SGT1").copy(status = ScheduleChangeRow.PROPOSED)
        fun at(h: Int, m: Int = 0) = friday.atTime(h, m).atZone(zone)
        val soon = InterventionEngine.forChange(venue, at(7, 45), fridaySlots)
        assertEquals(Urgency.URGENT, soon.urgency)
        assertEquals("COSC 472 today in SGT1?", soon.title)
        assertTrue(soon.body.endsWith(" · class at 10:00"))
        assertEquals(Urgency.HIGH, InterventionEngine.forChange(venue, at(6, 0), fridaySlots).urgency)
        assertEquals(Urgency.NORMAL, InterventionEngine.forChange(venue, at(6, 0).minusDays(1), fridaySlots).urgency)
        assertTrue(InterventionEngine.forChange(venue, at(6, 0).minusDays(1), fridaySlots).title.contains("tomorrow"))
        // Past its class by more than half an hour: not urgent any more.
        assertEquals(Urgency.HIGH, InterventionEngine.forChange(venue, at(10, 45), fridaySlots).urgency)
        // No clock known: the old card.
        assertEquals(Urgency.NORMAL, InterventionEngine.forChange(venue).urgency)
    }

    /** 2026-11-24, his class chat at 15:29: "We might have cosc 434 physically at 4pm, stay tuned for details!" */
    @Test
    fun `we might have a class physically at a time is that class, today`() {
        val tue = ClassChanges.detect("EB1/CS/23", "We might have cosc 434 physically at 4pm, stay tuned for details!", slots, monday.plusDays(1))!!
        assertEquals(ScheduleChange.Kind.EXTRA, tue.kind)
        assertEquals("COSC 434", tue.unit)
        assertEquals(LocalTime.of(16, 0), tue.time)
        assertEquals(monday.plusDays(1), tue.date)
        // On its own day it is the class moved to that time.
        val mon = detect("We might have cosc 434 physically at 4pm, stay tuned for details!")!!
        assertEquals(ScheduleChange.Kind.MOVED, mon.kind)
        assertEquals(monday, mon.date)
    }

    /** 2026-11-24, 21:59 in his class chat: the rep's line with a second sentence after it. */
    @Test
    fun `the rep's line with more after it is still the class at that time`() {
        val c = ClassChanges.detect("EB1/CS/23", "COSC 434 Kesho 8am. Get ready to present your group project", slots, monday.minusDays(1))!!
        assertEquals(ScheduleChange.Kind.MOVED, c.kind)
        assertEquals("COSC 434", c.unit)
        assertEquals(monday, c.date)
        assertEquals(LocalTime.of(8, 0), c.time)
    }

    /** 2026-11-24, 17:30: "Cosc 464 cat 2nd dec" is a CAT on Wed 2 Dec. */
    @Test
    fun `a CAT with a date keeps its date`() {
        val c = detect("Cosc 434 cat 2nd dec")!!
        assertEquals(ScheduleChange.Kind.ASSESSMENT, c.kind)
        assertEquals(LocalDate.of(2026, 12, 2), c.date)
    }
}
