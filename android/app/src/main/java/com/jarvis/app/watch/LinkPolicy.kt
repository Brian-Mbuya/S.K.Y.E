package com.jarvis.app.watch

/**
 * When to dial the watch, and how (2026-09-24): the decisions inside
 * [BleWatchProvider] that used to live in GATT callbacks, pulled out so every
 * one of them is pinned on the JVM. BLE is the unreliable part of the watch
 * link — the stack drops a client silently when the adapter goes down, an
 * attempt can hang for ever, a watch that refuses a second link can spin a
 * naive loop — so the rules are explicit and bounded:
 *
 *  - nothing is dialled without the grant, a chosen watch and Bluetooth on;
 *  - a live link, or an attempt still inside its patience, is left alone;
 *  - a stale attempt (no link after its patience) is torn down and redialled;
 *  - direct first (fast, fails in ~30 s); after [DIRECT_TRIES] misses, a
 *    background connect that waits for the watch to come in range — unless
 *    the system already holds a link to it (oraimo's), which connects at once;
 *  - after a drop, the redial waits 5 s, 10 s, 20 s … capped at a minute.
 */
object LinkPolicy {
    /** A direct connect that has not landed in this long has failed. */
    const val DIRECT_PATIENCE_MS = 45_000L

    /** A background connect waits for the watch to come in range; after this, start over. */
    const val AUTO_PATIENCE_MS = 10 * 60_000L

    /** Direct attempts before falling back to a background connect. */
    const val DIRECT_TRIES = 2

    const val FIRST_REDIAL_MS = 5_000L
    const val MAX_REDIAL_MS = 60_000L

    /** Everything the decision reads, as plain values. */
    data class Facts(
        val permission: Boolean,
        val watchChosen: Boolean,
        val bluetoothOn: Boolean,
        /** A GATT handle exists — an attempt in flight, or a live link. */
        val handleOpen: Boolean,
        val connected: Boolean,
        val attemptAt: Long,
        val backgroundMode: Boolean,
        /** Attempts since the last success. */
        val attempts: Int,
        /** The system already holds a GATT link to this watch (the companion app's). */
        val sharedLink: Boolean,
        val nowMs: Long,
    )

    sealed interface Step {
        /** Nothing to do: no grant, no watch, Bluetooth off (its return redials), or the link is fine. */
        data class Idle(val why: String) : Step

        /** An attempt is still inside its patience. */
        data object Wait : Step

        /** Dial now; [teardownFirst] closes a stale handle before it. */
        data class Dial(val background: Boolean, val viaSharedLink: Boolean, val teardownFirst: Boolean) : Step
    }

    fun next(f: Facts): Step {
        if (!f.permission) return Step.Idle("no Bluetooth grant")
        if (!f.watchChosen) return Step.Idle("no watch chosen")
        if (!f.bluetoothOn) return Step.Idle("Bluetooth off — its return redials")
        var teardown = false
        if (f.handleOpen) {
            if (f.connected) return Step.Idle("linked")
            val patience = if (f.backgroundMode) AUTO_PATIENCE_MS else DIRECT_PATIENCE_MS
            if (f.nowMs - f.attemptAt < patience) return Step.Wait
            teardown = true
        }
        val background = !f.sharedLink && f.attempts >= DIRECT_TRIES
        return Step.Dial(background = background, viaSharedLink = f.sharedLink, teardownFirst = teardown)
    }

    /** How long to wait before redialling after a drop: doubling from 5 s, capped at a minute. */
    fun redialDelayMs(attempts: Int): Long = (FIRST_REDIAL_MS shl attempts.coerceIn(0, 4)).coerceAtMost(MAX_REDIAL_MS)

    /** The adapter's own state changes: off drops the link; on starts afresh. */
    enum class AdapterChange { OFF, ON }

    /** What an adapter change does to the attempt counter: on is a fresh start. */
    fun attemptsAfter(change: AdapterChange, attempts: Int): Int = if (change == AdapterChange.ON) 0 else attempts
}
