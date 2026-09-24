package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow

/** A part of Jarvis the watchdog keeps an eye on. */
enum class HealthCheck { WORKER, WATCH_LINK, SYNC, REMINDER_ALARMS, NOTIFICATIONS, EXACT_ALARMS }

/** What the watchdog can do about a problem on its own. NONE means only he can fix it. */
enum class RecoveryAction { RESCHEDULE_WORKER, RELINK_WATCH, DRAIN_OUTBOX, REARM_REMINDERS, NONE }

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
    val armedReminders: Int,
    val notificationsAllowed: Boolean,
    val exactAlarmsAllowed: Boolean,
)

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

    /** Checks whose failure after every try is as likely absence as a fault: never escalated. */
    val QUIET_WHEN_EXHAUSTED = setOf(HealthCheck.WATCH_LINK)

    fun examine(f: HealthFacts): List<Finding> {
        val out = mutableListOf<Finding>()
        f.lastTickAt?.let { last ->
            val gap = f.nowMs - last
            if (gap > WORKER_LATE_MS) out += Finding(HealthCheck.WORKER, "no background tick for ${minutes(gap)}", RecoveryAction.RESCHEDULE_WORKER)
        }
        if (f.watchChosen && f.bluetoothOn && !f.watchLinked) {
            val since = f.watchLinkLostAt ?: f.watchLastSeenAt
            if (since == null || f.nowMs - since > WATCH_DOWN_MS) {
                out += Finding(HealthCheck.WATCH_LINK, since?.let { "watch link down for ${minutes(f.nowMs - it)}" } ?: "watch never linked", RecoveryAction.RELINK_WATCH)
            }
        }
        if (f.outboxPending > 0 && f.outboxOldestAt != null && f.nowMs - f.outboxOldestAt > OUTBOX_STUCK_MS) {
            val dell = f.lastSyncSuccessAt?.let { "the Dell last answered ${minutes(f.nowMs - it)} ago" } ?: "the Dell has not answered yet"
            out += Finding(HealthCheck.SYNC, "${f.outboxPending} writes queued for ${minutes(f.nowMs - f.outboxOldestAt)} — $dell", RecoveryAction.DRAIN_OUTBOX)
        }
        if (f.upcomingReminders > f.armedReminders) {
            out += Finding(HealthCheck.REMINDER_ALARMS, "${f.upcomingReminders - f.armedReminders} of ${f.upcomingReminders} upcoming reminders have no alarm", RecoveryAction.REARM_REMINDERS)
        }
        if (!f.notificationsAllowed) out += Finding(HealthCheck.NOTIFICATIONS, "notifications are blocked — nothing Jarvis says can reach you", RecoveryAction.NONE)
        if (!f.exactAlarmsAllowed) out += Finding(HealthCheck.EXACT_ALARMS, "exact alarms are off — reminders may ring late", RecoveryAction.NONE)
        return out
    }

    // --- the log --------------------------------------------------------------------------

    private fun check(row: EventRow): HealthCheck? = EventFields.string(row, "check")?.let { runCatching { HealthCheck.valueOf(it) }.getOrNull() }

    private fun action(row: EventRow): RecoveryAction? = row.refId?.let { runCatching { RecoveryAction.valueOf(it) }.getOrNull() }

    /**
     * Judge the attempts not yet judged: fixed when their check has no finding
     * now. Only attempts made before this run are judged (a fresh one waits).
     */
    fun verify(log: List<EventRow>, findings: List<Finding>, nowMs: Long): List<RecoveryVerdict> {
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
