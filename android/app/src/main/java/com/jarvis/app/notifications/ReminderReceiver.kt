package com.jarvis.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.MainActivity
import com.jarvis.app.R

/** Posts the notification when an alarm fires. Reads nothing from the network. */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ReminderScheduler.ACTION_SNOOZE -> return snooze(context, intent)
            ReminderScheduler.ACTION_DISMISS -> {
                intent.getStringExtra(ReminderScheduler.EXTRA_ID)?.let { NotificationManagerCompat.from(context).cancel(it.hashCode()) }
                return
            }
            ReminderScheduler.ACTION_FIRE -> Unit
            else -> return
        }

        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID) ?: return
        // It is ringing: a snooze written down for it has done its job.
        SnoozeBook(context).remove(id)
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty()
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty()
        val channel = intent.getStringExtra(ReminderScheduler.EXTRA_CHANNEL).orEmpty()
        val kind = intent.getStringExtra(ReminderScheduler.EXTRA_KIND).orEmpty()
        val deepLink = intent.getStringExtra(ReminderScheduler.EXTRA_DEEP_LINK).orEmpty()
        // How late the OS delivered it (2026-10-12: his TECNO lists Jarvis's exact alarms with a one-hour window;
        // this measures whether it fires them late). Read with `adb logcat -s JarvisReminders`.
        intent.getLongExtra(ReminderScheduler.EXTRA_FIRE_AT, 0L).takeIf { it > 0 }?.let { at ->
            Log.i(ReminderScheduler.TAG, "fired $kind ${(System.currentTimeMillis() - at) / 1000} s after its time")
            if (kind == "reminder") AlarmTrail.note(context, id, AlarmTrail.FIRED, "${(System.currentTimeMillis() - at) / 1000} s after its time")
        }

        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            // Permission was revoked after the alarm was set. Nothing to do —
            // the app stays usable and does not crash.
            Log.i(ReminderScheduler.TAG, "notification permission absent; skipping $id")
            if (kind == "reminder") AlarmTrail.note(context, id, AlarmTrail.NO_PERMISSION)
            return
        }

        NotificationChannels.ensure(context)

        // A reminder the owner typed is an alarm (v5): the service rings it —
        // over the lock screen, the chosen ringtone on loop, Dismiss and
        // Snooze — with or without a page. Classes and deadlines stay
        // notifications.
        if (kind == "reminder") {
            // A reminder read off a message says where it came from (repair notes P): the group, who, their words.
            val said = sourceLine(context, title, intent.getLongExtra(ReminderScheduler.EXTRA_FIRE_AT, 0L)) ?: body
            // In class nothing rings (2026-09-25): the wrist buzzes and says it, the shade keeps it.
            if (ClassMode.quietNow(context)) {
                ClassMode.quietReminder(context, id, title, said)
                AlarmTrail.note(context, id, AlarmTrail.HELD_QUIET)
                return
            }
            // Only a wake-up rings, and only when the Clock app did not hold it (2026-11-21, Brian: "strip features we can
            // get from the phone like the alarm"): the Clock app is his alarm clock; a reminder is a notification.
            if (title == "Wake up" || id.contains("backup:") || title.endsWith("(back-up)")) {
                AlarmService.ring(context, id, title, said, AlarmService.MODE_ALARM)
                return
            }
        }
        // The Dell arms a class alarm an hour before; the phone's schedule
        // engine already says get ready / leave / late from the place and his
        // own travel times, so this is a tick to re-evaluate, never a second
        // text that could disagree with the screen.
        if (kind == "class_start") {
            com.jarvis.app.sensors.SensorWorker.enqueue(context.applicationContext)
            return
        }

        val open =
            PendingIntent.getActivity(
                context,
                id.hashCode(),
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_OPEN_DEEP_LINK, deepLink)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat.Builder(context, NotificationChannels.resolve(channel))
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(open)
                .setPriority(NotificationCompat.PRIORITY_MAX)

        when (kind) {
            "class_start" -> {
                builder.setCategory(NotificationCompat.CATEGORY_EVENT)
                builder.addAction(0, "Open timetable", open)
                builder.addAction(0, "Snooze ${ReminderScheduler.SNOOZE_MINUTES} min",
                    snoozeIntent(context, intent, id))
            }
            "deadline" -> builder.addAction(0, "Open", open)
            // A reminder he set: a notification that can be pushed back, never a page that rings (2026-11-21).
            "reminder" -> {
                builder.setCategory(NotificationCompat.CATEGORY_REMINDER)
                builder.addAction(0, "Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", snoozeIntent(context, intent, id))
            }
        }

        val notification = builder.build()
        try {
            NotificationManagerCompat.from(context).notify(id.hashCode(), notification)
        } catch (e: SecurityException) {
            Log.w(ReminderScheduler.TAG, "notify refused for $id", e)
        }
    }

    private fun snoozeIntent(context: Context, source: Intent, id: String): PendingIntent {
        val intent =
            Intent(source).apply {
                action = ReminderScheduler.ACTION_SNOOZE
                setClass(context, ReminderReceiver::class.java)
                data = android.net.Uri.parse("jarvis://snooze/$id")
            }
        return PendingIntent.getBroadcast(
            context,
            ("snooze:$id").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Push one reminder back, from the notification itself.
     *
     * Read from Room rather than trusting the intent: the reminder may have
     * been changed or removed since the alarm was set, and a snooze must not
     * resurrect something that no longer exists.
     */
    private fun snooze(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ReminderScheduler.EXTRA_ID) ?: return
        NotificationManagerCompat.from(context).cancel(id.hashCode())

        val app = context.applicationContext as com.jarvis.app.JarvisApp
        goAsyncBounded(ReminderScheduler.TAG) {
            val event = app.container.database.reminderDao().byId(id)
            if (event == null) {
                Log.i(ReminderScheduler.TAG, "snooze ignored; $id is gone")
            } else {
                ReminderScheduler(context).snooze(event)
            }
        }
    }

    /** "From Isaac in GDG Core Team: “…”" for a reminder read off a message; null for one he set himself. A small file read. */
    private fun sourceLine(context: Context, title: String, fireAt: Long): String? {
        val app = context.applicationContext as? com.jarvis.app.JarvisApp ?: return null
        return runCatching {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeoutOrNull(1_000L) { app.container.provenance.of(title, fireAt) }?.let { app.container.provenance.line(it) }
            }
        }.getOrNull()
    }

    companion object {
        const val EXTRA_OPEN_DEEP_LINK = "open_deep_link"
    }
}