package com.jarvis.app.brain

import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His nights as the phone read them (dump, 2026-11-03); each dated by the morning he woke. */
class SleepCardTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun night(date: String, bed: String, wake: String, minutes: Int) = SleepNight(LocalDate.parse(date), LocalTime.parse(bed), LocalTime.parse(wake), minutes)

    private val nights =
        listOf(
            night("2026-10-29", "01:59", "09:30", 442),
            night("2026-10-31", "02:37", "07:03", 264),
            night("2026-11-01", "02:26", "10:02", 444),
            night("2026-11-02", "03:47", "08:31", 271),
        )

    private fun at(date: String, h: Int, m: Int) = ZonedDateTime.of(LocalDate.parse(date).atTime(h, m), zone)

    @Test
    fun `Fri 30 Oct, still up at 04 00 - not Thursday's night as last night, and not as usual`() {
        val card = SleepCard.of(nights.take(1), at("2026-10-30", 4, 0), awake = true)
        assertNull(card.night)
        assertEquals("TONIGHT", card.title)
        assertEquals("Still up at 04:00", card.verdict)
        assertTrue(card.note, card.note.contains("5h00 past 23:00"))
        assertTrue(card.note, card.note.contains("Wed night"))
    }

    @Test
    fun `later that day with no reading of the night, it says so`() {
        val card = SleepCard.of(nights.take(1), at("2026-10-30", 13, 0), awake = true)
        assertNull(card.night)
        assertEquals("No reading for last night yet", card.verdict)
    }

    @Test
    fun `asleep 01 59 is late, whatever his usual is`() {
        val card = SleepCard.of(nights.take(1), at("2026-10-29", 11, 0), awake = true)
        assertEquals(LocalDate.parse("2026-10-29"), card.night!!.date)
        assertEquals("Late", card.verdict)
        assertEquals(179L, card.lateBy)
        assertTrue(card.note, card.note.startsWith("Asleep 2h59 after 23:00"))
    }

    @Test
    fun `a short late night is called both`() {
        val card = SleepCard.of(nights, at("2026-11-02", 12, 0), awake = true)
        assertEquals("Late and short", card.verdict)
        assertTrue(card.note, card.note.contains("4h31 of 7 h"))
    }

    @Test
    fun `asleep by 23 00 for eight hours is on time`() {
        val card = SleepCard.of(listOf(night("2026-11-04", "22:50", "07:00", 490)), at("2026-11-04", 8, 0), awake = true)
        assertEquals("On time", card.verdict)
        assertEquals(0L, card.lateBy)
    }
}
