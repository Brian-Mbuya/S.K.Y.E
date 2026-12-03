package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow

/** A part of Jarvis the watchdog keeps an eye on. */
enum class HealthCheck { WORKER, WATCH_LINK, SYNC, REMINDER_ALARMS, NOTIFICATIONS, EXACT_ALARMS, LOCATION, USAGE_ACCESS, HOME, STORAGE, DATABASE, HEALTH_SYNC, UPDATES, TAILSCALE, STEPS, BACKGROUND }

/** What the watchdog can do about a problem on its own. NONE means only he can fix it. */
enum class RecoveryAction { RESCHEDULE_WORKER, RELINK_WATCH, DRAIN_OUTBOX, REARM_REMINDERS, FREE_CACHE, RECHECK_UPDATES, NONE }

/** Everything the watchdog reads — plain values, gathered by the Android side. */
data class HealthFacts(
    val nowMs: Long,
    /** The newest reading any tick wrote: the worker's heartbeat. */
    val lastTickAt: Long?,
    val watchChosen: Boolean,
    val bluetoothOn: Boolean,
    val watchLinked: Boolean,
    /** When the link last dropped with Bluetooth on, or null. */
    val watchLinkLostAt: Long?,
    /** When anything was last heard over the link, or null. */
    val watchLastSeenAt: Long?,
    val outboxPending: Int,
    val outboxOldestAt: Long?,
    val lastSyncSuccessAt: Long?,
    /** Reminders due in the next two days, and how many of them have an alarm armed. */
    val upcomingReminders: Int,
    /** Null when asking the phone threw: unknown, never "all armed" (2026-10-27). */
    val armedReminders: Int?,
    val notificationsAllowed: Boolean?,
    val exactAlarmsAllowed: Boolean,
    // --- the senses and the ground they stand on (2026-09-24) ---------------------------
    /** Place or location reading is on — and whether the phone's location services are. */
    val locationWanted: Boolean = false,
    val locationOn: Boolean? = true,
    /** Screen reading is on — and whether usage access is granted. */
    val usageWanted: Boolean = false,
    val usageAccess: Boolean? = true,
    /** Physical activity is granted: the phone counts steps (2026-10-27: lost on the reinstall, nothing said). */
    val stepsAllowed: Boolean? = true,
    /** Jarvis is the default home app now, and when it last was. */
    val isHome: Boolean? = true,
    val homeSeenAt: Long? = null,
    /** Free space where the database lives. */
    val freeBytes: Long? = null,
    /** Event writes the database refused in the last hour, and its last integrity check ("ok" when sound). */
    val dbWriteFailures: Int = 0,
    val dbCheck: String? = null,
    /** The newest night Health Connect has delivered, and today's date. */
    val newestNight: java.time.LocalDate? = null,
    val today: java.time.LocalDate? = null,
    /** The update check's verdict ([com.jarvis.app.updates.UpdateDiagnosis.Outcome] name) and when it last succeeded. */
    val updateOutcome: String? = null,
    val updateCheckedAt: Long? = null,
    /** When the phone last dialled the watch: a link still being made is not a link down. */
    val watchDialledAt: Long? = null,
    /** The Dell's address is a Tailscale one; the phone's network has the internet; a VPN is up (null: unknown). */
    val overTailnet: Boolean = false,
    /** Linked to a home server at all (2026-12-01): a phone on its own never hears about the Dell, sync or its updates. */
    val linked: Boolean = true,
    val internetUp: Boolean? = null,
    val vpnUp: Boolean? = null,
    /**
     * Probes that threw this run, named by the gatherer (2026-10-28, ChatGPT's review): a failed read of the heartbeat,
     * the outbox, free space, the database check or the watch's state used to fall back to a value that looked fine.
     */
    val unreadable: Set<HealthCheck> = emptySet(),
    /** How many runs in a row each check has been unknown, from [com.jarvis.app.sensors.HealthRecord], this run left out. */
    val unknownStreak: Map<HealthCheck, Int> = emptyMap(),
    /** Skye is exempt from battery optimisation (null: could not be read). */
    val batteryExempt: Boolean? = null,
    /** Android's standby bucket for Skye ([android.app.usage.UsageStatsManager] STANDBY_BUCKET_*), null when unread. */
    val standbyBucket: Int? = null,
) {
    /**
     * The checks that could not be read this run (2026-10-27: a check that threw used to read as healthy, and a recovery
     * was "verified" by it). Unknown is neither a finding nor a fix.
     */
    val unknown: Set<HealthCheck>
        get() =
            buildSet {
                if (armedReminders == null) add(HealthCheck.REMINDER_ALARMS)
                if (notificationsAllowed == null) add(HealthCheck.NOTIFICATIONS)
                if (locationOn == null) add(HealthCheck.LOCATION)
                if (usageAccess == null) add(HealthCheck.USAGE_ACCESS)
                if (isHome == null) add(HealthCheck.HOME)
                if (stepsAllowed == null) add(HealthCheck.STEPS)
                addAll(unreadable)
            }
}

