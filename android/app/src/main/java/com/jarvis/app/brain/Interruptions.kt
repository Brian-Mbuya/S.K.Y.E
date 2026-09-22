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
 * This gates the *push* (the notification), not the pull (a card he sees when he
 * opens the app). A suppressed intervention is recorded as an outcome so the
 * learning layer can see "made irrelevant by context".
 */
object Interruptions {
    fun ok(intervention: Intervention, a: Assessment): Boolean {
        if (intervention.urgency == Urgency.URGENT) return true

        if (a.sleep.value == SleepState.ASLEEP && a.sleep.confidence >= 0.55) return false

        if (a.availability.value == Availability.OCCUPIED) {
            if (intervention.urgency == Urgency.HIGH) return true
            return when (a.activity.value) {
                Activity.IN_CLASS, Activity.TRAVELLING -> intervention.type == Intervention.TYPE_CLASS
                Activity.EXERCISING -> intervention.type == Intervention.TYPE_ROUTINE
                else -> true
            }
        }
        return true
    }

    /** Why it was held, for the event log and the "why did Jarvis…" trace. */
    fun reason(a: Assessment): String =
        when {
            a.sleep.value == SleepState.ASLEEP -> "looks asleep (${pct(a.sleep.confidence)})"
            a.availability.value == Availability.OCCUPIED -> "${a.activity.value.name.lowercase().replace('_', ' ')} (${pct(a.activity.confidence)})"
            else -> "occupied"
        }

    private fun pct(c: Double) = "${(c * 100).toInt()}%"
}
