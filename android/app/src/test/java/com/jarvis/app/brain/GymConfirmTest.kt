package com.jarvis.app.brain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The nag stops when the phone or watch already shows he is training — no tap needed. */
class GymConfirmTest {
    private val now = 1_000_000_000_000L
    private fun minsAgo(m: Long) = now - m * 60_000L

    @Test
    fun `at a gym place, confirmed from location alone`() {
        assertTrue(GymConfirm.active("GYM", latestHr = null, hrAt = null, stepsInWindow = null, now = now))
        assertTrue(GymConfirm.active("Iron Temple GYM", null, null, null, now))
    }

    @Test
    fun `a fresh raised heart rate confirms it`() {
        assertTrue(GymConfirm.active("HOME", latestHr = 128, hrAt = minsAgo(5), stepsInWindow = null, now = now))
    }

    @Test
    fun `a raised heart rate that is stale does not`() {
        assertFalse(GymConfirm.active("HOME", latestHr = 128, hrAt = minsAgo(90), stepsInWindow = null, now = now))
    }

    @Test
    fun `a resting heart rate does not`() {
        assertFalse(GymConfirm.active("HOME", latestHr = 70, hrAt = minsAgo(2), stepsInWindow = null, now = now))
    }

    @Test
    fun `moving through the window confirms it, sitting still does not`() {
        assertTrue(GymConfirm.active("HOME", null, null, stepsInWindow = 1500, now = now))
        assertFalse(GymConfirm.active("HOME", null, null, stepsInWindow = 40, now = now))
    }

    @Test
    fun `no signals at all, not confirmed - the nag stands`() {
        assertFalse(GymConfirm.active("HOME", null, null, null, now))
        assertFalse(GymConfirm.active(null, null, null, null, now))
    }
}
