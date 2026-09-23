package com.jarvis.app.watch

import com.jarvis.app.brain.Intervention

/** What the phone knows about the watch, if there is one. */
data class WatchState(
    val connected: Boolean = false,
    val name: String? = null,
    val batteryPct: Int? = null,
    /** Epoch millis of the last thing heard from it. */
    val lastSeenAt: Long? = null,
    /** Steps today, heart rate, sleep — whatever the watch is willing to say. */
    val stepsToday: Int? = null,
    val heartRate: Int? = null,
)

/** The quick actions a watch could send back (§17). A provider says which it supports. */
enum class WatchAction {
    ACKNOWLEDGE,
    SNOOZE,
    COMPLETE_TASK,
    START_GYM,
    STOP_GYM,
    NEXT_TASK,
    MUTE,
    MEDIA_PLAY_PAUSE,
    MEDIA_NEXT,
    VOLUME,
    CAMERA_SHUTTER,
    FIND_PHONE,
    TIMER,
    QUICK_LOG,
}

/**
 * The seam for a watch (§16–§17): a control surface and a sensor node for
 * Jarvis, never a generic smartwatch app. Everything watch-specific — the
 * Oraimo's BLE protocol, whatever it turns out to expose — lives behind
 * this; the rest of the app talks to the interface.
 *
 * Nothing here assumes the current watch can do any of it. [supports] is
 * the truth, per action, and the default answer is no.
 */
interface WatchProvider {
    /** A short name for the settings sheet: "No watch", "Oraimo Watch 4". */
    val label: String

    suspend fun state(): WatchState

    fun supports(action: WatchAction): Boolean = false

    /** Show an intervention on the wrist, if the watch can show anything. */
    suspend fun show(intervention: Intervention) {}

    /** A short buzz, if the watch can buzz on request. */
    suspend fun vibrate() {}
}
