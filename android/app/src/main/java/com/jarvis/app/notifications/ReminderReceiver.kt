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
        if (intent.action != ReminderScheduler.ACTION_FIRE) return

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

        val builder =
            NotificationCompat.Builder(context, NotificationChannels.resolve(channel))
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(open)

        // One action per notification, and only where it means something.
        when (kind) {
            "class_start" -> builder.addAction(0, "Open timetable", open)
            "deadline" -> builder.addAction(0, "Open", open)
        }

        try {
            NotificationManagerCompat.from(context).notify(id.hashCode(), builder.build())
        } catch (e: SecurityException) {
            Log.w(ReminderScheduler.TAG, "notify refused for $id", e)
        }
    }

    companion object {
        const val EXTRA_OPEN_DEEP_LINK = "open_deep_link"
    }
}
