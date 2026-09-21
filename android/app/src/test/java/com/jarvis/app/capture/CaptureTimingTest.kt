package com.jarvis.app.capture

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.Routine
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A reminder with no clock time fires from what Jarvis knows (2026-09-21:
 * "wake me up tomorrow" landed at 09:00, in the middle of COSC 472).
 */
class CaptureTimingTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    // Monday 21 September 2026, 21:49 — Brian's evening.
    private val monday = ZonedDateTime.of(2026, 9, 21, 21, 49, 0, 0, nairobi)
    private val today: LocalDate = monday.toLocalDate()

    // Tuesday: COSC 472 at 07:00.
    private val slots = listOf(CachedSlot("s", "c", "COSC 472", "IS", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"))

    private fun fire(text: String, now: ZonedDateTime = monday) =
        CaptureViewModel.fireAt(CaptureParser.parse(text, now.toLocalDate())!!, now, Routine(), slots)

    @Test
    fun `wake me up tomorrow is the routine's wake time, not nine o'clock`() {
        // 07:00 class: up 75 min before, 05:45.
        assertEquals(ZonedDateTime.of(2026, 9, 22, 5, 45, 0, 0, nairobi), fire("wake me up tomorrow"))
        // The same with no day said: tonight is over, so tomorrow.
        assertEquals(ZonedDateTime.of(2026, 9, 22, 5, 45, 0, 0, nairobi), fire("wake me up"))
        // A time said wins.
        assertEquals(LocalTime.of(5, 30), fire("wake me up at 5:30").toLocalTime())
    }

    @Test
    fun `a plain reminder with no time avoids the class that would be running at nine`() {
        // Tuesday 09:00 is inside COSC 472 (07:00–10:00): five minutes after it ends.
        assertEquals(ZonedDateTime.of(2026, 9, 22, 10, 5, 0, 0, nairobi), fire("call mum tomorrow"))
        // Wednesday has no class at nine here: nine it is.
        assertEquals(LocalTime.of(9, 0), fire("call mum wednesday").toLocalTime())
    }

    @Test
    fun `a part of the day is a time`() {
        val afternoon = monday.withHour(11)
        assertEquals(LocalTime.of(20, 0), fire("buy milk tonight", afternoon).toLocalTime())
        assertEquals(today, fire("buy milk tonight", afternoon).toLocalDate())
        assertEquals(LocalTime.of(14, 0), fire("print the logbook this afternoon", afternoon).toLocalTime())
        // Tomorrow morning: half an hour after the 05:45 wake.
        assertEquals(ZonedDateTime.of(2026, 9, 22, 6, 15, 0, 0, nairobi), fire("pack the charger tomorrow morning"))
        assertEquals(CaptureKind.REMINDER, CaptureParser.parse("buy milk tonight", today)!!.kind)
        assertEquals("buy milk", CaptureParser.parse("buy milk tonight", today)!!.title)
    }
}
