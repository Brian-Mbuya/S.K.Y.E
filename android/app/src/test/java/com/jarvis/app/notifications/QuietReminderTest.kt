package com.jarvis.app.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Milestone 0 (2026-10-07): two reminders held quiet in one class both stay in the shade. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QuietReminderTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `two held reminders never share a slot`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // "Aa" and "BB" have the same hashCode: under the old 256-slot id they overwrote each other.
        assertEquals("Aa".hashCode(), "BB".hashCode())
        ClassMode.quietReminder(app, "Aa", "Pay the hostel", "Reminder")
        ClassMode.quietReminder(app, "BB", "Call Michelle", "Reminder")
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(2, shown.size)
    }
}
