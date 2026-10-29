package com.jarvis.app.capture

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Today's weekday at a time already gone is next week's (2026-10-14, the robot on his phone: "CAT ya 434 ni
 * Jumatano saa tatu asubuhi", typed on a Wednesday at 17:00, was dated that morning, eight hours past).
 */
class WeekdayGoneTest {
    private val wednesday = LocalDate.of(2026, 10, 14)
    private val fivePm = LocalDateTime.of(wednesday, LocalTime.of(17, 0))

    private fun parse(text: String, at: LocalDateTime = fivePm) = CaptureParser.parse(text, wednesday, setOf("COSC 434", "COSC 451"), clock = at)!!

    @Test
    fun `a weekday that is today at a past time is next week`() {
        assertEquals(LocalDate.of(2026, 10, 21), parse("CAT ya 434 ni Jumatano saa tatu asubuhi").date)
        assertEquals(LocalDate.of(2026, 10, 21), parse("COSC 451 assignment due Wednesday 9am").date)
    }

    @Test
    fun `later today, today and the word today stay today`() {
        assertEquals(wednesday, parse("COSC 451 assignment due Wednesday 8pm").date)
        assertEquals(wednesday, parse("CAT ya 434 ni Jumatano saa tatu asubuhi", LocalDateTime.of(wednesday, LocalTime.of(7, 0))).date)
        assertEquals(wednesday, parse("remind me today at 9am to call mum").date)
    }
}
