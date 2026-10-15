package com.jarvis.app.notifications

import android.content.Context
import android.util.Log
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.data.local.ReminderDao
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.di.AppContainer
import java.time.ZonedDateTime
import java.util.UUID

/**
 * A reminder typed on the phone is armed on the phone, now (v5, 2026-09-20).
 *
 * Until this, a capture went to the outbox, the Dell created the reminder,
 * the window was fetched, and only then was an alarm set — so "wake me up
 * at 5:30" typed at 22:00 with the Dell asleep would not ring. An alarm
 * clock cannot depend on a server. So the row goes into Room and the alarm
 * is armed here first, under a `local:` id; the outbox carries the same
 * event id to the Dell, and the next window sync swaps the local row for
 * the server's copy without a gap.
 *
 * Removing one is the mirror: cancel the alarm, drop the row, and tell the
 * Dell — by its id when we have one, by the event id when we do not.
 */
object LocalReminders {
    private const val TAG = "JarvisReminders"

    /** The words without the link, for the screen and the watch. */
    /** The words on screen: no link, and no "at 20:00" the row's own time already says (2026-10-08). */
    fun displayTitle(title: String): String = com.jarvis.app.brain.Links.strip(title).replace(Regex("""\s+at\s+\d{1,2}:\d{2}$"""), "")

    /** Arm [title] at [fireAt] on this phone and queue it for the Dell. Returns the armed row. */
    suspend fun add(container: AppContainer, context: Context, title: String, fireAt: ZonedDateTime, kind: String = "reminder"): ReminderEventEntity {
        val eventId = UUID.randomUUID().toString()
        val id = ReminderDao.LOCAL_PREFIX + eventId
        val row =
            ReminderEventEntity(
                id = id,
                alarmId = id.hashCode(),
                // "clock": his wake alarm, set in the Clock app, which rings it; kept here so his night is planned to it.
                kind = kind,
                channel = NotificationChannels.REMINDERS,
                fireAt = fireAt.toInstant().toEpochMilli(),
                title = title.take(80),
                body = if (title.length > 80) title else "Reminder",
                exact = true,
                deepLink = "jarvis://today",
            )
        container.database.reminderDao().upsert(listOf(row))
        if (kind == CLOCK) {
            EventLog.record(container.database, EventType.REMINDER_CREATED, id, mapOf("title" to row.title, "fireAt" to row.fireAt, "in" to "clock"))
            return row
        }
        ReminderScheduler(context).schedule(row)
        container.outbox.queueReminder(title, fireAt.toOffsetDateTime().toString(), fireAt.zone.id, eventId)
        EventLog.record(container.database, EventType.REMINDER_CREATED, id, mapOf("title" to row.title, "fireAt" to row.fireAt))
        Log.i(TAG, "armed $id for $fireAt")
        return row
    }

    /**
     * Silence and forget [row], here and on the Dell. A repeating reminder is
     * cached as one row per occurrence, all sharing the server's id; they go
     * together, and the Dell is told once.
     */
    /** A wake alarm the Clock app rings ([com.jarvis.app.control.ClockAlarms]); Skye only keeps its time. */
    const val CLOCK = "clock"

    suspend fun remove(container: AppContainer, context: Context, row: ReminderEventEntity) {
        if (row.kind == CLOCK) com.jarvis.app.control.ClockAlarms.dismiss(context, java.time.Instant.ofEpochMilli(row.fireAt).atZone(java.time.ZoneId.systemDefault()).toLocalTime())
        val dao = container.database.reminderDao()
        val scheduler = ReminderScheduler(context)
        val (serverId, eventId) =
            when {
                row.id.startsWith(ReminderDao.LOCAL_PREFIX) -> null to row.id.removePrefix(ReminderDao.LOCAL_PREFIX)
                // The window's id is "reminder:<reminder id>:<fire time>".
                row.id.startsWith("reminder:") -> row.id.split(":").getOrNull(1) to null
                else -> null to null
            }
        val rows = if (serverId == null) listOf(row) else dao.all().filter { it.id.startsWith("reminder:$serverId:") }.ifEmpty { listOf(row) }
        for (r in rows) {
            scheduler.cancel(r)
            dao.delete(r.id)
        }
        if (serverId != null || eventId != null) container.outbox.queueReminderDelete(serverId, eventId)
        EventLog.record(container.database, EventType.REMINDER_CANCELLED, row.id, mapOf("title" to row.title), outcome = "cancelled")
        Log.i(TAG, "removed ${row.id} (${rows.size} row(s))")
    }
}
