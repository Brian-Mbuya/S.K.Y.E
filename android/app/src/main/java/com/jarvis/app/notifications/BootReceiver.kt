package com.jarvis.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.jarvis.app.JarvisApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

        val pending = goAsync()
        val app = context.applicationContext as JarvisApp
        CoroutineScope(Dispatchers.IO).launch {
            try {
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
            } catch (e: Exception) {
                Log.w(ReminderScheduler.TAG, "rebuild after ${intent.action} failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
