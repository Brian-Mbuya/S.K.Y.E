package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.Decision
import com.jarvis.app.sensors.LocalJarvis

/** What to do with one intervention's notification this tick, once reconcile and the policy have spoken. */
data class Delivery(
    val notify: Boolean,
    /** The event to log about it: shown, deferred, suppressed — or nothing. */
    val record: String?,
    val verdict: PolicyVerdict?,
)

/**
 * From "this could be said" to "say it now / owe it / drop it" (2026-09-24).
 *
 * The reconcile step decides whether an intervention has something *new* to
 * say (a new state, a louder level, a nag due); the [Policy] decides whether
 * *now* is the moment. A held intervention used to be lost: its state was
 * stored as seen, so the next tick found nothing new and it never came — a
 * "get ready" held while he slept through an alarm-free morning never
 * reached him awake. Now a hold is logged as a deferral and the intervention
 * is *owed*: weighed again every tick until it is said, or its state moves on.
 *
 * Pure: the worker supplies the log and the policy.
 */
object Deliveries {
    fun decide(rec: Reconciled, owed: Boolean, policy: () -> PolicyVerdict): Delivery {
        val iv = rec.intervention
        if (iv.resolved || !iv.speaks) return Delivery(false, null, null)
        // LOW is a card he sees when he looks, never a push (2026-09-25): a change for next
        // Thursday has nothing to ask of him today. It is pushed when it grows louder.
        if (iv.urgency == Urgency.LOW) return Delivery(false, null, null)
        if (!rec.notify && !owed) return Delivery(false, null, null)
        val v = policy()
        return when (v.verdict) {
            Verdict.ACT -> Delivery(true, EventType.INTERVENTION_SHOWN, v)
            // A new hold is logged once; a re-weighed one that still waits is already on record.
            Verdict.WAIT -> Delivery(false, if (rec.notify) EventType.INTERVENTION_DEFERRED else null, v)
            Verdict.SUPPRESS -> Delivery(false, EventType.INTERVENTION_SUPPRESSED, v)
        }
    }

    /**
     * A held word is weighed again soon, not at the next quarter-hour: the game
     * he was in may be over in two minutes. The worker adds this moment to its
     * exact wake-ups whenever the policy held anything this tick; it lasts only
     * as long as the held state does (a PREPARE window, a low battery).
     */
    const val HELD_RECHECK_MINUTES = 5L

    fun recheckAt(heldAnything: Boolean, now: java.time.ZonedDateTime): java.time.ZonedDateTime? = if (heldAnything) now.plusMinutes(HELD_RECHECK_MINUTES) else null

    /**
     * Still owed: the last word about this intervention was a deferral, in the
     * state it is still in — and he has not answered it since (on the home
     * screen's card, say). An answered alert is never pushed after the fact.
     */
    fun owed(about: List<EventRow>, status: String): Boolean {
        val last = about.filter { it.type == EventType.INTERVENTION_SHOWN || it.type == EventType.INTERVENTION_DEFERRED }.maxByOrNull { it.at } ?: return false
        if (last.type != EventType.INTERVENTION_DEFERRED || EventFields.string(last, "status") != status) return false
        return about.none { it.type == EventType.INTERVENTION_RESPONSE && it.at >= last.at }
    }

    /** An intervention as the policy sees it: its kind, urgency, and how it relates to what he is doing. */
    fun proposal(iv: Intervention, a: Assessment): Proposal =
        Proposal(
            kind = ResponseModel.kindOf(iv.id).takeIf { it != "OTHER" } ?: iv.type,
            urgency = iv.urgency,
            aboutActivity = Policy.aboutActivity(iv.type, a.activity.value),
            underway = underway(iv, a),
            unconfirmed = iv.title.startsWith("Unconfirmed", ignoreCase = true),
            actBy = iv.leaveAt ?: iv.startsAt,
            asleep = a.asleep,
        )

    /** A nudge the phone's rules want to say, as the policy sees it. */
    fun proposal(d: Decision): Proposal =
        Proposal(kind = "NUDGE:${d.action}", urgency = if (d.urgent) Urgency.URGENT else Urgency.NORMAL, nag = d.action in LocalJarvis.NAG_ACTIONS)

    /**
     * "Leave now" while Activity Recognition already has him walking: the place
     * log lags a walk by minutes (Wi-Fi holds on down the corridor), so he is
     * probably on his way. Held a tick; if the place has not moved by then, it is
     * said — and running late is urgent regardless.
     */
    fun underway(iv: Intervention, a: Assessment): String? {
        val moving = a.movement.basis == Provenance.OBSERVED && (a.movement.value == Movement.WALKING || a.movement.value == Movement.VEHICLE)
        if (!moving) return null
        val leaving =
            (iv.type == Intervention.TYPE_CLASS && (iv.status == ClassState.PREPARE.name || iv.status == ClassState.LEAVE_NOW.name)) ||
                (iv.type == Intervention.TYPE_ROUTINE && iv.status == "DUE")
        return if (leaving) "already ${a.movement.value.name.lowercase()}" else null
    }
}
