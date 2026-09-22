package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jarvis reads the real rhythm off the screen log and proposes — with a reason, never silently. */
class RhythmTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 9, 22, 21, 0, 0, 0, nairobi)

    /** A week of screen-on readings: up at [wake], last lit at [sleep], each day. */
    private fun week(wake: LocalTime, sleep: LocalTime, days: Int = 7): List<Pair<Long, Boolean>> {
        val out = mutableListOf<Pair<Long, Boolean>>()
        for (i in 1..days) {
            val date = now.toLocalDate().minusDays(i.toLong())
            out += date.atTime(wake).atZone(nairobi).toInstant().toEpochMilli() to true
            out += date.atTime(2, 0).atZone(nairobi).toInstant().toEpochMilli() to false // deep night, ignored
            val sleepDate = if (sleep < LocalTime.of(4, 0)) date.plusDays(1) else date
            out += sleepDate.atTime(sleep).atZone(nairobi).toInstant().toEpochMilli() to true
        }
        return out
    }

    @Test
    fun `waking later than the target for a week becomes a proposal, with the count`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        val p = RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 55), LocalTime.of(22, 45)), now)
        val wake = p.single { it.setting == "wake" }
        assertEquals("06:55", wake.value)
        assertEquals(7, wake.samples)
        assertTrue(wake.reason, wake.reason.contains("06:55") && wake.reason.contains("06:30"))
    }

    @Test
    fun `a rhythm that matches the plan proposes nothing`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        assertTrue(RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 30), LocalTime.of(22, 55)), now).isEmpty())
    }

    @Test
    fun `too few days is not yet a habit`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30))
        assertTrue(RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 55), LocalTime.of(22, 45), days = 3), now).isEmpty())
    }

    @Test
    fun `staying up past midnight proposes a later bedtime, wrapping the clock`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        val p = RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 30), LocalTime.of(0, 20)), now)
        val bed = p.single { it.setting == "bedtime" }
        assertEquals("00:20", bed.value)
    }

    @Test
    fun `an unstated routine is never second-guessed`() {
        assertTrue(RhythmAnalytics.proposals(Routine(), week(LocalTime.of(6, 55), LocalTime.of(22, 45)), now).isEmpty())
    }

    @Test
    fun `accepting a proposal moves only that field`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        val moved = RhythmAnalytics.apply(routine, "wake", "06:55")
        assertEquals(LocalTime.of(6, 55), moved.wakeTarget)
        assertEquals(LocalTime.of(23, 0), moved.bedtimeLatest)
        assertNull(RhythmAnalytics.apply(routine, "wake", "nonsense").wakeTarget?.let { if (it == LocalTime.of(6, 30)) null else it })
    }
}
