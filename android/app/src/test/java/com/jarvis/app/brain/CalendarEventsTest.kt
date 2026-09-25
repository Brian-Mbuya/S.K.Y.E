package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** His calendars in the one context, on the phone alone (2026-09-25). */
class CalendarEventsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 6, 14, 30, 0, 0, zone) // a Tuesday
    private fun at(h: Int, m: Int, days: Long = 0) = now.toLocalDate().plusDays(days).atTime(h, m).atZone(zone)
    private val tuesday = CachedSlot("s", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", "Africa/Nairobi")
    private fun event(title: String, start: ZonedDateTime, end: ZonedDateTime, allDay: Boolean = false, busy: Boolean = true, id: Long = title.hashCode().toLong()) =
        CalendarEvent(id, title, start, end, allDay, location = null, calendar = "brian@gmail.com", busy = busy)

    @Test
    fun `a class his calendar repeats is left to the timetable`() {
        val copy = event("COSC464 lecture", at(16, 0), at(18, 0))
        val other = event("Dev Club briefing", at(17, 0), at(18, 0))
        val elsewhere = event("COSC 464 group work", at(19, 0), at(20, 0))
        assertTrue(CalendarEvents.duplicatesClass(copy, listOf(tuesday)))
        assertEquals(listOf("Dev Club briefing", "COSC 464 group work"), CalendarEvents.relevant(listOf(copy, other, elsewhere), listOf(tuesday), now).map { it.title })
        // What is already over is not his to keep in mind.
        assertTrue(CalendarEvents.relevant(listOf(event("Breakfast meeting", at(8, 0), at(9, 0))), emptyList(), now).isEmpty())
    }

    @Test
    fun `only timed events that show him busy keep the planner off`() {
        val busy =
            CalendarEvents.busyByDay(
                listOf(
                    event("Meeting", at(10, 0, 1), at(11, 0, 1)),
                    event("Birthday", at(0, 0, 1), at(0, 0, 2), allDay = true),
                    event("Holiday (free)", at(12, 0, 1), at(13, 0, 1), busy = false),
                    event("Night bus", at(23, 0, 2), at(1, 0, 3)),
                ),
                zone,
            )
        assertEquals(listOf(LocalTime.of(10, 0) to LocalTime.of(11, 0)), busy[now.toLocalDate().plusDays(1)])
        // Over midnight: the rest of one day and the start of the next.
        assertEquals(listOf(LocalTime.of(23, 0) to LocalTime.of(23, 59)), busy[now.toLocalDate().plusDays(2)])
        assertEquals(listOf(LocalTime.MIDNIGHT to LocalTime.of(1, 0)), busy[now.toLocalDate().plusDays(3)])
    }

    @Test
    fun `an all-day event is on its day but never the thing now, and a live event leads`() {
        val birthday = event("Mum's birthday", at(0, 0), at(0, 0, 1), allDay = true)
        val meeting = event("Supervisor meeting", at(14, 0), at(15, 0))
        val later = event("Dev Club briefing", at(3, 0, 3).withHour(17), at(3, 0, 3).withHour(18))
        val commitments = Headlines.calendar(listOf(birthday, meeting, later), listOf(tuesday), now).sortedBy { it.start }
        val allDay = commitments.single { it.title == "Mum's birthday" }
        assertTrue(allDay.allDay)
        assertFalse("an all-day event is never live", allDay.isLive(now))
        assertEquals("Supervisor meeting", Headlines.lead(commitments, now)!!.title)
        assertTrue("today's list keeps the all-day event", Headlines.today(commitments, now).any { it.title == "Mum's birthday" })
        // Three days out, an event is news, like a deadline or a reminder.
        assertEquals(listOf("Dev Club briefing"), Headlines.ahead(commitments, now).map { it.title })
        assertEquals(Commitment.Kind.EVENT, commitments.first().kind)
    }
}
