package com.jarvis.app.brain

import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loop, end to end (Phase 18/19): a deterministic simulated day driven
 * through the fused engines — Assessor → Interruptions → GymConfirm →
 * Predictor — proving they help each other, not just that each works alone.
 * No real time, no device: reproducible from the timeline.
 */
class SimulationTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 22, h, m, 0, 0, zone)
    private fun ago(ref: ZonedDateTime, min: Long) = ref.toInstant().toEpochMilli() - min * 60_000L

    private fun perceive(
        now: ZonedDateTime, place: String?, placeAt: Long? = null, screenOn: Boolean? = false,
        idleMin: Long? = null, charging: Boolean? = null, hr: Int? = null, hrAt: Long? = null,
        classState: ClassState? = null, gymActive: Boolean = false, gymConfirmed: Boolean = false, revisionLive: Boolean = false,
    ) = Perception(
        now, place, placeAt, screenOn, idleMin?.let { ago(now, it) }, 0, charging,
        hr != null, hr, hrAt, classState, gymActive, gymConfirmed, revisionLive,
        LocalTime.of(6, 30), LocalTime.of(23, 0), LocalTime.of(21, 30),
    )

    private fun reminder(urgency: Urgency = Urgency.NORMAL, type: String = Intervention.TYPE_REMINDER) =
        Intervention("r", type, "e", "S", 2, urgency, "Do laundry", "b", null, null, null, null, emptyList(), null)

    @Test
    fun `a full school day keeps every subsystem honest`() {
        // 06:45 — a phone touch just after wake: waking, available; a low reminder is fine.
        val waking = Assessor.assess(perceive(at(6, 45), "HOSTEL", idleMin = 3))
        assertEquals(SleepState.WAKE_CANDIDATE, waking.sleep.value)
        assertTrue(Interruptions.ok(reminder(Urgency.LOW), waking))

        // 08:10 — left the hostel, place just changed, screen off: travelling, not asleep.
        val commute = Assessor.assess(perceive(at(8, 10), "TOWN", placeAt = ago(at(8, 10), 3), idleMin = 40))
        assertEquals(Movement.VEHICLE, commute.movement.value)
        assertEquals(Activity.TRAVELLING, commute.activity.value)
        assertNotEquals(SleepState.ASLEEP, commute.sleep.value)
        assertFalse("a laundry reminder must not interrupt a commute", Interruptions.ok(reminder(), commute))

        // 10:20 — gym block, heart rate up: exercise auto-confirmed → no nag, and unrelated reminders wait.
        val gymActive = GymConfirm.active("HOME", latestHr = 132, hrAt = ago(at(10, 20), 3).let { it }, stepsInWindow = null, now = at(10, 20).toInstant().toEpochMilli())
        assertTrue("HR up in the gym window confirms the session", gymActive)
        val gym = Assessor.assess(perceive(at(10, 20), "GYM", gymActive = true, gymConfirmed = true))
        assertEquals(Activity.EXERCISING, gym.activity.value)
        assertFalse(Interruptions.ok(reminder(), gym))

        // 13:30 — in class on campus: fixed commitment, flexible reminders suppressed, class news allowed.
        val inClass = Assessor.assess(perceive(at(13, 30), "LECTURE_HALL", classState = ClassState.IN_CLASS))
        assertEquals(Activity.IN_CLASS, inClass.activity.value)
        assertEquals(Provenance.OBSERVED, inClass.activity.basis)
        assertFalse(Interruptions.ok(reminder(), inClass))
        assertTrue(Interruptions.ok(reminder(Urgency.URGENT), inClass)) // a running-late class still cuts through

        // 23:40 — home, still, on charge, deep night: asleep → only urgent survives.
        val night = Assessor.assess(perceive(at(23, 40), "HOME", idleMin = 95, charging = true))
        assertEquals(SleepState.ASLEEP, night.sleep.value)
        assertEquals(Availability.DO_NOT_DISTURB, night.availability.value)
        assertFalse(Interruptions.ok(reminder(), night))
        assertTrue(Interruptions.ok(reminder(Urgency.URGENT), night)) // the alarm still rings
    }

    @Test
    fun `the prediction loop learns a route and scores itself`() {
        // A fortnight of HOME→CAMPUS mornings, then reality confirms the guess.
        val log = mutableListOf<Pair<Long, String>>()
        for (d in 8..21) {
            log += ago(at(7, 0), (22 - d) * 24L * 60) to "HOME"
            log += ago(at(8, 0), (22 - d) * 24L * 60) to "CAMPUS"
        }
        val guess = Predictor.nextPlace(Predictor.transitions(log), "HOME", at(7, 30))!!
        assertEquals("CAMPUS", guess.place)
        assertTrue(Predictor.wasCorrect(guess.place, "CAMPUS")) // reality agrees → CONFIRMED
        assertFalse(Predictor.wasCorrect(guess.place, "TOWN")) // a different arrival → WRONG
    }
}
