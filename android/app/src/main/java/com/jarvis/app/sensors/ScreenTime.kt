package com.jarvis.app.sensors

/** Screen time from the system's on/off marks (2026-10-08). Pure, so it is tested on the JVM. */
object ScreenTime {
    /**
     * Minutes the screen was on between [from] and [to], from (time, on?) marks in any order. An "on"
     * before [from] counts from [from]; a stretch still open at [to] counts to [to] when [onNow].
     */
    fun minutes(marks: List<Pair<Long, Boolean>>, from: Long, to: Long, onNow: Boolean): Int {
        var total = 0L
        var since: Long? = null
        for ((at, on) in marks.sortedBy { it.first }) {
            if (at > to) break
            if (on) {
                if (since == null) since = maxOf(at, from)
            } else {
                since?.let { s -> if (at > from) total += at - maxOf(s, from) }
                since = null
            }
        }
        if (onNow) since?.let { total += to - maxOf(it, from) }
        return (total / 60_000L).toInt().coerceAtLeast(0)
    }
}
