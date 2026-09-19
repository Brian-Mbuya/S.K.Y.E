package com.jarvis.app.sensors

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ContextEventIn
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/**
 * The first sensor (ambient pivot 3a): the battery, every fifteen minutes.
 *
 * Reads the sticky battery broadcast — no receiver has to stay alive for
 * that — computes the drain against the previous reading, queues one
 * observation on the outbox and drains it. The outbox is what makes a dead
 * Dell harmless: the reading waits, idempotent on its id, until the link is
 * back. Off unless the Signals toggle is on; then nothing is read at all.
 */
class BatteryWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        val store = container.sensors
        if (!store.batteryEnabled.first()) return Result.success()

        val reading = read(applicationContext) ?: return Result.success()
        val previous = store.previousReading()
        val drain = Battery.drainPctPerHour(previous, reading)
        val fullSince =
            when {
                reading.charging && reading.pct >= 100 -> store.fullSince() ?: reading.atMillis
                else -> null
            }
        val fullFor = Battery.pluggedFullMinutes(fullSince, reading.atMillis)
        store.remember(reading, fullSince, drain)

        container.outbox.queueContext(
            ContextEventIn(
                eventId = UUID.randomUUID().toString(),
                source = "device",
                type = "battery",
                occurredAt = Instant.ofEpochMilli(reading.atMillis).toString(),
                features = Battery.features(reading, drain, fullFor),
            )
        )
        return try {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                container.outbox.drain(api, "Bearer $token")
            }
            Result.success()
        } catch (e: Exception) {
            // The reading is queued; the next run sends it.
            Log.i(TAG, "battery reading queued, server unreachable: ${e.message}")
            Result.success()
        }
    }

    companion object {
        const val TAG = "jarvis.battery"
        private const val PERIODIC = "jarvis-battery"
        private const val ONE_SHOT = "jarvis-battery-now"

        /** The current state from the sticky broadcast; null if the OS has none yet. */
        fun read(context: Context): BatteryReading? {
            val intent: Intent =
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    ?: return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return null
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging =
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
            return BatteryReading(
                atMillis = System.currentTimeMillis(),
                pct = (level * 100 / scale).coerceIn(0, 100),
                charging = charging,
            )
        }

        fun schedulePeriodic(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<BatteryWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
                    .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** One reading now — when the toggle is turned on, and on app open. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<BatteryWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
}
