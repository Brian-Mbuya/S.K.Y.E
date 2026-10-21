package com.jarvis.app.brain

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-week trial (2026-10-21): calibrated "where next", the unusual-day score, nudges that learn. */
class TrialTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val start = ZonedDateTime.of(2026, 9, 21, 0, 0, 0, 0, zone)

    /** Three weeks: home, campus at 09:00, the library at 14:00 on weekdays, home at 19:00. */
    private fun month(days: Int = 21): List<Predictor.Transition> =
        (0 until days).flatMap { d ->
            val day = start.plusDays(d.toLong())
            if (day.dayOfWeek.value >= 6) emptyList()
            else listOf(
                Predictor.Transition("HOME", "CAMPUS", day.withHour(9).toInstant().toEpochMilli()),
                Predictor.Transition("CAMPUS", "LIBRARY", day.withHour(14).toInstant().toEpochMilli()),
                Predictor.Transition("LIBRARY", "HOME", day.withHour(19).toInstant().toEpochMilli()),
            )
        }

    @Test
    fun `where next is a chance that sums to one, and backs off when this part of the day is thin`() {
        val moves = month()
        val now = start.plusDays(22).withHour(13) // a Tuesday afternoon, at campus
        val d = PlaceForecast.distribution(moves, "CAMPUS", now, 2.0, 2.0)
        assertEquals(1.0, d.values.sum(), 1e-9)
        val p = PlaceForecast.nextPlace(moves, "CAMPUS", now, arrivedAt = now.withHour(9).toInstant().toEpochMilli())
        assertNotNull(p)
        assertEquals("LIBRARY", p!!.place)
        // Never certain: the hierarchy keeps a little for the places he has not gone from here.
        assertTrue(p.confidence > 0.9 && p.confidence < 1.0)
        // Every stay at campus this long ended within the hour (he leaves at 14:00).
        assertEquals(1.0, p.leaveWithinHour!!, 1e-9)
        // Too few moves from a place: no guess.
        assertNull(PlaceForecast.nextPlace(moves, "GYM", now))
    }

    @Test
    fun `an ordinary day is not flagged, a first at an hour is`() {
        val moves = month(28)
        val tuesday = start.plusDays(29).withHour(17) // Tue 20 Oct, 17:00
        val ordinary = moves + month(1).map { it.copy(at = it.at + 29L * 86_400_000L) }.filter { it.at <= tuesday.toInstant().toEpochMilli() }
        assertNull(DaySurprise.line(DaySurprise.today(ordinary, tuesday)))
        // Home all day, then the gym at 16:00: never seen at that hour.
        val odd = moves + Predictor.Transition("HOME", "GYM", tuesday.withHour(16).toInstant().toEpochMilli())
        val line = DaySurprise.line(DaySurprise.today(odd, tuesday))
        assertNotNull(line)
        assertTrue(line!!, line.startsWith("Unusual day so far: gym at 16:00, a first at that hour"))
    }

    @Test
    fun `a sleep nag that does not beat what he does unasked is held, a charge nag is said`() {
        assertEquals("holdout", NudgeLearning.held("SLEEP_NOW", emptyList(), roll = 0.05, explore = 0.9))
        assertEquals("learned_quiet", NudgeLearning.held("SLEEP_NOW", emptyList(), roll = 0.5, explore = 0.9))
        // One time in ten it is said anyway, so a nag that starts working can show it.
        assertNull(NudgeLearning.held("SLEEP_NOW", emptyList(), roll = 0.5, explore = 0.05))
        assertNull(NudgeLearning.held("CHARGE_NOW", emptyList(), roll = 0.5, explore = 0.9))
        // Other nudges are not the trial's.
        assertNull(NudgeLearning.held("WAKE_UP", emptyList(), roll = 0.05, explore = 0.9))
    }
}
