package com.jarvis.app.brain

/**
 * Attention intelligence (2026-09-22, Phase 9): Jarvis stops behaving like a
 * reminder-spam engine. Before an intervention is allowed to *interrupt* — a
 * notification, a buzz — it must earn it against what he is actually doing.
 *
 * The rule is deterministic and conservative:
 *  - anything URGENT (a leaving-now class, a dying battery, an alarm) always cuts through;
 *  - while he is (confidently) asleep, nothing but urgent gets through;
 *  - while he is occupied — in class, exercising, travelling — only interventions
 *    *about that activity*, or HIGH-urgency ones, may interrupt; the laundry
 *    reminder waits.
 *
 * Since 2026-09-24 this is the assessment-only view of [Policy] — the one
 * decision about interrupting — with no device signals, no learned landing
 * rate and no density. The sensor worker calls [Policy] with all of them.
 *
 * This gates the *push* (the notification), not the pull (a card he sees when he
 * opens the app).
 */
object Interruptions {
    fun ok(intervention: Intervention, a: Assessment): Boolean = verdict(intervention, a).acts

    fun verdict(intervention: Intervention, a: Assessment): PolicyVerdict =
        Policy.decide(
            Proposal(intervention.type, intervention.urgency, aboutActivity = Policy.aboutActivity(intervention.type, a.activity.value)),
            AttentionModel.read(AttentionInputs(nowMs = 0L, assessment = a, screenOn = null, lastInteractiveAt = null)),
        )

    /** Why it was held, for the event log and the "why did Jarvis…" trace. */
    fun reason(a: Assessment): String =
        when {
            a.sleep.value == SleepState.ASLEEP -> "looks asleep (${pct(a.sleep.confidence)})"
            a.availability.value == Availability.OCCUPIED -> "${a.activity.value.name.lowercase().replace('_', ' ')} (${pct(a.activity.confidence)})"
            else -> "occupied"
        }

    private fun pct(c: Double) = "${(c * 100).toInt()}%"
}
