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

/** 2026-11-25: COSC 464 (16–19) over a taken 17:00 gym, the fellowship 19–21 — the gym must not land at 21:00. */
class GymDisplacedTest {
    private val zone = java.time.ZoneId.of("Africa/Nairobi")

    @org.junit.Test fun aTakenGymPushedByANewClassIsOffTodayNotAtNight() {
        val day = java.time.LocalDate.of(2026, 11, 25)
        fun at(h: Int) = day.atTime(h, 0).atZone(zone)
        val gym = com.jarvis.app.sensors.RoutineItem("pick:gym:gym", "Gym", at(17), at(18), "GYM")
        val (items, moves) = AdaptivePlan.replan(listOf(gym), listOf(at(16) to at(19), at(19) to at(21)), at(12), emptySet(), java.time.LocalTime.of(23, 0), gymLatest = java.time.LocalTime.of(19, 0))
        org.junit.Assert.assertTrue(items.none { it.key.startsWith("pick:gym") && it.start.hour >= 19 })
        org.junit.Assert.assertTrue(moves.any { it.reason.contains("off today") })
    }
}