/** One problem found now, and what would fix it. */
data class Finding(val check: HealthCheck, val problem: String, val action: RecoveryAction)

/** What the watchdog decides to do about a finding this run. */
sealed interface HealStep {
    val finding: Finding

    /** Try the recovery now. */
    data class Attempt(override val finding: Finding, val attempt: Int) : HealStep

    /** Tell him: it needs him, or the budget of attempts is spent. */
    data class Escalate(override val finding: Finding, val why: String) : HealStep

    /** Recently escalated or tried, and nothing new to add: wait. */
    data class Hold(override val finding: Finding, val why: String) : HealStep
}

/** A recovery attempt's outcome, once the next run can see it. */
data class RecoveryVerdict(val action: RecoveryAction, val check: HealthCheck, val fixed: Boolean, val attemptAt: Long)

/**
 * Self-healing, bounded (2026-09-24, §20):
 *
 *     detect → attempt a safe recovery → verify on the next run → record → escalate only when it fails
 *
 * The phone is the unreliable part of Jarvis's world as much as the Dell is:
 * WorkManager's periodic work is deferred or dropped on a Tecno in a
 * restricted bucket, the BLE link hangs after Bluetooth cycles, alarms vanish
 * with a reboot or a killed process, the outbox backs up behind a dead Dell.
 * Each has a recovery the phone can run by itself; each recovery is tried at
 * most [MAX_ATTEMPTS] times in [ATTEMPT_WINDOW_MS], spaced by a doubling
 * backoff, and verified on the next run by the problem being gone. When the
 * budget is spent — or when only he can fix it (a notification grant) — it is
 * escalated to the SYSTEMS card, at most once per [ESCALATE_EVERY_MS].
 * There is no loop that retries for ever.
 *
 * Pure: the Android side gathers [HealthFacts], executes [HealStep.Attempt]s
 * and logs the events this names.
 */
object Watchdog {
    /** The periodic tick is every 15 minutes; this long without one is a missed worker. */
    const val WORKER_LATE_MS = 40 * 60_000L

    /** The watch link down this long, with Bluetooth on and a watch chosen, needs a redial. */
    const val WATCH_DOWN_MS = 10 * 60_000L

    /** Writes queued this long, and the queue is stuck. */
    const val OUTBOX_STUCK_MS = 6 * 60 * 60_000L

    const val MAX_ATTEMPTS = 3
    const val ATTEMPT_WINDOW_MS = 60 * 60_000L
    const val FIRST_BACKOFF_MS = 5 * 60_000L
    const val ESCALATE_EVERY_MS = 6 * 60 * 60_000L

    /** Jarvis stopped being the home screen this recently: said once; after that it is his choice. */
    const val HOME_LOST_MS = 24 * 60 * 60_000L

