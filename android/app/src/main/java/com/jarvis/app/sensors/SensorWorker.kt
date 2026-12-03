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
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.FreshSignals
import com.jarvis.app.brain.InterventionEngine
import com.jarvis.app.brain.PlaceResolver
import com.jarvis.app.brain.ScheduleEngine
import com.jarvis.app.brain.TravelTimeEstimator
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.ReadingRow
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.data.remote.DecisionIn
import com.jarvis.app.data.remote.DecisionsBatchIn
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.InterventionNotifier
import com.jarvis.app.notifications.NudgeNotifier
import java.time.Instant
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /** Expedited work on Android 11 and older runs as a foreground service for a moment; this is its quiet line. */
    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo {
        com.jarvis.app.notifications.NotificationChannels.ensure(applicationContext)
        val n =
            androidx.core.app.NotificationCompat.Builder(applicationContext, com.jarvis.app.notifications.NotificationChannels.QUIET)
                .setSmallIcon(com.jarvis.app.R.drawable.ic_stat_jarvis)
                .setContentTitle("Skye")
                .setContentText("Checking the time, the place and what is next")
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_MIN)
                .build()
        return androidx.work.ForegroundInfo(0x5157, n)
    }

    override suspend fun doWork(): Result {
        val startedAt = System.currentTimeMillis()
        // Every tick: a listener Android unbound (TECNO's battery manager) is asked back (v3 T2).
        JarvisNotificationListener.rebind(applicationContext)
        return try {
            TICK.withLock { tick() }
        } finally {
            rerunIfAskedSince(applicationContext, startedAt)
        }
    }

    /**
     * One tick, in phases (2026-09-29). As one function this was 25,322 dex code units, past
     * what Android compiles, like the context build it calls; each phase is its own small
     * function now. The order is the same: heal, sense, decide, speak, learn, schedule, sync.
     */
    private suspend fun tick(): Result {
        val app = applicationContext as JarvisApp
        val container = app.container
        // First, before this tick writes its heartbeat: is anything broken, and did the
        // last recoveries work? (§20 — bounded, logged, escalated only when it fails.)
        SelfHealing.run(applicationContext, container, SelfHealing.FROM_WORKER)
        val now = Instant.now()
        val nowMs = now.toEpochMilli()
        seedWeekly(container, nowMs)
        val (reading, drain) = senseBattery(container, now, nowMs)
        val sensed = sensePlace(container, now, nowMs, reading)
        val (screenOn, screenOnMinutes) = senseScreen(container, now, nowMs)
        // The phone's own step counter, for the hours the watch is off his wrist (2026-10-09).
        runCatching { PhoneSteps.sample(applicationContext, nowMs) }
        housekeeping(container, now, nowMs)

        // The forecast first, so this tick's plan reads this hour's forecast, not last hour's (2026-10-27). Fetched only when
        // the cached one is over an hour old; offline, the old one stays and the engine treats it as unknown once stale.
        runCatching { Sensors.lastLocation(applicationContext)?.let { com.jarvis.app.ai.WeatherBook.fresh(applicationContext, it.lat, it.lon) } }

        // --- decide, here, from the one context ------------------------------------
        val zoned = ZonedDateTime.now()
        val ctx = container.context.build(zoned, FreshSignals(battery = reading, drainPctPerHour = drain, place = sensed.place, screenOn = screenOn, screenOnMinutes = screenOnMinutes))
        // A taken offer that is over (the gym done, the library reached) takes its reminder with it (2026-10-10).
        runCatching {
            val taken = com.jarvis.app.brain.DayOptimizer.picks(applicationContext, zoned.toLocalDate())
            for (r in com.jarvis.app.brain.DayOptimizer.orphans(ctx.reminders, taken, ctx.routineToday, nowMs)) {
                com.jarvis.app.notifications.LocalReminders.remove(container, applicationContext, r)
            }
            // A taken offer the plan moved off a class (2026-11-03): the pick and its reminder take the plan's time.
            for (p in taken) {
                val key = com.jarvis.app.brain.DayOptimizer.keyOf(p)
                val item = ctx.routineToday.firstOrNull { it.key == key } ?: continue
                if (kotlin.math.abs(item.start.toInstant().toEpochMilli() - p.startMs) >= 60_000L && item.note?.contains("class at") == true) {
                    com.jarvis.app.brain.TakenMoves.move(container, applicationContext, zoned.toLocalDate(), key, item.start)
                }
            }
        }
        val situation = ctx.situation()
        val inClass = surfaces(container, ctx, zoned, nowMs)
        // His repeating reminders and alarms: the next of each armed, here, with the Dell off or on (2026-10-11).
        runCatching { com.jarvis.app.notifications.RepeatBook.arm(container, applicationContext, zoned) }
        runCatching { removeWrongDeadline(container) }
        runCatching { removeGuessedOpening(container) }
        // What the names in his world are, asked of the Dell once a day by the term alone (2026-11-03).
        runCatching { com.jarvis.app.ai.TermBook.refresh(applicationContext as com.jarvis.app.JarvisApp, nowMs) }
        // The week's films: the slate kept, the slots replanned, the one notice (2026-11-04).
        runCatching { com.jarvis.app.ai.FilmBook.tick(applicationContext as com.jarvis.app.JarvisApp, ctx, nowMs, inClass) }
        // His classes and coursework kept in his own Google calendar, months ahead (2026-11-05).
        runCatching { com.jarvis.app.control.CalendarMirror.tick(applicationContext, ctx, nowMs) }
        val policy = policy(container, ctx, zoned, nowMs)
        // One optimal day (2026-11-16): every task pinned to a slot and rung there; a slot he let pass asked about once,
        // through the same policy as everything else Skye says.
        runCatching { com.jarvis.app.brain.DayTick.tick(container, applicationContext, ctx, inClass) { policy.weigh(it) } }
        // The one ledger, in the shadow: read and checked once an hour, read by nothing yet.
        runCatching { com.jarvis.app.brain.ThingsShadow.tick(container, applicationContext, ctx) }
        val (decision, heldNudge) = nudge(container, ctx, situation, policy, nowMs)
        val spoke = interventions(container, ctx, zoned, nowMs, policy, inClass, sensed.previousPlace)
        // Proposals whose class came and went unanswered are history, not cards; words about days
        // two months gone are let go (they were never pruned before 2026-09-25).
        runCatching { com.jarvis.app.brain.ClassChangeIntake.expire(container.database, zoned) }
        runCatching { container.database.scheduleChangeDao().pruneBefore(zoned.toLocalDate().minusDays(60).toString()) }
        judge(container, ctx, nowMs, sensed, spoke)
        EventLog.prune(container.database, nowMs)
        scheduleNext(ctx, zoned, situation, decision, heldNudge || spoke.held)
        container.ticks.value = nowMs
        Log.i(TAG, "tick done: ${decision.action} · ${ctx.state} · ${ctx.interventions.joinToString { "${it.type}:${it.status}" }.ifBlank { "no interventions" }}")
        tellDell(container, ctx, nowMs, policy.episodes)
        runCatching { sendDayCounts(container, zoned, now, nowMs) }
        // Skye's own workload for the phone's state (PerfMode, 2026-10-28): hot, low on battery or in his hands, the
        // optional work below waits for a later tick. Alarms, reminders, his writes and the self-check above never wait.
        val mode = perfMode(ctx)
        if (mode.allows(com.jarvis.app.brain.PerfMode.Work.DEFERRABLE)) {
            // The news on the lecturers' strike, every two hours when online: a class heads-up says it (NewsBook).
            runCatching { com.jarvis.app.ai.NewsBook.refreshStrike(applicationContext, nowMs) }
            // Three weeks of where he went and what he did there, read again every six hours: what Skye learns, and the
            // gaps it asks him about (Learner).
            runCatching { com.jarvis.app.brain.Learner.refresh(applicationContext, container.database, ctx.slots, zoned) }
            // Message lines the Dell missed while it was off, read now it is back (the Dell reads messages first).
            runCatching { com.jarvis.app.brain.MessageIntake.dellCatchUp(app, nowMs).takeIf { it > 0 }?.let { Log.i(TAG, "dell catch-up: $it line(s)") } }
            // Each finished day queued for the P4 in the outbox, and what it has read fetched into Room (Nightly, Brief v2 M1).
            runCatching { com.jarvis.app.ai.Nightly.run(app, zoned, ctx.slots) }
            // The morning's news, picked by what his chats talk about: once a morning, kept for the day (NewsBrief).
            runCatching { com.jarvis.app.ai.NewsBrief.refresh(applicationContext, container.messages, zoned) }
        } else {
            Log.i(TAG, "optional work waits: $mode")
        }
        // Fences round the places an errand waits on, so a short stop there still wakes the brain.
        runCatching {
            val errands = container.database.errandDao().open().filter { it.doneAt == null }
            com.jarvis.app.places.Geofences.sync(applicationContext, container.sensors.spots.first() + container.sensors.learnedPlaces(), errands.map { it.place }, everyPlace = true)
        }
        // The silent brain (dual brain M2, 2026-10-09): message lines for the phone's model, reviews of predictions
        // that keep failing — queued once, run when the phone can afford it (cognition/Cognition).
        runCatching {
            val ended = com.jarvis.app.cognition.Cognition.tick(app, ctx)
            if (ended > 0) Log.i(TAG, "silent brain: $ended job(s) ended")
        }
        // Lines waiting for the P4's word on whether they are tasks (2026-11-04): the Dell may have come back.
        runCatching {
            val settled = com.jarvis.app.ai.TaskMind.drain(app)
            if (settled > 0) Log.i(TAG, "task reads: $settled settled")
        }
        // Last, because it replaces the app: a waiting update, installed only when it cannot touch him.
        runCatching {
            container.updates.autoInstallIfDue(
                com.jarvis.app.updates.UpdatePolicy.Moment(
                    nowMs = System.currentTimeMillis(),
                    charging = ctx.battery?.charging == true,
                    screenOn = ctx.screenOn,
                    inClass = inClass,
                    alarmRinging = com.jarvis.app.notifications.AlarmService.ringing.value != null,
                    nextRingAt = ctx.reminders.map { it.fireAt }.filter { it >= nowMs }.minOrNull(),
                ),
            )
        }
        return Result.success()
    }

    /** This tick's [com.jarvis.app.brain.PerfMode], from the context and the phone's thermal status. */
    private fun perfMode(ctx: com.jarvis.app.brain.JarvisContext): com.jarvis.app.brain.PerfMode {
        val thermal = if (android.os.Build.VERSION.SDK_INT >= 29) runCatching { (applicationContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus }.getOrNull() else null
        return com.jarvis.app.brain.PerfMode.of(ctx.battery?.pct, ctx.battery?.charging == true, thermal, ctx.screenOn == true, ctx.attention.value)
    }

    /** What he told Jarvis about his week (2026-09-28), added once to the routine he keeps. */
    private suspend fun seedWeekly(container: AppContainer, nowMs: Long) {
        val store = container.sensors
        // Events filed under a group's name before 2026-10-08 get the poster's own name.
        runCatching { com.jarvis.app.brain.ClassChangeIntake.renameFromPosters(applicationContext as JarvisApp, java.time.LocalDate.now(), nowMs) }
        // Tasks a past misreading made (2026-10-08): taken back on the phone and the Dell.
        runCatching {
            for (t in container.database.taskDao().pending().filter { com.jarvis.app.brain.MessageIntel.misfiledAssignment(it.title, it.detail) }) {
                container.database.taskDao().setStatus(t.id, "skipped")
                container.outbox.queueTaskDelete(t.id, t.title)
                EventLog.record(container.database, EventType.TASK_SKIPPED, t.id, mapOf("why" to "misread message"), outcome = "deleted", at = nowMs)
            }
        }
        // Everything below is what Brian said about HIS week (church, Rotaract, his gym plan, his sleep): only on his own
        // build, never a stranger's phone (2026-12-01, fresh-phone run planned "Gym 15:00 · free after class" on day 1).
        if (com.jarvis.app.BuildConfig.SERVER_URL.isBlank()) return
        runCatching {
            val prefs = applicationContext.getSharedPreferences("jarvis_seeds", Context.MODE_PRIVATE)
            val routineNow = store.routine.first()
            // Only into a routine he keeps; until he has one, it waits.
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY, false) && routineNow.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated(routineNow)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY, true).apply()
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "seed:weekly", mapOf("added" to "church Sun 10-13, Rotaract Wed 19-21, gym open Sat 9-13"), outcome = "adjusted", at = nowMs)
            }
            // What he said on 2026-10-01 — no gym for now; sleep is six hours from his schedule, not a
            // fixed time — applied once, after the week's seed above.
            // His days as his repair notes put them (2026-10-07): Friday no gym and no early wake, the
            // weekend no 05:00 wake, no study on Saturday night — applied once; his own edits stand.
            val routineDays = store.routine.first()
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_07, false) && routineDays.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated20261007(routineDays)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_07, true).apply()
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "seed:2026-10-07", mapOf("added" to "Fri no gym, no wake before 07:00; Sat/Sun no wake before 07:00; no study after 18:00 Sat"), outcome = "adjusted", at = nowMs)
            }
            val routineThen = store.routine.first()
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_01, false) && routineThen.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated20261001(routineThen)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_01, true).apply()
                EventLog.record(
                    container.database, EventType.RHYTHM_ADJUST, "seed:2026-10-01",
                    mapOf("changed" to "gym paused; sleep need 6 h; wake from his alarms, classes and real mornings; bedtime and wind-down follow it"),
                    outcome = "adjusted", at = nowMs,
                )
            }
            if (!prefs.getBoolean(STATEMENT_ERRANDS_KEY, false)) {
                runCatching {
                    val dao = container.database.errandDao()
                    for (e in dao.open().filter { it.title.equals("I won't be going to any class", ignoreCase = true) }) {
                        dao.delete(e.id)
                        EventLog.record(container.database, EventType.RHYTHM_ADJUST, "errand:${e.id}", mapOf("removed" to "a statement read as an errand", "title" to e.title), outcome = "adjusted", at = nowMs)
                    }
                }
                prefs.edit().putBoolean(STATEMENT_ERRANDS_KEY, true).apply()
            }
            val routineSleep = store.routine.first()
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_19, false) && routineSleep.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated20261019(routineSleep)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_19, true).apply()
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "seed:2026-10-19", mapOf("changed" to "sleep need 7.5 h (guidance 7–9 h for 18–25), floor 7 h"), outcome = "adjusted", at = nowMs)
            }
            // The week he asked for (2026-11-15): a standard four-day upper/lower loaded once, only
            // into a routine with no plan of its own; his no-gym Friday and his own hours stand.
            val routineWeek = store.routine.first()
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_11_15, false) && routineWeek.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated20261115(routineWeek)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_11_15, true).apply()
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "seed:2026-11-15", mapOf("added" to "weekly gym plan: Upper/Lower x2 (Mon, Tue, Thu, Sat), carries missed days"), outcome = "adjusted", at = nowMs)
            }
            val routineLib = store.routine.first()
            if (!prefs.getBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_10, false) && routineLib.enabled) {
                com.jarvis.app.sensors.RoutineSeeds.stated20261010(routineLib)?.let { store.setRoutineJson(it.toJson()) }
                prefs.edit().putBoolean(com.jarvis.app.sensors.RoutineSeeds.KEY_2026_10_10, true).apply()
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "seed:2026-10-10", mapOf("changed" to "revision at the library (his word)"), outcome = "adjusted", at = nowMs)
            }
            // A plan renamed by the poster rule before it knew plans (2026-10-10: Michelle's 16:00 became "Yeah definitely").
            if (!prefs.getBoolean(PLANS_RENAMED_KEY, false)) {
                runCatching {
                    val dao = container.database.scheduleChangeDao()
                    for (r in dao.from(java.time.LocalDate.now().toString()).filter { it.kind == com.jarvis.app.brain.ScheduleChange.Kind.EVENT.name && com.jarvis.app.brain.Consequence.fromDirectChat(it) && !it.unit.startsWith(com.jarvis.app.brain.Consequence.PLAN_PREFIX) }) {
                        dao.rename(r.id, "${com.jarvis.app.brain.Consequence.PLAN_PREFIX}${com.jarvis.app.brain.MessageReader.shortName(com.jarvis.app.brain.Consequence.chatOf(r.source))}".take(40))
                    }
                }
                prefs.edit().putBoolean(PLANS_RENAMED_KEY, true).apply()
            }
            // His one-to-one chats read again for plans, once (2026-10-10): a time said to him before the rule existed.
            if (!prefs.getBoolean(PLANS_REREAD_KEY, false)) {
                val caught = runCatching { com.jarvis.app.brain.MessageIntake.catchUpPlans(applicationContext as com.jarvis.app.JarvisApp, nowMs) }.getOrDefault(emptyList())
                prefs.edit().putBoolean(PLANS_REREAD_KEY, true).apply()
                EventLog.record(container.database, EventType.MESSAGE_READ, "reread:plans:2026-10-10", mapOf("caught" to caught.joinToString(" · ").take(400)), outcome = "reread", at = nowMs)
            }
            // His chats read again with the 2026-10-01 rules, once: what slipped and is still ahead lands now.
            if (!prefs.getBoolean(CHAT_REREAD_KEY, false)) {
                val caught = runCatching { com.jarvis.app.brain.MessageIntake.catchUp(applicationContext as com.jarvis.app.JarvisApp, nowMs) }.getOrDefault(emptyList())
                prefs.edit().putBoolean(CHAT_REREAD_KEY, true).apply()
                EventLog.record(container.database, EventType.MESSAGE_READ, "reread:2026-10-01", mapOf("caught" to caught.joinToString(" · ").take(400)), outcome = "reread", at = nowMs)
            }
        }
    }

    private suspend fun senseBattery(container: AppContainer, now: Instant, nowMs: Long): Pair<BatteryReading?, Double?> {
        val store = container.sensors
        val db = container.database
        if (!store.isEnabled(Sensor.BATTERY)) return null to null
        val current = readBattery(applicationContext) ?: return null to null
        val previous = store.previousReading()
        val drain = Battery.drainPctPerHour(previous, current)
        val fullSince =
            if (current.charging && current.pct >= 100) store.fullSince() ?: current.atMillis else null
        if (previous != null && previous.charging != current.charging) {
            EventLog.record(db, if (current.charging) EventType.CHARGING_STARTED else EventType.CHARGING_STOPPED, null, mapOf("pct" to current.pct), at = nowMs)
        }
        if (previous != null && current.pct <= LocalJarvis.CHARGE_BELOW_PCT && previous.pct > LocalJarvis.CHARGE_BELOW_PCT && !current.charging) {
            EventLog.record(db, EventType.BATTERY_LOW, null, mapOf("pct" to current.pct), at = nowMs)
        }
        store.remember(current, fullSince, drain)
        val features = Battery.features(current, drain, Battery.pluggedFullMinutes(fullSince, current.atMillis))
        db.readingDao().put(ReadingRow(source = "device", at = nowMs, json = features.toString()))
        queue(container, "device", "battery", features, now)
        return current to drain
    }

    private class Sensed(val previousPlace: Pair<String, Long>?, val place: String?)

    /** The fix this tick goes by, and how he is moving. */
    private class FixRead(val fix: Sensors.Fix?, val motion: Pair<String, Long>?, val moving: Boolean, val looking: Boolean)

    /** What the place readers said before the five-minute hold. */
    private class PlaceRead(
        val wifi: String?,
        val wifiPlaces: Map<String, String>,
        val sensed: com.jarvis.app.brain.ResolvedPlace?,
        val seen: Sensors.WifiSeen?,
        val prints: Map<String, Map<String, Int>>,
    )

    /**
     * Where he is, in phases (2026-12-02): this was one function of 17,794 code units, past what ART will compile, so it
     * ran interpreted on every tick ("Method exceeds compiler instruction limit" in the test phone's log). Each phase is
     * small on purpose; keep new reads in the phase they belong to (CLAUDE.md, "Hot methods stay compilable").
     */
    private suspend fun sensePlace(container: AppContainer, now: Instant, nowMs: Long, reading: BatteryReading?): Sensed {
        val store = container.sensors
        val previousPlace = store.lastPlace.first()
        val read = senseFix(container, now, nowMs, reading)
        learnFromFix(container, read, nowMs)
        if (!store.isEnabled(Sensor.PLACE)) return Sensed(previousPlace, null)
        val placeRead = readPlace(container, read, previousPlace, nowMs)
        refreshOutings(container, nowMs)
        // A spot passed on the way is not an arrival: it counts once held for five minutes (PlaceDwell).
        val sensed = placeRead.sensed
        val dwellMs = com.jarvis.app.brain.PlaceDwell.dwellFor(sensed?.basis, read.motion)
        val dwell = com.jarvis.app.brain.PlaceDwell.step(previousPlace?.first, runCatching { store.pendingPlace.first() }.getOrNull(), sensed, nowMs, dwellMs)
        runCatching { store.setPendingPlace(dwell.pending) }
        if (dwell.holding) {
            // Back as soon as it can count, not at the next quarter hour.
            dwell.pending?.let { enqueueAfter(applicationContext, (it.second + dwellMs - nowMs).coerceAtLeast(0L) + 10_000L) }
            return Sensed(previousPlace, previousPlace?.first)
        }
        learnAtPlace(container, read, placeRead, nowMs)
        // Arrived when first seen there, not when it became sure.
        recordPlace(container, now, nowMs, sensed, previousPlace, dwell.since, read.fix)
        candidatesAndTrips(container, placeRead, read.fix, nowMs)
        // Predictions are made and judged after the context is built (PredictionLedger, below).
        return Sensed(previousPlace, sensed?.place)
    }

    private suspend fun senseFix(container: AppContainer, now: Instant, nowMs: Long, reading: BatteryReading?): FixRead {
        val store = container.sensors
        // A class close enough to matter gets one fresh fix — and so does a last
        // fix too rough or too old to name a building (2026-09-23: the place
        // flickered all afternoon on ±2.3 km cell guesses). Otherwise the OS's last
        // known one is enough and costs nothing. A nearly flat phone is spared.
        val located = store.isEnabled(Sensor.LOCATION) || store.isEnabled(Sensor.PLACE)
        val known = if (located) Sensors.lastLocation(applicationContext) else null
        // Eight minutes, not twenty (2026-10-29, Brian: "location takes too long to update").
        // Sooner while he is moving or using the phone, and sharper while he moves (2026-11-04, "update faster").
        val motion = runCatching { store.motion.first() }.getOrNull()
        val moving = com.jarvis.app.brain.PlaceDwell.moving(motion, nowMs)
        val looking = (applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
        val poor = com.jarvis.app.brain.PlaceDwell.wantsFix(known?.accuracyM, known?.atMillis, nowMs, looking, moving)
        val spare = reading?.let { it.pct >= 15 || it.charging } ?: true
        val wantFresh = store.isEnabled(Sensor.PLACE) && spare && (classNear(container.database, ZonedDateTime.now()) || poor)
        val fix = if (!located) null else if (wantFresh) Sensors.freshLocation(applicationContext, moving = moving) else known
        if (store.isEnabled(Sensor.LOCATION) && fix != null) {
            queue(container, "location", "location", fix.features(nowMs), now)
        }
        return FixRead(fix, motion, moving, looking)
    }

    /** What a fix teaches before the place is read: a building a class or meeting named, and the place he said he is at. */
    private suspend fun learnFromFix(container: AppContainer, read: FixRead, nowMs: Long) {
        val fix = read.fix ?: return
        val store = container.sensors
        val db = container.database
        // A building learned from being there while a class or meeting named it (VenueLearner, 2026-12-02).
        runCatching {
            val today = ZonedDateTime.now().toLocalDate()
            val classes = com.jarvis.app.brain.ScheduleEngine.today(
                com.jarvis.app.brain.ClassChanges.apply(db.academicDao().slots(), today, db.scheduleChangeDao().accepted(today.toString())), ZonedDateTime.now(),
            ).mapNotNull { s -> s.venue?.let { com.jarvis.app.brain.VenueLearner.OnNow(it, s.start.toInstant().toEpochMilli(), s.end.toInstant().toEpochMilli()) } }
            val meetings = db.reminderDao().upcoming(nowMs - 60 * 60_000L).mapNotNull { r -> com.jarvis.app.brain.VenueLearner.venueOf(r.title)?.let { com.jarvis.app.brain.VenueLearner.OnNow(it, r.fireAt, r.fireAt + 60 * 60_000L) } }
            com.jarvis.app.brain.VenueLearner.sampleFor(classes + meetings, fix.lat, fix.lon, fix.accuracyM, nowMs)?.let { b ->
                com.jarvis.app.brain.VenueLearner.learn(applicationContext, b, fix.lat, fix.lon, store.spots.first())?.let { spot ->
                    store.addSpot(spot)
                    EventLog.record(db, EventType.PLACE_NAMED, spot.label, mapOf("from" to "a class or meeting there", "lat" to spot.lat, "lon" to spot.lon), at = nowMs)
                }
            }
        }
        // "I'm at X" said before the GPS had a fix: the first sharp, still fix after it places X.
        runCatching {
            PlaceResolver.saidSpot(store.manualPlace.first(), fix, read.moving, store.spots.first(), nowMs)?.let { spot ->
                store.addSpot(spot)
                EventLog.record(db, EventType.PLACE_NAMED, spot.place, mapOf("from" to "you said", "lat" to spot.lat, "lon" to spot.lon), at = nowMs)
            }
        }
    }

    /** The Wi-Fi name he named, then a spot he named, then recent history; the access points; the map where nothing of his covers it. */
    private suspend fun readPlace(container: AppContainer, read: FixRead, previousPlace: Pair<String, Long>?, nowMs: Long): PlaceRead {
        val store = container.sensors
        val fix = read.fix
        // The name is looked up and forgotten; the category is what is published.
        val wifi = Sensors.currentSsid(applicationContext)
        val wifiPlaces = store.places.first()
        var sensed = PlaceResolver.resolve(nowMs, wifi, wifiPlaces, fix, PlaceResolver.withLearned(store.spots.first(), store.learnedPlaces()), previousPlace)
        // The access points around him know the room where a fix sits at ±100 m (WifiPrints).
        val seen = runCatching { Sensors.wifiSeen(applicationContext, ask = read.moving || read.looking) }.getOrNull()
        val prints = com.jarvis.app.brain.WifiPrints.read(applicationContext)
        sensed = com.jarvis.app.brain.WifiPrints.over(sensed, seen?.let { com.jarvis.app.brain.WifiPrints.match(prints, it.connected, it.around) }, nowMs)
        // None of his places, or only a public network that reaches here: ask the map what is at this point
        // (OpenStreetMap: the gym, the library, the church), keep it as his place, and read again (2026-10-11).
        if (fix != null && fix.accuracyM in 1..PlaceResolver.SPOT_ACCURACY_M && nowMs - fix.atMillis <= 10 * 60_000L &&
            (sensed == null || (sensed.basis == "wifi" && sensed.place.uppercase() !in PlaceResolver.PRIVATE_NETWORKS)) &&
            nameFromMap(container, fix, sensed, nowMs)
        ) {
            sensed = PlaceResolver.resolve(nowMs, wifi, wifiPlaces, fix, PlaceResolver.withLearned(store.spots.first(), store.learnedPlaces()), previousPlace)
        }
        return PlaceRead(wifi, wifiPlaces, sensed, seen, prints)
    }

    /** The map's name for the point he is at, kept as his place. True when one was added. */
    private suspend fun nameFromMap(container: AppContainer, fix: Sensors.Fix, sensed: com.jarvis.app.brain.ResolvedPlace?, nowMs: Long): Boolean {
        val poi =
            runCatching {
                com.jarvis.app.places.OsmPlaces.at(com.jarvis.app.places.OsmPlaces.near(applicationContext, fix.lat, fix.lon, nowMs), fix.lat, fix.lon, fix.accuracyM)
            }.getOrNull()?.takeIf { poi -> sensed == null || poi.kind != sensed.place } ?: return false
        container.sensors.addSpot(NamedSpot(label = poi.name, lat = poi.lat, lon = poi.lon, radiusM = if (poi.kind == "CAMPUS") 150 else minOf(60, (com.jarvis.app.brain.World.kind(poi.kind)?.reachM ?: 60) + 10), place = poi.kind))
        EventLog.record(container.database, EventType.PLACE_NAMED, poi.kind, mapOf("label" to poi.name, "via" to "openstreetmap"), at = nowMs)
        return true
    }

    /** The leisure places around home, for free-time outings (2026-12-01), fetched at most once a week. */
    private suspend fun refreshOutings(container: AppContainer, nowMs: Long) {
        runCatching {
            container.sensors.spots.first().firstOrNull { it.place.equals("HOME", ignoreCase = true) }?.let { home ->
                container.scope.launch { runCatching { com.jarvis.app.places.Outings.refresh(applicationContext, home.lat, home.lon, nowMs) } }
            }
        }
    }

    /** What being at a place teaches: its access points, its GPS point, a class's room, the map's name, the routes between places. */
    private suspend fun learnAtPlace(container: AppContainer, read: FixRead, placeRead: PlaceRead, nowMs: Long) {
        val store = container.sensors
        val fix = read.fix
        val resolved = placeRead.sensed
        val place = resolved?.place
        val seen = placeRead.seen
        // Held here and not moving: these access points are this place's (never learned from their own reading).
        if (place != null && resolved.basis != "print" && resolved.basis != "history" && !read.moving && seen != null) {
            runCatching { com.jarvis.app.brain.WifiPrints.write(applicationContext, com.jarvis.app.brain.WifiPrints.learn(placeRead.prints, place, listOfNotNull(seen.connected) + seen.around)) }
        }
        // On a Wi-Fi he named, with a sharp fix: learn where that place is.
        // Also when the access points named it (a place with no Wi-Fi of his, the hostel, the gym), with a sharper fix and standing still.
        if (place != null && fix != null && nowMs - fix.atMillis <= 10 * 60_000L && ((resolved.basis == "wifi" && fix.accuracyM in 1..50) || (resolved.basis == "print" && fix.accuracyM in 1..30 && !read.moving))) {
            runCatching { store.learnPlaceFix(place, fix.lat, fix.lon) }
        }
        if (fix != null) learnVenue(container, fix, place, nowMs)
        // Somewhere none of his places covers, for half an hour: the map names it (PlaceNamer), no Maps link needed.
        if (fix != null && PlaceResolver.goodForSpot(fix, nowMs)) {
            runCatching { com.jarvis.app.places.PlaceNamer.onTick(applicationContext, container, fix, placed = place != null, nowMs) }
                .getOrNull()?.let { Log.i(TAG, "places: $it") }
        }
        // The step counter starts as soon as it is allowed, not only at the next launch (2026-10-27).
        runCatching { com.jarvis.app.sensors.PhoneSteps.start(applicationContext) }
        // The map's walking routes between his places, a few a tick, kept 60 days: the default travel time (2026-10-27).
        runCatching {
            val spots = store.spots.first() + store.learnedPlaces()
            com.jarvis.app.places.RouteBook.fetchMissing(applicationContext, com.jarvis.app.brain.PlaceAreas.nearestPairs(spots).values.toList())
        }
    }

    /** The place published, logged as a reading, and the change in the event log with how long it took to say. */
    private suspend fun recordPlace(
        container: AppContainer,
        now: Instant,
        nowMs: Long,
        resolved: com.jarvis.app.brain.ResolvedPlace?,
        previousPlace: Pair<String, Long>?,
        arrivedAt: Long,
        fix: Sensors.Fix?,
    ) {
        val db = container.database
        val place = resolved?.place ?: return
        if (resolved.basis != "history") {
            container.sensors.rememberPlace(place, nowMs)
            val features = JsonObject(mapOf("place" to JsonPrimitive(place)))
            if (arrivedAt < nowMs && previousPlace?.first != place) db.readingDao().put(ReadingRow(source = "place", at = arrivedAt, json = features.toString()))
            db.readingDao().put(ReadingRow(source = "place", at = nowMs, json = features.toString()))
            // The Dell takes a closed list of places: his own (a church, a friend's) go as UNKNOWN, never by name.
            queue(container, "place", "place", JsonObject(mapOf("place" to JsonPrimitive(com.jarvis.app.brain.PlaceAreas.forDell(place)))), now)
        }
        if (previousPlace?.first != place) {
            // How long HOME took to say it, and how sharp the fix was: the week's review reads these (2026-11-04).
            EventLog.record(db, EventType.PLACE_CHANGED, place, mapOf("from" to previousPlace?.first, "basis" to resolved.basis, "lag_s" to (nowMs - arrivedAt) / 1000, "accuracy_m" to fix?.accuracyM), at = arrivedAt)
            previousPlace?.first?.let { EventLog.record(db, EventType.LEFT_PLACE, it, mapOf("to" to place), at = arrivedAt) }
            EventLog.record(db, EventType.ARRIVED_PLACE, place, mapOf("from" to previousPlace?.first), at = arrivedAt)
        }
    }

    /** A network he has not named, worth asking about once he has dwelt on it; and trips, from the place log, for "leave by". */
    private suspend fun candidatesAndTrips(container: AppContainer, placeRead: PlaceRead, fix: Sensors.Fix?, nowMs: Long) {
        val db = container.database
        val wifi = placeRead.wifi
        if (wifi != null && wifi !in placeRead.wifiPlaces) {
            val existing = db.placeCandidateDao().byName(wifi)
            val row = PlaceResolver.candidate(existing, wifi, fix, nowMs)
            db.placeCandidateDao().put(row)
            if (PlaceResolver.worthAsking(row, nowMs) && (existing == null || !PlaceResolver.worthAsking(existing, nowMs))) {
                EventLog.record(db, EventType.PLACE_CANDIDATE, wifi, mapOf("samples" to row.samples), at = nowMs)
            }
        }
        val after = db.travelDao().lastDepartedAt() ?: 0L
        val log = db.readingDao().since("place", maxOf(after - 4 * 60 * 60_000L, nowMs - 7L * 24 * 60 * 60_000L)).mapNotNull { row ->
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("place")?.jsonPrimitive?.content?.let { row.at to it }
        }
        for (trip in TravelTimeEstimator.transitions(log, ZonedDateTime.now().zone, after)) db.travelDao().put(trip)
    }

    /** A class running now, and a sharp fix away from his other places: that is where its room is. */
    private suspend fun learnVenue(container: AppContainer, fix: Sensors.Fix, place: String?, nowMs: Long) {
        val store = container.sensors
        runCatching {
            val zoned = ZonedDateTime.now()
            // The day as it really is (2026-10-27): a cancelled or moved class, read off the raw timetable, taught a room
            // from wherever he was instead. Accepted changes bend it here as they do on every screen.
            val accepted = container.database.scheduleChangeDao().accepted(zoned.toLocalDate().toString())
            val slots = com.jarvis.app.brain.ClassChanges.apply(com.jarvis.app.brain.Announced.load(container.database, zoned.toLocalDate(), nowMs), zoned.toLocalDate(), accepted)
            val running = ScheduleEngine.today(slots, zoned).firstOrNull { it.venue != null && !zoned.isBefore(it.start.plusMinutes(10)) && zoned.isBefore(it.end.minusMinutes(10)) }
            // A class he said he is skipping is not where he is either.
            val skipped = running?.let { r -> container.database.eventDao().ofType(EventType.INTERVENTION_RESPONSE, nowMs - 36L * 60 * 60_000L).any { it.refId?.startsWith("class:${r.code}") == true && it.outcome?.contains("skip", ignoreCase = true) == true } } == true
            // Somewhere unknown is not campus: only a place the phone named as campus may teach a room.
            val onCampus = place != null && com.jarvis.app.brain.PlaceAreas.onCampus(place) && !skipped
            if (running != null && onCampus && com.jarvis.app.brain.VenueBook.learnable(fix, nowMs, running = true, spots = store.spots.first())) {
                store.learnVenueFix(com.jarvis.app.brain.VenueBook.key(running.venue!!), "${running.code}:${running.start.toLocalDate()}", fix.lat, fix.lon)
            }
        }
    }

    private suspend fun senseScreen(container: AppContainer, now: Instant, nowMs: Long): Pair<Boolean?, Int?> {
        val store = container.sensors
        val db = container.database
        if (!store.isEnabled(Sensor.SCREEN)) return null to null
        val screen = Sensors.readScreen(applicationContext, nowMs)
        val screenOn = (screen["screen_on"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val wasOn = db.readingDao().since("screen", nowMs - 60 * 60_000L).lastOrNull()?.let { row ->
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("screen_on")?.jsonPrimitive?.content?.toBooleanStrictOrNull()
        }
        if (screenOn != null && wasOn != null && wasOn != screenOn) {
            EventLog.record(db, if (screenOn) EventType.SCREEN_ON else EventType.SCREEN_OFF, null, emptyMap(), at = nowMs)
        }
        val screenOnMinutes = (screen["screen_on_minutes"] as? JsonPrimitive)?.content?.toIntOrNull()
        val usage = Sensors.readUsage(applicationContext) ?: JsonObject(emptyMap())
        val features = JsonObject(screen + usage)
        db.readingDao().put(ReadingRow(source = "screen", at = nowMs, json = features.toString()))
        queue(container, "screen", "screen", features, now)
        return screenOn to screenOnMinutes
    }

    /** M-Pesa's daily backfill, the passive extras, pruning, and the watch's health data. */
    private suspend fun housekeeping(container: AppContainer, now: Instant, nowMs: Long) {
        // Messages whose reading failed are read again, at most three times (15 Oct brief).
        runCatching { com.jarvis.app.brain.MessageIntake.retryFailed(applicationContext as com.jarvis.app.JarvisApp, nowMs) }
        // His wake alarms: still in the Clock app? If not, Skye rings them (one authority, never both).
        runCatching { com.jarvis.app.notifications.LocalReminders.checkClock(container, applicationContext, nowMs) }
        val store = container.sensors
        val db = container.database
        // M-Pesa comes from its notifications only (2026-10-14, his answer: the SMS inbox backfill is gone, ADR 0007).
        // The cheap passive extras every tick — dataset for the brain, decides nothing now.
        runCatching {
            val extras = Sensors.extras(applicationContext)
            db.readingDao().put(ReadingRow(source = "extra", at = nowMs, json = extras.toString()))
            // "device", not "extra": the Dell has no "extra" source and refused every one of
            // these since 2026-09-22 (found by the brain snapshot on 2026-09-23).
            queue(container, "device", "device_extra", extras, now)
        }
        db.readingDao().prune(nowMs - 14L * 24 * 60 * 60_000L)

        // The watch's health data (sleep/steps/HR) through Health Connect, when
        // oraimo health is syncing there — real rhythm for the brain (L1,
        // docs/JARVIS_ON_WATCH.md). Guarded end to end: no HC, no grant, no data
        // means the snapshot is simply left as it was. Not on the screen path.
        runCatching {
            // At most every half hour (2026-09-29): nights and the day's steps move slowly, and on his phone the
            // Health Connect service is killed for memory often enough that every tick's bind failed noisily.
            val lastRead = runCatching { store.healthSnapshot.first()?.at }.getOrNull()
            if (lastRead != null && nowMs - lastRead in 0 until 30 * 60_000L) return@runCatching
            HealthConnect.read(applicationContext, ZonedDateTime.now().zone, now)?.let { snapshot ->
                store.setHealthSnapshot(snapshot)
                Log.i(TAG, "health: ${snapshot.nights.size} nights, steps=${snapshot.steps}, hr=${snapshot.heartRate}")
            }
        }
    }

    /**
     * Everything outside the app that shows the context — class mode, the wrist, the HUD line,
     * the widget and tile, the watch face, the lock picture — and the watch's pulse on demand.
     * Returns whether he is in class now.
     */
    private suspend fun surfaces(container: AppContainer, ctx: com.jarvis.app.brain.JarvisContext, zoned: ZonedDateTime, nowMs: Long): Boolean {
        // Class mode (2026-09-25): in class the ringer goes to vibrate and back after, and nothing
        // rings — today's windows are kept for the reminder alarms, which fire without a context.
        val gone = ctx.nextClass?.takeIf { it.state == com.jarvis.app.brain.ClassState.SKIPPED || it.state == com.jarvis.app.brain.ClassState.MISSED }?.start?.toInstant()?.toEpochMilli()
        // As he lives it: a class he is plainly not at (home, town) does not silence the phone (repair notes X).
        val classWindows =
            runCatching {
                com.jarvis.app.brain.ClassQuiet.asLived(com.jarvis.app.brain.ClassQuiet.windows(ctx.slots, ctx.changes, zoned.toLocalDate(), zoned.zone).filter { it.from != gone }, ctx, nowMs)
            }.getOrDefault(emptyList())
        // Somewhere quiet by its nature (2026-10-11, World): church, the library, a hospital — as in class.
        val quietHere = runCatching { com.jarvis.app.brain.World.read(ctx.situation!!) }.getOrNull()?.takeIf { it.quiet }
        val inClass = com.jarvis.app.brain.ClassQuiet.inClass(ctx) || com.jarvis.app.brain.ClassQuiet.inClass(classWindows, nowMs) || quietHere != null
        runCatching { com.jarvis.app.notifications.ClassMode.remember(applicationContext, classWindows) }
        runCatching {
            com.jarvis.app.notifications.ClassMode.holdQuiet(
                applicationContext,
                if (quietHere != null) nowMs + com.jarvis.app.notifications.ClassMode.PLACE_HOLD_MS else 0L,
                quietHere?.let { "you're ${it.kind.at.replaceFirstChar { c -> c.lowercase() }}" },
            )
        }
        runCatching {
            // The ringer is hers to switch in class; she says so on the one list of what she did (SkyeLog).
            val line =
                when (com.jarvis.app.notifications.ClassMode.apply(applicationContext, inClass)) {
                    com.jarvis.app.notifications.ClassMode.Switched.TO_VIBRATE -> com.jarvis.app.brain.SkyeLog.SILENCED
                    com.jarvis.app.notifications.ClassMode.Switched.BACK_TO_RING -> com.jarvis.app.brain.SkyeLog.RINGING
                    null -> null
                }
            if (line != null) EventLog.record(container.database, EventType.SKYE_ACTED, "ringer", mapOf("line" to line, "from" to com.jarvis.app.brain.SkyeLog.FROM_PLACE), outcome = "acted")
        }
        // The wrist's status line, from the same context as the screen.
        runCatching { container.wrist.onTick(ctx) }
        // The watch he wears, linked without a tap once Bluetooth is granted; the
        // link (and with it this process) kept alive; the live line refreshed.
        runCatching { container.watch.autoLink() }
        runCatching { com.jarvis.app.watch.WatchLinkService.ensure(applicationContext) }
        runCatching {
            val (title, text) = com.jarvis.app.watch.WatchLine.hud(ctx)
            com.jarvis.app.watch.WatchLinkService.hud(applicationContext, title, text)
        }
        runCatching { com.jarvis.app.surfaces.Surfaces.publish(applicationContext, ctx) }
        // The face, kept current: a new one goes onto the wrist over the link by itself (on its own
        // scope, never holding the tick); without the link, or when that failed, said once, quietly.
        runCatching {
            val face = com.jarvis.app.watch.WatchFaceRenderer
            face.refresh(applicationContext, com.jarvis.app.brain.WatchFace.model(ctx, face.corner(applicationContext)))
            val watch = container.watch
            val auto = face.autoPush(applicationContext) && watch.linked
            if (auto) {
                val app = applicationContext
                container.scope.launch { runCatching { face.pushIfDue(app, watch) } }
            }
            if (!auto || face.pushFailed(applicationContext)) face.nudgeIfDue(applicationContext, zoned.hour, watch.configured())
        }
        // The lock screen's picture, when he turned it on: redrawn only when today's classes say something new.
        runCatching { com.jarvis.app.surfaces.LockScreen.refresh(applicationContext, com.jarvis.app.brain.LockFaces.model(ctx)) }
        // Ask the watch for a reading only when it would settle something (§14).
        runCatching {
            val plan =
                com.jarvis.app.brain.WatchSampling.plan(
                    com.jarvis.app.brain.SamplingFacts(
                        nowMs = nowMs,
                        presence = ctx.watchPresence.value,
                        watchBatteryPct = ctx.watch.batteryPct,
                        heartRateAt = ctx.watch.heartRateAt,
                        lastRequestAt = container.watch.lastHrRequestAt,
                        assessment = ctx.assessment,
                        gymLive = ctx.gymLive,
                        gymConfirmed = ctx.interventions.any { it.type == com.jarvis.app.brain.Intervention.TYPE_ROUTINE && it.outcome == "in_progress" },
                        screenOn = ctx.screenOn,
                        atGym = com.jarvis.app.brain.PlaceCapabilities.samePlace(ctx.place, "GYM"),
                    ),
                )
            // The watch's live step count, every tick: a read, cheap, and the steps by hour need it.
            runCatching { container.watch.refreshSteps() }
            if (plan.requestHeartRate) {
                container.watch.requestHeartRate()
                Log.i(TAG, "asked the watch for a pulse: ${plan.reason}")
            }
        }
        return inClass
    }

    /**
     * The policy's evidence: what became of everything Jarvis said. Every interruption is an
     * experiment (brain/Outcomes.kt); how often each kind lands at this hour, in this attention
     * state, is read off the log, and the policy holds an ordinary thing back when it usually
     * lands badly now.
     */
    private class TickPolicy(
        val episodes: List<com.jarvis.app.brain.Episode>,
        private val ctx: com.jarvis.app.brain.JarvisContext,
        private val hour: Int,
        private val daypart: com.jarvis.app.brain.Predictor.Daypart,
        private val recentInterruptions: Int,
        private val saidToday: Int = 0,
    ) {
        val attentionName: String = ctx.attention.value.name

        fun weigh(p: com.jarvis.app.brain.Proposal) =
            com.jarvis.app.brain.Policy.decide(
                p,
                ctx.attention,
                com.jarvis.app.brain.ResponseModel.landRate(episodes, p.kind, hour, daypart, ctx.attention.value),
                recentInterruptions,
                neverLands = com.jarvis.app.brain.ResponseModel.neverLands(episodes, p.kind),
                wakeAt = ctx.wake?.let { w -> ctx.now.toLocalDate().atTime(w).atZone(ctx.now.zone).let { if (it.isAfter(ctx.now)) it else it.plusDays(1) } },
                saidToday = saidToday,
            )
    }

    private suspend fun policy(container: AppContainer, ctx: com.jarvis.app.brain.JarvisContext, zoned: ZonedDateTime, nowMs: Long): TickPolicy {
        val db = container.database
        val learning =
            com.jarvis.app.brain.ResponseModel.EVENT_TYPES.flatMap { type ->
                runCatching { db.eventDao().ofType(type, nowMs - 45L * 24 * 60 * 60_000L) }.getOrDefault(emptyList())
            }
        val episodes = com.jarvis.app.brain.ResponseModel.episodes(learning, zoned.zone, nowMs)
        val recentInterruptions =
            learning.count { (it.type == EventType.INTERVENTION_SHOWN || it.type == EventType.JARVIS_SPOKE) && nowMs - it.at in 0..com.jarvis.app.brain.Policy.DENSITY_WINDOW_MS }
        // The day's budget (Policy.DAY_BUDGET): every push since midnight counts, whatever it was about.
        val dayStart = zoned.toLocalDate().atStartOfDay(zoned.zone).toInstant().toEpochMilli()
        val saidToday = learning.count { (it.type == EventType.INTERVENTION_SHOWN || it.type == EventType.JARVIS_SPOKE) && it.at in dayStart..nowMs }
        return TickPolicy(episodes, ctx, zoned.hour, com.jarvis.app.brain.Predictor.daypart(zoned.toLocalTime()), recentInterruptions, saidToday)
    }

    /**
     * The rules say what may be said; the policy says whether now is the moment. A held nudge
     * stays a card on the screen (the pull) and is weighed again next tick; only the push waits.
     * Returns the decision and whether a nudge was held.
     */
    private suspend fun nudge(
        container: AppContainer,
        ctx: com.jarvis.app.brain.JarvisContext,
        situation: Situation,
        policy: TickPolicy,
        nowMs: Long,
    ): Pair<Decision, Boolean> {
        val db = container.database
        val history = db.decisionDao().spokenSince(nowMs - 31L * 24 * 60 * 60_000L)
        val decision = LocalJarvis.decide(situation, history)
        // The trial (2026-10-20): a nag that does not beat what he does unasked is held, and one in seven is a holdout.
        val learned =
            if (decision.speaks && com.jarvis.app.brain.Trial.on(applicationContext)) {
                com.jarvis.app.brain.NudgeLearning.held(decision.action, policy.episodes, kotlin.random.Random.nextDouble(), kotlin.random.Random.nextDouble())
            } else null
        val nudgeVerdict = if (decision.speaks && learned == null) policy.weigh(com.jarvis.app.brain.Deliveries.proposal(decision)) else null
        val pushed = decision.speaks && learned == null && nudgeVerdict?.acts == true
        db.decisionDao().put(
            DecisionRow(
                id = decision.id,
                at = nowMs,
                action = decision.action,
                reasons = decision.reasons.joinToString("\n"),
                spoke = pushed,
                suppressedBy = if (decision.speaks && !pushed) (learned ?: "held:${nudgeVerdict?.reason ?: "policy"}") else decision.suppressedBy,
                urgent = decision.urgent,
                response = null,
                synced = false,
            )
        )
        if (pushed) {
            NudgeNotifier.show(applicationContext, decision.id, decision.action, decision.reasons, decision.urgent)
            // The wrist hears what the phone says (the wake alarm buzzes it on its own); a night nag stays off the
            // wrist of someone who may be asleep.
            if (decision.action != "WAKE_UP" && decision.action !in NudgeNotifier.SILENT) {
                runCatching { container.watch.tell(NudgeNotifier.TITLES[decision.action] ?: decision.action, decision.reasons.firstOrNull().orEmpty()) }
            }
            EventLog.record(db, EventType.JARVIS_SPOKE, decision.id, mapOf("action" to decision.action, "urgent" to decision.urgent, "attention" to policy.attentionName, "why" to nudgeVerdict?.reason), at = nowMs)
        }
        db.decisionDao().prune(nowMs - 45L * 24 * 60 * 60_000L)
        return decision to (decision.speaks && !pushed)
    }

    /** What the interventions did this tick: anything held, and the class states entered. */
    private class Spoke(
        val held: Boolean,
        val classEntered: Map<String, com.jarvis.app.brain.ClassState>,
        /** When he really left (Activity Recognition's start of motion), for a class now TRAVELLING. */
        val classLeftAt: Map<String, Long>,
    )

    /** The interventions: one state, one text, everywhere. */
    private suspend fun interventions(
        container: AppContainer,
        ctx: com.jarvis.app.brain.JarvisContext,
        zoned: ZonedDateTime,
        nowMs: Long,
        policy: TickPolicy,
        inClass: Boolean,
        previousPlace: Pair<String, Long>?,
    ): Spoke {
        val db = container.database
        val interventionDao = db.interventionDao()
        val liveIds = ctx.interventions.map { it.id }.toSet()
        // Anything held this tick is weighed again in minutes, not at the next quarter-hour.
        var heldAnything = false
        val classEntered = mutableMapOf<String, com.jarvis.app.brain.ClassState>()
        val classLeftAt = mutableMapOf<String, Long>()
        val motion = runCatching { container.sensors.motion.first() }.getOrNull()
        for (intervention in ctx.interventions) {
            val existing = interventionDao.byId(intervention.id)
            val result = InterventionEngine.reconcile(intervention, existing, zoned)
            if (existing?.status != intervention.status) {
                logState(db, ctx, intervention, result, nowMs, previousPlace, motion, classEntered, classLeftAt)
            }
            interventionDao.put(result.row)
            if (deliver(container, ctx, intervention, result, nowMs, policy, inClass)) heldAnything = true
            if (result.cancel) InterventionNotifier.cancel(applicationContext, intervention.id)
        }
        // Anything open that the context no longer produces is over: resolved without a word.
        for (row in interventionDao.open()) {
            if (row.id !in liveIds && row.type != com.jarvis.app.brain.Intervention.TYPE_BUDGET) {
                interventionDao.put(row.copy(outcome = row.outcome ?: "resolved", updatedAt = nowMs))
                InterventionNotifier.cancel(applicationContext, row.id)
            }
        }
        interventionDao.prune(nowMs - 30L * 24 * 60 * 60_000L)
        // A card left unanswered for a week is not coming back to be answered.
        runCatching { interventionDao.pruneUnanswered(nowMs - 7L * 24 * 60 * 60_000L) }
        return Spoke(heldAnything, classEntered, classLeftAt)
    }

    /** A state change, logged under its own kind (gym and brief states were written as CLASS_STATE until 2026-09-24). */
    private suspend fun logState(
        db: com.jarvis.app.data.local.JarvisDatabase,
        ctx: com.jarvis.app.brain.JarvisContext,
        intervention: com.jarvis.app.brain.Intervention,
        result: com.jarvis.app.brain.Reconciled,
        nowMs: Long,
        previousPlace: Pair<String, Long>?,
        motion: Pair<String, Long>?,
        classEntered: MutableMap<String, com.jarvis.app.brain.ClassState>,
        classLeftAt: MutableMap<String, Long>,
    ) {
        if (intervention.type == com.jarvis.app.brain.Intervention.TYPE_CLASS) {
            runCatching { com.jarvis.app.brain.ClassState.valueOf(intervention.status) }.getOrNull()?.let { classEntered[intervention.id] = it }
        }
        val type =
            when (intervention.type) {
                com.jarvis.app.brain.Intervention.TYPE_BUDGET -> EventType.BUDGET_BAND
                com.jarvis.app.brain.Intervention.TYPE_CLASS -> EventType.CLASS_STATE
                else -> EventType.INTERVENTION_STATE
            }
        // "start" makes each row self-describing for the habits (Forecasts.startOf).
        val left =
            if (type == EventType.CLASS_STATE && intervention.status == com.jarvis.app.brain.ClassState.TRAVELLING.name) {
                com.jarvis.app.brain.Forecasts.leftAt(nowMs, previousPlace?.second, motion).also { classLeftAt[intervention.id] = it.first }
            } else null
        EventLog.record(
            db, type, intervention.id,
            mapOf(
                "state" to intervention.status, "place" to ctx.place, "level" to result.row.level, "start" to intervention.startsAt?.toInstant()?.toEpochMilli(),
                "leftAt" to left?.first, "leftBasis" to left?.second,
            ),
            outcome = intervention.outcome, at = nowMs,
        )
    }

    /**
     * Attention (§9): the push must be earned against what he is doing, what tends to land now
     * and how much has been said lately. Held means owed. Returns whether it was held.
     */
    private suspend fun deliver(
        container: AppContainer,
        ctx: com.jarvis.app.brain.JarvisContext,
        intervention: com.jarvis.app.brain.Intervention,
        result: com.jarvis.app.brain.Reconciled,
        nowMs: Long,
        policy: TickPolicy,
        inClass: Boolean,
    ): Boolean {
        val db = container.database
        val owed = result.intervention.speaks && !result.notify && com.jarvis.app.brain.Deliveries.owed(db.eventDao().about(intervention.id), intervention.status)
        val delivery =
            com.jarvis.app.brain.Deliveries.decide(result, owed) { policy.weigh(com.jarvis.app.brain.Deliveries.proposal(result.intervention, ctx.assessment)) }
        // No morning brief and no voice (2026-11-21, the final design): what earns a push is shown, quietly, and buzzes the wrist.
        if (delivery.notify) {
            // In class the phone stays silent and the wrist carries it (2026-09-25).
            InterventionNotifier.show(applicationContext, result.intervention, quiet = inClass)
            runCatching {
                val iv = result.intervention
                container.wrist.onIntervention(iv.title, iv.body, buzz = iv.urgency >= com.jarvis.app.brain.Urgency.NORMAL)
            }
        }
        delivery.record?.let { type ->
            EventLog.record(
                db,
                type,
                intervention.id,
                mapOf("level" to result.row.level, "status" to intervention.status, "attention" to policy.attentionName, "why" to delivery.verdict?.reason),
                outcome = if (type == EventType.INTERVENTION_SUPPRESSED) "made_irrelevant_by_context" else null,
                at = nowMs,
            )
        }
        return delivery.verdict?.verdict == com.jarvis.app.brain.Verdict.WAIT
    }

    /**
     * Predictions, made then judged (§5): the next place, and the class's departure and arrival.
     * Each kind is judged by its own rule, so accuracy is measurable per kind and a prediction
     * never touches a fact. Then a recurring block, judged once its day is done (§5.5).
     */
    private suspend fun judge(container: AppContainer, ctx: com.jarvis.app.brain.JarvisContext, nowMs: Long, sensed: Sensed, spoke: Spoke) {
        val db = container.database
        runCatching {
            val predictionLog =
                listOf(EventType.PREDICTION_CREATED, EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_WRONG).flatMap { db.eventDao().ofType(it, nowMs - 24L * 60 * 60_000L) }
            val entries = mutableListOf<com.jarvis.app.brain.LedgerEntry>()
            if (sensed.place != null) entries += com.jarvis.app.brain.PredictionLedger.placeStep(predictionLog, sensed.previousPlace?.first, sensed.place) { ctx.nextPlace }
            ctx.nextClass?.let { cls ->
                val entered = spoke.classEntered[cls.id]
                val arrivedAt =
                    if (entered == com.jarvis.app.brain.ClassState.ARRIVED || entered == com.jarvis.app.brain.ClassState.IN_CLASS) {
                        db.eventDao().ofType(EventType.ARRIVED_PLACE, cls.departedAt ?: (nowMs - 3 * 60 * 60_000L)).firstOrNull { com.jarvis.app.brain.PlaceAreas.onCampus(it.refId) }?.at
                    } else null
                entries += com.jarvis.app.brain.PredictionLedger.classStep(cls, entered, predictionLog, nowMs, arrivedAt, departedAt = spoke.classLeftAt[cls.id])
            }
            // What comes after the latest session, judged when the next one begins.
            entries += com.jarvis.app.brain.PredictionLedger.activityStep(predictionLog, ctx.sessions.filter { it.start <= nowMs }.maxByOrNull { it.start }) { ctx.nextActivity }
            // Whether he made the class, judged by the class's own outcome, whichever class it was.
            entries += com.jarvis.app.brain.PredictionLedger.attendanceVerdicts(predictionLog, db.eventDao().ofType(EventType.CLASS_STATE, nowMs - 24L * 60 * 60_000L))
            for (e in entries) EventLog.record(db, e.type, e.refId, e.context, at = nowMs + e.offsetMs)
        }
        runCatching {
            ctx.revision?.let { r ->
                com.jarvis.app.brain.Recurring.verdict(r, nowMs)?.let { (ref, verdict) ->
                    if (db.eventDao().ofType(EventType.BLOCK_JUDGED, nowMs - 36L * 60 * 60_000L).none { it.refId == ref }) {
                        EventLog.record(db, EventType.BLOCK_JUDGED, ref, verdict, outcome = if (r.seen != null) "seen" else "not_seen", at = nowMs)
                    }
                }
            }
        }
    }

    /**
     * The next moment the routine or the timetable cares about, to the minute. The gym block
     * earns its own exact ticks — the heads-up, the start, and a nag point while it is due and
     * unstarted — so "gym in 8 min" fires on time even with the app closed, not at the next
     * quarter-hour.
     */
    private fun scheduleNext(ctx: com.jarvis.app.brain.JarvisContext, zoned: ZonedDateTime, situation: Situation, decision: Decision, heldAnything: Boolean) {
        val gymTicks = mutableListOf<ZonedDateTime>()
        ctx.routineToday.firstOrNull { it.key == "gym" }?.let { gym ->
            val start = gym.start
            val end = gym.end ?: start.plusMinutes(60)
            val started = ctx.gymTicks.isNotEmpty() || ctx.gymSkips.isNotEmpty()
            if (!started && zoned.isBefore(end)) {
                gymTicks += start.minusMinutes(InterventionEngine.ROUTINE_LEAD_MINUTES)
                gymTicks += start
                if (zoned.isAfter(start)) gymTicks += zoned.plusMinutes(InterventionEngine.NAG_MINUTES)
            }
        }
        val recheck = listOfNotNull(com.jarvis.app.brain.Deliveries.recheckAt(heldAnything, zoned))
        RoutineAlarms.schedule(applicationContext, RoutineAlarms.next(situation, decision, ScheduleEngine.ticks(ctx.nextClass, zoned) + gymTicks + recheck + com.jarvis.app.ai.FilmBook.ticks(applicationContext, zoned)))
    }

    /** And tell the Dell, if it is there. */
    private suspend fun tellDell(container: AppContainer, ctx: com.jarvis.app.brain.JarvisContext, nowMs: Long, episodes: List<com.jarvis.app.brain.Episode>) {
        try {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                val auth = "Bearer $token"
                container.outbox.drain(api, auth)
                syncDecisions(container, api, auth)
                uploadBrain(container, api, auth, ctx, nowMs, episodes)
                // What the phone learned, kept on the Dell daily, so a reinstall picks up where this one is (2026-10-27).
                runCatching { com.jarvis.app.data.sync.PhoneMemory.restoreIfFresh(container, applicationContext) }
                if (com.jarvis.app.data.sync.PhoneMemory.settled(applicationContext)) runCatching { container.sensors.signalsOnByDefault() }
                // Plans made in chats before this build read them (once per build).
                container.scope.launch { runCatching { com.jarvis.app.ai.ChatPlans.catchUp(applicationContext as com.jarvis.app.JarvisApp) } }
                runCatching { com.jarvis.app.data.sync.PhoneMemory.restoreMissing(container, applicationContext, nowMs) }.onFailure { Log.i(TAG, "week not put back: ${it.message}") }
                runCatching { com.jarvis.app.data.sync.PhoneMemory.backupIfDue(container, applicationContext, nowMs) }.onFailure { Log.i(TAG, "memory not kept: ${it.message}") }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.i(TAG, "readings queued, server unreachable: ${e.message}")
        }
        // Phone-only, so outside the Dell's try: a moved class rings at its new time and the old ring comes down every
        // tick, Dell or no Dell (2026-12-01: with Tailscale off from Sat to Mon the first failed Dell call skipped this,
        // and "COSC 472 at 07:00" stayed armed for a class moved to 10:30).
        container.scope.launch {
            runCatching { com.jarvis.app.brain.ClassChangeIntake.catchUp(applicationContext as com.jarvis.app.JarvisApp) }
            runCatching { com.jarvis.app.notifications.MovedClassRings.reconcile(applicationContext as com.jarvis.app.JarvisApp) }
            // Copies of one reminder go here too, not only after a Dell sync (2026-12-01: one webinar post heard in three
            // groups rang three times with the Dell unreachable).
            runCatching {
                val dao = container.database.reminderDao()
                com.jarvis.app.notifications.ReminderDedupe.extras(dao.all()).forEach { com.jarvis.app.notifications.LocalReminders.remove(container, applicationContext, it) }
            }
        }
    }

    /**
     * The phone's mind, to the Dell, at most hourly (2026-09-23). The phone
     * decides alone now, and when a card was wrong ("Bedtime was 22:10 — 198
     * min ago" at 09:06) nobody off the phone could see why. This sends the
     * context the screen is drawn from — what it believes, the plan, the
     * interventions, the alerts it would show, the money, the watch, the
     * sync state — so it can be read and debugged from the Dell.
     */
    private suspend fun uploadBrain(
        container: AppContainer,
        api: com.jarvis.app.data.remote.JarvisApi,
        auth: String,
        ctx0: com.jarvis.app.brain.JarvisContext,
        nowMs: Long,
        episodes: List<com.jarvis.app.brain.Episode>,
    ) {
        val store = container.sensors
        // His answers to the Dell's readings go back to it: its next readings are made with them (learned.py).
        runCatching {
            // Only while he lets the Dell read his messages (Settings → Privacy, roadmap M1).
            val owed = container.labels.dellBound(com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(applicationContext)).take(200)
            if (owed.isNotEmpty()) {
                val zone = java.time.ZoneId.systemDefault()
                api.putLabels(auth, owed.map { com.jarvis.app.data.remote.LabelIn(it.messageId, it.text.take(600), it.chat.take(120), it.kind.lowercase(), it.verdict == com.jarvis.app.ai.LabelBook.RIGHT, java.time.Instant.ofEpochMilli(it.at).atZone(zone).toOffsetDateTime().toString()) })
                container.labels.markSent(owed.map { it.messageId }.toSet())
            }
        }
        val last = store.brainUploadAt() ?: 0L
        if (nowMs - last < 55 * 60_000L) return
        val db = container.database
        // Memory for the boundary: the habits, what lands, and how his days relate (§21, §22).
        val ctx =
            runCatching {
                val classLog = db.eventDao().ofType(EventType.CLASS_STATE, nowMs - 120L * 24 * 60 * 60_000L)
                val stateLog = db.eventDao().ofType(EventType.INTERVENTION_STATE, nowMs - 120L * 24 * 60 * 60_000L)
                val departures = com.jarvis.app.brain.Forecasts.departures(classLog) { row -> com.jarvis.app.brain.Forecasts.startOf(row, ctx0.slots, ctx0.now.zone) }
                val nights = runCatching { store.healthSnapshot.first()?.nights }.getOrNull().orEmpty()
                val ledger = if (store.isEnabled(Sensor.MPESA)) runCatching { db.ledgerDao().since(nowMs - 120L * 24 * 60 * 60_000L) }.getOrDefault(emptyList()) else emptyList()
                val associations =
                    com.jarvis.app.brain.Associations.find(
                        com.jarvis.app.brain.Associations.features(
                            nights, classLog + stateLog, departures, ctx0.now.zone, ctx0.now.toLocalDate(),
                            ledger = ledger, oneOffAbove = ctx0.budgets.dailyKes * Money.ONE_OFF_MULTIPLE,
                        ),
                    )
                ctx0.copy(memory = com.jarvis.app.brain.Memory.beliefs(ctx0, departures, episodes, associations))
            }.getOrDefault(ctx0)
        val clock = java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH)
        fun s(v: String?) = v?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull
        val decisions = runCatching { db.decisionDao().since(nowMs - 24 * 60 * 60_000L) }.getOrDefault(emptyList())
        suspend fun newest(source: String): Long? = runCatching { db.readingDao().since(source, nowMs - 24 * 60 * 60_000L).maxOfOrNull { it.at } }.getOrNull()
        val placeAccuracy = ctx.predictionAccuracy.firstOrNull { it.kind == com.jarvis.app.brain.PredictionKind.PLACE }
        val healthLines =
            com.jarvis.app.brain.Diagnostics.report(
                now = nowMs,
                placeAt = ctx.placeAt,
                screenAt = newest("screen"),
                batteryAt = newest("device"),
                watchConnected = ctx.watch.connected,
                watchSeenAt = com.jarvis.app.brain.WatchFusion.lastEvidenceAt(ctx.watch),
                lastSyncAt = runCatching { db.syncStateDao().get(com.jarvis.app.data.local.SyncDomain.OUTBOX)?.lastSuccessAt }.getOrNull(),
                eventCount = runCatching { db.eventDao().count() }.getOrDefault(0),
                predictionCorrect = placeAccuracy?.right ?: 0,
                predictionTotal = placeAccuracy?.total ?: 0,
            ).map { "${it.system}: ${it.status}" }
        val recoveryLines =
            listOf(EventType.RECOVERY_ATTEMPTED, EventType.RECOVERY_VERIFIED, EventType.RECOVERY_FAILED, EventType.RECOVERY_ESCALATED, EventType.RECOVERY_CLEARED)
                .flatMap { t -> runCatching { db.eventDao().ofType(t, nowMs - 24 * 60 * 60_000L) }.getOrDefault(emptyList()) }
                .sortedBy { it.at }
                .takeLast(20)
                .map { "${java.time.Instant.ofEpochMilli(it.at).atZone(ctx.now.zone).format(clock)} ${it.type} ${it.refId ?: ""} ${it.context ?: ""}" }
        val debug =
            JsonObject(
                mapOf(
                    "app" to JsonPrimitive(com.jarvis.app.AppVersion.name(applicationContext)),
                    "outboxPending" to JsonPrimitive(runCatching { container.outbox.pendingCount() }.getOrDefault(-1)),
                    "outboxRejections" to kotlinx.serialization.json.JsonArray(container.outbox.lastRejections.map { JsonPrimitive(it) }),
                    "watchLinked" to JsonPrimitive(container.watch.linked),
                    "watchChosen" to JsonPrimitive(container.watch.configured()),
                    "watchCanLink" to JsonPrimitive(container.watch.canLink()),
                    "watchLog" to kotlinx.serialization.json.JsonArray(container.watch.journal().takeLast(15).map { JsonPrimitive(it) }),
                    // Which rooms have a learned spot — never the coordinates (pre-LLM hardening §7: no coordinates off the phone).
                    "venues" to kotlinx.serialization.json.JsonArray(runCatching { store.learnedVenues() }.getOrDefault(emptyMap()).keys.sorted().map { JsonPrimitive(it) }),
                    // What Jarvis made of each message, never the message itself.
                    "heard" to kotlinx.serialization.json.JsonArray(runCatching { container.messages.since(nowMs - 24 * 60 * 60_000L) }.getOrDefault(emptyList()).filter { it.kind != "NOISE" && it.summary.isNotBlank() }.takeLast(25).map { JsonPrimitive("${java.time.Instant.ofEpochMilli(it.at).atZone(ctx.now.zone).format(clock)} [${it.kind}/${it.via}] ${it.summary}") }),
                    "fix" to s(ctx.fix?.let { "±${it.accuracyM} m ${it.provider} ${((nowMs - it.atMillis) / 60_000L)} min old" }),
                    "placeBasis" to s(ctx.placeAt?.let { java.time.Instant.ofEpochMilli(it).atZone(ctx.now.zone).format(clock) }),
                    "routineToday" to kotlinx.serialization.json.JsonArray(ctx.routineToday.map { JsonPrimitive("${it.start.format(clock)} ${it.title}") }),
                    "reminders" to kotlinx.serialization.json.JsonArray(ctx.reminders.take(20).map { JsonPrimitive("${java.time.Instant.ofEpochMilli(it.fireAt).atZone(ctx.now.zone).format(clock)} [${it.kind}] ${it.title}") }),
                    "deadlines" to kotlinx.serialization.json.JsonArray(ctx.deadlines.map { JsonPrimitive("${it.assessmentDate} ${it.dueTime ?: ""} ${it.courseCode} ${it.kind} ${it.title ?: ""}") }),
                    // The headline and why, not the body: a change card's body quotes the message it came from.
                    "interventions" to kotlinx.serialization.json.JsonArray(ctx.interventions.map { JsonPrimitive("${it.type}:${it.status}:L${it.level} ${it.title}" + (if (it.why.isNotEmpty()) " (${it.why.joinToString("; ")})" else "")) }),
                    "decisions24h" to kotlinx.serialization.json.JsonArray(decisions.filter { it.spoke }.take(30).map { JsonPrimitive("${java.time.Instant.ofEpochMilli(it.at).atZone(ctx.now.zone).format(clock)} ${it.action} ${it.response ?: ""}: ${it.reasons.replace("\n", " ")}") }),
                    "travel" to kotlinx.serialization.json.JsonArray(ctx.travelHistory.takeLast(20).map { JsonPrimitive("${it.fromPlace}->${it.toPlace} ${it.minutes}m") }),
                    "travelPriors" to JsonObject(ctx.travelPriors.entries.associate { (k, v) -> "${k.first}->${k.second}" to JsonPrimitive(v) }),
                    "nextClassTravel" to s(ctx.nextClass?.let { "${it.code} ${it.state} leave ${it.leaveAt.format(clock)} (${it.travel.minutes}m, ${it.travel.basis})" }),
                    "money" to s(ctx.money?.let { "week ${it.week.spentKes} of ${it.week.budgetKes} (${"%.2f".format(it.week.elapsed)} of the week), today ${it.today.spentKes}, balance ${it.position.balanceKes}, fuliza ${it.position.fulizaOutstandingKes}" }),
                    // Is the machinery working (Diagnostics), and what did the watchdog do about it?
                    "health" to kotlinx.serialization.json.JsonArray(healthLines.map { JsonPrimitive(it) }),
                    "recoveries" to kotlinx.serialization.json.JsonArray(recoveryLines.map { JsonPrimitive(it) }),
                    // The coursework open, as the screen says it (title and when due; never the brief).
                    "coursework" to kotlinx.serialization.json.JsonArray(ctx.coursework.map { JsonPrimitive("${it.title} · ${com.jarvis.app.brain.CourseworkBook.meta(it, ctx.now.toLocalDateTime())}") }),
                )
            )
        val snapshot = JsonObject(ctx.toJson() + ("debug" to debug))
        runCatching { api.putPhoneState(auth, snapshot) }.onSuccess { store.setBrainUploadAt(nowMs) }
    }

    /** Yesterday's counts for the Dell, once ([com.jarvis.app.brain.DayCounts], 2026-11-03): numbers only, through the outbox. */
    private suspend fun sendDayCounts(container: AppContainer, zoned: ZonedDateTime, now: Instant, nowMs: Long) {
        val day = com.jarvis.app.brain.DayCounts.due(applicationContext, zoned) ?: return
        val db = container.database
        val since = day.atStartOfDay(zoned.zone).toInstant().toEpochMilli()
        val types = listOf(EventType.INTERVENTION_SHOWN, EventType.SUGGESTION_DECIDED, EventType.BLOCK_JUDGED, EventType.CHORE_DONE, EventType.RHYTHM_ADJUST, EventType.REMINDER_SHOWN, EventType.PLACE_CHANGED)
        val events = types.flatMap { runCatching { db.eventDao().ofType(it, since) }.getOrDefault(emptyList()) }
        val week = com.jarvis.app.brain.Announced.load(db, day, nowMs)
        val accepted = runCatching { db.scheduleChangeDao().accepted(day.toString()) }.getOrDefault(emptyList())
        val classes =
            ScheduleEngine.today(com.jarvis.app.brain.ClassChanges.apply(week, day, accepted), day.atTime(12, 0).atZone(zoned.zone))
                .map { it.start.toInstant().toEpochMilli() to it.end.toInstant().toEpochMilli() }
        val counts = com.jarvis.app.brain.DayCounts.count(events, day, zoned.zone, classes)
        val features = JsonObject(com.jarvis.app.brain.DayCounts.features(day, counts).mapValues { (_, v) -> if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })
        queue(container, "device", "day_counts", features, now)
        com.jarvis.app.brain.DayCounts.sent(applicationContext, day)
    }

    /** Once: the reminder "Deadline by 19:00" that "gym closes at 7pm" made in the bar (2026-11-04), which he asked to have gone. */
    private suspend fun removeWrongDeadline(container: AppContainer) {
        val p = applicationContext.getSharedPreferences("jarvis_once", Context.MODE_PRIVATE)
        if (p.getBoolean("wrong_deadline_1104", false)) return
        com.jarvis.app.notifications.LocalReminders.titled(container.database.reminderDao().upcoming(System.currentTimeMillis()), "Deadline by 19:00")
            .forEach { com.jarvis.app.notifications.LocalReminders.remove(container, applicationContext, it) }
        p.edit().putBoolean("wrong_deadline_1104", true).apply()
    }

    /** Once: the opening hour the bar guessed when he typed "gym closes at 7pm" ([com.jarvis.app.brain.LifeFacts]). */
    private suspend fun removeGuessedOpening(container: AppContainer) {
        val p = applicationContext.getSharedPreferences("jarvis_once", Context.MODE_PRIVATE)
        if (p.getBoolean("gym_open_guess_1105", false)) return
        val routine = container.sensors.routine.first()
        val fixed = com.jarvis.app.brain.LifeFacts.withoutGuessedOpening(routine)
        if (fixed != routine) container.sensors.setRoutineJson(fixed.toJson())
        p.edit().putBoolean("gym_open_guess_1105", true).apply()
    }

    /** A class within ninety minutes, or in progress: worth a fresh fix. */
    private suspend fun classNear(db: com.jarvis.app.data.local.JarvisDatabase, now: ZonedDateTime): Boolean {
        val slots = com.jarvis.app.brain.Announced.load(db, now.toLocalDate(), now.toInstant().toEpochMilli())
        return ScheduleEngine.today(slots, now).any { it.end.isAfter(now) && it.start.isBefore(now.plusMinutes(90)) }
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
        /** Errands that were his statements ("I won't be going to any class …"), cleaned once (2026-10-20). */
        private const val STATEMENT_ERRANDS_KEY = "statement_errands_2026_10_20"

        const val TAG = "jarvis.sensors"
        /** The one catch-up read of his chats with the 2026-10-01 rules. */
        private const val CHAT_REREAD_KEY = "chat_reread_2026_10_01"
        private const val PLANS_REREAD_KEY = "plans_reread_2026_10_10"
        private const val PLANS_RENAMED_KEY = "plans_renamed_2026_10_10"
        private const val PERIODIC = "jarvis-sensors"
        private const val ONE_SHOT = "jarvis-sensors-now"
        private const val ONE_SHOT_AGAIN = "jarvis-sensors-again"
        const val ONE_SHOT_DWELL = "sensor-worker-dwell"
        private const val ONE_SHOT_SOON = "jarvis-sensors-soon"

        /** One tick at a time: the periodic and a one-shot used to interleave their reads and writes. */
        private val TICK = kotlinx.coroutines.sync.Mutex()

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
                            // A nudge the attention policy held is silence to the Dell — DO_NOTHING
                            // with the gate named, its convention — and says what was held and why.
                            val held = !it.spoke && it.action != LocalJarvis.DO_NOTHING
                            val reasons = it.reasons.split('\n').filter { r -> r.isNotBlank() }
                            DecisionIn(
                                id = it.id,
                                at = Instant.ofEpochMilli(it.at).toString(),
                                action = if (held) LocalJarvis.DO_NOTHING else it.action,
                                reasons = if (held) listOf("withheld ${it.action}: ${it.suppressedBy?.removePrefix("held:") ?: "policy"}") + reasons else reasons,
                                spoke = it.spoke,
                                suppressedBy = if (held) "attention" else it.suppressedBy,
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

        /**
         * One run now — a toggle turned on, the app opened, an exact alarm fired.
         *
         * Expedited (2026-09-23): the exact alarm at "leave by" / bedtime / the
         * gym fired on time, but it only *enqueued* this worker, and plain work
         * is the OS's to defer — on a Tecno in a restricted bucket, by minutes.
         * That was the "reminders come late". Expedited work runs at once; when
         * the quota is spent it falls back to ordinary work rather than failing.
         */
        fun enqueue(context: Context) {
            requestedAt = System.currentTimeMillis()
            val request =
                OneTimeWorkRequestBuilder<SensorWorker>()
                    .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
            // KEEP, never REPLACE (2026-09-29): REPLACE cancelled the tick already running, half-way
            // through the context build, every time a tap or an alarm asked for a fresh one — and a
            // cancellation landing in that build aborted the whole process on his phone (Android 13's
            // interpreter, 00:23). A request that arrives mid-tick is kept by [requestedAt] instead:
            // the running tick sees it at the end and runs once more.
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, request)
        }

        /**
         * One run after [delayMs] (2026-10-22, Brian: "takes quite a while to notice location"): a fence crossed asks
         * for a tick now, which sees the new place and starts its five-minute hold, and one when the hold is up, which
         * makes it an arrival — instead of waiting for the next 15-minute tick, often two.
         */
        fun enqueueAfter(context: Context, delayMs: Long) {
            val request =
                OneTimeWorkRequestBuilder<SensorWorker>()
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT_DWELL, ExistingWorkPolicy.KEEP, request)
        }

        /**
         * One run soon, shared by everything that asks for it meanwhile (2026-11-12). A message arriving, the phone
         * unlocked and a change of movement each asked for a run at once: 460 runs in ten hours on his phone, one
         * every 78 seconds, 2 h 23 min of CPU. None of those moments needs the day rebuilt this second: a message that
         * changes something asks for its own run ([com.jarvis.app.brain.MessageIntake]), a place crossed has its fence,
         * an alarm its exact time, and his own taps still go through [enqueue]. These wait [TickBatch.delayMs] and
         * become one run.
         */
        fun enqueueSoon(context: Context, lastTickMs: Long, nowMs: Long = System.currentTimeMillis()) {
            val request =
                OneTimeWorkRequestBuilder<SensorWorker>()
                    .setInitialDelay(TickBatch.delayMs(nowMs, lastTickMs), TimeUnit.MILLISECONDS)
                    .build()
            // KEEP: the first to ask sets the time, the rest ride along.
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT_SOON, ExistingWorkPolicy.KEEP, request)
        }

        /** When a fresh tick was last asked for; a tick that started before it runs again once it ends. */
        @Volatile private var requestedAt = 0L

        /** Called by a finishing tick: asked for again while it ran? Then one more, never a pile. */
        internal fun rerunIfAskedSince(context: Context, startedAt: Long) {
            if (requestedAt > startedAt) {
                val request =
                    OneTimeWorkRequestBuilder<SensorWorker>()
                        .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        .build()
                // Appended, not kept: when the finishing tick is itself this one, the rerun follows it.
                WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT_AGAIN, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
            }
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
}
