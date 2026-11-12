package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No fixed timetable (2026-11-03, Brian: "remove the static timetable coz most classes are decided through whatsapp"):
 * a timetable row is a class only on a day the class group announced it.
 */
class AnnouncedTest {
    private val tuesday = LocalDate.of(2026, 11, 3)
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String? = null) =
        CachedSlot("id-$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    // His Dell timetable as seeded on 2026-10-27.
    private val timetable =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00"),
            slot("COSC 464", 2, "16:00", "19:00"),
            slot("COSC 451", 4, "07:00", "10:00"),
        )

    private fun row(kind: ScheduleChange.Kind, unit: String, date: LocalDate, time: String? = null, source: String = "EB1/CS/23 · Kelvin") =
        ScheduleChangeRow(id = 9, unit = unit, kind = kind.name, date = date.toString(), time = time, venue = null, source = source, excerpt = "x", confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)

    @Test
    fun `nothing announced is no class at all - the 07 00 COSC 472 is gone`() {
        val week = Announced.week(timetable, tuesday, Announced.heard(emptyList(), emptyList()))
        assertTrue(week.toString(), week.isEmpty())
        assertTrue(ScheduleEngine.today(ClassChanges.apply(week, tuesday, emptyList()), tuesday.atTime(6, 0).atZone(zone)).isEmpty())
    }

    @Test
    fun `a class the group confirmed is on that day, and only that day`() {
        val week = Announced.week(timetable, tuesday, Announced.heard(listOf("class:COSC 428:2026-11-04"), emptyList()))
        assertEquals(listOf("COSC 428"), week.map { it.courseCode })
        val wed = ScheduleEngine.today(ClassChanges.apply(week, tuesday.plusDays(1), emptyList()), tuesday.plusDays(1).atTime(8, 0).atZone(zone))
        assertEquals("10:00", wed.single().start.toLocalTime().toString())
    }

    @Test
    fun `an extra class announced for a unit with no row that day becomes a block`() {
        val thursday = tuesday.plusDays(2)
        val accepted = listOf(row(ScheduleChange.Kind.EXTRA, "COSC 482", thursday, "08:00"))
        val week = Announced.week(timetable, tuesday, Announced.heard(emptyList(), accepted))
        // A unit with no timetable row has no zone of its own: the announcement is in the phone's own time. Asked in
        // Nairobi, this passed on his Dell and failed on every CI run (UTC) from 2026-10-30: 08:00 read back as 11:00.
        val day = ScheduleEngine.today(ClassChanges.apply(week, thursday, accepted), thursday.atTime(7, 0).atZone(ZoneId.systemDefault()))
        assertEquals("COSC 482", day.single().code)
        assertEquals("08:00", day.single().start.toLocalTime().toString())
    }

    @Test
    fun `a moved class is heard and lands at its new time`() {
        val accepted = listOf(row(ScheduleChange.Kind.MOVED, "COSC 472", tuesday, "14:00"))
        val week = Announced.week(timetable, tuesday, Announced.heard(emptyList(), accepted))
        val day = ScheduleEngine.today(ClassChanges.apply(week, tuesday, accepted), tuesday.atTime(7, 0).atZone(zone))
        assertEquals("14:00", day.single().start.toLocalTime().toString())
    }

    @Test
    fun `the class group's word applies at once, anyone else's waits for a card`() {
        val change = ScheduleChange(ScheduleChange.Kind.EXTRA, "COSC 451", tuesday.plusDays(1), java.time.LocalTime.of(8, 0), null, "EB1/CS/23: Kelvin", "Cosc 451 tomorrow 8am", 0.8)
        assertTrue(Trust.applies(change, Consequence.Outcome.NEW, emptyList()))
        assertFalse(Trust.applies(change.copy(source = "Chuka Love Fellowship: Jose"), Consequence.Outcome.NEW, emptyList()))
        // Inferred (no unit named) stays a card even from the group.
        assertFalse(Trust.applies(change.copy(confidence = 0.6), Consequence.Outcome.NEW, emptyList()))
    }
}
