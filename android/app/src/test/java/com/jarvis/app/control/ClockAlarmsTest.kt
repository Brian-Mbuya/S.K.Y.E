package com.jarvis.app.control

import com.jarvis.app.control.ClockAlarms.Verdict
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Test

/** 15 Oct brief: asked is not set; one authority rings each wake-up. */
class ClockAlarmsTest {
    private val at = 1_800_000_000_000L
    private val min = 60_000L

    @Test
    fun `the clock app's alarm is confirmed only when it is the phone's next alarm at that time`() {
        assertEquals(Verdict.VERIFIED, ClockAlarms.judge(at, nextIsOurs = false, at = at))
        assertEquals(Verdict.VERIFIED, ClockAlarms.judge(at + 30_000L, nextIsOurs = false, at = at))
        // Nothing set, or the next alarm comes after it: the Clock app never stored it, Skye must ring it.
        assertEquals(Verdict.MISSING, ClockAlarms.judge(null, nextIsOurs = false, at = at))
        assertEquals(Verdict.MISSING, ClockAlarms.judge(at + 90 * min, nextIsOurs = false, at = at))
        // Only Skye's own alarms ahead: the Clock app does not have it.
        assertEquals(Verdict.MISSING, ClockAlarms.judge(at, nextIsOurs = true, at = at))
        // An earlier alarm hides it: no verdict yet, never a false "missing" that would ring twice.
        assertEquals(Verdict.UNKNOWN, ClockAlarms.judge(at - 60 * min, nextIsOurs = false, at = at))
        assertEquals(Verdict.UNKNOWN, ClockAlarms.judge(at - 60 * min, nextIsOurs = true, at = at))
    }

    @Test
    fun `repeat days go to the clock app in its own numbering`() {
        assertEquals(arrayListOf(2, 3, 4, 5, 6), ClockAlarms.calendarDays(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)))
        assertEquals(arrayListOf(1, 7), ClockAlarms.calendarDays(setOf(DayOfWeek.SUNDAY, DayOfWeek.SATURDAY)))
    }
}