    /** Below this much free space, writes start to fail. */
    const val LOW_STORAGE_BYTES = 150L * 1024 * 1024

    /** This many refused writes in an hour is a database fault, not a blip. */
    const val DB_FAILURES = 3

    /** Days since Health Connect's newest night, with the watch seen lately, before it is a stalled sync. */
    const val HEALTH_STALE_DAYS = 3L

    /** The Dell unheard this long, with the internet up and no VPN on the phone: Tailscale is off. */
    const val TAILSCALE_OFF_MS = 60 * 60_000L

    /** How long update checks may fail before it is worth a card. */
    const val UPDATE_QUIET_MS = 6 * 60 * 60_000L

    /** Checks whose failure after every try is as likely absence as a fault: never escalated. */
    val QUIET_WHEN_EXHAUSTED = setOf(HealthCheck.WATCH_LINK)

    /** Unknown this many runs in a row, and not being able to look is itself a finding. */
    const val UNKNOWN_RUNS = 3

    /** Android's restricted and rare standby buckets ([android.app.usage.UsageStatsManager]). */
    private const val BUCKET_RARE = 40
    private const val BUCKET_RESTRICTED = 45

    /**
     * Why the worker stops, as far as the phone can tell (2026-10-28): rescheduling a worker that Android or HiOS keeps
     * stopping fixes the symptom, so the cause goes with the finding. A vendor power manager has no public API on HiOS:
     * that cause is only ever "likely", never claimed.
     */
    fun workerCause(f: HealthFacts): String =
        when {
            f.batteryExempt == false -> "battery optimisation is on for Skye"
            f.standbyBucket == BUCKET_RESTRICTED -> "Android has put Skye in its restricted group"
            f.standbyBucket == BUCKET_RARE -> "Android runs Skye rarely (its rare group)"
            f.batteryExempt == true -> "Skye is exempt from battery optimisation, so the phone's own power manager is the likely cause (unconfirmed)"
            else -> "cause unconfirmed"
        }

    fun examine(f: HealthFacts): List<Finding> {
        val out = mutableListOf<Finding>()
        val unknown = f.unknown
        if (HealthCheck.WORKER !in unknown) f.lastTickAt?.let { last ->
            val gap = f.nowMs - last
            if (gap > WORKER_LATE_MS) {
                out += Finding(HealthCheck.WORKER, "no background tick for ${minutes(gap)} — ${workerCause(f)}", RecoveryAction.RESCHEDULE_WORKER)
                // The cause he can fix, said as its own item: rescheduling alone would only meet it again.
                if (f.batteryExempt == false) out += Finding(HealthCheck.BACKGROUND, "battery optimisation is on for Skye — set Skye's battery use to Unrestricted so its checks keep running", RecoveryAction.NONE)
            }
        }
        // A check that could not be read for several runs: not being able to look is the problem (never "healthy").
        for ((check, runs) in f.unknownStreak) {
            if (check in unknown && runs + 1 >= UNKNOWN_RUNS) out += Finding(check, "Skye couldn't check this the last ${runs + 1} times", RecoveryAction.NONE)
        }
        return out + examineKnown(f, unknown)
    }

