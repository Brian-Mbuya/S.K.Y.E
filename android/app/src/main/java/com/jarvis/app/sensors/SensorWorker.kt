package com.jarvis.app.sensors

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.di.AppContainer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Every signal that is on, every fifteen minutes (v5 phase 3).
 *
 * Reads what the OS already knows — the sticky battery broadcast, the current
 * network's name, the screen and the last half hour of app usage — queues one
 * observation per source on the outbox and drains it. The outbox is what
 * makes a dead Dell harmless: the readings wait, idempotent on their ids,
 * until the link is back. A signal that is off is not read at all. Nothing
 * here asks the user anything.
 */
class SensorWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        val store = container.sensors
        val now = Instant.now()
        var queued = 0

        if (store.isEnabled(Sensor.BATTERY)) {
            readBattery(applicationContext)?.let { reading ->
                val previous = store.previousReading()
                val drain = Battery.drainPctPerHour(previous, reading)
                val fullSince =
                    if (reading.charging && reading.pct >= 100) store.fullSince() ?: reading.atMillis else null
                store.remember(reading, fullSince, drain)
                queue(
                    container,
                    "device",
                    "battery",
                    Battery.features(reading, drain, Battery.pluggedFullMinutes(fullSince, reading.atMillis)),
                    now,
                )
                queued += 1
            }
        }
        if (store.isEnabled(Sensor.PLACE)) {
            // The network name is looked up and forgotten; only the category
            // the owner gave it leaves the phone.
            val place = store.placeFor(Sensors.currentSsid(applicationContext))
            if (place != null) {
                store.rememberPlace(place, now.toEpochMilli())
                queue(container, "place", "place", JsonObject(mapOf("place" to JsonPrimitive(place))), now)
                queued += 1
            }
        }
        if (store.isEnabled(Sensor.SCREEN)) {
            val screen = Sensors.readScreen(applicationContext, now.toEpochMilli())
            val usage = Sensors.readUsage(applicationContext) ?: JsonObject(emptyMap())
            queue(container, "screen", "screen", JsonObject(screen + usage), now)
            queued += 1
        }

        return try {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                container.outbox.drain(api, "Bearer $token")
            }
            Result.success()
        } catch (e: Exception) {
            Log.i(TAG, "$queued reading(s) queued, server unreachable: ${e.message}")
            Result.success()
        }
    }

    private suspend fun queue(
        container: AppContainer,
        source: String,
        type: String,
        features: JsonObject,
        now: Instant,
    ) {
        container.outbox.queueContext(
            ContextEventIn(
                eventId = UUID.randomUUID().toString(),
                source = source,
                type = type,
                occurredAt = now.toString(),
                features = features,
            )
        )
    }

    companion object {
        const val TAG = "jarvis.sensors"
        private const val PERIODIC = "jarvis-sensors"
        private const val ONE_SHOT = "jarvis-sensors-now"

        /** The current battery state from the sticky broadcast; null if the OS has none yet. */
        fun readBattery(context: Context): BatteryReading? {
            val intent: Intent =
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return null
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging =
                status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            return BatteryReading(
                atMillis = System.currentTimeMillis(),
                pct = (level * 100 / scale).coerceIn(0, 100),
                charging = charging,
            )
        }

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SensorWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** One reading now — when a toggle is turned on, and on app open. */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SensorWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
}
