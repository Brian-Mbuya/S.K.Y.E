package com.jarvis.app.notifications

import android.app.AlarmManager
import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.ReminderEventEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Milestone 0, scenario V (2026-10-07): he snoozes, the phone reboots or Jarvis updates itself,
 * and `rebuild()` used to re-arm only rows still in the future — the snoozed one was gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SnoozeSurvivesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(app, JarvisDatabase::class.java).allowMainThreadQueries().build()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @After fun close() = db.close()

    @Test
    fun `a snoozed alarm comes back after the alarms are wiped`() = runBlocking {
        val now = 1_791_300_000_000L
        val rang = ReminderEventEntity("local:call", 4242, "reminder", "alarms_v2", now - 60_000, "call Michelle", "Reminder", true, "jarvis://home")
        db.reminderDao().upsert(listOf(rang))
        val scheduler = ReminderScheduler(app)
        scheduler.snooze(rang, now)
        assertEquals(1, alarms.scheduledAlarms.size)

        // A reboot / MY_PACKAGE_REPLACED: AlarmManager forgets everything.
        alarms.scheduledAlarms.toList().forEach { app.getSystemService(AlarmManager::class.java).cancel(it.operation!!) }
        assertTrue(alarms.scheduledAlarms.isEmpty())

        val armed = ReminderScheduler(app).rebuild(db.reminderDao(), now = now + 60_000)
        assertEquals(1, armed)
        val back = alarms.scheduledAlarms.single()
        assertEquals(now + ReminderScheduler.SNOOZE_MINUTES * 60_000, back.triggerAtTime)
    }

    @Test
    fun `a snooze already rung is not armed again`() = runBlocking {
        val now = 1_791_300_000_000L
        val rang = ReminderEventEntity("local:gym", 4343, "reminder", "alarms_v2", now - 60_000, "gym", "Reminder", true, "jarvis://home")
        db.reminderDao().upsert(listOf(rang))
        ReminderScheduler(app).snooze(rang, now)
        SnoozeBook(app).remove(rang.id) // the receiver does this when it rings
        alarms.scheduledAlarms.toList().forEach { app.getSystemService(AlarmManager::class.java).cancel(it.operation!!) }
        assertEquals(0, ReminderScheduler(app).rebuild(db.reminderDao(), now = now + 60_000))
    }
}
