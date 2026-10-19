package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A class on a public holiday is asked, never assumed (2026-10-19: Mashujaa Day and COSC 472 at 07:00). */
class HolidaysTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val mon = LocalDate.of(2026, 10, 19)
    private val tue = mon.plusDays(1)
    private val slots = listOf(CachedSlot("s472", "c472", "COSC 472", "COSC 472", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"))
    private fun allDay(day: LocalDate, title: String, cal: String) = CalendarEvent(1, title, day.atStartOfDay(zone), day.plusDays(1).atStartOfDay(zone), true, null, cal, busy = false)

    @Test
    fun `tomorrow's class on a public holiday is asked once`() {
        val asks = Holidays.asks(mon, listOf(allDay(tue, "Mashujaa Day", "Holidays in Kenya")), slots, emptyList()) { false }
        assertEquals(listOf("holiday:COSC 472:2026-10-20"), asks.map { it.id })
        assertEquals("Tue 20 Oct is Mashujaa Day: is COSC 472 at 07:00 still on?", Holidays.title(asks.single(), mon))
        assertTrue(Holidays.asks(mon, listOf(allDay(tue, "Mashujaa Day", "Holidays in Kenya")), slots, emptyList()) { true }.isEmpty())
    }

    @Test
    fun `an all-day event from another calendar is not a holiday`() {
        val nextMon = mon.plusDays(7)
        assertTrue(Holidays.asks(nextMon, listOf(allDay(nextMon.plusDays(1), "Mum's birthday", "brian@gmail.com")), slots, emptyList()) { false }.isEmpty())
    }
}
