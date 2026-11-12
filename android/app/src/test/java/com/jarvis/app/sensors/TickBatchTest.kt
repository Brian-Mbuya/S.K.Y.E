package com.jarvis.app.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background asks for a run are batched: a burst is one run, and noise alone is at most twelve runs an hour. */
class TickBatchTest {
    private val now = 1_800_000_000_000L

    @Test
    fun `a run that just happened makes the next one wait out the quiet`() {
        assertEquals(TickBatch.QUIET_MS, TickBatch.delayMs(now, now))
        assertEquals(4 * 60_000L, TickBatch.delayMs(now, now - 60_000L))
    }

    @Test
    fun `long after the last run it still waits two minutes, so a burst is one run`() {
        assertEquals(TickBatch.WITHIN_MS, TickBatch.delayMs(now, now - 30 * 60_000L))
        assertEquals(TickBatch.WITHIN_MS, TickBatch.delayMs(now, now - 3 * 60_000L - 1))
    }

    @Test
    fun `no run known, or a clock that went backwards, is the plain wait`() {
        assertEquals(TickBatch.WITHIN_MS, TickBatch.delayMs(now, 0L))
        assertEquals(TickBatch.WITHIN_MS, TickBatch.delayMs(now, now + 60_000L))
    }

    @Test
    fun `a message a minute all day is at most twelve runs an hour`() {
        // Each run is kept until it fires (KEEP), then the next message schedules the next one.
        var last = now
        var runs = 0
        var pending: Long? = null
        for (minute in 1..600) {
            val t = now + minute * 60_000L
            pending?.let { if (it <= t) { last = it; runs++; pending = null } }
            if (pending == null) pending = t + TickBatch.delayMs(t, last)
        }
        assertTrue("runs in ten hours: $runs", runs in 100..120)
    }
}
