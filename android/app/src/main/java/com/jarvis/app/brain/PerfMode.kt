package com.jarvis.app.brain

/**
 * How much of its own work Skye does now (2026-10-28, ChatGPT's review P1: "optimize Skye's workload, not other apps").
 * Picked from the phone's state by fixed rules, never by a model. It only ever holds back Skye's own optional work: an
 * alarm, a reminder, a write he made, the self-check and the watch link run in every mode. Android's own thermal and
 * battery management are left alone.
 *
 *  - HOT: the phone reports moderate heat or worse — nothing optional until it cools.
 *  - LOW_BATTERY: 20% or less and not charging — nothing optional.
 *  - INTERACTIVE: he is using the phone — background reading waits so the screen stays smooth; the model waits too.
 *  - CHARGING: the time for the heavy, deferred work.
 *  - NORMAL: the rest.
 */
enum class PerfMode {
    HOT,
    LOW_BATTERY,
    INTERACTIVE,
    CHARGING,
    NORMAL,
    ;

    /** What a piece of Skye's work is worth when the phone is short. */
    enum class Work {
        /** Alarms, reminders, his writes, the self-check, the watch link: always. */
        ESSENTIAL,

        /** Worth doing, fine later: news, learning his patterns, the nightly digest, catching up on messages. */
        DEFERRABLE,

        /** Model inference on the phone. */
        MODEL,
    }

    fun allows(work: Work): Boolean =
        when (work) {
            Work.ESSENTIAL -> true
            Work.DEFERRABLE -> this != HOT && this != LOW_BATTERY
            Work.MODEL -> this == CHARGING || this == NORMAL
        }

    companion object {
        /** PowerManager.THERMAL_STATUS_MODERATE. */
        const val WARM = 2
        const val LOW_PCT = 20

        fun of(batteryPct: Int?, charging: Boolean, thermal: Int?, screenOn: Boolean, attention: AttentionState?): PerfMode =
            when {
                (thermal ?: 0) >= WARM -> HOT
                charging -> CHARGING
                batteryPct != null && batteryPct <= LOW_PCT -> LOW_BATTERY
                screenOn && attention in setOf(AttentionState.AVAILABLE, AttentionState.EXPECTING_INTERACTION) -> INTERACTIVE
                else -> NORMAL
            }
    }
}
