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

    @Test
    fun `every exercise ticked or skipped is a finished workout, whenever it was done`() {
        val push = com.jarvis.app.sensors.Workout("Push", listOf("Bench press", "Shoulder press", "Dips", "Flyes", "Triceps"))
        // 29 Sep: all five ticked at 09:53, before the 10:15 block.
        assertTrue(GymConfirm.finished(push, setOf(0, 1, 2, 3), setOf(4), null))
        assertFalse(GymConfirm.finished(push, setOf(0, 1), emptySet(), null))
        assertFalse(GymConfirm.finished(push, emptySet(), emptySet(), null))
        // Ended with a tap is finished, however many were done.
        val ended = com.jarvis.app.data.local.WorkoutRow("2026-09-29", "Push", 5, "0", "", now - 3_600_000L, now - 600_000L)
        assertTrue(GymConfirm.finished(push, setOf(0), emptySet(), ended))
        assertFalse(GymConfirm.finished(null, emptySet(), emptySet(), null))
    }
}
