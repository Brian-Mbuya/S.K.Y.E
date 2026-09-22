package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Failures are explainable, not a bare "error" (Phase 14/24). */
class DiagnosticsTest {
    private val now = 1_000_000_000_000L
    private fun ago(min: Long) = now - min * 60_000L

    @Test
    fun `a fresh signal reads fresh, a stale one spells out its age`() {
        assertTrue(Diagnostics.freshness("LOCATION", ago(0), now, 30 * 60_000L).healthy)
        val stale = Diagnostics.freshness("WATCH", ago(18), now, 15 * 60_000L)
        assertFalse(stale.healthy)
        assertTrue(stale.status, stale.status.contains("18m"))
    }

    @Test
    fun `no data is unhealthy, not silently fine`() {
        assertFalse(Diagnostics.freshness("SCREEN", null, now, 30 * 60_000L).healthy)
    }

    @Test
    fun `a disconnected watch is called out`() {
        val report = Diagnostics.report(now, ago(1), ago(1), ago(1), watchConnected = false, watchSeenAt = null, lastSyncAt = ago(2), eventCount = 40, predictionCorrect = 0, predictionTotal = 0)
        val watch = report.first { it.system == "WATCH" }
        assertEquals("DISCONNECTED", watch.status)
        assertFalse(watch.healthy)
    }

    @Test
    fun `prediction warms up before it is judged, then reports accuracy`() {
        val warming = Diagnostics.report(now, ago(1), ago(1), ago(1), true, ago(1), ago(1), 40, 0, 0).first { it.system == "PREDICTION" }
        assertTrue(warming.healthy) // no verdicts yet is not a failure
        assertEquals("WARMING UP", warming.status)

        val judged = Diagnostics.report(now, ago(1), ago(1), ago(1), true, ago(1), ago(1), 40, 6, 8).first { it.system == "PREDICTION" }
        assertTrue(judged.status, judged.status.contains("6/8"))
        assertTrue(judged.healthy)
    }

    @Test
    fun `problems surfaces exactly the unhealthy lines`() {
        val report = Diagnostics.report(now, ago(90), ago(1), ago(1), true, ago(1), ago(1), 40, 0, 0)
        val problems = Diagnostics.problems(report)
        assertTrue(problems.any { it.system == "LOCATION" }) // 90m old, past the 30m floor
        assertTrue(problems.none { it.system == "SCREEN" })
    }
}
