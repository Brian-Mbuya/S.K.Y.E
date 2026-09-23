package com.jarvis.app.watch

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.notifications.NotificationChannels
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * The watch link, kept (2026-09-23).
 *
 * Two problems, one fix. The BLE link to the Oraimo lived only as long as the
 * process, and the Tecno kills background processes — so the wrist went quiet
 * whenever the app had not been opened lately. And a killed, restricted app is
 * exactly why "the reminders come late": its work waits for the OS's leisure.
 *
 * A foreground service of type `connectedDevice` is what Android offers an app
 * that holds a link to a wearable: while it runs, the process stays, the link
 * stays, and Jarvis's own work runs when it asks to. Its notification is the
 * quietest there is (minimum importance: no icon, no sound, folded at the
 * bottom of the shade). Off in Settings → Watch, for whoever would rather not.
 */
class WatchLinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? JarvisApp ?: return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        val shown =
            runCatching {
                val n = notification()
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(ID, n)
            }
        if (shown.isFailure) {
            // Refused (started from the background at a moment Android does not
            // allow): nothing breaks — the next exact alarm or app open tries again.
            Log.w(TAG, "could not hold the watch link in the foreground", shown.exceptionOrNull())
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        app.container.watch.start()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private fun notification(): android.app.Notification {
        NotificationChannels.ensure(this)
        val open =
            PendingIntent.getActivity(
                this, ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Builder(this, NotificationChannels.QUIET)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Jarvis · watch linked")
            .setContentText("Keeps the Oraimo and your reminders on time. Off in Settings → Watch.")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .build()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    companion object {
        private const val TAG = "jarvis.watch.link"
        private const val ID = 0x5741
        private const val ACTION_STOP = "com.jarvis.app.watch.STOP_LINK"

        @Volatile private var running = false

        /**
         * Start (or keep) the link when a watch is chosen, the permission is there
         * and he has not turned it off; stop it otherwise. Safe to call from
         * anywhere — a start Android refuses is simply retried next time.
         */
        fun ensure(context: Context) {
            val app = context.applicationContext as? JarvisApp ?: return
            val wanted = app.container.watch.configured() && runBlocking { runCatching { app.container.sensors.watchLinkOn.first() }.getOrDefault(true) }
            val intent = Intent(context, WatchLinkService::class.java)
            if (wanted) {
                // Already holding it: just make sure the link itself is up.
                if (running) {
                    app.container.watch.start()
                    return
                }
                runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure { Log.i(TAG, "link start deferred: ${it.message}") }
            } else if (running) {
                runCatching { context.startService(intent.setAction(ACTION_STOP)) }
            }
        }
    }
}
