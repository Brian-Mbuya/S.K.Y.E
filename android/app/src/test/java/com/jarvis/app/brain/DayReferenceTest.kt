package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian's pack, brief 01 C (2026-10-19): his "tomorrow" when he is still up after midnight. Sat 17 Oct 2026. */
class DayReferenceTest {
    private val sat = LocalDate.of(2026, 10, 17)
    private val sun = sat.plusDays(1)
    private val mon = sat.plusDays(2)

    private fun at(day: LocalDate, h: Int, m: Int = 0) = day.atTime(h, m)

    private fun date(text: String, now: LocalDateTime, lastWake: LocalDateTime?) = DayReference.parse(text, DayReference.of(now, lastWake))?.date

    // He woke on Saturday morning and has not slept since.
    private val wokeSat = at(sat, 9)

    @Test
    fun `Saturday 23-50 before sleep - tomorrow is Sunday`() {
        assertEquals(sun, date("gym tomorrow at 10am", at(sat, 23, 50), wokeSat))
        assertFalse(DayReference.of(at(sat, 23, 50), wokeSat).shifted)
    }

    @Test
    fun `Sunday 00-30 still up from Saturday - tomorrow is still Sunday`() {
        val ref = DayReference.of(at(sun, 0, 30), wokeSat)
        assertTrue(ref.shifted)
        assertEquals(sat, ref.today)
        assertEquals(sun, date("gym tomorrow at 10am", at(sun, 0, 30), wokeSat))
        assertEquals(sun, date("kesho asubuhi call mum", at(sun, 0, 30), wokeSat))
        assertEquals(sun, date("tomorrow morning revise 435", at(sun, 0, 30), wokeSat))
        // Today, tonight and leo already mean the calendar day that has begun.
        assertEquals(sun, date("today 2pm laundry", at(sun, 0, 30), wokeSat))
        assertEquals(sun, date("leo saa nane laundry", at(sun, 0, 30), wokeSat))
        // The day after tomorrow counts from the same awake day.
        assertEquals(mon, date("keshokutwa submit report", at(sun, 0, 30), wokeSat))
    }

    @Test
    fun `the resolved date is said on the chip when the reference moved`() {
        val c = DayReference.parse("gym tomorrow at 10am", DayReference.of(at(sun, 0, 30), wokeSat))!!
        assertEquals("Sun 18 Oct · you're still up from Saturday", c.dayLabel)
        assertEquals(LocalTime.of(10, 0), c.time)
    }

    @Test
    fun `Sunday 05-30 after sleep - tomorrow is Monday`() {
        assertEquals(mon, date("gym tomorrow at 10am", at(sun, 5, 30), at(sun, 5, 10)))
        // From 05:00 the clock decides even with no night recorded.
        assertEquals(mon, date("gym tomorrow at 10am", at(sun, 5, 30), null))
    }

    @Test
    fun `he slept and woke after midnight - the calendar decides`() {
        assertEquals(mon, date("gym tomorrow at 10am", at(sun, 3, 0), at(sun, 2, 45)))
    }

    @Test
    fun `an afternoon wake is the calendar day`() {
        assertEquals(mon, date("gym tomorrow at 10am", at(sun, 15, 0), at(sun, 14, 20)))
    }

    @Test
    fun `no sleep signal at all - before five is still the evening before`() {
        assertEquals(sun, date("gym tomorrow at 10am", at(sun, 1, 15), null))
    }

    @Test
    fun `explicit dates and weekdays are never shifted`() {
        val now = at(sun, 0, 30)
        assertEquals(LocalDate.of(2026, 10, 24), date("COSC 435 CAT 24 October", now, wokeSat))
        assertEquals(LocalDate.of(2026, 10, 24), date("COSC 435 CAT 24/10/2026", now, wokeSat))
        assertEquals(mon, date("gym monday 6pm", now, wokeSat))
        assertEquals(null, DayReference.parse("gym monday 6pm", DayReference.of(now, wokeSat))?.dayLabel?.takeIf { it.contains("still up") })
    }

    @Test
    fun `a wake recorded after now is not a sleep since midnight`() {
        assertTrue(DayReference.of(at(sun, 0, 30), at(sun, 9, 0)).shifted)
    }
}
