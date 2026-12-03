package com.jarvis.app.sensors

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.HealStep
import com.jarvis.app.brain.HealthCheck
import com.jarvis.app.brain.HealthFacts
import com.jarvis.app.brain.RecoveryAction
import com.jarvis.app.brain.Watchdog
import com.jarvis.app.data.local.SyncDomain
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderScheduler
import kotlinx.coroutines.flow.first

/**
 * The watchdog's hands (2026-09-24, §20): gathers [HealthFacts] from the
 * phone, lets [Watchdog] decide, carries out the bounded recoveries, and
 * writes every step to the event store — attempted, verified or failed on
 * the next run, escalated, cleared. Runs at the start of every worker tick,
 * when the app opens, and after a reboot; each run is cheap and never throws.
 */
object SelfHealing {
    private const val TAG = "jarvis.heal"

    /** Where a run was started from; a run inside the worker must not enqueue the worker. */
    const val FROM_WORKER = "worker"
    const val FROM_APP = "app"
    const val FROM_BOOT = "boot"

    private val LOG_TYPES =
        listOf(EventType.RECOVERY_ATTEMPTED, EventType.RECOVERY_VERIFIED, EventType.RECOVERY_FAILED, EventType.RECOVERY_ESCALATED, EventType.RECOVERY_CLEARED)

    suspend fun run(context: Context, container: AppContainer, trigger: String) {
        // Off the main thread: the app calls this on opening, and the integrity check reads the whole file.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runOnce(context, container, trigger) }
    }

    private suspend fun runOnce(context: Context, container: AppContainer, trigger: String) {
        val previous = HealthRecord.read(context)
        val attempts = mutableMapOf<String, String>()
        runCatching {
            val db = container.database
            val now = System.currentTimeMillis()
            val facts = gather(context, container, now).copy(unknownStreak = previous?.streak().orEmpty())
            val findings = Watchdog.examine(facts)
            val unknown = facts.unknown
            // Written before the event log is touched: a database that throws below still leaves this run on record.
            HealthRecord.write(context, HealthRecord(now, trigger, ok = true, findings = findings.associate { it.check.name to it.problem }, unknownStreak = HealthRecord.nextStreak(facts.unknownStreak, unknown)))
            val log = LOG_TYPES.flatMap { db.eventDao().ofType(it, now - 24L * 60 * 60_000L) }
            for (v in Watchdog.verify(log, findings, now, unknown)) {
                EventLog.record(db, if (v.fixed) EventType.RECOVERY_VERIFIED else EventType.RECOVERY_FAILED, v.action.name, mapOf("check" to v.check.name, "attemptAt" to v.attemptAt, "trigger" to trigger), at = now)
            }
            for (check in Watchdog.cleared(log, findings, now)) {
                // Cleared only when it was looked at: an unreadable check is not a problem gone.
                if (check in unknown) continue
                EventLog.record(db, EventType.RECOVERY_CLEARED, check.name, mapOf("check" to check.name, "trigger" to trigger), at = now)
            }
            for (step in Watchdog.plan(findings, log, now)) {
                when (step) {
                    is HealStep.Attempt -> {
                        val done = runCatching { execute(step.finding.action, context, container, trigger) }
                        attempts[step.finding.action.name] = if (done.isSuccess) "done" else done.exceptionOrNull()?.message ?: "failed"
                        Log.i(TAG, "${step.finding.action} (try ${step.attempt}): ${step.finding.problem} → ${if (done.isSuccess) "done" else done.exceptionOrNull()?.message}")
                        EventLog.record(
                            db, EventType.RECOVERY_ATTEMPTED, step.finding.action.name,
                            mapOf("check" to step.finding.check.name, "problem" to step.finding.problem, "attempt" to step.attempt, "trigger" to trigger, "error" to done.exceptionOrNull()?.message),
                            at = now,
                        )
                    }
                    is HealStep.Escalate -> {
                        Log.w(TAG, "escalating ${step.finding.check}: ${step.finding.problem} (${step.why})")
                        EventLog.record(db, EventType.RECOVERY_ESCALATED, step.finding.check.name, mapOf("check" to step.finding.check.name, "problem" to step.finding.problem, "why" to step.why), at = now)
                    }
                    is HealStep.Hold -> Unit
                }
            }
            if (attempts.isNotEmpty()) HealthRecord.read(context)?.let { HealthRecord.write(context, it.copy(attempts = attempts)) }
        }.onFailure {
            Log.w(TAG, "watchdog run failed", it)
            // The failure itself is on record, outside the database that may be what failed.
            val now = System.currentTimeMillis()
            HealthRecord.write(
                context,
                (previous ?: HealthRecord()).copy(at = now, trigger = trigger, ok = false, error = "${it.javaClass.simpleName}: ${it.message}", failedRuns = (previous?.failedRuns ?: 0) + 1, attempts = attempts),
            )
        }
    }

