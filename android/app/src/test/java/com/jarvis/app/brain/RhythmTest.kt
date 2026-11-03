package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.SleepNight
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
    fun `staying up past midnight is never adopted as the bedtime - it is coached instead`() {
        // 2026-11-03, Brian: "shouldn't I be recommended to sleep early". His stored bedtime had drifted to 02:30 this way.
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        val p = RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 30), LocalTime.of(0, 20)), now)
        assertTrue(p.toString(), p.none { it.setting == "bedtime" })
    }

    @Test
    fun `sleeping earlier than the target still proposes it, wrapping the clock`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(0, 30))
        val p = RhythmAnalytics.proposals(routine, week(LocalTime.of(6, 30), LocalTime.of(22, 40)), now)
        assertEquals("22:40", p.single { it.setting == "bedtime" }.value)
    }

    @Test
    fun `an unstated routine is never second-guessed`() {
        assertTrue(RhythmAnalytics.proposals(Routine(), week(LocalTime.of(6, 55), LocalTime.of(22, 45)), now).isEmpty())
    }

    @Test
    fun `the watch is the better witness - real sleep overrides the screen proxy`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        // The screen says he is bang on target — on its own this proposes nothing.
        val screen = week(LocalTime.of(6, 30), LocalTime.of(22, 55))
        // But the watch, which actually measures sleep, has him rising at 07:05 for six nights.
        val nights =
            (1..6).map { i ->
                val d = now.toLocalDate().minusDays(i.toLong())
                SleepNight(d, LocalTime.of(23, 40), LocalTime.of(7, 5), 445)
            }
        val wake = RhythmAnalytics.proposals(routine, screen, now, nights).single { it.setting == "wake" }
        assertEquals("07:05", wake.value) // six watch nights carry the median over the odd screen night
        assertTrue(wake.reason, wake.reason.contains("watch"))
    }

    @Test
    fun `nights the watch was off are filled by the phone, and the median follows the majority`() {
        val routine = Routine(enabled = true, wakeTarget = LocalTime.of(6, 30), bedtimeLatest = LocalTime.of(23, 0))
        val screen = week(LocalTime.of(6, 55), LocalTime.of(22, 45)) // four phone nights drift to 06:55
        val nights =
            (1..3).map { i -> // three watch nights at 09:00 — the minority
                val d = now.toLocalDate().minusDays(i.toLong())
                SleepNight(d, LocalTime.of(0, 30), LocalTime.of(9, 0), 510)
            }
        val wake = RhythmAnalytics.proposals(routine, screen, now, nights).single { it.setting == "wake" }
        assertEquals("06:55", wake.value) // phone majority sets the median, not the watch's three 09:00s
        assertTrue(wake.reason, wake.reason.contains("phone")) // and the reason names both sources honestly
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
