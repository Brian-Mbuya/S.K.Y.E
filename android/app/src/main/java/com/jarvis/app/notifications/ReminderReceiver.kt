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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE).orEmpty()
        val body = intent.getStringExtra(ReminderScheduler.EXTRA_BODY).orEmpty()
        val channel = intent.getStringExtra(ReminderScheduler.EXTRA_CHANNEL).orEmpty()
        val kind = intent.getStringExtra(ReminderScheduler.EXTRA_KIND).orEmpty()
        val deepLink = intent.getStringExtra(ReminderScheduler.EXTRA_DEEP_LINK).orEmpty()

        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            // Permission was revoked after the alarm was set. Nothing to do —
            // the app stays usable and does not crash.
            Log.i(ReminderScheduler.TAG, "notification permission absent; skipping $id")
            return
        }

        NotificationChannels.ensure(context)

        // A reminder the owner typed is an alarm (v5): the service rings it —
        // over the lock screen, the chosen ringtone on loop, Dismiss and
        // Snooze — with or without a page. Classes and deadlines stay
        // notifications.
        if (kind == "reminder") {
            // In class nothing rings (2026-09-25): the wrist buzzes and says it, the shade keeps it.
            if (ClassMode.inClassNow(context)) {
                ClassMode.quietReminder(context, id, title, body)
                return
            }
            AlarmService.ring(context, id, title, body, AlarmService.MODE_ALARM)
            return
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

        val pending = goAsync()
        val app = context.applicationContext as com.jarvis.app.JarvisApp
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val event = app.container.database.reminderDao().byId(id)
                if (event == null) {
                    Log.i(ReminderScheduler.TAG, "snooze ignored; $id is gone")
                } else {
                    ReminderScheduler(context).snooze(event)
                }
            } catch (e: Exception) {
                Log.w(ReminderScheduler.TAG, "snooze failed for $id", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_DEEP_LINK = "open_deep_link"
    }
}