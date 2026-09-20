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

        // A reminder the owner typed is an alarm (v5): the alarm channel, the
        // alarm sound on loop, and a full-screen page over the lock screen
        // with Dismiss and Snooze. Classes and deadlines stay notifications.
        val alarm = kind == "reminder"
        val builder =
            NotificationCompat.Builder(context, if (alarm) NotificationChannels.ALARMS else NotificationChannels.resolve(channel))
                .setSmallIcon(R.drawable.ic_launcher)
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
            "reminder" -> {
                val ring =
                    PendingIntent.getActivity(
                        context,
                        ("alarm:$id").hashCode(),
                        AlarmActivity.intent(context, intent),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                builder
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setFullScreenIntent(ring, true)
                    .setOngoing(true)
                    .setContentIntent(ring)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .addAction(0, "Dismiss", dismissIntent(context, id))
                    .addAction(0, "Snooze ${ReminderScheduler.SNOOZE_MINUTES} min", snoozeIntent(context, intent, id))
            }
        }

        val notification = builder.build()
        if (alarm) notification.flags = notification.flags or android.app.Notification.FLAG_INSISTENT
        try {
            NotificationManagerCompat.from(context).notify(id.hashCode(), notification)
        } catch (e: SecurityException) {
            Log.w(ReminderScheduler.TAG, "notify refused for $id", e)
        }
        // Full-screen intents are only honoured by the OS when the screen is
        // off; with it on, the page is opened here so the alarm still rings.
        if (alarm) {
            val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (power?.isInteractive == true) runCatching { context.startActivity(AlarmActivity.intent(context, intent)) }
        }
    }

    private fun dismissIntent(context: Context, id: String): PendingIntent {
        val intent =
            Intent(context, ReminderReceiver::class.java).apply {
                action = ReminderScheduler.ACTION_DISMISS
                data = android.net.Uri.parse("jarvis://dismiss/$id")
                putExtra(ReminderScheduler.EXTRA_ID, id)
            }
        return PendingIntent.getBroadcast(
            context,
            ("dismiss:$id").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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