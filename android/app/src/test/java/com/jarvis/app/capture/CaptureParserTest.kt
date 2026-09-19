package com.jarvis.app.capture

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The brief's acceptance line, and the rules around it. */
class CaptureParserTest {
    // Wednesday 2026-09-09.
    private val today = LocalDate.of(2026, 9, 9)
    private val units = setOf("COSC 434", "COSC 451", "COSC 464")

    @Test
    fun `cat 451 friday 2pm is a deadline on COSC 451 on Friday at 14 00`() {
        val c = CaptureParser.parse("cat 451 friday 2pm", today, units)!!
        assertEquals(CaptureKind.DEADLINE, c.kind)
        assertEquals("COSC 451", c.unitCode)
        assertEquals("CAT", c.deadlineKind)
        assertEquals(LocalDate.of(2026, 9, 11), c.date)
        assertEquals(DayOfWeek.FRIDAY, c.date!!.dayOfWeek)
        assertEquals(LocalTime.of(14, 0), c.time)
        assertEquals("Fri", c.dayLabel)
        assertEquals("CAT", c.title)
    }

    @Test
    fun `a time or the word remind makes a reminder`() {
        val call = CaptureParser.parse("Call mum 7pm", today, units)!!
        assertEquals(CaptureKind.REMINDER, call.kind)
        assertEquals(LocalTime.of(19, 0), call.time)
        assertEquals("Call mum", call.title)
        assertNull(call.date)

        val remind = CaptureParser.parse("remind me to print the logbook tomorrow", today)!!
        assertEquals(CaptureKind.REMINDER, remind.kind)
        assertEquals(today.plusDays(1), remind.date)
        assertEquals("Tomorrow", remind.dayLabel)
    }

    @Test
    fun `anything else is a task, never an error`() {
        val task = CaptureParser.parse("buy a new charger", today, units)!!
        assertEquals(CaptureKind.TASK, task.kind)
        assertEquals("buy a new charger", task.title)
        assertNull(task.unitCode)
        assertNull(CaptureParser.parse("   ", today))
    }

    @Test
    fun `a bare number is a unit only when the phone knows that unit`() {
        assertEquals("COSC 451", CaptureParser.parse("revise 451", today, units)!!.unitCode)
        assertNull(CaptureParser.parse("read 300 pages", today, units)!!.unitCode)
        assertEquals("read 300 pages", CaptureParser.parse("read 300 pages", today, units)!!.title)
        // Explicit codes work without a cache; unknown ones stay text with one.
        assertEquals("COSC 428", CaptureParser.parse("cosc 428 quiz", today)!!.unitCode)
        assertNull(CaptureParser.parse("cosc 428 quiz", today, units)!!.unitCode)
    }

    @Test
    fun `times come in the shapes people type`() {
        assertEquals(LocalTime.of(14, 0), CaptureParser.parse("x 14:00", today)!!.time)
        assertEquals(LocalTime.of(18, 30), CaptureParser.parse("x 6.30pm", today)!!.time)
        assertEquals(LocalTime.of(0, 15), CaptureParser.parse("x 12:15am", today)!!.time)
        assertEquals(LocalTime.of(12, 0), CaptureParser.parse("x 12pm", today)!!.time)
    }

    @Test
    fun `days resolve forward from today`() {
        // Today is Wednesday: "wed" is today, "tue" is next Tuesday.
        assertEquals(today, CaptureParser.parse("x wed", today)!!.date)
        assertEquals(LocalDate.of(2026, 9, 15), CaptureParser.parse("x tue", today)!!.date)
        assertEquals("Today", CaptureParser.parse("x tonight", today)!!.dayLabel)
        assertEquals(LocalDate.of(2026, 10, 17), CaptureParser.parse("x 17/10", today)!!.date)
        // A date already gone this year means next year.
        assertEquals(LocalDate.of(2027, 1, 5), CaptureParser.parse("x 5/1", today)!!.date)
    }

    @Test
    fun `an exam with no date is still a deadline and the title survives`() {
        val c = CaptureParser.parse("cosc 464 exam revision plan", today, units)!!
        assertEquals(CaptureKind.DEADLINE, c.kind)
        assertEquals("Exam", c.deadlineKind)
        assertEquals("revision plan", c.title)
        assertNull(c.date)
    }
}
