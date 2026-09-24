package com.jarvis.app.sensors

/**
 * One change at the front of the screen, from the usage event log: [packageName]
 * came to the front ([front] = true) or left it. A null package leaving is the
 * screen going off, which takes everything off the front.
 */
data class UsageMark(val at: Long, val packageName: String?, val front: Boolean)

/**
 * Foreground time inside a window, from the usage *events* (2026-09-24).
 *
 * `queryUsageStats` answers with whole buckets, not the range asked for: for a
 * half-hour range it returns today's daily bucket, so every "last 30 minutes"
 * feature counted each minute since the bucket rolled over (about 03:00 in
 * Nairobi) and only ever grew. Study-app time passed 15 minutes by mid-morning
 * and every later reading looked like studying. The events carry timestamps, so
 * the window can be cut exactly.
 *
 * One app is taken to be in front at a time: a resume closes whatever was in
 * front, so a pause the log missed cannot run on for hours.
 *
 * Pure, so the clipping is checked on the JVM.
 */
object UsageWindow {
    /** Milliseconds each package spent in front within [start, end). */
    fun millisByPackage(marks: List<UsageMark>, start: Long, end: Long): Map<String, Long> {
        if (end <= start) return emptyMap()
        val out = mutableMapOf<String, Long>()
        var front: Pair<String, Long>? = null
        fun close(at: Long) {
            val (pkg, since) = front ?: return
            val overlap = minOf(at, end) - maxOf(since, start)
            if (overlap > 0) out[pkg] = (out[pkg] ?: 0L) + overlap
            front = null
        }
        for (m in marks.sortedBy { it.at }) {
            if (m.at >= end) break
            val pkg = m.packageName
            when {
                m.front && pkg != null -> {
                    if (front?.first == pkg) continue
                    close(m.at)
                    front = pkg to m.at
                }
                // The screen went off, or the app in front left it; a late pause of an
                // app already replaced changes nothing.
                pkg == null || front?.first == pkg -> close(m.at)
            }
        }
        close(end)
        return out
    }

    /** The last app that was in front during [start, end): the window's foreground app. */
    fun lastInFront(marks: List<UsageMark>, start: Long, end: Long): String? {
        val inWindow = millisByPackage(marks, start, end).keys
        return marks.filter { it.front && it.packageName in inWindow && it.at < end }.maxByOrNull { it.at }?.packageName
    }
}
