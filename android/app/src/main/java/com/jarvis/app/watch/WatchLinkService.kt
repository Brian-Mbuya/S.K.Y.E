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
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.MainActivity
import com.jarvis.app.R
import com.jarvis.app.notifications.NotificationChannels
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * The watch link, kept — and Jarvis's live line (2026-09-23).
 *
 * Two problems, one fix. The BLE link to the Oraimo lived only as long as the
 * process, and the Tecno kills background processes — so the wrist went quiet
 * whenever the app had not been opened lately. And a killed, restricted app is
 * exactly why "the reminders come late": its work waits for the OS's leisure.
 *
 * A foreground service of type `connectedDevice` is what Android offers an app
 * that holds a link to a wearable: while it runs, the process stays, the link
 * stays, and Jarvis's own work runs when it asks to.
 *
 * Its notification was a line nobody read ("watch linked"). Since the evening
 * of the 23rd it is the most useful line Jarvis has: what is next, and what it
 * asks of him — "COSC 464 · in 40 min / leave 15:40 · SRP B01A" — silent, in
 * the shade and on the lock screen, refreshed every time the worker thinks.
 * Jarvis in the phone's own surfaces, not only behind an icon. Off in Settings.
 */
class WatchLinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    /** `adb shell dumpsys activity service com.jarvis.app/.watch.WatchLinkService`: the day as Jarvis sees it ([com.jarvis.app.brain.Dump]), over USB only. */
    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        val app = applicationContext as? JarvisApp ?: return
        // "export": his months as counts by day and week, for his slides (Export), nothing else.
        if (args?.contains("export") == true) {
            runCatching { runBlocking { kotlinx.coroutines.withTimeout(60_000L) { com.jarvis.app.brain.Export.write(app.container, writer) } } }
                .onFailure { writer.println("export failed: $it") }
            return
        }
        runCatching { runBlocking { kotlinx.coroutines.withTimeout(30_000L) { com.jarvis.app.brain.Dump.write(app.container, writer) } } }
            .onFailure { writer.println("dump failed: $it") }
    }

    /** He unlocked the phone and the last fix is over two minutes old: look again (2026-11-04, "update faster"). */
    private val unlocked =
        object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val last = runCatching { com.jarvis.app.sensors.Sensors.lastLocation(context) }.getOrNull()
                if (last == null || System.currentTimeMillis() - last.atMillis > 2 * 60_000L) {
                    // Soon, not now (2026-11-12): he unlocks the phone dozens of times a day, and HOME asks for its own run when he opens it.
                    val app = context.applicationContext
                    com.jarvis.app.sensors.SensorWorker.enqueueSoon(app, (app as? com.jarvis.app.JarvisApp)?.container?.ticks?.value ?: 0L)
                }
            }
        }

    /**
     * A Wi-Fi joined or lost is a place changing (2026-12-02, found on the test phone): the hostel and the campus are named by
     * their networks and have no fence, so walking in waited for the quarter-hour tick. Now it asks for a batched run.
     */
    private val wifi =
        object : android.net.ConnectivityManager.NetworkCallback() {
            private fun soon() {
                val app = applicationContext
                com.jarvis.app.sensors.SensorWorker.enqueueSoon(app, (app as? JarvisApp)?.container?.ticks?.value ?: 0L)
            }
            override fun onAvailable(network: android.net.Network) = soon()
            override fun onLost(network: android.net.Network) = soon()
        }

    override fun onCreate() {
        super.onCreate()
        runCatching { ContextCompat.registerReceiver(this, unlocked, android.content.IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED) }
        runCatching {
            val request = android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build()
            getSystemService(android.net.ConnectivityManager::class.java)?.registerNetworkCallback(request, wifi)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? JarvisApp ?: return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        val shown =
            runCatching {
                val n = notification(this, lastTitle, lastText)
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
        runCatching { unregisterReceiver(unlocked) }
        runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(wifi) }
        running = false
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    companion object {
        private const val TAG = "jarvis.watch.link"
        private const val ID = 0x5741
        private const val ACTION_STOP = "com.jarvis.app.watch.STOP_LINK"

        @Volatile private var running = false
        @Volatile private var lastTitle = "Skye"
        @Volatile private var lastText = "Watching the time, the place and what is next."

        private fun notification(context: Context, title: String, text: String): android.app.Notification {
            NotificationChannels.ensure(context)
            val open =
                PendingIntent.getActivity(
                    context, ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            return NotificationCompat.Builder(context, NotificationChannels.HUD)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText("Skye")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setColor(0xFFFF7A1A.toInt())
                .setContentIntent(open)
                .build()
        }

        /**
         * The live line: what is next and what it asks of him. Replaces the
         * service's notification in place (no sound, no buzz); remembered for the
         * next start. A no-op while the service is not running.
         */
        fun hud(context: Context, title: String, text: String) {
            val same = title == lastTitle && text == lastText
            lastTitle = title
            lastText = text
            // Without the service (no watch yet, or no Bluetooth grant) the line is
            // still posted — a plain ongoing notification in the same place — so
            // "what's next" is in the shade whether or not a watch is linked.
            if (same && running) return
            runCatching { NotificationManagerCompat.from(context).notify(ID, notification(context, title, text)) }
        }

        /**
         * Start (or keep) the link when a watch is chosen — or can be, once the
         * Bluetooth grant is there — and he has not turned it off; stop it
         * otherwise. Safe to call from anywhere — a start Android refuses is
         * simply retried next time.
         */
        fun ensure(context: Context) {
            val app = context.applicationContext as? JarvisApp ?: return
            val watch = app.container.watch
            val wanted = (watch.configured() || watch.canLink()) && runBlocking { runCatching { app.container.sensors.watchLinkOn.first() }.getOrDefault(true) }
            val intent = Intent(context, WatchLinkService::class.java)
            if (wanted) {
                // Already holding it: just make sure the link itself is up.
                if (running) {
                    watch.start()
                    return
                }
                runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure { Log.i(TAG, "link start deferred: ${it.message}") }
            } else if (running) {
                runCatching { context.startService(intent.setAction(ACTION_STOP)) }
            }
        }
    }
}
