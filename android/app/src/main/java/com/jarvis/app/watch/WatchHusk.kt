package com.jarvis.app.watch

/**
 * Is a "connected" watch link really carrying anything? (2026-10-19, Brian: "steps from the watch weren't counted
 * today".) The phone held the link as connected all day and the pulse came in, but the step counter (FEE1) was never
 * answered until the app restarted and dialled again. Pure, so the rule is tested on its own.
 */
object WatchHusk {
    /**
     * A connected link is stale when it never became ready within [staleMs] of being dialled, or when it has been
     * ready that long without the step counter answering since. [stepsAt], [readyAt] and [dialledAt] are 0 when never.
     */
    fun stale(ready: Boolean, readyAt: Long, stepsAt: Long, dialledAt: Long, now: Long, staleMs: Long): Boolean =
        if (!ready) dialledAt > 0 && now - dialledAt > staleMs
        else readyAt > 0 && now - maxOf(readyAt, stepsAt) > staleMs
}
