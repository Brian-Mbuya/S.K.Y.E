package com.jarvis.app.brain

import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sleep, movement and activity read from *several* signals at once, never one —
 * and every read says how sure it is and where it came from (Phase 3, 18, 20).
 */
class AssessmentTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 22, h, m, 0, 0, zone)
    private fun ms(ref: ZonedDateTime, minsAgo: Long) = ref.toInstant().toEpochMilli() - minsAgo * 60_000L

    private fun p(
        now: ZonedDateTime,
        place: String? = null,
        placeAt: Long? = null,
        screenOn: Boolean? = false,
        idleMin: Long? = null,
        charging: Boolean? = null,
        watchConnected: Boolean = false,
        heartRate: Int? = null,
        watchSeenAt: Long? = null,
        classState: ClassState? = null,
        gymActive: Boolean = false,
        gymConfirmed: Boolean = false,
        revisionLive: Boolean = false,
        wake: LocalTime? = LocalTime.of(6, 30),
        bedtime: LocalTime? = LocalTime.of(23, 0),
        windDown: LocalTime? = LocalTime.of(21, 30),
    ) = Perception(
        now, place, placeAt, screenOn,
        idleMin?.let { ms(now, it) }, 0, charging,
        watchConnected, heartRate, watchSeenAt, classState, gymActive, gymConfirmed, revisionLive, wake, bedtime, windDown,
    )

    @Test
    fun `home, still, on charge, deep in the night reads as asleep`() {
        val a = Assessor.assess(p(at(2, 0), place = "HOME", idleMin = 95, charging = true))
        assertEquals(SleepState.ASLEEP, a.sleep.value)
        assertTrue(a.sleep.confidence > 0.6)
        assertEquals(Provenance.INFERRED, a.sleep.basis) // never OBSERVED — we don't watch him sleep
        assertEquals(Availability.DO_NOT_DISTURB, a.availability.value)
    }

    @Test
    fun `screen off but the place is changing at night is travel, not sleep`() {
        // The trap: screen off + night would naively say "asleep". Movement overrides it.
        val a = Assessor.assess(p(at(23, 30), place = "TOWN", placeAt = ms(at(23, 30), 4), screenOn = false, idleMin = 30))
        assertNotEquals(SleepState.ASLEEP, a.sleep.value)
        assertEquals(Movement.VEHICLE, a.movement.value)
        assertEquals(Activity.TRAVELLING, a.activity.value)
    }

    @Test
    fun `a phone touch a moment ago is never sleep`() {
        val a = Assessor.assess(p(at(0, 30), place = "HOSTEL", idleMin = 2))
        assertEquals(SleepState.AWAKE, a.sleep.value)
    }

    @Test
    fun `gym block, confirmed, reads as exercising and occupied`() {
        val a = Assessor.assess(p(at(10, 30), place = "GYM", gymActive = true, gymConfirmed = true))
        assertEquals(Movement.EXERCISE, a.movement.value)
        assertEquals(Activity.EXERCISING, a.activity.value)
        assertEquals(Availability.OCCUPIED, a.availability.value)
    }

    @Test
    fun `in class on campus is observed, not merely inferred`() {
        val a = Assessor.assess(p(at(13, 30), place = "LECTURE_HALL", classState = ClassState.IN_CLASS))
        assertEquals(Activity.IN_CLASS, a.activity.value)
        assertEquals(Provenance.OBSERVED, a.activity.basis)
        assertEquals(Availability.OCCUPIED, a.availability.value)
    }

    @Test
    fun `a morning phone touch just after the wake window reads as waking`() {
        val a = Assessor.assess(p(at(6, 45), place = "HOSTEL", idleMin = 3))
        assertEquals(SleepState.WAKE_CANDIDATE, a.sleep.value)
    }

    @Test
    fun `an ordinary evening at home is awake and available`() {
        val a = Assessor.assess(p(at(20, 0), place = "HOME", idleMin = 5, windDown = LocalTime.of(21, 30)))
        assertEquals(SleepState.AWAKE, a.sleep.value)
        assertEquals(Availability.AVAILABLE, a.availability.value)
    }

    @Test
    fun `observed motion from activity recognition is taken as fact`() {
        val now = at(15, 0)
        val perc = p(now, place = "TOWN").copy(observedMotion = Movement.VEHICLE, observedMotionAt = now.toInstant().toEpochMilli())
        val a = Assessor.assess(perc)
        assertEquals(Movement.VEHICLE, a.movement.value)
        assertEquals(Provenance.OBSERVED, a.movement.basis)
        assertEquals(Activity.TRAVELLING, a.activity.value)
    }

    @Test
    fun `stale observed motion is ignored in favour of current evidence`() {
        val now = at(15, 0)
        val perc = p(now, place = "HOME", idleMin = 3).copy(observedMotion = Movement.VEHICLE, observedMotionAt = ms(now, 40))
        val a = Assessor.assess(perc)
        assertNotEquals(Movement.VEHICLE, a.movement.value) // 40m-old AR reading is not "now"
    }

    @Test
    fun `stillness reported hours ago still holds — a transition lasts until the next one`() {
        // Activity Recognition reports transitions: "still" at 13:00, nothing since, is still at 16:00.
        val now = at(16, 0)
        val perc = p(now, place = "LIBRARY", idleMin = 50).copy(observedMotion = Movement.STATIONARY, observedMotionAt = ms(now, 180))
        val a = Assessor.assess(perc)
        assertEquals(Movement.STATIONARY, a.movement.value)
        assertEquals(Provenance.OBSERVED, a.movement.basis)
        assertTrue("belief fades with age", a.movement.confidence < 0.9)
        assertEquals(ms(now, 180), a.movement.at)
    }

    @Test
    fun `stillness past its hold, or overtaken by a place change, is not believed`() {
        val now = at(16, 0)
        val old = Assessor.assess(p(now, place = "LIBRARY", idleMin = 50).copy(observedMotion = Movement.STATIONARY, observedMotionAt = ms(now, 5 * 60)))
        assertNotEquals(Provenance.OBSERVED, old.movement.basis)
        val moved = Assessor.assess(p(now, place = "TOWN", placeAt = ms(now, 20), idleMin = 50).copy(observedMotion = Movement.STATIONARY, observedMotionAt = ms(now, 90)))
        assertNotEquals(Provenance.OBSERVED, moved.movement.basis)
    }

    @Test
    fun `a heart rate is judged by when it was measured, not when it was read`() {
        val now = at(2, 0)
        // A resting pulse from the afternoon must not add "resting heart rate" to tonight's sleep read.
        val stale = Assessor.assess(p(now, place = "HOME", idleMin = 70, charging = true, watchConnected = true, heartRate = 55, watchSeenAt = ms(now, 10 * 60)))
        val none = Assessor.assess(p(now, place = "HOME", idleMin = 70, charging = true))
        assertEquals("a ten-hour-old pulse adds nothing", none.sleep.confidence, stale.sleep.confidence, 1e-9)
        val fresh = Assessor.assess(p(now, place = "HOME", idleMin = 70, charging = true, watchConnected = true, heartRate = 55, watchSeenAt = ms(now, 5)))
        assertTrue("a fresh resting pulse is evidence", fresh.sleep.confidence > stale.sleep.confidence)
    }

    @Test
    fun `weak evidence yields unknown, not a confident guess`() {
        val a = Assessor.assess(p(at(15, 0), place = null, idleMin = 30))
        assertTrue(a.activity.value == Activity.UNKNOWN || a.activity.confidence < 0.6)
    }
}
