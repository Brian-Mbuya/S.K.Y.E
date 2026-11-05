package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `a link still being dialled is not "never linked" — the watchdog waits for it`() {
        // At app start nothing has been heard yet: without the dial time this was a fault 0.2 s in.
        val starting = facts(linked = false, seenAt = null).copy(watchDialledAt = now - 2_000L)
        assertTrue(Watchdog.examine(starting).isEmpty())
        // A dial that has gone ten minutes without linking is.
        val stuck = facts(linked = false, seenAt = null).copy(watchDialledAt = ago(12))
        assertEquals(listOf(HealthCheck.WATCH_LINK), Watchdog.examine(stuck).map { it.check })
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
    fun `a check that cannot be read is unknown - no finding, and no fix verified by it`() {
        // 2026-10-27: asking the phone threw and the answer defaulted to "fine".
        val blind = facts(upcoming = 3).copy(armedReminders = null, notificationsAllowed = null, locationWanted = true, locationOn = null)
        assertTrue(Watchdog.examine(blind).isEmpty())
        assertEquals(setOf(HealthCheck.REMINDER_ALARMS, HealthCheck.NOTIFICATIONS, HealthCheck.LOCATION), blind.unknown)
        val log = listOf(attempted(RecoveryAction.REARM_REMINDERS, HealthCheck.REMINDER_ALARMS, 15))
        assertTrue("not judged while unknown", Watchdog.verify(log, emptyList(), now, blind.unknown).isEmpty())
        assertEquals(true, Watchdog.verify(log, emptyList(), now).single().fixed)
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

    @Test
    fun `a sense that is on but blind is found, and only when it is on`() {
        val blind = Watchdog.examine(facts().copy(locationWanted = true, locationOn = false, usageWanted = true, usageAccess = false))
        assertEquals(listOf(HealthCheck.LOCATION, HealthCheck.USAGE_ACCESS), blind.map { it.check })
        assertTrue(blind.all { it.action == RecoveryAction.NONE })
        assertTrue("sensors off: nothing to see", Watchdog.examine(facts().copy(locationOn = false, usageAccess = false)).isEmpty())
    }

    @Test
    fun `losing the home screen is said while fresh, then left as his choice`() {
        assertEquals(HealthCheck.HOME, Watchdog.examine(facts().copy(isHome = false, homeSeenAt = ago(20))).single().check)
        assertTrue("a day on, it was his choice", Watchdog.examine(facts().copy(isHome = false, homeSeenAt = ago(25 * 60))).isEmpty())
        assertTrue("never the home screen: nothing lost", Watchdog.examine(facts().copy(isHome = false, homeSeenAt = null)).isEmpty())
    }

    @Test
    fun `a full disk is cleared from Jarvis's own cache first, then escalated`() {
        val full = Watchdog.examine(facts().copy(freeBytes = 90L * 1024 * 1024)).single()
        assertEquals(RecoveryAction.FREE_CACHE, full.action)
        assertTrue(full.problem, full.problem.contains("90 MB free"))
        assertEquals(HealStep.Attempt(full, 1), Watchdog.plan(listOf(full), emptyList(), now).single())
        val tried = listOf(20L, 35L, 50L).map { attempted(RecoveryAction.FREE_CACHE, HealthCheck.STORAGE, it) }
        assertTrue("three tries and still full: his to fix", Watchdog.plan(listOf(full), tried, now).single() is HealStep.Escalate)
        assertTrue(Watchdog.examine(facts().copy(freeBytes = 2L * 1024 * 1024 * 1024)).isEmpty())
    }

    @Test
    fun `a database that refuses writes or reports damage is escalated`() {
        assertTrue(Watchdog.examine(facts().copy(dbWriteFailures = 2, dbCheck = "ok")).isEmpty())
        assertTrue(Watchdog.examine(facts().copy(dbWriteFailures = 3)).single().problem.contains("refused 3 writes"))
        val damaged = Watchdog.examine(facts().copy(dbCheck = "*** in database main *** Page 12: btreeInitPage() returns error code 11")).single()
        assertEquals(HealthCheck.DATABASE, damaged.check)
        assertTrue(damaged.problem.startsWith("the phone's database reports damage"))
    }

    @Test
    fun `health data that stops arriving while the watch is worn is a stalled sync, not a night off`() {
        val today = java.time.LocalDate.of(2027, 1, 15)
        val stalled = facts().copy(newestNight = today.minusDays(4), today = today)
        assertTrue(Watchdog.examine(stalled).single().problem.contains("since Mon 11"))
        assertTrue("two days is a sync that has not run yet", Watchdog.examine(stalled.copy(newestNight = today.minusDays(2))).isEmpty())
        assertTrue("not worn: no nights to sync", Watchdog.examine(stalled.copy(watchLastSeenAt = null)).isEmpty())
    }

    @Test
    fun `an update check that failed is asked again, and a Dell that is behind is not his to fix from the phone`() {
        val failed = Watchdog.examine(facts().copy(updateOutcome = "CHECK_FAILED", updateCheckedAt = facts().nowMs - 30L * 60 * 60_000L)).single()
        assertEquals(HealthCheck.UPDATES, failed.check)
        assertEquals(RecoveryAction.RECHECK_UPDATES, failed.action)
        assertTrue(failed.problem, failed.problem.contains("has not succeeded for 30 h"))
        // A Dell behind is not on NEEDS YOU (2026-11-05): builds go on over adb, so the OTA channel lags by design.
        assertTrue(Watchdog.examine(facts().copy(updateOutcome = "SERVER_BEHIND")).isEmpty())
        assertTrue(Watchdog.examine(facts().copy(updateOutcome = "WRONG_CHANNEL")).isEmpty())
        assertTrue(Watchdog.examine(facts().copy(updateOutcome = "CURRENT")).isEmpty())
        assertTrue("never checked is not a fault", Watchdog.examine(facts().copy(updateOutcome = "NEVER_CHECKED")).isEmpty())
    }

    @Test
    fun `tailscale off on the phone is said within the hour, not after six`() {
        // 2026-10-14: off from 02:48 — the phone on his home Wi-Fi, the Dell reachable only over Tailscale, and
        // nothing reached it or the P4 all day without a word.
        val off = facts(success = ago(14 * 60)).copy(overTailnet = true, internetUp = true, vpnUp = false)
        val found = Watchdog.examine(off).single()
        assertEquals(HealthCheck.TAILSCALE, found.check)
        assertEquals(RecoveryAction.NONE, found.action)
        assertTrue(found.problem, found.problem.startsWith("Tailscale is off on this phone, so the Dell last heard from Skye 14 h"))
        // Only he can switch it on: escalated at once, so it is on HOME.
        assertTrue(Watchdog.plan(listOf(found), emptyList(), now).single() is HealStep.Escalate)
        // Not yet an hour: a blip. No internet at all, a VPN up, or a Dell on the LAN: not this.
        assertTrue(Watchdog.examine(off.copy(lastSyncSuccessAt = ago(30))).isEmpty())
        assertTrue(Watchdog.examine(off.copy(internetUp = false)).isEmpty())
        assertTrue(Watchdog.examine(off.copy(internetUp = null)).isEmpty())
        assertTrue(Watchdog.examine(off.copy(vpnUp = true)).isEmpty())
        assertTrue(Watchdog.examine(off.copy(overTailnet = false)).isEmpty())
    }

    @Test
    fun `a tailscale address is told from a LAN one`() {
        assertTrue(com.jarvis.app.sensors.SelfHealing.tailnet("https://desktop-9629o3k.tail126952.ts.net"))
        assertTrue(com.jarvis.app.sensors.SelfHealing.tailnet("http://100.123.116.10:8000/"))
        assertFalse(com.jarvis.app.sensors.SelfHealing.tailnet("http://192.168.100.23:8000"))
        assertFalse(com.jarvis.app.sensors.SelfHealing.tailnet("http://100.200.1.1:8000"))
        assertFalse(com.jarvis.app.sensors.SelfHealing.tailnet(""))
    }

    /** 2026-10-28, ChatGPT's review: a probe that threw must read as unknown, never as a healthy default. */
    @Test
    fun `a read that failed is unknown, never a healthy value`() {
        // The outbox could not be read: no "queue stuck", and no "queue empty, all fine" either — SYNC is unknown.
        val f = facts(pending = 0, linked = false, lostAt = null, seenAt = null).copy(unreadable = setOf(HealthCheck.SYNC, HealthCheck.WATCH_LINK, HealthCheck.WORKER))
        assertTrue(Watchdog.examine(f).isEmpty())
        assertEquals(setOf(HealthCheck.SYNC, HealthCheck.WATCH_LINK, HealthCheck.WORKER), f.unknown)
        // An unreadable step grant is unknown too.
        assertTrue(HealthCheck.STEPS in facts().copy(stepsAllowed = null).unknown)
    }

    @Test
    fun `a check unknown three runs running is itself a finding`() {
        val twice = facts().copy(unreadable = setOf(HealthCheck.DATABASE), unknownStreak = mapOf(HealthCheck.DATABASE to 1))
        assertTrue(Watchdog.examine(twice).isEmpty())
        val thrice = twice.copy(unknownStreak = mapOf(HealthCheck.DATABASE to 2))
        val found = Watchdog.examine(thrice).single()
        assertEquals(HealthCheck.DATABASE, found.check)
        assertEquals(RecoveryAction.NONE, found.action)
        assertTrue(found.problem.contains("couldn't check"))
        // Read again this run: the old streak says nothing.
        assertTrue(Watchdog.examine(facts().copy(unknownStreak = mapOf(HealthCheck.DATABASE to 5))).isEmpty())
    }

    @Test
    fun `a late worker says why, and battery optimisation is its own item`() {
        val late = facts(lastTick = ago(95)).copy(batteryExempt = false)
        val found = Watchdog.examine(late)
        assertTrue(found[0].problem, found[0].problem.contains("battery optimisation is on"))
        assertEquals(listOf(HealthCheck.WORKER, HealthCheck.BACKGROUND), found.map { it.check })
        // Exempt, yet stopped: the phone's own power manager, said as likely, never claimed.
        val exempt = Watchdog.examine(facts(lastTick = ago(95)).copy(batteryExempt = true)).single()
        assertTrue(exempt.problem.contains("likely cause (unconfirmed)"))
        assertTrue(Watchdog.examine(facts(lastTick = ago(95)).copy(standbyBucket = 45)).single().problem.contains("restricted group"))
        // Not late: battery optimisation alone is not nagged.
        assertTrue(Watchdog.examine(facts().copy(batteryExempt = false)).isEmpty())
    }

    @Test
    fun `an unknown check is not verified fixed by not being found`() {
        val attempt = ev(EventType.RECOVERY_ATTEMPTED, RecoveryAction.DRAIN_OUTBOX.name, ago(30), mapOf("check" to "SYNC"))
        assertTrue(Watchdog.verify(listOf(attempt), emptyList(), now, unknown = setOf(HealthCheck.SYNC)).isEmpty())
        assertEquals(true, Watchdog.verify(listOf(attempt), emptyList(), now).single().fixed)
    }
}
