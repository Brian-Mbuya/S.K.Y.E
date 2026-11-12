package com.jarvis.app.sensors

/**
 * How long a run that is not urgent waits, so that everything asking in that time is one run (2026-11-12).
 *
 * Measured on his phone over ten hours: 460 runs, one every 78 seconds, each rebuilding the whole day. Most were
 * asked for by a chat notification, an unlock, or a flicker between walking and standing. Two rules:
 *
 * - a run waits at least [WITHIN_MS], so a burst of messages is read as one moment;
 * - and no sooner than [QUIET_MS] after the last run, so background noise alone costs at most twelve runs an hour.
 *
 * Nothing urgent comes through here: alarms, fences, money, a message that changed something and his own taps ask
 * for a run directly.
 */
object TickBatch {
    const val WITHIN_MS = 2 * 60_000L
    const val QUIET_MS = 5 * 60_000L

    /** The wait from [nowMs], given when the last run was ([lastTickMs], 0 when none is known). */
    fun delayMs(nowMs: Long, lastTickMs: Long): Long {
        if (lastTickMs <= 0L || lastTickMs > nowMs) return WITHIN_MS
        val quietLeft = lastTickMs + QUIET_MS - nowMs
        return maxOf(WITHIN_MS, quietLeft).coerceAtMost(QUIET_MS)
    }
}