    private fun examineKnown(f: HealthFacts, unknown: Set<HealthCheck>): List<Finding> {
        val out = mutableListOf<Finding>()
        // A dial in the last few minutes is a link being made (2026-09-29: at every start the watchdog
        // "relinked" 0.2 s after the first dial, tearing it down, and the phone held three GATT links).
        val dialling = f.watchDialledAt != null && f.nowMs - f.watchDialledAt in 0 until WATCH_DOWN_MS
        if (HealthCheck.WATCH_LINK !in unknown && f.watchChosen && f.bluetoothOn && !f.watchLinked && !dialling) {
            val since = f.watchLinkLostAt ?: f.watchLastSeenAt
            if (since == null || f.nowMs - since > WATCH_DOWN_MS) {
                out += Finding(HealthCheck.WATCH_LINK, since?.let { "watch link down for ${minutes(f.nowMs - it)}" } ?: "watch never linked", RecoveryAction.RELINK_WATCH)
            }
        }
        if (f.linked && HealthCheck.SYNC !in unknown && f.outboxPending > 0 && f.outboxOldestAt != null && f.nowMs - f.outboxOldestAt > OUTBOX_STUCK_MS) {
            val dell = f.lastSyncSuccessAt?.let { "the Dell last answered ${minutes(f.nowMs - it)} ago" } ?: "the Dell has not answered yet"
            out += Finding(HealthCheck.SYNC, "${f.outboxPending} writes queued for ${minutes(f.nowMs - f.outboxOldestAt)} — $dell", RecoveryAction.DRAIN_OUTBOX)
        }
        if (f.armedReminders != null && f.upcomingReminders > f.armedReminders) {
            out += Finding(HealthCheck.REMINDER_ALARMS, "${f.upcomingReminders - f.armedReminders} of ${f.upcomingReminders} upcoming reminders have no alarm", RecoveryAction.REARM_REMINDERS)
        }
        if (f.notificationsAllowed == false) out += Finding(HealthCheck.NOTIFICATIONS, "notifications are blocked — nothing Skye says can reach you", RecoveryAction.NONE)
        if (!f.exactAlarmsAllowed) out += Finding(HealthCheck.EXACT_ALARMS, "exact alarms are off — reminders may ring late", RecoveryAction.NONE)
        // The senses: a sensor that is on but blind is worse than one that is off.
        if (f.locationWanted && f.locationOn == false) {
            out += Finding(HealthCheck.LOCATION, "location is off — the phone cannot tell where you are, and Wi-Fi names need it too", RecoveryAction.NONE)
        }
        if (f.usageWanted && f.usageAccess == false) {
            out += Finding(HealthCheck.USAGE_ACCESS, "usage access is off — study time and the app in front cannot be seen", RecoveryAction.NONE)
        }
        // Steps (2026-10-27, Brian: "does the phone steps not count any more"): the reinstall dropped the grant and nothing said so.
        if (f.stepsAllowed == false) {
            out += Finding(HealthCheck.STEPS, "physical activity is off — the phone can't count your steps", RecoveryAction.NONE)
        }
        // The launcher: lost lately (an update, another launcher's prompt), said once; long gone is his choice.
        if (f.isHome == false && f.homeSeenAt != null && f.nowMs - f.homeSeenAt < HOME_LOST_MS) {
            out += Finding(HealthCheck.HOME, "Skye stopped being the home screen", RecoveryAction.NONE)
        }
        // The ground: space to write, and a database that takes the writes.
        if (HealthCheck.STORAGE !in unknown && f.freeBytes != null && f.freeBytes < LOW_STORAGE_BYTES) {
            out += Finding(HealthCheck.STORAGE, "storage nearly full: ${f.freeBytes / (1024 * 1024)} MB free — records may stop saving", RecoveryAction.FREE_CACHE)
        }
        val damaged = f.dbCheck?.takeIf { it != "ok" }
        if (HealthCheck.DATABASE !in unknown && (damaged != null || f.dbWriteFailures >= DB_FAILURES)) {
            out +=
                Finding(
                    HealthCheck.DATABASE,
                    damaged?.let { "the phone's database reports damage: ${it.take(80)}" } ?: "the phone's database refused ${f.dbWriteFailures} writes in the last hour",
                    RecoveryAction.NONE,
                )
        }
        // Worn (the link heard it today) but no night arrives: the watch app has stopped syncing.
        val worn = f.watchLastSeenAt != null && f.nowMs - f.watchLastSeenAt < 24 * 60 * 60_000L
        if (f.watchChosen && worn && f.newestNight != null && f.today != null && java.time.temporal.ChronoUnit.DAYS.between(f.newestNight, f.today) >= HEALTH_STALE_DAYS) {
            val day = "${f.newestNight.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${f.newestNight.dayOfMonth}"
            out += Finding(HealthCheck.HEALTH_SYNC, "no night from Health Connect since $day though the watch is worn — is oraimo health syncing?", RecoveryAction.NONE)
        }
        // Updates (2026-09-28: "check for update says it's up to date" while the Dell had stopped
        // publishing): a check that failed or went stale is tried again; a server that is behind or
        // on the wrong channel is the Dell's to fix, and said so.
        // The Dell answers only over Tailscale (2026-10-14: off on his phone from 02:48, and nothing reached the Dell or the
        // P4 all day without a word). Internet up and no VPN is the phone's side, his to fix at once — unlike the Dell
        // being off, which SYNC waits six hours to say.
        val dellQuiet = f.lastSyncSuccessAt == null || f.nowMs - f.lastSyncSuccessAt > TAILSCALE_OFF_MS
        if (f.linked && f.overTailnet && f.internetUp == true && f.vpnUp == false && dellQuiet) {
            val since = f.lastSyncSuccessAt?.let { "the Dell last heard from Skye ${minutes(f.nowMs - it)} ago" } ?: "the Dell has not heard from Skye"
            out += Finding(HealthCheck.TAILSCALE, "Tailscale is off on this phone, so $since — turn it on", RecoveryAction.NONE)
        }
        // One failed check is the phone off the tailnet for a while, not a fault (2026-10-08: a morning on mobile
        // data raised "Updates · 1 OFF"): said only when nothing has answered for UPDATE_QUIET_MS.
        val answeredLately = f.updateCheckedAt != null && f.nowMs - f.updateCheckedAt < UPDATE_QUIET_MS
        when (f.updateOutcome) {
            "CHECK_FAILED", "STALE_CACHE" -> if (f.linked && !answeredLately)
                out += Finding(HealthCheck.UPDATES, "the update check has not succeeded" + (f.updateCheckedAt?.let { " for ${minutes(f.nowMs - it)}" } ?: "") + " — Skye can't tell whether a newer build exists", RecoveryAction.RECHECK_UPDATES)
            // A Dell that serves an older or non-release build is not a finding (2026-11-05, Brian: the "Updates" card sat on
            // NEEDS YOU for days): his builds go on over adb, so the OTA channel is behind by design, and nothing on the
            // phone, nor anything he can do from it, fixes the Dell's channel. The /updates diagnosis still says it.
            "SERVER_BEHIND", "WRONG_CHANNEL" -> Unit
        }
        return out
    }

