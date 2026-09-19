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

/**
 * Every sensor that is on, every fifteen minutes (ambient pivot, phase 3).
 *
 * Reads what the OS already knows — the sticky battery broadcast, the last
 * known location, the current network, the last half hour of app usage,
 * whether the screen is on — queues one observation per source on the
 * outbox and drains it. The outbox is what makes a dead Dell harmless: the
 * readings wait, idempotent on their ids, until the link is back. A sensor
 * that is off is not read at all.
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
                queue(container, Sensor.BATTERY, "battery", Battery.features(reading, drain, Battery.pluggedFullMinutes(fullSince, reading.atMillis)), now)
                queued += 1
            }
        }
        if (store.isEnabled(Sensor.WIFI)) {
            val places = store.places.first()
            Sensors.readWifi(applicationContext) { ssid -> places[ssid] }?.let {
                queue(container, Sensor.WIFI, "wifi", it, now)
                queued += 1
                // The place, on its own source, is what LEAVE_FOR_CLASS reads.
                val place = it["place"]
                if (place != null) {
                    queue(container, Sensor.WIFI, "place", JsonObject(mapOf("place" to place)), now, source = "place")
                }
            }
        }
        if (store.isEnabled(Sensor.LOCATION)) {
            Sensors.readLocation(applicationContext)?.let {
                queue(container, Sensor.LOCATION, "location", it, now)
                queued += 1
            }
        }
        if (store.isEnabled(Sensor.USAGE)) {
            Sensors.readUsage(applicationContext)?.let {
                queue(container, Sensor.USAGE, "usage", it, now)
                queued += 1
            }
        }
        if (store.isEnabled(Sensor.SCREEN)) {
            queue(container, Sensor.SCREEN, "screen", Sensors.readScreen(applicationContext), now)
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
        sensor: Sensor,
        type: String,
        features: JsonObject,
        now: Instant,
        source: String = sensor.source,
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
