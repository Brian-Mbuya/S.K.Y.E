package com.jarvis.app.updates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jarvis replaces himself only when it cannot touch Brian, and once per version. */
class UpdatePolicyTest {
    private val now = 1_800_000_000_000L
    private val quiet = UpdatePolicy.Moment(now, charging = true, screenOn = false, inClass = false, alarmRinging = false, nextRingAt = null)

    @Test
    fun `on charge, screen off, nothing near — install`() = assertTrue(UpdatePolicy.mayInstall(quiet, 1443400, 0))

    @Test
    fun `not on battery, not with the screen on or unknown, not in class, not while ringing`() {
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(charging = false), 1443400, 0))
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(screenOn = true), 1443400, 0))
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(screenOn = null), 1443400, 0))
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(inClass = true), 1443400, 0))
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(alarmRinging = true), 1443400, 0))
    }

    @Test
    fun `not with an alarm due in the next half hour, one further off is fine`() {
        assertFalse(UpdatePolicy.mayInstall(quiet.copy(nextRingAt = now + 20 * 60_000L), 1443400, 0))
        assertTrue(UpdatePolicy.mayInstall(quiet.copy(nextRingAt = now + 45 * 60_000L), 1443400, 0))
    }

    @Test
    fun `a version already tried waits for him`() = assertFalse(UpdatePolicy.mayInstall(quiet, 1443400, 1443400))
}