    private suspend fun gather(context: Context, container: AppContainer, now: Long): HealthFacts {
        val db = container.database
        // Every probe that throws is named unknown (2026-10-28, ChatGPT's review): never an empty queue, a missing heartbeat
        // or "no reminders" standing in for a read that failed.
        val unreadable = mutableSetOf<HealthCheck>()
        suspend fun <T> probe(check: HealthCheck, read: suspend () -> T): T? =
            try {
                read()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                unreadable += check
                null
            }
        // The worker writes an "extra" reading every tick: its newest one is the heartbeat.
        val lastTick = probe(HealthCheck.WORKER) { db.readingDao().since("extra", now - 3L * 24 * 60 * 60_000L).maxOfOrNull { it.at } }
        val watch = probe(HealthCheck.WATCH_LINK) { container.watch.state() }
        val pending = probe(HealthCheck.SYNC) { db.outboxDao().pending() }.orEmpty()
        val syncOk = probe(HealthCheck.SYNC) { db.syncStateDao().get(SyncDomain.OUTBOX)?.lastSuccessAt?.takeIf { it > 0 } }
        val scheduler = ReminderScheduler(context)
        // The Clock app rings his wake alarm, not Skye: it is checked by checkClock (and backed up when unconfirmed), never
        // counted as an alarm Skye failed to arm (2026-10-27: "1 of 5 upcoming reminders have no alarm" was the 05:40 wake).
        val upcoming = probe(HealthCheck.REMINDER_ALARMS) { db.reminderDao().upcoming(now).filter { it.fireAt < now + 48L * 60 * 60_000L && it.kind != com.jarvis.app.notifications.LocalReminders.CLOCK } }
        val store = container.sensors
        val isHome = runCatching { isDefaultHome(context) }.getOrNull()
        val homeSeenAt = runCatching { store.homeSeenAt() }.getOrNull()
        // Refreshed at most every half hour: this runs every tick, and the check only needs "lately".
        if (isHome == true && (homeSeenAt == null || now - homeSeenAt > 30 * 60_000L)) runCatching { store.setHomeSeenAt(now) }
        return HealthFacts(
            nowMs = now,
            lastTickAt = lastTick,
            watchChosen = container.watch.configured(),
            bluetoothOn = container.watch.canLink(),
            watchLinked = container.watch.linked,
            watchLinkLostAt = watch?.linkLostAt,
            watchLastSeenAt = watch?.lastSeenAt,
            outboxPending = pending.size,
            outboxOldestAt = pending.minOfOrNull { it.createdAt },
            lastSyncSuccessAt = syncOk,
            upcomingReminders = upcoming?.size ?: 0,
            armedReminders = upcoming?.let { u -> runCatching { u.count { scheduler.isArmed(it) } }.getOrNull() },
            notificationsAllowed = runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrNull(),
            exactAlarmsAllowed = scheduler.canScheduleExact(),
            locationWanted = runCatching { store.isEnabled(Sensor.PLACE) || store.isEnabled(Sensor.LOCATION) }.getOrDefault(false),
            locationOn = runCatching { locationOn(context) }.getOrNull(),
            usageWanted = runCatching { store.isEnabled(Sensor.SCREEN) }.getOrDefault(false),
            usageAccess = runCatching { Sensors.usageAccessGranted(context) }.getOrNull(),
            stepsAllowed = runCatching { androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrNull(),
            isHome = isHome,
            homeSeenAt = if (isHome == true) now else homeSeenAt,
            freeBytes = probe(HealthCheck.STORAGE) { context.filesDir.usableSpace },
            dbWriteFailures = EventLog.refusedSince(now - 60 * 60_000L),
            dbCheck = dbCheck(container, now).also { if (it == null) unreadable += HealthCheck.DATABASE },
            newestNight = runCatching { store.healthSnapshot.first()?.nights?.maxOfOrNull { it.date } }.getOrNull(),
            today = java.time.LocalDate.now(),
            updateOutcome = runCatching { container.updates.state.value.report?.outcome?.name }.getOrNull(),
            updateCheckedAt = runCatching { container.updates.state.value.report?.lastCheckMillis ?: container.updates.lastOkAt }.getOrNull(),
            watchDialledAt = container.watch.dialledAt,
            overTailnet = runCatching { tailnet(container.settings.baseUrl.first()) }.getOrDefault(false),
            linked = com.jarvis.app.settings.ServerLink.linked(context),
            internetUp = network(context)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            vpnUp = network(context)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN),
            unreadable = unreadable,
            batteryExempt = runCatching { context.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) }.getOrNull(),
            standbyBucket = runCatching { context.getSystemService(android.app.usage.UsageStatsManager::class.java)?.appStandbyBucket }.getOrNull(),
        )
    }

    /** The phone's network now, as Android rates it; null with none. */
    private fun network(context: Context): android.net.NetworkCapabilities? =
        runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            cm?.getNetworkCapabilities(cm.activeNetwork)
        }.getOrNull()

    /** A Tailscale name (….ts.net) or address (100.64.0.0/10). */
    internal fun tailnet(url: String): Boolean {
        val host = runCatching { java.net.URI(url.trim()).host }.getOrNull()?.lowercase() ?: return false
        if (host.endsWith(".ts.net")) return true
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    /** Jarvis is what the home button opens. */
    private fun isDefaultHome(context: Context): Boolean {
        val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
    }

    private fun locationOn(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager ?: return true
        return androidx.core.location.LocationManagerCompat.isLocationEnabled(lm)
    }

    /** SQLite's own quick check, at most daily — it reads the whole file. */
    @Volatile private var lastDbCheck: Pair<Long, String?>? = null

    private fun dbCheck(container: AppContainer, now: Long): String? {
        lastDbCheck?.takeIf { now - it.first < 24L * 60 * 60_000L }?.let { return it.second }
        val result =
            runCatching {
                container.database.openHelper.readableDatabase.query("PRAGMA quick_check").use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
        lastDbCheck = now to result
        return result
    }

    /**
     * What may be cleared when storage runs low (2026-10-28, ChatGPT's review: the old sweep took everything in the cache
     * older than ten minutes, which held a staged update in `updates/` and the model's compiled cache). An allowlist: only
     * what Skye makes again by itself — the watch face picture and stray temp files — and nothing touched in ten minutes.
     * Returns the bytes freed.
     */
    internal fun freeCache(cacheDir: java.io.File, nowMs: Long = System.currentTimeMillis()): Long {
        val disposable = (cacheDir.listFiles().orEmpty().filter { it.name in DISPOSABLE_DIRS }.flatMap { it.walkBottomUp().filter { f -> f.isFile }.toList() }) +
            cacheDir.listFiles().orEmpty().filter { it.isFile && (it.name.endsWith(".tmp") || it.name.startsWith("tmp")) }
        var freed = 0L
        for (f in disposable) {
            if (nowMs - f.lastModified() <= 10 * 60_000L) continue
            val size = f.length()
            if (f.delete()) freed += size
        }
        return freed
    }

    /** Cache folders Skye remakes on demand. Never `updates/` (a staged APK) or the model engine's files. */
    private val DISPOSABLE_DIRS = setOf("watch")

    private suspend fun execute(action: RecoveryAction, context: Context, container: AppContainer, trigger: String) {
        when (action) {
            RecoveryAction.RESCHEDULE_WORKER -> {
                // Put the periodic back if the OS dropped it, keep the process alive, and —
                // unless this run *is* the worker — run a tick now.
                SensorWorker.schedulePeriodic(context)
                runCatching { com.jarvis.app.watch.WatchLinkService.ensure(context) }
                if (trigger != FROM_WORKER) SensorWorker.enqueue(context)
            }
            RecoveryAction.RELINK_WATCH -> container.watch.relink()
            RecoveryAction.DRAIN_OUTBOX -> {
                val token = container.settings.token.first()
                if (token.isNotBlank()) container.outbox.drain(container.api(container.settings.baseUrl.first()), "Bearer $token")
            }
            RecoveryAction.REARM_REMINDERS -> ReminderScheduler(context).rebuild(container.database.reminderDao())
            // Only Jarvis's own cache, and nothing touched in the last ten minutes (an update
            // being installed, the face being written). All of it is made again on demand.
            RecoveryAction.FREE_CACHE -> freeCache(context.cacheDir)
            // Ask again; the next run reads the new verdict, and only a real answer clears it.
            RecoveryAction.RECHECK_UPDATES -> container.updates.check()
            RecoveryAction.NONE -> Unit
        }
    }
}
