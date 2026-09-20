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
import com.jarvis.app.notifications.NudgeNotifier
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Every signal that is on, every fifteen minutes (v5 phase 3), and the
 * decision that follows (2026-09-20).
 *
 * Reads what the OS already knows — the sticky battery broadcast, the last
 * fix, the current network's name, the screen and the last half hour of app
 * usage — queues one observation per source on the outbox, drains it, and
 * then **asks the Dell whether there is anything to say**. If there is, it
 * is raised here, on the phone, by the phone: delivery never waits on a push
 * service. With the Dell away, the one time-critical rule — a battery about
 * to die — runs locally (non-negotiable 7).
 */
class SensorWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        val store = container.sensors
        val now = Instant.now()
        var queued = 0
        var reading: BatteryReading? = null

        if (store.isEnabled(Sensor.BATTERY)) {
            readBattery(applicationContext)?.let { current ->
                reading = current
                val previous = store.previousReading()
                val drain = Battery.drainPctPerHour(previous, current)
                val fullSince =
                    if (current.charging && current.pct >= 100) store.fullSince() ?: current.atMillis else null
                store.remember(current, fullSince, drain)
                queue(
                    container,
                    "device",
                    "battery",
                    Battery.features(current, drain, Battery.pluggedFullMinutes(fullSince, current.atMillis)),
                    now,
                )
                queued += 1
            }
        }
        val fix = if (store.isEnabled(Sensor.LOCATION) || store.isEnabled(Sensor.PLACE)) Sensors.lastLocation(applicationContext) else null
        if (store.isEnabled(Sensor.LOCATION) && fix != null) {
            queue(container, "location", "location", fix.features(now.toEpochMilli()), now)
            queued += 1
        }
        if (store.isEnabled(Sensor.PLACE)) {
            // The Wi-Fi name first, then a spot he named on the map. The name
            // is looked up and forgotten; the category is what is published.
            val place =
                store.placeFor(Sensors.currentSsid(applicationContext))
                    ?: fix?.takeIf { now.toEpochMilli() - it.atMillis < 30 * 60_000L }?.let { store.spotFor(it.lat, it.lon)?.place }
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
        if (store.isEnabled(Sensor.MPESA)) {
            // The inbox holds months of history: read it once a day, idempotent
            // on the transaction codes, so the ledger is never weeks behind.
            val last = store.backfillAt() ?: 0L
            if (now.toEpochMilli() - last > 24 * 60 * 60_000L) {
                val rows = runCatching { MpesaBackfill.run(applicationContext, container) }.getOrDefault(0)
                store.setBackfillAt(now.toEpochMilli())
                if (rows > 0) Log.i(TAG, "M-Pesa backfill queued $rows transactions")
            }
        }

        val token = container.settings.token.first()
        val reachable =
            try {
                if (token.isNotBlank()) {
                    val api = container.api(container.settings.baseUrl.first())
                    val auth = "Bearer $token"
                    container.outbox.drain(api, auth)
                    // The decision, now, over what was just published.
                    val decision = api.evaluate(auth)
                    if (decision.speaks && decision.recommendationId != null && store.markNudgeShown(decision.recommendationId)) {
                        NudgeNotifier.show(
                            applicationContext,
                            decision.recommendationId,
                            decision.action,
                            decision.reasons,
                            urgent = decision.action == "CHARGE_NOW" && (reading?.pct ?: 100) <= LocalRules.URGENT_PCT,
                        )
                    }
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                Log.i(TAG, "$queued reading(s) queued, server unreachable: ${e.message}")
                false
            }
        if (!reachable) reading?.let { LocalRules.charge(applicationContext, store, it) }
        else reading?.let { if (it.charging) store.setChargeWarnedPct(null) }
        return Result.success()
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

/**
 * The rule that must not depend on the Dell: a phone about to die is warned
 * by the phone. Once per step down — 20, 10, 5 — and reset by a charge.
 */
object LocalRules {
    const val WARN_PCT = 20
    const val URGENT_PCT = 10
    private val STEPS = listOf(WARN_PCT, URGENT_PCT, 5)

    suspend fun charge(context: Context, store: SensorStore, reading: BatteryReading) {
        if (reading.charging) {
            store.setChargeWarnedPct(null)
            return
        }
        val step = STEPS.filter { reading.pct <= it }.minOrNull() ?: return
        val warned = store.chargeWarnedPct()
        if (warned != null && warned <= step) return
        store.setChargeWarnedPct(step)
        NudgeNotifier.show(
            context,
            id = "local:charge:$step",
            action = "CHARGE_NOW",
            reasons = listOf("${reading.pct}% and not charging", "Jarvis is unreachable — said by the phone itself"),
            urgent = reading.pct <= URGENT_PCT,
        )
    }
}
