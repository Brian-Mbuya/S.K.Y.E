package com.jarvis.app.watch

import com.jarvis.app.brain.Intervention
import com.jarvis.app.sensors.SensorStore
import kotlinx.coroutines.flow.first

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

/** The watch there is not, yet: nothing connected, nothing supported. */
object NoWatch : WatchProvider {
    override val label: String = "No watch"

    override suspend fun state(): WatchState = WatchState()
}

/**
 * The Oraimo as it stands today, reading its sensors through Health Connect
 * (docs/JARVIS_ON_WATCH.md, L1). oraimo health writes the watch's sleep, steps
 * and heart rate into Health Connect; [com.jarvis.app.sensors.SensorWorker]
 * reads them each tick into a snapshot, and this provider surfaces that snapshot
 * as the watch's state. Cheap: it reads the stored snapshot, never Health
 * Connect itself, so it is safe on the screen-refresh path.
 *
 * Notifications still mirror to the wrist via Android on their own. Pushing
 * Jarvis's own alerts and reading its buttons back (L2) is still ahead and
 * needs the BLE protocol; until then [supports] stays no for every action.
 */
class OraimoWatch(private val store: SensorStore) : WatchProvider {
    override val label: String = "Oraimo Watch 5 Max"

    override suspend fun state(): WatchState {
        val snapshot = runCatching { store.healthSnapshot.first() }.getOrNull()
        return WatchState(
            connected = snapshot != null,
            name = "Oraimo Watch 5 Max",
            lastSeenAt = snapshot?.at,
            stepsToday = snapshot?.steps,
            heartRate = snapshot?.heartRate,
        )
    }
}
