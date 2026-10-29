package com.jarvis.app.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.getSystemService
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.ReminderDao

/**
 * Schedules cached reminders with `AlarmManager`.
 *
 * This is the whole point of ADR 0005: alarms are armed from Room, so they fire
 * with the backend unreachable, the app swiped away, or the phone offline for a
 * day. Nothing here touches the network.
 *
 * Exact alarms are used only for class starts and user-set reminders, and only
 * when the OS grants them. Everything else uses an inexact alarm, which
 * survives Doze with a delay the user will not notice on a daily brief.
 */
class ReminderScheduler(private val context: Context) {

    private val alarms = context.getSystemService<AlarmManager>()

    private fun intentFor(event: ReminderEventEntity): PendingIntent? {
        val intent =
            Intent(context, ReminderReceiver::class.java).apply {
                action = ACTION_FIRE
                // A distinct data URI keeps PendingIntents from being treated as
                // equal — extras alone do not distinguish them.
                data = android.net.Uri.parse("jarvis://reminder/${event.id}")
                putExtra(EXTRA_ID, event.id)
                putExtra(EXTRA_TITLE, event.title)
                putExtra(EXTRA_BODY, event.body)
                putExtra(EXTRA_CHANNEL, event.channel)
                putExtra(EXTRA_KIND, event.kind)
                putExtra(EXTRA_DEEP_LINK, event.deepLink)
                putExtra(EXTRA_FIRE_AT, event.fireAt)
            }
        return PendingIntent.getBroadcast(
            context,
            event.alarmId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Whether this reminder's alarm is armed right now — asked without
     * creating one (FLAG_NO_CREATE). A reboot, a force-stop or a crash clears
     * alarms silently; the watchdog uses this to notice and re-arm.
     */
    fun isArmed(event: ReminderEventEntity): Boolean {
        val intent =
            Intent(context, ReminderReceiver::class.java).apply {
                action = ACTION_FIRE
                data = android.net.Uri.parse("jarvis://reminder/${event.id}")
            }
        return PendingIntent.getBroadcast(context, event.alarmId, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) != null
    }

    /** Whether the OS will honour an exact alarm right now. */
    fun canScheduleExact(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarms?.canScheduleExactAlarms() == true
        } else {
            true
        }

    fun schedule(event: ReminderEventEntity, now: Long = System.currentTimeMillis()) {
        val manager = alarms ?: return
        if (event.fireAt <= now) return
        // The Clock app rings his wake alarms; Skye never rings them a second time.
        if (event.kind == LocalReminders.CLOCK) return
        val pending = intentFor(event) ?: return
        var how: String
        try {
            if (event.kind == "reminder" && canScheduleExact()) {
                // A reminder he typed is an alarm clock to the OS too: never
                // deferred by Doze, and the clock icon shows in the status bar.
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(event.fireAt, pending), pending)
                how = "alarm clock"
            } else if (event.exact && canScheduleExact()) {
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    event.fireAt,
                    pending,
                )
                how = "exact"
            } else {
                // Degrade rather than fail. A daily brief a few minutes late is
                // fine; a crash because a permission was denied is not.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, event.fireAt, pending)
                how = if (canScheduleExact()) "inexact" else "inexact: exact alarms not allowed"
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "exact alarm refused, falling back to inexact", e)
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, event.fireAt, pending)
            how = "inexact: exact refused"
        }
        // Asked is not armed (2026-10-19): the OS is asked whether it holds it.
        if (event.kind == "reminder") {
            val held = isArmed(event)
            AlarmTrail.note(context, event.id, if (held) AlarmTrail.ARMED else AlarmTrail.NOT_ARMED, if (held) "$how, checked with the phone" else how, title = event.title, due = event.fireAt)
        }
    }

    fun cancel(event: ReminderEventEntity) {
        intentFor(event)?.let { alarms?.cancel(it) }
    }

    /**
     * Arm every future reminder in the cache and cancel the ones that are gone.
     *
     * Called after a sync, after boot, and after a timezone change. Because
     * alarm ids are derived from the server's stable event id, re-arming an
     * unchanged reminder replaces its alarm rather than adding a second one.
     */
    suspend fun rebuild(
        dao: ReminderDao,
        cancelled: List<ReminderEventEntity> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): Int {
        cancelled.forEach(::cancel)
        dao.deleteFired(now - FIRED_RETENTION_MILLIS)
        val upcoming = dao.upcoming(now)
        upcoming.forEach { schedule(it, now) }
        // A snoozed alarm lives only in AlarmManager, which a reboot or a self-update empties:
        // the book brings it back at its snoozed time (2026-10-07, scenario V).
        var snoozed = 0
        for ((id, at) in snoozes.live(now)) {
            val row = dao.byId(id)
            if (row == null || id in cancelled.map { it.id }) {
                snoozes.remove(id)
                continue
            }
            schedule(row.copy(fireAt = at), now)
            snoozed += 1
        }
        Log.i(TAG, "armed ${upcoming.size} reminder(s) and $snoozed snoozed; cancelled ${cancelled.size}")
        return upcoming.size + snoozed
    }

    /** Snoozes by reminder id, kept outside AlarmManager so they outlive a reboot. */
    private val snoozes = SnoozeBook(context)

    /**
     * Re-arm one reminder a few minutes later.
     *
     * The alarm id is derived from the event id, so the replacement claims the
     * same slot as the original: snoozing can only ever leave exactly one
     * pending alarm, never a duplicate.
     */
    fun snooze(event: ReminderEventEntity, now: Long = System.currentTimeMillis()) {
        val manager = alarms ?: return
        val pending = intentFor(event) ?: return
        manager.cancel(pending)
        val fireAt = now + SNOOZE_MINUTES * 60_000
        snoozes.put(event.id, fireAt)
        try {
            if (canScheduleExact()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "exact snooze refused; using inexact", e)
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
        }
        Log.i(TAG, "snoozed ${event.id} for $SNOOZE_MINUTES min")
    }

    companion object {
        const val TAG = "JarvisReminders"
        const val ACTION_FIRE = "com.jarvis.app.FIRE_REMINDER"
        const val ACTION_SNOOZE = "com.jarvis.app.SNOOZE_REMINDER"
        const val ACTION_DISMISS = "com.jarvis.app.action.DISMISS"
        const val EXTRA_FIRE_AT = "fire_at"
        const val SNOOZE_MINUTES = 10L
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_KIND = "kind"
        const val EXTRA_DEEP_LINK = "deep_link"

        /** Keep fired reminders briefly so a reboot right after one does not lose it. */
        private const val FIRED_RETENTION_MILLIS = 6 * 60 * 60 * 1000L
    }
}