package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.MoneyPlan.Period
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** His money period is learned from when his money comes in (Brian, 2026-12-01), on his real October-November pay-ins. */
class MoneyPeriodTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private var n = 0

    private fun row(at: String, amount: Double, who: String, direction: String = "in", kind: String = "receive") =
        LedgerRow("T${n++}", LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli(), kind, direction, amount, null, null, null, null, who)

    /** His real incoming money, 27 Oct to 30 Nov (amounts and days as M-Pesa had them; names as M-Pesa writes them). */
    private val his =
        listOf(
            row("2026-10-27T16:43", 1000.0, "JOHN KAMAU 0700***000"),
            row("2026-10-28T16:59", 200.0, "ESTHER MULAYA 0721***111"),
            row("2026-10-29T14:28", 50.0, "JOHN OKOTH 0795***682"),
            row("2026-10-31T18:38", 3000.0, "JOHN KAMAU 0700**"),
            row("2026-11-01T00:19", 185.0, "ERIC WAIRIMU 0796***52"),
            row("2026-11-09T11:31", 500.0, "Edwin Kawa 0717***866"),
            row("2026-11-09T11:46", 1200.0, "JOHN KAMAU 0700***000"),
            row("2026-11-11T15:22", 5000.0, "JOHN KAMAU 0700***000"),
            row("2026-11-14T07:38", 800.0, "ESTHER MULAYA 0721***111"),
            row("2026-11-14T11:52", 1000.0, "JOHN KAMAU 0700***000"),
            row("2026-11-16T18:25", 2000.0, "JOHN KAMAU 0700***000"),
            row("2026-11-26T20:46", 150.0, "ESTHER MULAYA"),
            row("2026-11-28T16:02", 1000.0, "JOHN KAMAU 0700***000"),
            row("2026-11-29T09:23", 1500.0, "JOHN KAMAU 0700***000"),
            row("2026-11-30T12:57", 4000.0, "JOHN KAMAU 0700***000"),
        )

    private val plan = MoneyPlan(Period.WEEK, 1200, chosen = true)

    @Test fun learnsHisSourceAndGap() {
        val p = MoneyPeriods.of(plan, his, LocalDate.of(2026, 12, 1), zone)
        assertTrue(p.learned)
        assertEquals("John Kamau", p.source)
        // Arrivals: 27 Oct, 31 Oct, 9-11 Nov, 14-16 Nov, 28-30 Nov; gaps 4, 9, 5, 14 → median 7.
        assertEquals(5, p.arrivals)
        assertEquals(7, p.gapDays)
        assertEquals(LocalDate.of(2026, 11, 28), p.start)
        assertEquals(LocalDate.of(2026, 12, 4), p.end)
        assertEquals(1200, p.budget)
        assertEquals(6500, p.cameIn)
        assertEquals(4, p.daysLeft(LocalDate.of(2026, 12, 1)))
    }

    @Test fun lateMoneyRunsThePeriodOn() {
        val p = MoneyPeriods.of(plan, his, LocalDate.of(2026, 12, 9), zone)
        assertTrue(p.late)
        assertEquals(LocalDate.of(2026, 12, 9), p.end)
        assertEquals(1, p.daysLeft(LocalDate.of(2026, 12, 9)))
    }

    @Test fun aFriendPayingBackStartsNothing() {
        val p = MoneyPeriods.of(plan, his + row("2026-12-01T10:00", 300.0, "JOHN KAMAU 0700***000"), LocalDate.of(2026, 12, 1), zone)
        assertEquals(LocalDate.of(2026, 11, 28), p.start)
        val q = MoneyPeriods.of(plan, his + row("2026-12-01T10:00", 300.0, "ESTHER MULAYA"), LocalDate.of(2026, 12, 1), zone)
        assertEquals(LocalDate.of(2026, 11, 28), q.start)
    }

    @Test fun aNewArrivalStartsANewPeriod() {
        val p = MoneyPeriods.of(plan, his + row("2026-12-05T09:00", 2000.0, "JOHN KAMAU 0700***000"), LocalDate.of(2026, 12, 5), zone)
        assertEquals(LocalDate.of(2026, 12, 5), p.start)
    }

    @Test fun tooLittleHistoryKeepsHisPlan() {
        val p = MoneyPeriods.of(plan, his.take(4), LocalDate.of(2026, 11, 3), zone)
        assertFalse(p.learned)
        assertEquals(MoneyPlan.window(plan, LocalDate.of(2026, 11, 3)).start, p.start)
    }

    @Test fun loansAndOutgoingNeverCount() {
        val noise = his.filter { it.counterparty?.startsWith("JOHN") != true } + row("2026-11-20T10:00", 2000.0, "Fuliza", kind = "fuliza") + row("2026-11-21T10:00", 3000.0, "JOHN KAMAU", direction = "out", kind = "send")
        assertFalse(MoneyPeriods.of(plan, noise, LocalDate.of(2026, 12, 1), zone).learned)
    }

    @Test fun budgetFollowsTheGap() {
        val monthly = MoneyPlan(Period.MONTH, 9000, chosen = true)
        val p = MoneyPeriods.of(monthly, his, LocalDate.of(2026, 12, 1), zone)
        // A monthly plan's pay-in bar is higher (KSh 1,050): 31 Oct, 9-11 Nov, 16 Nov, 29-30 Nov → gaps 9, 7, 13 → 9 days.
        assertEquals(9, p.gapDays)
        assertEquals(2700, p.budget)
    }

    @Test fun pageAndAlertsCountTheSameDays() {
        val today = LocalDate.of(2026, 12, 1)
        val spends =
            his + listOf(
                row("2026-11-27T12:00", 400.0, "SHOP", direction = "out", kind = "buygoods"),
                row("2026-11-28T18:00", 300.0, "SHOP", direction = "out", kind = "buygoods"),
                row("2026-11-30T18:00", 500.0, "SHOP", direction = "out", kind = "buygoods"),
            )
        val view = com.jarvis.app.ui.skye.MoneyView.of(spends, Budgets(170.0, 1200.0), today.atTime(12, 0).atZone(zone), plan = plan)
        val period = MoneyPeriods.of(plan, spends, today, zone)
        val summary = Money.summary(spends, today.atTime(12, 0).atZone(zone), Budgets(170.0, 1200.0), period)
        assertEquals(800, view.monthSpent)
        assertEquals(800.0, summary.week.spentKes, 0.01)
        assertEquals(view.monthBudget.toDouble(), summary.week.budgetKes, 0.01)
    }
}
