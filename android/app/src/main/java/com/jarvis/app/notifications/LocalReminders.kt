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

    /** The rows of [rows] made on this phone and shown exactly as [title]. */
    fun titled(rows: List<ReminderEventEntity>, title: String): List<ReminderEventEntity> =
        rows.filter { it.id.startsWith(ReminderDao.LOCAL_PREFIX) && displayTitle(it.title) == title }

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
        AlarmTrail.note(context, id, AlarmTrail.ASKED, if (kind == CLOCK) "the Clock app rings it" else "Skye rings it", title = row.title, due = row.fireAt)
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

    /** Skye's own ring for a Clock alarm it cannot confirm yet, this long after it. */
    const val BACKUP_AFTER_MS = 2 * 60_000L

    /** The back-up's row id: local to the phone, never sent to the Dell. */
    fun backupId(clockRowId: String): String = ReminderDao.LOCAL_PREFIX + "backup:" + clockRowId.removePrefix(ReminderDao.LOCAL_PREFIX)

    /**
     * One authority for each wake-up (15 Oct brief): each upcoming "clock" row is checked against the phone's next
     * alarm clock. Confirmed, it stays the Clock app's. Missing (the Clock app never stored it, or it was turned off
     * there), Skye takes it over: the row becomes Skye's own reminder alarm, armed now, so something always rings and
     * never both. Hidden behind an earlier alarm, it is checked again next tick. Runs on the phone; no Dell, no network.
     */
    suspend fun checkClock(container: AppContainer, context: Context, nowMs: Long = System.currentTimeMillis()): Map<String, com.jarvis.app.control.ClockAlarms.Verdict> {
        val dao = container.database.reminderDao()
        val rows = runCatching { dao.upcoming(nowMs) }.getOrDefault(emptyList()).filter { it.kind == CLOCK }.sortedBy { it.fireAt }
        val out = linkedMapOf<String, com.jarvis.app.control.ClockAlarms.Verdict>()
        for (row in rows) {
            val v = com.jarvis.app.control.ClockAlarms.verify(context, row.fireAt)
            out[row.id] = v
            when (v) {
                com.jarvis.app.control.ClockAlarms.Verdict.MISSING -> {
                    AlarmTrail.note(context, row.id, AlarmTrail.CLOCK_MISSING, title = row.title, due = row.fireAt)
                    val mine = row.copy(kind = "reminder")
                    dao.upsert(listOf(mine))
                    ReminderScheduler(context).schedule(mine, nowMs)
                    EventLog.record(container.database, EventType.REMINDER_CREATED, row.id, mapOf("title" to row.title, "fireAt" to row.fireAt, "in" to "skye", "why" to "clock app did not hold it"))
                    Log.w(TAG, "wake ${row.id}: not in the Clock app; Skye rings it")
                }
                com.jarvis.app.control.ClockAlarms.Verdict.VERIFIED -> {
                    AlarmTrail.note(context, row.id, AlarmTrail.CLOCK_CONFIRMED, title = row.title, due = row.fireAt)
                    Log.i(TAG, "wake ${row.id}: confirmed in the Clock app")
                    // Confirmed: Skye's back-up goes, so only the Clock app rings.
                    dao.byId(backupId(row.id))?.let { b -> ReminderScheduler(context).cancel(b); dao.delete(b.id) }
                }
                com.jarvis.app.control.ClockAlarms.Verdict.UNKNOWN -> {
                    // Hidden behind an earlier alarm, so not yet confirmed (audit 2 N23; the assessment: "an alarm reported as
                    // set is actually registered or has a verified fallback"): Skye arms its own two minutes after, on this
                    // phone only, and takes it away once the Clock app's is confirmed.
                    if (dao.byId(backupId(row.id)) == null) {
                        val backup = row.copy(id = backupId(row.id), alarmId = backupId(row.id).hashCode(), kind = "reminder", fireAt = row.fireAt + BACKUP_AFTER_MS, title = row.title.take(70) + " (back-up)")
                        dao.upsert(listOf(backup))
                        ReminderScheduler(context).schedule(backup, nowMs)
                        AlarmTrail.note(context, backup.id, AlarmTrail.ASKED, "Skye's back-up for an unconfirmed Clock alarm", title = backup.title, due = backup.fireAt)
                    }
                    Log.i(TAG, "wake ${row.id}: behind an earlier alarm; Skye's back-up armed, checked again later")
                }
            }
            // Only the soonest can be seen; a later one waits for its turn.
            if (v != com.jarvis.app.control.ClockAlarms.Verdict.MISSING) break
        }
        return out
    }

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
        // The ring of an offer he took (the gym at 06:15): cancelling it hands the offer back, so Skye can offer it again in
        // a free stretch later that day (2026-11-24: "i did cancel it in the morning … why wasn't it suggested for another
        // time"). Before, the pick stayed taken and the day counted the gym as done.
        runCatching {
            val day = java.time.Instant.ofEpochMilli(row.fireAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            com.jarvis.app.brain.DayOptimizer.pickFor(com.jarvis.app.brain.DayOptimizer.picks(context, day), row)?.let { com.jarvis.app.brain.DayOptimizer.untake(context, day, it.id) }
        }
        Log.i(TAG, "removed ${row.id} (${rows.size} row(s))")
    }
}
