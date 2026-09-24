package com.jarvis.app.brain

import com.jarvis.app.watch.WatchState

/** How the watch stands with the phone right now (§18). */
enum class WatchPresence {
    /** The BLE link is up and the watch spoke on it recently: it is within a few metres of the phone. */
    CONNECTED,

    /** No link of Jarvis's own, but a fresh reading reached the phone another way (the oraimo app → Health Connect). */
    PRESENT,

    /** It was heard from, but not lately: what it last said no longer describes now. */
    STALE,

    /** Nothing for hours. */
    ABSENT,

    /** No watch has ever said anything. */
    UNKNOWN,
}

/**
 * The watch as a second witness, never a data source taken on trust
 * (2026-09-24). Two routes bring watch data to the phone — Jarvis's own BLE
 * link ([com.jarvis.app.watch.BleWatchProvider]) and the oraimo app's sync into
 * Health Connect — and each reading keeps the time it was *measured*.
 *
 * The bug this replaces: the Health Connect snapshot's `at` is when the phone
 * *read* Health Connect (every tick), and the state used it as "the watch was
 * last seen", while the heart rate fell back to the snapshot's newest sample —
 * up to twelve hours old. So a morning's resting pulse could be read at night
 * as "fresh heart rate, 58 — resting", and the watch showed "connected"
 * whenever any Health Connect data existed. Now a reading is current only
 * while its own measurement is, and "connected" means the link.
 *
 * Pure Kotlin: every threshold is pinned on the JVM.
 */
object WatchFusion {
    /** A heart rate older than this no longer describes him. */
    const val HR_FRESH_MS = 20 * 60_000L

    /** The link counts as live while the watch spoke on it this recently. */
    const val LINK_FRESH_MS = 20 * 60_000L

    /** Past this, silence is absence rather than a gap. */
    const val ABSENT_AFTER_MS = 3 * 60 * 60_000L

    /** A clock a little ahead of the phone's is tolerated; a reading from the future is not. */
    private const val SKEW_MS = 2 * 60_000L

    /** The living range; the watch has reported 1 bpm (23 Sep) and 0xFF for "not worn". */
    val LIVING_BPM = 30..230

    /** One heart-rate reading and where it came from: "ble" (the link) or "health" (Health Connect). */
    data class Sample(val bpm: Int, val at: Long, val source: String)

    /** The newest real reading among the witnesses. */
    fun latest(vararg samples: Sample?): Sample? = samples.filterNotNull().filter { it.bpm in LIVING_BPM }.maxByOrNull { it.at }

    /**
     * A heart rate that describes *now*, or null: measured within
     * [HR_FRESH_MS], not from the future, and not overtaken by the watch
     * saying it came off the wrist.
     */
    fun freshHeartRate(w: WatchState, nowMs: Long): Int? {
        val bpm = w.heartRate ?: return null
        val at = w.heartRateAt ?: return null
        val age = nowMs - at
        if (age > HR_FRESH_MS || age < -SKEW_MS) return null
        if (w.offWristAt != null && w.offWristAt >= at) return null
        return bpm.takeIf { it in LIVING_BPM }
    }

    /** The newest moment anything from the watch was measured or heard. */
    fun lastEvidenceAt(w: WatchState): Long? = listOfNotNull(w.lastSeenAt, w.heartRateAt, w.offWristAt).maxOrNull()

    /**
     * Where the watch stands (§18), with the evidence. Connected needs the
     * link *and* recent traffic on it — an open handle alone proved nothing on
     * 23 Sep, when Bluetooth had been off for an hour.
     */
    fun presence(w: WatchState, nowMs: Long): Assessed<WatchPresence> {
        val linkLive = w.connected && w.lastSeenAt != null && nowMs - w.lastSeenAt in -SKEW_MS..LINK_FRESH_MS
        if (linkLive) {
            return Assessed(WatchPresence.CONNECTED, 0.9, Provenance.OBSERVED, listOf("link up, heard ${ago(nowMs - w.lastSeenAt!!)} ago"), at = w.lastSeenAt)
        }
        val hr = freshHeartRate(w, nowMs)
        if (hr != null) {
            val via = if (w.heartRateSource == "ble") "the link" else "Health Connect"
            return Assessed(WatchPresence.PRESENT, 0.75, Provenance.OBSERVED, listOf("heart rate $hr ${ago(nowMs - w.heartRateAt!!)} ago via $via"), at = w.heartRateAt)
        }
        val last = lastEvidenceAt(w) ?: return Assessed(WatchPresence.UNKNOWN, 0.0, Provenance.INFERRED, listOf("never heard from"))
        val age = nowMs - last
        return if (age <= ABSENT_AFTER_MS) {
            Assessed(WatchPresence.STALE, 0.6, Provenance.OBSERVED, listOf("last heard ${ago(age)} ago"), at = last)
        } else {
            Assessed(WatchPresence.ABSENT, 0.7, Provenance.INFERRED, listOf("nothing for ${ago(age)}"), at = last)
        }
    }

    /**
     * On his wrist? True on a fresh living heart rate; false when the watch
     * said "not worn" after its last reading; null when nothing recent says.
     */
    fun worn(w: WatchState, nowMs: Long): Assessed<Boolean>? {
        val off = w.offWristAt
        val hrAt = w.heartRateAt
        if (off != null && nowMs - off <= HR_FRESH_MS && (hrAt == null || off >= hrAt)) {
            return Assessed(false, 0.85, Provenance.OBSERVED, listOf("the watch said it is not being worn ${ago(nowMs - off)} ago"), at = off)
        }
        val hr = freshHeartRate(w, nowMs) ?: return null
        return Assessed(true, 0.8, Provenance.OBSERVED, listOf("heart rate $hr ${ago(nowMs - hrAt!!)} ago"), at = hrAt)
    }

    /**
     * Is the phone with him (§18)? The watch is on his wrist and the link
     * reaches ten metres, so a link that was up, then dropped while Bluetooth
     * stayed on — and the phone has sat untouched and still since — says he
     * walked away from the phone. Then the phone's place is the phone's, not
     * his, and "still at home, class started" is not something to shout about.
     *
     * One dropped link is not enough on its own (Bluetooth hiccups): the
     * phone must also be untouched since the drop, and the link must have
     * stayed down for [LEFT_BEHIND_AFTER_MS]. Null when nothing says either way.
     */
    fun phoneLeftBehind(w: WatchState, nowMs: Long, lastInteractiveAt: Long?, phoneStill: Boolean): Assessed<Boolean>? {
        val lost = w.linkLostAt ?: return null
        if (w.connected || w.bluetoothOn == false) return null
        val since = nowMs - lost
        if (since < LEFT_BEHIND_AFTER_MS || since > ABSENT_AFTER_MS) return null
        val touchedSince = lastInteractiveAt != null && lastInteractiveAt >= lost
        if (touchedSince || !phoneStill) return Assessed(false, 0.6, Provenance.INFERRED, listOf("the phone has been used or moved since the watch link dropped"), at = lost)
        return Assessed(
            true,
            0.6,
            Provenance.INFERRED,
            listOf("the watch link dropped ${ago(since)} ago with Bluetooth on", "the phone has not been touched or moved since"),
            at = lost,
        )
    }

    /** How long the link must stay down, the phone untouched, before "he left the phone" is said. */
    const val LEFT_BEHIND_AFTER_MS = 10 * 60_000L

    private fun ago(ms: Long): String {
        val m = ms / 60_000L
        return when {
            m < 1 -> "moments"
            m < 60 -> "$m min"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}
