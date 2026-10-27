package com.jarvis.app.sensors

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.HealStep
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
        runCatching {
            val db = container.database
            val now = System.currentTimeMillis()
            val facts = gather(context, container, now)
            val findings = Watchdog.examine(facts)
            val log = LOG_TYPES.flatMap { db.eventDao().ofType(it, now - 24L * 60 * 60_000L) }
            for (v in Watchdog.verify(log, findings, now, facts.unknown)) {
                EventLog.record(db, if (v.fixed) EventType.RECOVERY_VERIFIED else EventType.RECOVERY_FAILED, v.action.name, mapOf("check" to v.check.name, "attemptAt" to v.attemptAt, "trigger" to trigger), at = now)
            }
            for (check in Watchdog.cleared(log, findings, now)) {
                EventLog.record(db, EventType.RECOVERY_CLEARED, check.name, mapOf("check" to check.name, "trigger" to trigger), at = now)
            }
            for (step in Watchdog.plan(findings, log, now)) {
                when (step) {
                    is HealStep.Attempt -> {
                        val done = runCatching { execute(step.finding.action, context, container, trigger) }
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
        }.onFailure { Log.w(TAG, "watchdog run failed", it) }
    }

    private suspend fun gather(context: Context, container: AppContainer, now: Long): HealthFacts {
        val db = container.database
        // The worker writes an "extra" reading every tick: its newest one is the heartbeat.
        val lastTick = runCatching { db.readingDao().since("extra", now - 3L * 24 * 60 * 60_000L).maxOfOrNull { it.at } }.getOrNull()
        val watch = runCatching { container.watch.state() }.getOrNull()
        val pending = runCatching { db.outboxDao().pending() }.getOrDefault(emptyList())
        val syncOk = runCatching { db.syncStateDao().get(SyncDomain.OUTBOX)?.lastSuccessAt?.takeIf { it > 0 } }.getOrNull()
        val scheduler = ReminderScheduler(context)
        // The Clock app rings his wake alarm, not Skye: it is checked by checkClock (and backed up when unconfirmed), never
        // counted as an alarm Skye failed to arm (2026-10-27: "1 of 5 upcoming reminders have no alarm" was the 05:40 wake).
        val upcoming = runCatching { db.reminderDao().upcoming(now).filter { it.fireAt < now + 48L * 60 * 60_000L && it.kind != com.jarvis.app.notifications.LocalReminders.CLOCK } }.getOrDefault(emptyList())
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
            upcomingReminders = upcoming.size,
            armedReminders = runCatching { upcoming.count { scheduler.isArmed(it) } }.getOrNull(),
            notificationsAllowed = runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrNull(),
            exactAlarmsAllowed = scheduler.canScheduleExact(),
            locationWanted = runCatching { store.isEnabled(Sensor.PLACE) || store.isEnabled(Sensor.LOCATION) }.getOrDefault(false),
            locationOn = runCatching { locationOn(context) }.getOrNull(),
            usageWanted = runCatching { store.isEnabled(Sensor.SCREEN) }.getOrDefault(false),
            usageAccess = runCatching { Sensors.usageAccessGranted(context) }.getOrNull(),
            stepsAllowed = runCatching { androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrNull(),
            isHome = isHome,
            homeSeenAt = if (isHome == true) now else homeSeenAt,
            freeBytes = runCatching { context.filesDir.usableSpace }.getOrNull(),
            dbWriteFailures = EventLog.refusedSince(now - 60 * 60_000L),
            dbCheck = dbCheck(container, now),
            newestNight = runCatching { store.healthSnapshot.first()?.nights?.maxOfOrNull { it.date } }.getOrNull(),
            today = java.time.LocalDate.now(),
            updateOutcome = runCatching { container.updates.state.value.report?.outcome?.name }.getOrNull(),
            updateCheckedAt = runCatching { container.updates.state.value.report?.lastCheckMillis ?: container.updates.lastOkAt }.getOrNull(),
            watchDialledAt = container.watch.dialledAt,
            overTailnet = runCatching { tailnet(container.settings.baseUrl.first()) }.getOrDefault(false),
            internetUp = network(context)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            vpnUp = network(context)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN),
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
            RecoveryAction.FREE_CACHE ->
                context.cacheDir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 10 * 60_000L }?.forEach { it.deleteRecursively() }
            // Ask again; the next run reads the new verdict, and only a real answer clears it.
            RecoveryAction.RECHECK_UPDATES -> container.updates.check()
            RecoveryAction.NONE -> Unit
        }
    }
}
