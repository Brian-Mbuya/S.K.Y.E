package com.jarvis.app.brain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The interrupt must be earned against what he is doing (Phase 9). */
class InterruptionsTest {
    private fun iv(type: String, urgency: Urgency) =
        Intervention(
            id = "x", type = type, eventId = "e", status = "S", level = 2, urgency = urgency,
            title = "t", body = "b", startsAt = null, leaveAt = null, destination = null,
            currentPlace = null, actions = emptyList(), outcome = null,
        )

    private fun state(sleep: SleepState = SleepState.AWAKE, activity: Activity = Activity.UNKNOWN, avail: Availability = Availability.AVAILABLE, conf: Double = 0.8) =
        Assessment(
            movement = Assessed(Movement.UNKNOWN, conf, Provenance.INFERRED),
            sleep = Assessed(sleep, conf, Provenance.INFERRED),
            activity = Assessed(activity, conf, Provenance.INFERRED),
            availability = Assessed(avail, conf, Provenance.INFERRED),
        )

    @Test
    fun `urgent always cuts through, even asleep`() {
        assertTrue(Interruptions.ok(iv(Intervention.TYPE_CLASS, Urgency.URGENT), state(sleep = SleepState.ASLEEP)))
    }

    @Test
    fun `asleep suppresses ordinary interventions`() {
        assertFalse(Interruptions.ok(iv(Intervention.TYPE_REMINDER, Urgency.NORMAL), state(sleep = SleepState.ASLEEP)))
        assertFalse(Interruptions.ok(iv(Intervention.TYPE_BUDGET, Urgency.LOW), state(sleep = SleepState.ASLEEP)))
    }

    @Test
    fun `in class, only class interventions may interrupt`() {
        val inClass = state(activity = Activity.IN_CLASS, avail = Availability.OCCUPIED)
        assertTrue(Interruptions.ok(iv(Intervention.TYPE_CLASS, Urgency.NORMAL), inClass))
        assertFalse(Interruptions.ok(iv(Intervention.TYPE_BUDGET, Urgency.NORMAL), inClass)) // laundry/budget waits
        assertFalse(Interruptions.ok(iv(Intervention.TYPE_REMINDER, Urgency.LOW), inClass))
    }

    @Test
    fun `exercising, only the gym block may interrupt`() {
        val gym = state(activity = Activity.EXERCISING, avail = Availability.OCCUPIED)
        assertTrue(Interruptions.ok(iv(Intervention.TYPE_ROUTINE, Urgency.NORMAL), gym))
        assertFalse(Interruptions.ok(iv(Intervention.TYPE_REMINDER, Urgency.NORMAL), gym))
    }

    @Test
    fun `high urgency still interrupts while occupied`() {
        assertTrue(Interruptions.ok(iv(Intervention.TYPE_REMINDER, Urgency.HIGH), state(activity = Activity.IN_CLASS, avail = Availability.OCCUPIED)))
    }

    @Test
    fun `available lets everything through`() {
        assertTrue(Interruptions.ok(iv(Intervention.TYPE_BUDGET, Urgency.LOW), state()))
    }
}
