package com.jarvis.app.brain

/** Whether to ask the watch for a fresh heart rate now, and why. */
data class SamplingPlan(val requestHeartRate: Boolean, val reason: String)

/** What the sampling decision reads — plain values, so it is pinned on the JVM. */
data class SamplingFacts(
    val nowMs: Long,
    val presence: WatchPresence,
    val watchBatteryPct: Int?,
    /** The newest pulse either witness has, and when it was measured. */
    val heartRateAt: Long?,
    val lastRequestAt: Long?,
    val assessment: Assessment,
    /** The gym block is running now. */
    val gymLive: Boolean,
    /** …and something already says he is at it (a tick, the place, the pulse, the steps). */
    val gymConfirmed: Boolean,
    val screenOn: Boolean?,
    /** At the gym now: his pulse is the session's record (2026-10-10). */
    val atGym: Boolean = false,
)

/**
 * Adaptive watch sampling (2026-09-24, §14). The Watch 5 Max already measures
 * heart rate every five minutes on its own and hands the readings to Health
 * Connect; asking it for a reading on demand costs its battery and the link's
 * air time. So Jarvis asks only when the answer would settle a question it
 * actually has:
 *
 *  - the gym block is running and nothing confirms he is at it — a raised
 *    pulse ends the nag ([GymConfirm]);
 *  - awake, phone down, and the activity read is unknown or weak — a pulse
 *    tells rest from movement;
 *
 * and never while it might be his night (the watch's own sleep log is the
 * witness), with the watch's battery low, without a link to ask over, when a
 * reading is already fresh, or more often than every ten minutes. Pure.
 */
object WatchSampling {
    const val MIN_GAP_MS = 10 * 60_000L
    const val UNCERTAIN_GAP_MS = 30 * 60_000L
    const val FRESH_ENOUGH_MS = 5 * 60_000L
    const val LOW_WATCH_BATTERY = 15

    fun plan(f: SamplingFacts): SamplingPlan {
        fun no(why: String) = SamplingPlan(false, why)
        if (f.presence != WatchPresence.CONNECTED) return no("no link to ask over")
        f.watchBatteryPct?.let { if (it <= LOW_WATCH_BATTERY) return no("the watch is at $it%") }
        val sleep = f.assessment.sleep.value
        if (sleep == SleepState.ASLEEP || sleep == SleepState.SLEEP_CANDIDATE) return no("it may be his night — the watch's own log is the witness")
        val sinceAsked = f.lastRequestAt?.let { f.nowMs - it }
        if (sinceAsked != null && sinceAsked in 0 until MIN_GAP_MS) return no("asked ${sinceAsked / 60_000L} min ago")
        if (f.heartRateAt != null && f.nowMs - f.heartRateAt in 0..FRESH_ENOUGH_MS) return no("a reading is already fresh")
        if (f.gymLive && !f.gymConfirmed) return SamplingPlan(true, "the gym block is running and nothing confirms it")
        // At the gym: every ten minutes, so the session has its pulse (2026-10-10: "heart rate increased a lot yet
        // nothing happened" — the phone kept no pulse of the hour he trained).
        if (f.atGym) return SamplingPlan(true, "at the gym: the pulse is the session's record")
        val weak = f.assessment.activity.value == Activity.UNKNOWN || f.assessment.activity.confidence < 0.4
        if (weak && f.screenOn != true && (sinceAsked == null || sinceAsked >= UNCERTAIN_GAP_MS)) {
            return SamplingPlan(true, "what he is doing is unclear")
        }
        return no("nothing a reading would decide")
    }
}
