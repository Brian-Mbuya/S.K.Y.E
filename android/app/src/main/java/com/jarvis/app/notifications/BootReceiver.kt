package com.jarvis.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.jarvis.app.JarvisApp

/**
 * Rebuilds the alarm set from Room.
 *
 * `AlarmManager` forgets everything on reboot, so without this every future
 * reminder is silently lost until the next sync — which on a phone that is
 * often off Wi-Fi could be hours. A timezone change matters for the same
 * reason: the instants are still correct, but the alarms need re-arming
 * against the new wall clock.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED -> Unit
            else -> return
        }

        val app = context.applicationContext as JarvisApp
        // Boot and an update are background broadcasts (60 s); the alarms come first either way.
        // Reboots and updates drop geofences; the next tick re-adds them.
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) com.jarvis.app.places.Geofences.forget(context)
        goAsyncBounded(ReminderScheduler.TAG, deadlineMs = 25_000L) {
            NotificationChannels.ensure(context)
            val armed =
                ReminderScheduler(context).rebuild(app.container.database.reminderDao())
            Log.i(ReminderScheduler.TAG, "${intent.action}: re-armed $armed reminder(s)")
            // Refresh in the background too, but only as an extra: the
            // rebuild above already restored everything the cache knows.
            ReminderSyncWorker.enqueue(context)
            // After a reboot the watch link comes back by itself.
            runCatching { com.jarvis.app.watch.WatchLinkService.ensure(context) }
            // And the watchdog looks over what a reboot tends to break.
            com.jarvis.app.sensors.SelfHealing.run(context, app.container, com.jarvis.app.sensors.SelfHealing.FROM_BOOT)
        }
    }
}