    // --- the log --------------------------------------------------------------------------

    private fun check(row: EventRow): HealthCheck? = EventFields.string(row, "check")?.let { runCatching { HealthCheck.valueOf(it) }.getOrNull() }

    private fun action(row: EventRow): RecoveryAction? = row.refId?.let { runCatching { RecoveryAction.valueOf(it) }.getOrNull() }

    /**
     * Judge the attempts not yet judged: fixed when their check has no finding
     * now. Only attempts made before this run are judged (a fresh one waits).
     */
    fun verify(log: List<EventRow>, findings: List<Finding>, nowMs: Long, unknown: Set<HealthCheck> = emptySet()): List<RecoveryVerdict> {
        // Keyed by action and time: several recoveries run in one pass share a timestamp.
        val judged =
            log.filter { it.type == EventType.RECOVERY_VERIFIED || it.type == EventType.RECOVERY_FAILED }
                .mapNotNull { v -> EventFields.long(v, "attemptAt")?.let { v.refId to it } }
                .toSet()
        val failing = findings.map { it.check }.toSet()
        return log.filter { it.type == EventType.RECOVERY_ATTEMPTED && it.at < nowMs && (it.refId to it.at) !in judged }
            .mapNotNull { a ->
                val c = check(a) ?: return@mapNotNull null
                val act = action(a) ?: return@mapNotNull null
                // Could not be looked at this run: judged on a later one, never "fixed" by not knowing.
                if (c in unknown) return@mapNotNull null
                RecoveryVerdict(act, c, fixed = c !in failing, attemptAt = a.at)
            }
    }

