package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gym is the place and the pulse together (2026-10-13, Brian: "101 pulse doesn't mean am in the gym, location
 * and heartrate should both play a factor"). The nag stops when both say he is training — no tap needed.
 */
class GymConfirmTest {
    private val now = 1_000_000_000_000L
    private fun minsAgo(m: Long) = now - m * 60_000L

    @Test
    fun `at a gym place with nothing from the watch, the place alone`() {
        assertTrue(GymConfirm.active("GYM", latestHr = null, hrAt = null, stepsInWindow = null, now = now))
        assertTrue(GymConfirm.active("Iron Temple GYM", null, null, null, now))
        // A pulse an hour old says nothing about now.
        assertTrue(GymConfirm.active("GYM", latestHr = 92, hrAt = minsAgo(90), stepsInWindow = null, now = now))
    }

    @Test
    fun `at the gym, the pulse must agree`() {
        assertTrue(GymConfirm.active("GYM", latestHr = 128, hrAt = minsAgo(5), stepsInWindow = null, now = now, usualResting = 88))
        // 13 Oct: past the gym spot on the walk home from Hillside, pulse 101 against his usual 88.
        assertFalse(GymConfirm.active("GYM", latestHr = 101, hrAt = minsAgo(2), stepsInWindow = null, now = now, usualResting = 88))
        // Moving about the floor between sets counts.
        assertTrue(GymConfirm.active("GYM", latestHr = 101, hrAt = minsAgo(2), stepsInWindow = 1500, now = now, usualResting = 88))
    }

    @Test
    fun `a raised pulse or steps anywhere else are not the gym`() {
        assertFalse(GymConfirm.active("HOME", latestHr = 128, hrAt = minsAgo(5), stepsInWindow = null, now = now))
        assertFalse(GymConfirm.active("HOME", null, null, stepsInWindow = 1500, now = now))
        assertFalse(GymConfirm.active(null, latestHr = 140, hrAt = minsAgo(1), stepsInWindow = 2000, now = now))
        assertFalse(GymConfirm.active("HOME", null, null, null, now))
    }

    @Test
    fun `his training pulse is his usual resting plus 25, never under 110`() {
        assertEquals(113, GymConfirm.trainingPulse(88))
        assertEquals(110, GymConfirm.trainingPulse(62))
        assertEquals(110, GymConfirm.trainingPulse(null))
    }

    @Test
    fun `a peak and a second reading near it say training - one stair does not, a walk does not`() {
        val gym = listOf(11 * 60 + 25 to 118, 11 * 60 + 30 to 142, 11 * 60 + 35 to 151)
        assertEquals(true, GymConfirm.trained(gym, 11 * 60 + 22, 11 * 60 + 58, 88))
        val walk = listOf(18 * 60 + 35 to 97, 18 * 60 + 40 to 101, 18 * 60 + 45 to 99, 18 * 60 + 50 to 100)
        assertEquals(false, GymConfirm.trained(walk, 18 * 60 + 32, 19 * 60 + 5, 88))
        val stair = listOf(18 * 60 + 35 to 97, 18 * 60 + 40 to 116, 18 * 60 + 45 to 95)
        assertEquals(false, GymConfirm.trained(stair, 18 * 60 + 32, 19 * 60 + 5, 88))
        assertNull(GymConfirm.trained(emptyList(), 18 * 60 + 32, 19 * 60 + 5, 88))
        assertNull("readings outside the stay are not in it", GymConfirm.trained(gym, 18 * 60, 19 * 60, 88))
    }

    private val zone = ZoneId.of("Africa/Nairobi")
    private fun ms(h: Int, m: Int) = ZonedDateTime.of(2026, 10, 13, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private fun change(place: String, h: Int, m: Int) = EventRow(at = ms(h, m), type = EventType.PLACE_CHANGED, refId = place, context = null, outcome = null)

    @Test
    fun `13 Oct - Hillside, past the gym spot at 101, home - is not a gym day`() {
        val evening = listOf(change("HILLSIDE", 16, 53), change("GYM", 18, 32), change("HOME", 19, 5))
        val walk = listOf(18 * 60 + 35 to 97, 18 * 60 + 40 to 101, 18 * 60 + 45 to 99, 18 * 60 + 50 to 100, 18 * 60 + 55 to 96, 19 * 60 to 95)
        assertNull(GymConfirm.visitToday(evening, ms(23, 0), zone, walk, 88))
        assertTrue(GymConfirm.visitDays(evening, zone, ms(23, 0), { walk }, 88).isEmpty())
        // The same 33 minutes with the watch off: too short for the place alone.
        assertNull(GymConfirm.visitToday(evening, ms(23, 0), zone, emptyList(), 88))
    }

    @Test
    fun `an hour at the gym with the watch on the charger counts by the place`() {
        val hour = listOf(change("GYM", 17, 0), change("HOME", 18, 5))
        assertEquals(ms(17, 0) to ms(18, 5), GymConfirm.visitToday(hour, ms(19, 0), zone, emptyList(), 88))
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
