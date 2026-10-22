package com.jarvis.app.ai

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The weekly brief is Saturday evening's (2026-10-22), about the week that Saturday ends. */
class WeeklyBriefTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 10, day, hour, 0, 0, 0, zone)

    @Test
    fun `saturday evening and sunday, never before`() {
        assertFalse(WeeklyBrief.due(at(24, 17))) // Saturday 17:00
        assertTrue(WeeklyBrief.due(at(24, 18)))
        assertTrue(WeeklyBrief.due(at(25, 9))) // Sunday
        assertFalse(WeeklyBrief.due(at(26, 9))) // Monday
    }

    @Test
    fun `saturday's brief and sunday's are the same week`() {
        assertEquals(LocalDate.of(2026, 10, 18), WeeklyBrief.weekOf(at(24, 19)))
        assertEquals(LocalDate.of(2026, 10, 18), WeeklyBrief.weekOf(at(25, 10)))
    }

    @Test
    fun `the voice is stripped`() {
        assertTrue(com.jarvis.app.speech.Voice.STRIPPED)
    }
}