    /** What to do about each finding, within the budget. */
    fun plan(findings: List<Finding>, log: List<EventRow>, nowMs: Long): List<HealStep> =
        findings.map { f ->
            val lastEscalated = log.filter { it.type == EventType.RECOVERY_ESCALATED && check(it) == f.check }.maxOfOrNull { it.at }
            val recentlyEscalated = lastEscalated != null && nowMs - lastEscalated < ESCALATE_EVERY_MS
            if (f.action == RecoveryAction.NONE) {
                return@map if (recentlyEscalated) HealStep.Hold(f, "already told") else HealStep.Escalate(f, "only you can fix this")
            }
            val attempts = log.filter { it.type == EventType.RECOVERY_ATTEMPTED && action(it) == f.action && nowMs - it.at in 0 until ATTEMPT_WINDOW_MS }.sortedBy { it.at }
            if (attempts.size >= MAX_ATTEMPTS) {
                // A watch that will not link after three fresh dials is most likely somewhere
                // else — on the charger at home — which is not a fault to put on SYSTEMS.
                // The background connect keeps waiting for it; the link log says what happened.
                if (f.check in QUIET_WHEN_EXHAUSTED) return@map HealStep.Hold(f, "budget spent — it may simply be out of range")
                return@map if (recentlyEscalated) HealStep.Hold(f, "budget spent, already told")
                else HealStep.Escalate(f, "$MAX_ATTEMPTS tries in the last hour did not fix it")
            }
            val last = attempts.lastOrNull()?.at
            val backoff = FIRST_BACKOFF_MS shl (attempts.size - 1).coerceAtLeast(0)
            if (last != null && nowMs - last < backoff) return@map HealStep.Hold(f, "next try in ${minutes(backoff - (nowMs - last))}")
            HealStep.Attempt(f, attempts.size + 1)
        }

    /**
     * What is wrong now and not fixed, for the SYSTEMS card: escalated in the
     * last [ESCALATE_EVERY_MS] and not verified fixed since.
     */
    fun open(log: List<EventRow>, nowMs: Long): List<Finding> {
        val escalations = log.filter { it.type == EventType.RECOVERY_ESCALATED && nowMs - it.at in 0..ESCALATE_EVERY_MS }
        return escalations.groupBy { check(it) }
            .mapNotNull { (c, rows) ->
                c ?: return@mapNotNull null
                val latest = rows.maxByOrNull { it.at }!!
                val fixedSince = log.any { it.type == EventType.RECOVERY_VERIFIED && check(it) == c && it.at > latest.at }
                val clearedSince = log.any { it.type == EventType.RECOVERY_CLEARED && check(it) == c && it.at > latest.at }
                if (fixedSince || clearedSince) null else Finding(c, EventFields.string(latest, "problem") ?: c.name, RecoveryAction.NONE)
            }
    }

    /**
     * Escalated problems the latest run no longer finds: cleared, whatever
     * fixed them (a grant given, the Dell back, a link that came back alone).
     */
    fun cleared(log: List<EventRow>, findings: List<Finding>, nowMs: Long): List<HealthCheck> {
        val failing = findings.map { it.check }.toSet()
        return open(log, nowMs).map { it.check }.filter { it !in failing }
    }

    private fun minutes(ms: Long): String {
        val m = ms / 60_000L
        return when {
            m < 60 -> "$m min"
            m < 48 * 60 -> "${m / 60} h ${m % 60} min"
            else -> "${m / (24 * 60)} days"
        }
    }
}
