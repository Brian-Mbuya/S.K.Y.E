package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Kenya's public holidays without the internet (2026-10-19, Brian: "tomorrow is a holiday which i never knew about"). */
class KenyaHolidaysTest {
    @Test
    fun `the fixed days, Easter, and a Sunday holiday moving to Monday`() {
        assertEquals("Mashujaa Day", KenyaHolidays.on(LocalDate.of(2026, 10, 20))?.name)
        assertEquals(LocalDate.of(2026, 4, 5), KenyaHolidays.easter(2026))
        assertEquals("Good Friday", KenyaHolidays.on(LocalDate.of(2026, 4, 3))?.name)
        assertEquals("Easter Monday", KenyaHolidays.on(LocalDate.of(2026, 4, 6))?.name)
        // Madaraka Day 2025 fell on a Sunday: the Monday is off.
        assertEquals("Madaraka Day (observed)", KenyaHolidays.on(LocalDate.of(2025, 6, 2))?.name)
        assertNull(KenyaHolidays.on(LocalDate.of(2026, 10, 21)))
    }

    @Test
    fun `the evening before, once, even with no holidays calendar`() {
        val eve = ZonedDateTime.of(2026, 10, 19, 19, 0, 0, 0, ZoneId.of("Africa/Nairobi"))
        val n = Holidays.eve(eve, emptyList())!!
        assertEquals("holiday-eve:2026-10-20", n.key)
        assertEquals("Tomorrow is Mashujaa Day", n.title)
        assertNull(Holidays.eve(eve.withHour(9), emptyList()))
    }
}
