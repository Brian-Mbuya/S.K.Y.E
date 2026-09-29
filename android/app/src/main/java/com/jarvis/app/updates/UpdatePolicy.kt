package com.jarvis.app.updates

/**
 * When Jarvis may install an update by itself (2026-09-29). Replacing the app restarts it —
 * the launcher blinks, the watch link redials — so only when that cannot touch him: on charge,
 * the screen off, not in class, no alarm ringing and nothing due to ring in the next half hour.
 * Once per version: a refused or asked-for install waits for him, it is not retried every tick.
 * Pure, so the rule is pinned on the JVM.
 */
object UpdatePolicy {
    /** How often the tick asks the Dell whether a newer build exists: one small GET, hourly. */
    const val CHECK_EVERY_MS = 60 * 60_000L

    /** Nothing may be due to ring this soon. */
    const val QUIET_AHEAD_MS = 30 * 60_000L

    data class Moment(
        val nowMs: Long,
        val charging: Boolean,
        val screenOn: Boolean?,
        val inClass: Boolean,
        val alarmRinging: Boolean,
        /** The next reminder or class alarm, if one is armed. */
        val nextRingAt: Long?,
    )

    fun mayInstall(m: Moment, version: Int, alreadyTried: Int): Boolean =
        version != alreadyTried &&
            m.charging &&
            m.screenOn == false &&
            !m.inClass &&
            !m.alarmRinging &&
            (m.nextRingAt == null || m.nextRingAt - m.nowMs !in 0 until QUIET_AHEAD_MS)
}
