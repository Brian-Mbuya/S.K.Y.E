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
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.ReadingRow
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.data.remote.DecisionIn
import com.jarvis.app.data.remote.DecisionsBatchIn
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.NudgeNotifier
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Every signal that is on, every fifteen minutes — and then Jarvis decides,
 * here, on the phone (v5, 2026-09-20).
 *
 * Reads what the OS already knows, keeps a copy in Room, queues one
 * observation per source for the Dell, and runs [LocalJarvis] over what the
 * phone has: the readings, the timetable, the ledger, its own decision log.
 * If there is something to say it is raised here. The Dell receives the
 * readings and the decisions when the link is back and stays the record;
 * nothing a notification needs waits on it. No GPU, no model.
 */
class SensorWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        val store = container.sensors
        val db = container.database
        val now = Instant.now()
        val nowMs = now.toEpochMilli()
        var reading: BatteryReading? = null
        var drain: Double? = null

        if (store.isEnabled(Sensor.BATTERY)) {
            readBattery(applicationContext)?.let { current ->
                reading = current
                val previous = store.previousReading()
                drain = Battery.drainPctPerHour(previous, current)
                val fullSince =
                    if (current.charging && current.pct >= 100) store.fullSince() ?: current.atMillis else null
                store.remember(current, fullSince, drain)
                val features = Battery.features(current, drain, Battery.pluggedFullMinutes(fullSince, current.atMillis))
                db.readingDao().put(ReadingRow(source = "device", at = nowMs, json = features.toString()))
                queue(container, "device", "battery", features, now)
            }
        }
        val fix = if (store.isEnabled(Sensor.LOCATION) || store.isEnabled(Sensor.PLACE)) Sensors.lastLocation(applicationContext) else null
        if (store.isEnabled(Sensor.LOCATION) && fix != null) {
            queue(container, "location", "location", fix.features(nowMs), now)
        }
        var place: String? = null
        if (store.isEnabled(Sensor.PLACE)) {
            // The Wi-Fi name first, then a spot he named on the map. The name
            // is looked up and forgotten; the category is what is published.
            place =
                store.placeFor(Sensors.currentSsid(applicationContext))
                    ?: fix?.takeIf { nowMs - it.atMillis < 30 * 60_000L }?.let { store.spotFor(it.lat, it.lon)?.place }
            if (place != null) {
                store.rememberPlace(place, nowMs)
                val features = JsonObject(mapOf("place" to JsonPrimitive(place)))
                db.readingDao().put(ReadingRow(source = "place", at = nowMs, json = features.toString()))
                queue(container, "place", "place", features, now)
            }
        }
        var screenOn: Boolean? = null
        var screenOnMinutes: Int? = null
        if (store.isEnabled(Sensor.SCREEN)) {
            val screen = Sensors.readScreen(applicationContext, nowMs)
            screenOn = (screen["screen_on"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            screenOnMinutes = (screen["screen_on_minutes"] as? JsonPrimitive)?.content?.toIntOrNull()
            val usage = Sensors.readUsage(applicationContext) ?: JsonObject(emptyMap())
            val features = JsonObject(screen + usage)
            db.readingDao().put(ReadingRow(source = "screen", at = nowMs, json = features.toString()))
            queue(container, "screen", "screen", features, now)
        }
        if (store.isEnabled(Sensor.MPESA)) {
            // The inbox holds months of history: read it once a day, idempotent
            // on the transaction codes, so the ledger is never weeks behind.
            val last = store.backfillAt() ?: 0L
            if (nowMs - last > 24 * 60 * 60_000L) {
                val rows = runCatching { MpesaBackfill.run(applicationContext, container) }.getOrDefault(0)
                store.setBackfillAt(nowMs)
                if (rows > 0) Log.i(TAG, "M-Pesa backfill queued $rows transactions")
            }
        }
        db.readingDao().prune(nowMs - 14L * 24 * 60 * 60_000L)

        // --- decide, here ---------------------------------------------------------
        val zoned = ZonedDateTime.now()
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val routine = store.routine.first()
        // Tonight's bedtime belongs to the day that started this morning; after
        // midnight it is still "last night's" until the wake time.
        val night = if (zoned.toLocalTime() < LocalTime.of(4, 0)) zoned.toLocalDate().minusDays(1) else zoned.toLocalDate()
        val situation =
            Situation(
                now = zoned,
                battery = reading,
                drainPctPerHour = drain,
                drainHistory = drainHistory(db, nowMs),
                knownSockets = knownSockets(db, nowMs),
                place = place ?: store.lastPlace.first()?.takeIf { nowMs - it.second < 45 * 60_000L }?.first,
                screenOn = screenOn ?: Sensors.readScreen(applicationContext, nowMs)["screen_on"]?.let { (it as? JsonPrimitive)?.content?.toBooleanStrictOrNull() },
                screenOnMinutes = screenOnMinutes,
                slots = slots,
                money =
                    if (store.isEnabled(Sensor.MPESA)) {
                        val ledger = db.ledgerDao().since(nowMs - 60L * 24 * 60 * 60_000L)
                        if (ledger.isEmpty()) null else Money.summary(ledger, zoned, store.budgets.first())
                    } else null,
                routine = routine,
                bedtime = RoutinePlanner.bedtime(routine, slots, night, zoned.zone),
                wake = RoutinePlanner.wakeTime(routine, slots, zoned.toLocalDate(), zoned.zone),
                lastInteractiveAt = Sensors.lastInteractiveAt(applicationContext, nowMs),
                nagsEnabled = store.nagsEnabled.first(),
            )
        val history = db.decisionDao().spokenSince(nowMs - 31L * 24 * 60 * 60_000L)
        val decision = LocalJarvis.decide(situation, history)
        db.decisionDao().put(
            DecisionRow(
                id = decision.id,
                at = nowMs,
                action = decision.action,
                reasons = decision.reasons.joinToString("\n"),
                spoke = decision.speaks,
                suppressedBy = decision.suppressedBy,
                urgent = decision.urgent,
                response = null,
                synced = false,
            )
        )
        if (decision.speaks) {
            NudgeNotifier.show(applicationContext, decision.id, decision.action, decision.reasons, decision.urgent)
        }
        db.decisionDao().prune(nowMs - 45L * 24 * 60 * 60_000L)
        // The next moment the routine cares about, to the minute.
        RoutineAlarms.schedule(applicationContext, RoutineAlarms.next(situation, decision))

        // --- and tell the Dell, if it is there --------------------------------------
        try {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                val auth = "Bearer $token"
                container.outbox.drain(api, auth)
                syncDecisions(container, api, auth)
                runCatching { api.routine(auth) }.getOrNull()?.let { store.setRoutineJson(it.toString()) }
            }
        } catch (e: Exception) {
            Log.i(TAG, "readings queued, server unreachable: ${e.message}")
        }
        return Result.success()
    }

    /** Drain readings from the last week, today's excluded — a baseline that includes today judges nothing. */
    private suspend fun drainHistory(db: com.jarvis.app.data.local.JarvisDatabase, nowMs: Long): List<Double> =
        db.readingDao()
            .since("device", nowMs - 7L * 24 * 60 * 60_000L)
            .filter { it.at < nowMs - 24L * 60 * 60_000L }
            .mapNotNull { row ->
                runCatching { kotlinx.serialization.json.Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()
                    ?.get("drain_pct_per_hour")?.jsonPrimitive?.doubleOrNull
            }
            .filter { it > 0 }

    /** Places the phone was charging at, by a place reading in the half hour before. */
    private suspend fun knownSockets(db: com.jarvis.app.data.local.JarvisDatabase, nowMs: Long): List<String> {
        val since = nowMs - 30L * 24 * 60 * 60_000L
        val places = db.readingDao().since("place", since)
        val devices = db.readingDao().since("device", since)
        val counts = mutableMapOf<String, Int>()
        for (d in devices) {
            val charging =
                runCatching { kotlinx.serialization.json.Json.parseToJsonElement(d.json) as JsonObject }.getOrNull()
                    ?.get("charging")?.jsonPrimitive?.content == "true"
            if (!charging) continue
            val place =
                places.lastOrNull { it.at <= d.at && d.at - it.at <= 30 * 60_000L }?.let { p ->
                    runCatching { kotlinx.serialization.json.Json.parseToJsonElement(p.json) as JsonObject }.getOrNull()
                        ?.get("place")?.jsonPrimitive?.content
                } ?: continue
            if (place == "UNKNOWN") continue
            counts[place] = (counts[place] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }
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

        /**
         * The phone's decisions and responses, to the Dell's log. Idempotent
         * on the decision id, so a retry over a flaky link records nothing twice.
         */
        suspend fun syncDecisions(container: AppContainer, api: com.jarvis.app.data.remote.JarvisApi, auth: String) {
            val dao = container.database.decisionDao()
            val pending = dao.unsynced()
            if (pending.isEmpty()) return
            api.importDecisions(
                auth,
                DecisionsBatchIn(
                    decisions =
                        pending.map {
                            DecisionIn(
                                id = it.id,
                                at = Instant.ofEpochMilli(it.at).toString(),
                                action = it.action,
                                reasons = it.reasons.split('\n').filter { r -> r.isNotBlank() },
                                spoke = it.spoke,
                                suppressedBy = it.suppressedBy,
                                urgent = it.urgent,
                                response = it.response,
                            )
                        }
                ),
            )
            dao.markSynced(pending.map { it.id })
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
