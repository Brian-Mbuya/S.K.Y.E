package com.jarvis.app.watch

import com.jarvis.app.brain.Intervention

/**
 * What the phone knows about the watch, if there is one. Every reading keeps
 * the time it was *measured*; nothing here says "now" on its own — ask
 * [com.jarvis.app.brain.WatchFusion] whether a reading still describes him.
 */
data class WatchState(
    /** Jarvis's own BLE link is up — not "some watch data exists somewhere". */
    val connected: Boolean = false,
    val name: String? = null,
    val batteryPct: Int? = null,
    /** Epoch millis of the last thing heard over the link itself. */
    val lastSeenAt: Long? = null,
    /** Steps today, as Health Connect last had them. */
    val stepsToday: Int? = null,
    val heartRate: Int? = null,
    /** When [heartRate] was measured (the sample's own time, not the read). */
    val heartRateAt: Long? = null,
    /** "ble" for the link, "health" for Health Connect. */
    val heartRateSource: String? = null,
    /** The last time the watch answered a heart-rate request with "not worn". */
    val offWristAt: Long? = null,
    /** When the link last dropped with the phone's Bluetooth still on. */
    val linkLostAt: Long? = null,
    /** The phone's Bluetooth adapter, when known. */
    val bluetoothOn: Boolean? = null,
    /** When Health Connect was last read — a read, never proof the watch was near. */
    val healthReadAt: Long? = null,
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
