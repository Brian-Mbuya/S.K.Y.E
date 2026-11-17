package com.jarvis.app.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FixPickTest {
    private val now = 1_700_000_000_000L

    private fun fix(accuracyM: Int, ageMin: Long, provider: String = "test") =
        Sensors.Fix(lat = -0.33, lon = 37.65, accuracyM = accuracyM, atMillis = now - ageMin * 60_000L, provider = provider)

    @Test
    fun `a three minute old GPS fix beats a fresh cell guess`() {
        // The library afternoon (2026-09-23): newest-wins picked the ±2.3 km tower guess every time.
        val gps = fix(15, ageMin = 3, provider = "gps")
        val cell = fix(2_300, ageMin = 0, provider = "network")
        assertEquals(gps, FixPick.best(listOf(cell, gps), now))
    }

    @Test
    fun `a fresh sharp fix beats an old sharp one`() {
        val old = fix(15, ageMin = 25)
        val fresh = fix(40, ageMin = 0)
        assertEquals(fresh, FixPick.best(listOf(old, fresh), now))
    }

    @Test
    fun `an hour old fix is only a fallback`() {
        val stale = fix(10, ageMin = 90)
        val rough = fix(900, ageMin = 5)
        // The rough-but-fresh one wins: the stale one says nothing about now.
        assertEquals(rough, FixPick.best(listOf(stale, rough), now))
        // With only stale ones, the newest of them still answers (the weather does not need sharpness).
        assertEquals(stale, FixPick.best(listOf(stale, fix(10, ageMin = 120)), now))
    }

    @Test
    fun `no fixes is null`() {
        assertNull(FixPick.best(emptyList(), now))
    }

    @Test
    fun `doubt grows with age at walking speed`() {
        assertEquals(100.0, FixPick.doubt(100, now, now), 0.01)
        assertEquals(100.0 + FixPick.AGE_COST_M_PER_MIN * 10, FixPick.doubt(100, now - 10 * 60_000L, now), 0.01)
    }
}
