package com.jarvis.app.brain

/** What the policy says about one thing that could be said now. */
enum class Verdict {
    /** Say it now. */
    ACT,

    /** Not now — it is still owed, and is weighed again at the next tick. */
    WAIT,

    /** Never mind: it no longer needs saying. */
    SUPPRESS,
}

/** A policy verdict with the rule that produced it and the reads it weighed. */
data class PolicyVerdict(val verdict: Verdict, val reason: String, val trail: List<String>) {
    val acts: Boolean get() = verdict == Verdict.ACT
}

/**
 * Something Jarvis could say, as the policy sees it: what kind of thing
 * (the response model's key), how pressing, and how it relates to what he is
 * doing right now.
 */
data class Proposal(
    /** "CLASS", "ROUTINE", "BUDGET", "NUDGE:CHARGE_NOW" — the key the response model learns under. */
    val kind: String,
    val urgency: Urgency,
    /** It is about what he is doing: the class he is heading to, the gym block he is in. */
    val aboutActivity: Boolean = false,
    /** What it asks for already seems to be happening (he is walking; the place has not caught up). */
    val underway: String? = null,
    /** A repetition he asked for ("Nag me"): the timing is his, not learned away. */
    val nag: Boolean = false,
    /** It rests on a word nobody has confirmed ("might", one person, a forward). */
    val unconfirmed: Boolean = false,
    /** When he must act on it at the latest (the leave time of the class it moves). */
    val actBy: java.time.ZonedDateTime? = null,
    /** He looks asleep right now. */
    val asleep: Boolean = false,
)

/**
 * The one decision about interrupting (2026-09-24, §7):
 *
 *     what do I know → what is likely → what could I do → would it help →
 *     am I allowed → is he attentive enough → ACT / WAIT / SUPPRESS
 *
 * Both of Jarvis's voices go through here — the interventions (class, gym,
 * budget, brief) and the phone's nudges (battery, sleep, money) — so there
 * is one rule for "not now", not two. What may be said at all (permissions,
 * the nudge gates, confidence floors, "stop this") is decided before this
 * and is not weakened by it: the policy only ever holds back.
 *
 * Deterministic and pure: the same reads give the same verdict, and the
 * trail says which rule fired.
 */
object Policy {
    /** Interruptions said in this window count toward "enough lately". */
    const val DENSITY_WINDOW_MS = 30 * 60_000L

    /** More than this many ordinary interruptions in the window, and the next ordinary one waits. */
    const val DENSITY_LIMIT = 2

    /**
     * Pushes in a day before an ordinary one becomes a card only (2026-11-17, "quieter Skye": about six a day).
     * Pressing and urgent things, and nags he asked for, are never counted out.
     */
    const val DAY_BUDGET = 6

    /** Below this learned landing rate, an ordinary interruption waits for a better moment. */
    const val POOR_LANDING = 0.25

    /** …but only on this much evidence. */
    const val LEARNED_MIN_SAMPLES = 6

    fun decide(
        p: Proposal,
        attention: Assessed<AttentionState>,
        landRate: Assessed<Double>? = null,
        recentInterruptions: Int = 0,
        neverLands: String? = null,
        /** When he next wakes, if Jarvis knows: an unconfirmed word that can wait for it, waits. */
        wakeAt: java.time.ZonedDateTime? = null,
        /** Pushes already made today, of any kind. */
        saidToday: Int = 0,
    ): PolicyVerdict {
        val trail = mutableListOf("attention ${ResponseModel.label(attention.value)} (${pct(attention.confidence)}): ${attention.why.joinToString("; ").ifBlank { "no detail" }}")
        landRate?.let { trail += "landing ${pct(it.value)}: ${it.why.joinToString("; ")}" }
        fun v(verdict: Verdict, reason: String) = PolicyVerdict(verdict, reason, trail)

        if (p.urgency == Urgency.NONE) return v(Verdict.SUPPRESS, "nothing to act on")
        // A kind he has let pass every time, over and over, stops being pushed (2026-10-07: budget
        // alerts 0 of 27, change alerts 0 of 17 in a week). It stays on the screen; only the push
        // goes. Urgent things still ring: a class moved in 20 minutes is not a habit to learn from.
        if (neverLands != null && p.urgency != Urgency.URGENT && !p.nag) return v(Verdict.SUPPRESS, "never lands — $neverLands; shown, not pushed")
        // Already happening: hold it one tick — the place log lags a walk by minutes.
        p.underway?.let { if (p.urgency != Urgency.URGENT) return v(Verdict.WAIT, "already under way: $it") }
        // Asleep, and it is only a rumour: confidence never lowers urgency, but a word nobody has
        // confirmed does not wake him when acting can wait for his alarm (repair notes W, 2026-10-07:
        // a 05:00 group message about a 07:00 class rang while he slept).
        if (p.urgency == Urgency.URGENT && p.unconfirmed && p.asleep && wakeAt != null && (p.actBy == null || !p.actBy.isBefore(wakeAt))) {
            return v(Verdict.WAIT, "unconfirmed — waits for your wake at ${"%02d:%02d".format(wakeAt.hour, wakeAt.minute)}")
        }
        if (p.urgency == Urgency.URGENT) return v(Verdict.ACT, "urgent")

        val high = p.urgency == Urgency.HIGH
        when (attention.value) {
            AttentionState.UNAVAILABLE -> return v(Verdict.WAIT, attention.why.firstOrNull() ?: "unavailable")
            AttentionState.BUSY -> if (!(high || p.aboutActivity)) return v(Verdict.WAIT, "busy — ${attention.why.firstOrNull() ?: "occupied"}")
            AttentionState.MILDLY_OCCUPIED ->
                if (!(high || p.aboutActivity || p.nag)) return v(Verdict.WAIT, "occupied — ${attention.why.firstOrNull() ?: "not a good moment"}")
            AttentionState.INTERRUPTIBLE, AttentionState.AVAILABLE, AttentionState.EXPECTING_INTERACTION -> Unit
        }
        if (!high && !p.nag && recentInterruptions >= DENSITY_LIMIT) {
            return v(Verdict.WAIT, "said enough lately — $recentInterruptions interruptions in ${DENSITY_WINDOW_MS / 60_000L} min")
        }
        if (!high && !p.nag && saidToday >= DAY_BUDGET) {
            return v(Verdict.SUPPRESS, "said enough today — $saidToday pushes; shown, not pushed")
        }
        if (!high && !p.nag && landRate != null && (landRate.samples ?: 0) >= LEARNED_MIN_SAMPLES && landRate.value < POOR_LANDING) {
            return v(Verdict.WAIT, "usually lands badly now — ${landRate.why.firstOrNull() ?: ""}".trimEnd(' ', '—'))
        }
        return v(Verdict.ACT, if (high) "pressing" else "a good moment")
    }

    /** Is this kind of thing about what he is doing now? */
    fun aboutActivity(kind: String, activity: Activity): Boolean =
        when (activity) {
            Activity.IN_CLASS, Activity.TRAVELLING -> kind == Intervention.TYPE_CLASS
            Activity.EXERCISING -> kind == Intervention.TYPE_ROUTINE
            else -> false
        }

    private fun pct(c: Double) = "${(c * 100).toInt()}%"
}
