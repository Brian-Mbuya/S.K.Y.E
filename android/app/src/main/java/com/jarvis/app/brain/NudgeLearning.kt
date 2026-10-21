package com.jarvis.app.brain

/**
 * Nudges that learn from his answers (2026-10-20, the trial; research experiment 16). His month showed a sleep nudge
 * changed nothing (the screen went off within 30 minutes 15.3% of the time after one, 16.1% without) and was swiped
 * away 72–90% of the time after midnight; a charge nudge helped a little. A learning rule beat Skye's fixed nags at
 * every cost tried. So, per nag:
 *
 *  - the chance it lands (he did what it asked: [Outcomes]) is learned from his episodes, starting from his month;
 *  - it is said only when that beats what he does unasked by a margin; otherwise held ("learned_quiet"), except one
 *    time in ten, so a nag that starts working can show it;
 *  - one approved nag in seven is held back at random ("holdout"), so the Dell can measure what a nag really changes.
 *
 * Pure: the caller gives the episodes and a random number.
 */
object NudgeLearning {
    const val HOLDOUT = 0.15
    const val EXPLORE = 0.10
    const val MARGIN = 0.05
    const val PRIOR_EPISODES = 10.0

    /** What he does unasked within the window (his month, 20 Sep – 20 Oct): plugs in, puts the screen down. */
    val UNASKED = mapOf("CHARGE_NOW" to 0.235, "SLEEP_NOW" to 0.161)

    /** How often each landed when said, over the same month: the starting belief, worth [PRIOR_EPISODES]. */
    private val PRIOR = mapOf("CHARGE_NOW" to 0.476, "SLEEP_NOW" to 0.153)

    /** The chance [action] lands, his month blended with his episodes since. */
    fun landRate(action: String, episodes: List<Episode>): Double? {
        val prior = PRIOR[action] ?: return null
        val judged = episodes.filter { it.kind == "NUDGE:$action" && it.landed != null }
        return (judged.count { it.landed == true } + prior * PRIOR_EPISODES) / (judged.size + PRIOR_EPISODES)
    }

    /** Null when [action] may be said now; else why it is held. [roll] and [explore] are uniform in [0, 1). */
    fun held(action: String, episodes: List<Episode>, roll: Double, explore: Double): String? {
        val unasked = UNASKED[action] ?: return null
        if (roll < HOLDOUT) return "holdout"
        val rate = landRate(action, episodes) ?: return null
        if (rate >= unasked + MARGIN) return null
        if (explore < EXPLORE) return null
        // Short: the Dell keeps the reason in 48 characters.
        return "learned_quiet"
    }
}
