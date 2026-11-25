package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GymPatternTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 11, 25, 12, 0, 0, 0, zone)

    @Test fun twoMonthsOfMondaysAndThursdaysAtFiveAreHisGym() {
        val visits = (1L..8L).flatMap { w ->
            listOf(now.minusWeeks(w).with(DayOfWeek.MONDAY).withHour(17).withMinute(10), now.minusWeeks(w).with(DayOfWeek.THURSDAY).withHour(17).withMinute(40))
        } + now.minusWeeks(3).with(DayOfWeek.SATURDAY).withHour(10)
        val p = GymPattern.of(visits, now)
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), p.days)
        assertTrue(p.known)
        assertEquals(LocalTime.of(17, 30), p.usual)
        assertEquals(LocalTime.of(19, 0), p.latestStart())
        assertTrue(p.said().startsWith("Usually Mon, Thu around 17:30"))
    }

    @Test fun twoVisitsAreNotAPattern() {
        val p = GymPattern.of(listOf(now.minusDays(3), now.minusDays(10)), now)
        assertFalse(p.known)
        assertEquals(LocalTime.of(20, 0), p.latestStart())
    }
}
