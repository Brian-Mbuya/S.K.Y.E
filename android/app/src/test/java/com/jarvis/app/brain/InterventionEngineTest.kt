package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One state, one text: the screen and the notification read the same
 * intervention, it escalates, it nags, and it stops (acceptance 5, 8, 11–13).
 */
class InterventionEngineTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 21, h, m, 0, 0, nairobi)

    private val monday = listOf(CachedSlot("s", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"))

    private fun event(now: ZonedDateTime, place: String?, responses: Map<String, String> = emptyMap()) =
        ScheduleEngine.current(monday, now, place, now.toInstant().toEpochMilli(), emptyList(), responses, departurePlaceOf = { "HOME" })!!

    private fun ledger(vararg rows: Pair<ZonedDateTime, Double>): List<LedgerRow> =
        rows.mapIndexed { i, (at, amount) -> LedgerRow("T$i", at.toInstant().toEpochMilli(), "buygoods", "out", amount, null, null, null, null, null) }

    @Test
    fun `the class intervention escalates through the levels with one text each`() {
        val prepare = InterventionEngine.forClass(event(at(12, 10), "HOME"), "HOME", at(12, 10))!!
        assertEquals(1, prepare.level)
        assertEquals("Get ready for COSC 434", prepare.title)
        // Pressing, like "leave now": an ordinary line waited whenever he was on the phone (2026-09-25).
        assertEquals(Urgency.HIGH, prepare.urgency)
        assertEquals("Leave by 12:25 — 25 min from home, SRP R403 at 13:00.", prepare.body)
        assertEquals(listOf(InterventionAction.GOING, InterventionAction.SKIP), prepare.actions)

        val leave = InterventionEngine.forClass(event(at(12, 30), "HOME"), "HOME", at(12, 30))!!
        assertEquals(2, leave.level)
        assertEquals("Time to leave", leave.title)
        assertEquals(Urgency.HIGH, leave.urgency)

        val late = InterventionEngine.forClass(event(at(12, 45), "HOME"), "HOME", at(12, 45))!!
        assertEquals(3, late.level)
        assertEquals("Running late", late.title)
        assertEquals("COSC 434 at 13:00, SRP R403 — still at home, 25 min from home.", late.body)
        assertEquals(Urgency.URGENT, late.urgency)

        assertNull(InterventionEngine.forClass(event(at(9, 0), "HOME"), "HOME", at(9, 0)))
    }

    @Test
    fun `arriving resolves it and in class is an outcome`() {
        val arrived = InterventionEngine.forClass(event(at(12, 40), "LECTURE_HALL"), "LECTURE_HALL", at(12, 40))!!
        assertEquals("At destination", arrived.title)
        assertFalse(arrived.speaks)
        // Campus is on the way to the room, not the room — quiet, but not "arrived".
        val onCampus = InterventionEngine.forClass(event(at(12, 40), "CAMPUS"), "CAMPUS", at(12, 40))!!
        assertEquals("On the way", onCampus.title)
        assertFalse(onCampus.speaks)
        val inClass = InterventionEngine.forClass(event(at(14, 0), "CAMPUS"), "CAMPUS", at(14, 0))!!
        assertTrue(inClass.resolved)
        val missed = InterventionEngine.forClass(event(at(13, 30), "HOME"), "HOME", at(13, 30))!!
        assertEquals("missed", missed.outcome)
    }

    @Test
    fun `reconcile says it once per level, nags after ten minutes unanswered, and stops when answered`() {
        val now = at(12, 30)
        val leave = InterventionEngine.forClass(event(now, "HOME"), "HOME", now)!!
        val first = InterventionEngine.reconcile(leave, null, now)
        assertTrue(first.notify)
        assertEquals(2, first.row.level)

        // Same state two minutes later: nothing new to say.
        val quiet = InterventionEngine.reconcile(leave, first.row, now.plusMinutes(2))
        assertFalse(quiet.notify)
        assertEquals(first.row.updatedAt, quiet.row.updatedAt)

        // Ten minutes on, still LEAVE_NOW and no answer: the nag, level 4.
        val nag = InterventionEngine.reconcile(leave, first.row, now.plusMinutes(10))
        assertTrue(nag.notify)
        assertEquals(4, nag.row.level)

        // He said "I'm going": the state is TRAVELLING, nothing speaks, the notification goes.
        val going = InterventionEngine.forClass(event(now.plusMinutes(3), "HOME", mapOf(leave.id to "going")), "HOME", now.plusMinutes(3))!!
        val answered = InterventionEngine.reconcile(going, nag.row.copy(response = "going", respondedAt = now.plusMinutes(3).toInstant().toEpochMilli()), now.plusMinutes(3))
        assertFalse(answered.notify)
        assertTrue(answered.cancel)
    }

    @Test
    fun `budget bands at eighty and a hundred per cent, and over by an amount`() {
        val evening = at(20, 0)
        fun pace(spent: Double) = Money.summary(ledger(evening.minusHours(2) to spent), evening, Budgets()).today
        assertEquals(InterventionEngine.BudgetBand.NONE, InterventionEngine.band(pace(60.0)))
        assertEquals(InterventionEngine.BudgetBand.APPROACHING, InterventionEngine.band(pace(120.0)))
        assertEquals(InterventionEngine.BudgetBand.EXHAUSTED, InterventionEngine.band(pace(150.0)))
        assertEquals(InterventionEngine.BudgetBand.OVER, InterventionEngine.band(pace(180.0)))

        assertEquals("Approaching today's limit — KSh 30 left.", InterventionEngine.budgetLine("day", pace(120.0)))
        assertEquals("Today's normal budget is used up.", InterventionEngine.budgetLine("day", pace(150.0)))
        assertEquals("Over today's normal budget by KSh 30.", InterventionEngine.budgetLine("day", pace(180.0)))

        val warn = InterventionEngine.forBudget("day", pace(120.0), "2026-09-21")!!
        assertEquals("Approaching today's budget", warn.title)
        assertEquals("KSh 120 of KSh 150 · 80% used · KSh 30 left.", warn.body)
        assertEquals(1, warn.level)
        val over = InterventionEngine.forBudget("day", pace(180.0), "2026-09-21")!!
        assertEquals("Over today's budget by KSh 30", over.title)
        assertEquals(3, over.level)
        assertNull(InterventionEngine.forBudget("day", pace(60.0), "2026-09-21"))
    }

    @Test
    fun `spending on course to overstep is said early, before the eighty per cent line`() {
        // 100 of 150 by 10:00 — 42 % of the day gone, on course for 240.
        val ten = at(10, 0)
        val pace = Money.summary(ledger(ten.minusHours(1) to 60.0, ten.minusMinutes(20) to 40.0), ten, Budgets()).today
        assertEquals(InterventionEngine.BudgetBand.ON_COURSE, InterventionEngine.band(pace))
        assertEquals("At this rate: KSh 240 by the end of today.", InterventionEngine.budgetLine("day", pace))
        val early = InterventionEngine.forBudget("day", pace, "2026-09-21")!!
        assertEquals("On course to overspend today", early.title)
        assertTrue(early.body, early.body.endsWith("at this rate KSh 240."))
    }

    @Test
    fun `a budget band is said when it rises and not again while it holds`() {
        val evening = at(20, 0)
        val pace = Money.summary(ledger(evening.minusHours(2) to 120.0), evening, Budgets()).today
        val warn = InterventionEngine.forBudget("day", pace, "2026-09-21")!!
        val first = InterventionEngine.reconcile(warn, null, evening)
        assertTrue(first.notify)
        // The budget nag does not repeat: level 1 stays quiet while the band holds.
        assertFalse(InterventionEngine.reconcile(warn, first.row, evening.plusMinutes(30)).notify)
        val over = InterventionEngine.forBudget("day", Money.summary(ledger(evening.minusHours(2) to 180.0), evening, Budgets()).today, "2026-09-21")!!
        assertTrue(InterventionEngine.reconcile(over, first.row, evening.plusMinutes(31)).notify)
    }
}
