package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detect → recover → verify → record → escalate only when it fails; never loop for ever (§20). */
class WatchdogTest {
    private val now = 1_800_000_000_000L
    private fun ago(min: Long) = now - min * 60_000L

    private fun facts(
        lastTick: Long? = ago(10),
        chosen: Boolean = true,
        bluetooth: Boolean = true,
        linked: Boolean = true,
        lostAt: Long? = null,
        seenAt: Long? = ago(1),
        pending: Int = 0,
        oldest: Long? = null,
        success: Long? = ago(20),
        upcoming: Int = 0,
        armed: Int = 0,
        notifications: Boolean = true,
        exact: Boolean = true,
    ) = HealthFacts(now, lastTick, chosen, bluetooth, linked, lostAt, seenAt, pending, oldest, success, upcoming, armed, notifications, exact)

    @Test
    fun `a healthy phone has nothing to say`() = assertTrue(Watchdog.examine(facts()).isEmpty())

    @Test
    fun `each fault is found with the recovery that fits it`() {
        val findings = Watchdog.examine(facts(lastTick = ago(95), linked = false, lostAt = ago(25), pending = 4, oldest = ago(8 * 60), upcoming = 3, armed = 1, notifications = false, exact = false))
        assertEquals(
            listOf(RecoveryAction.RESCHEDULE_WORKER, RecoveryAction.RELINK_WATCH, RecoveryAction.DRAIN_OUTBOX, RecoveryAction.REARM_REMINDERS, RecoveryAction.NONE, RecoveryAction.NONE),
            findings.map { it.action },
        )
        assertTrue(findings[0].problem, findings[0].problem.contains("1 h 35 min"))
        assertTrue(findings[3].problem.startsWith("2 of 3"))
    }

    @Test
    fun `Bluetooth off, or no watch chosen, is not a link fault`() {
        assertTrue(Watchdog.examine(facts(bluetooth = false, linked = false, lostAt = ago(60))).isEmpty())
        assertTrue(Watchdog.examine(facts(chosen = false, linked = false)).isEmpty())
        // A drop a few minutes ago is still inside its own reconnect.
        assertTrue(Watchdog.examine(facts(linked = false, lostAt = ago(4))).isEmpty())
    }

    private fun ev(type: String, ref: String?, at: Long, ctx: Map<String, Any?>) = EventRow(at = at, type = type, refId = ref, context = EventLog.json(ctx), outcome = null)

    private fun attempted(action: RecoveryAction, check: HealthCheck, minAgo: Long) = ev(EventType.RECOVERY_ATTEMPTED, action.name, ago(minAgo), mapOf("check" to check.name))

    private val watchDown = Finding(HealthCheck.WATCH_LINK, "watch link down for 25 min", RecoveryAction.RELINK_WATCH)

    @Test
    fun `recoveries are tried, spaced by a doubling backoff, and bounded`() {
        assertEquals(HealStep.Attempt(watchDown, 1), Watchdog.plan(listOf(watchDown), emptyList(), now).single())
        // One try 3 minutes ago: wait for the 5-minute backoff.
        val one = listOf(attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 3))
        assertTrue(Watchdog.plan(listOf(watchDown), one, now).single() is HealStep.Hold)
        assertEquals(HealStep.Attempt(watchDown, 2), Watchdog.plan(listOf(watchDown), listOf(attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 6)), now).single())
        // Two tries, the last 7 minutes ago: the backoff is now 10 minutes.
        val two = listOf(attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 20), attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 7))
        assertTrue(Watchdog.plan(listOf(watchDown), two, now).single() is HealStep.Hold)
        // Three in the hour: no fourth. A watch that will not link is most likely elsewhere —
        // held quietly, not put on SYSTEMS.
        val three = two + attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 40)
        val quiet = Watchdog.plan(listOf(watchDown), three, now).single()
        assertTrue(quiet is HealStep.Hold)
        assertTrue((quiet as HealStep.Hold).why.contains("out of range"))
    }

    @Test
    fun `a recovery that keeps failing is escalated once, then held`() {
        val stuck = Finding(HealthCheck.SYNC, "4 writes queued for 8 h", RecoveryAction.DRAIN_OUTBOX)
        val three = listOf(20L, 35L, 50L).map { attempted(RecoveryAction.DRAIN_OUTBOX, HealthCheck.SYNC, it) }
        assertTrue(Watchdog.plan(listOf(stuck), three, now).single() is HealStep.Escalate)
        val told = three + ev(EventType.RECOVERY_ESCALATED, HealthCheck.SYNC.name, ago(60), mapOf("check" to HealthCheck.SYNC.name, "problem" to "queued"))
        assertTrue(Watchdog.plan(listOf(stuck), told, now).single() is HealStep.Hold)
    }

    @Test
    fun `what only he can fix is escalated at once, and not again for hours`() {
        val blocked = Finding(HealthCheck.NOTIFICATIONS, "notifications are blocked", RecoveryAction.NONE)
        assertTrue(Watchdog.plan(listOf(blocked), emptyList(), now).single() is HealStep.Escalate)
        val told = listOf(ev(EventType.RECOVERY_ESCALATED, HealthCheck.NOTIFICATIONS.name, ago(30), mapOf("check" to "NOTIFICATIONS", "problem" to "blocked")))
        assertTrue(Watchdog.plan(listOf(blocked), told, now).single() is HealStep.Hold)
        assertTrue(Watchdog.plan(listOf(blocked), told.map { it.copy(at = ago(7 * 60)) }, now).single() is HealStep.Escalate)
    }

    @Test
    fun `an attempt is verified by its problem being gone on the next run`() {
        val log = listOf(attempted(RecoveryAction.RELINK_WATCH, HealthCheck.WATCH_LINK, 15), attempted(RecoveryAction.REARM_REMINDERS, HealthCheck.REMINDER_ALARMS, 15))
        val stillDown = listOf(watchDown)
        val verdicts = Watchdog.verify(log, stillDown, now).associateBy { it.action }
        assertEquals(false, verdicts.getValue(RecoveryAction.RELINK_WATCH).fixed)
        assertEquals(true, verdicts.getValue(RecoveryAction.REARM_REMINDERS).fixed)
        // Judged once only.
        val judged = log + ev(EventType.RECOVERY_FAILED, RecoveryAction.RELINK_WATCH.name, ago(1), mapOf("check" to "WATCH_LINK", "attemptAt" to ago(15)))
        assertEquals(listOf(RecoveryAction.REARM_REMINDERS), Watchdog.verify(judged, stillDown, now).map { it.action })
    }

    @Test
    fun `the SYSTEMS card shows what is escalated and still wrong, and clears itself`() {
        val told = ev(EventType.RECOVERY_ESCALATED, HealthCheck.WATCH_LINK.name, ago(30), mapOf("check" to "WATCH_LINK", "problem" to "watch link down for 2 h"))
        assertEquals("watch link down for 2 h", Watchdog.open(listOf(told), now).single().problem)
        // The link came back by itself: cleared.
        assertEquals(listOf(HealthCheck.WATCH_LINK), Watchdog.cleared(listOf(told), emptyList(), now))
        val cleared = ev(EventType.RECOVERY_CLEARED, HealthCheck.WATCH_LINK.name, ago(5), mapOf("check" to "WATCH_LINK"))
        assertTrue(Watchdog.open(listOf(told, cleared), now).isEmpty())
        // Old escalations age out.
        assertTrue(Watchdog.open(listOf(told.copy(at = ago(7 * 60))), now).isEmpty())
    }
}
