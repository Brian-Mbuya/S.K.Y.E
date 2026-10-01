package com.jarvis.app.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 1 Oct 2026, 02:48–04:03: his screen timeout is "never", the phone lay lit on the desk, and every
 * quarter-hour from bedtime + 45 min the sleep nag took the screen with a chime on the alarm stream.
 * A night nag is a silent banner; a dying phone still takes the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NudgeNotifierTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager get() = app.getSystemService(NotificationManager::class.java)

    @Before
    fun allowNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun `a sleep nag is a silent banner, never the page`() {
        NudgeNotifier.show(app, "n1", "SLEEP_NOW", listOf("Bedtime was 02:00 — 123 min ago. Phone down."), urgent = true)
        val n = shadowOf(manager).getNotification(NudgeNotifier.notificationId("n1"))
        assertEquals(NotificationChannels.NIGHT, n.channelId)
        assertNull("never takes the screen", n.fullScreenIntent)
        val channel = manager.getNotificationChannel(NotificationChannels.NIGHT)
        assertNull("no sound", channel.sound)
        assertFalse("no buzz", channel.shouldVibrate())
        assertEquals("a banner on the lit screen", NotificationManager.IMPORTANCE_HIGH, channel.importance)
    }

    @Test
    fun `a dying phone still takes the screen`() {
        NudgeNotifier.show(app, "n2", "CHARGE_NOW", listOf("4% and not charging"), urgent = true)
        val n = shadowOf(manager).getNotification(NudgeNotifier.notificationId("n2"))
        assertEquals(NotificationChannels.URGENT, n.channelId)
        assertNotNull(n.fullScreenIntent)
    }
}
