package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.InterventionRow
import com.jarvis.app.sensors.Decision
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A held intervention is owed, not lost (2026-09-24). */
class DeliveryTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 9, 24, 12, 10, 0, 0, zone)
    private val id = "class:COSC 434:2026-09-24"

    private fun iv(status: String = "PREPARE", urgency: Urgency = Urgency.NORMAL, level: Int = 1, outcome: String? = null, type: String = Intervention.TYPE_CLASS) =
        Intervention(id, type, "COSC 434", status, level, urgency, "Get ready", "b", now.plusMinutes(50), now.plusMinutes(20), null, "HOSTEL", emptyList(), outcome)

    private fun row(status: String, level: Int = 1, updatedMinAgo: Long = 1) =
        InterventionRow(id, Intervention.TYPE_CLASS, "COSC 434", status, level, null, null, null, null, null, null, 0, now.minusMinutes(updatedMinAgo).toInstant().toEpochMilli(), null)

    private fun verdict(v: Verdict) = { PolicyVerdict(v, v.name.lowercase(), emptyList()) }

    private fun ev(type: String, status: String, minAgo: Long) =
        EventRow(at = now.minusMinutes(minAgo).toInstant().toEpochMilli(), type = type, refId = id, context = EventLog.json(mapOf("status" to status)), outcome = null)

    @Test
    fun `a new state that the policy clears is shown`() {
        val rec = InterventionEngine.reconcile(iv(), null, now)
        val d = Deliveries.decide(rec, owed = false, policy = verdict(Verdict.ACT))
        assertTrue(d.notify)
        assertEquals(EventType.INTERVENTION_SHOWN, d.record)
    }

    @Test
    fun `a new state held by the policy is logged once as a deferral`() {
        val rec = InterventionEngine.reconcile(iv(), null, now)
        val d = Deliveries.decide(rec, owed = false, policy = verdict(Verdict.WAIT))
        assertFalse(d.notify)
        assertEquals(EventType.INTERVENTION_DEFERRED, d.record)
    }

    @Test
    fun `a held intervention comes back — owed — and is said when the moment is right`() {
        // The state is already stored, so reconcile finds nothing new…
        val rec = InterventionEngine.reconcile(iv(), row("PREPARE"), now)
        assertFalse(rec.notify)
        // …but the log says it was held in this state, so it is weighed again.
        val owed = Deliveries.owed(listOf(ev(EventType.INTERVENTION_DEFERRED, "PREPARE", 12)), "PREPARE")
        assertTrue(owed)
        val stillWaiting = Deliveries.decide(rec, owed, verdict(Verdict.WAIT))
        assertFalse(stillWaiting.notify)
        assertNull("a re-weighed hold is not logged again", stillWaiting.record)
        val now2 = Deliveries.decide(rec, owed, verdict(Verdict.ACT))
        assertTrue(now2.notify)
        assertEquals(EventType.INTERVENTION_SHOWN, now2.record)
    }

    @Test
    fun `once said, or once the state has moved on, nothing is owed`() {
        assertFalse(Deliveries.owed(listOf(ev(EventType.INTERVENTION_DEFERRED, "PREPARE", 12), ev(EventType.INTERVENTION_SHOWN, "PREPARE", 5)), "PREPARE"))
        assertFalse(Deliveries.owed(listOf(ev(EventType.INTERVENTION_DEFERRED, "PREPARE", 12)), "LEAVE_NOW"))
        assertFalse(Deliveries.owed(emptyList(), "PREPARE"))
    }

    @Test
    fun `an alert he answered on the card is not owed any more`() {
        val deferred = ev(EventType.INTERVENTION_DEFERRED, "LEAVE_NOW", 12)
        val answered = EventRow(at = now.minusMinutes(5).toInstant().toEpochMilli(), type = EventType.INTERVENTION_RESPONSE, refId = id, context = EventLog.json(mapOf("response" to "going")), outcome = "going")
        assertTrue(Deliveries.owed(listOf(deferred), "LEAVE_NOW"))
        assertFalse(Deliveries.owed(listOf(deferred, answered), "LEAVE_NOW"))
    }

    @Test
    fun `nothing new and nothing owed asks the policy nothing`() {
        var asked = false
        val rec = InterventionEngine.reconcile(iv(), row("PREPARE"), now)
        Deliveries.decide(rec, owed = false) { asked = true; PolicyVerdict(Verdict.ACT, "", emptyList()) }
        assertFalse(asked)
    }

    @Test
    fun `a resolved intervention is never delivered`() {
        val rec = InterventionEngine.reconcile(iv(status = "IN_CLASS", urgency = Urgency.NONE, level = 5, outcome = "in_class"), row("LEAVE_NOW", 2), now)
        val d = Deliveries.decide(rec, owed = true, policy = verdict(Verdict.ACT))
        assertFalse(d.notify)
        assertNull(d.record)
    }

    private fun assessment(movement: Movement, basis: Provenance) =
        Assessment(
            movement = Assessed(movement, 0.9, basis),
            sleep = Assessed(SleepState.AWAKE, 0.6, Provenance.INFERRED),
            activity = Assessed(Activity.UNKNOWN, 0.2, Provenance.INFERRED),
            availability = Assessed(Availability.AVAILABLE, 0.6, Provenance.INFERRED),
        )

    @Test
    fun `leave-now while already observed walking is under way`() {
        val walking = assessment(Movement.WALKING, Provenance.OBSERVED)
        assertEquals("already walking", Deliveries.underway(iv(status = "LEAVE_NOW", urgency = Urgency.HIGH), walking))
        // An inferred walk is not enough; nor is a budget alert.
        assertNull(Deliveries.underway(iv(status = "LEAVE_NOW"), assessment(Movement.WALKING, Provenance.INFERRED)))
        assertNull(Deliveries.underway(iv(status = "APPROACHING", type = Intervention.TYPE_BUDGET), walking))
        val p = Deliveries.proposal(iv(status = "LEAVE_NOW", urgency = Urgency.HIGH), walking)
        assertEquals("CLASS", p.kind)
        assertEquals(Verdict.WAIT, Policy.decide(p, Assessed(AttentionState.MILDLY_OCCUPIED, 0.8, Provenance.OBSERVED)).verdict)
    }

    @Test
    fun `a nudge is proposed under its own kind, and nags are his`() {
        val nag = Deliveries.proposal(Decision("d", "SLEEP_NOW", listOf("r"), null, urgent = false))
        assertEquals("NUDGE:SLEEP_NOW", nag.kind)
        assertTrue(nag.nag)
        val urgent = Deliveries.proposal(Decision("d", "CHARGE_NOW", listOf("r"), null, urgent = true))
        assertEquals(Urgency.URGENT, urgent.urgency)
        assertFalse(Deliveries.proposal(Decision("d", "FINANCIAL_WARNING", listOf("r"), null, urgent = false)).nag)
    }

    @Test
    fun `class tallies count classes only`() {
        fun state(ref: String, outcome: String) = EventRow(at = 1, type = EventType.CLASS_STATE, refId = ref, context = null, outcome = outcome)
        val tally = BehaviorAnalytics.classOutcomes(listOf(state("class:A:1", "missed"), state("routine:gym:1", "missed"), state("routine:gym:2", "in_progress")))
        assertEquals(mapOf("missed" to 1), tally)
    }

    @Test
    fun `a held word is weighed again in minutes, not at the next quarter-hour`() {
        assertEquals(now.plusMinutes(5), Deliveries.recheckAt(heldAnything = true, now = now))
        assertEquals(null, Deliveries.recheckAt(heldAnything = false, now = now))
    }
}
