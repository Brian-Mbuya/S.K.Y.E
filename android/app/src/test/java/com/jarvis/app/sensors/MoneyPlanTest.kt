package com.jarvis.app.sensors

import com.jarvis.app.sensors.MoneyPlan.Period
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/** v3 T3: the money plan's sums, every period, mid-period, over budget, the last day. */
class MoneyPlanTest {
    private val thu = LocalDate.of(2026, 11, 19)

    @Test fun dailyTargetPerPeriod() {
        assertEquals(370, MoneyPlan(Period.WEEK, 2600).dailyTarget)
        assertEquals(400, MoneyPlan(Period.DAY, 400).dailyTarget)
        assertEquals(360, MoneyPlan(Period.FORTNIGHT, 5000).dailyTarget)
        assertEquals(330, MoneyPlan(Period.MONTH, 10000).dailyTarget)
        assertEquals(370, MoneyPlan(Period.VARIES, 2600).dailyTarget)
        assertEquals(250, MoneyPlan(Period.WEEK, 2600, dailyOverride = 250).dailyTarget)
    }

    @Test fun weekStartsMondayAndCountsTodayIn() {
        assertEquals(LocalDate.of(2026, 11, 16)..LocalDate.of(2026, 11, 22), MoneyPlan.window(Period.WEEK, thu))
        assertEquals(4, MoneyPlan.daysLeft(Period.WEEK, thu))
        assertEquals(1, MoneyPlan.daysLeft(Period.DAY, thu))
        assertEquals(12, MoneyPlan.daysLeft(Period.MONTH, thu))
    }

    @Test fun fortnightIsTwoWeeksFromAnchorMonday() {
        val w = MoneyPlan.window(Period.FORTNIGHT, thu)
        assertEquals(14L, java.time.temporal.ChronoUnit.DAYS.between(w.start, w.endInclusive) + 1)
        assertEquals(java.time.DayOfWeek.MONDAY, w.start.dayOfWeek)
    }

    /** The board: 1,760 of 2,600 spent by Thursday, 3 days left → 280 a day. */
    /** Brian, 2026-11-24: safe to spend is what is left of the budget; 1,200 with 170 spent is 1,030. */
    @Test fun safeIsWhatIsLeft() {
        assertEquals(1030, MoneyPlan.left(MoneyPlan(Period.WEEK, 1200), 170))
        assertEquals(780, MoneyPlan.left(MoneyPlan(Period.WEEK, 1200, setAside = 250), 170))
        assertEquals(0, MoneyPlan.left(MoneyPlan(Period.WEEK, 1200), 1500))
    }

    /** "1200 till Saturday": on Tue 24 Nov the period is Sun 22 – Sat 28, five days left with today. */
    @Test fun aWeekCanEndOnSaturday() {
        val plan = MoneyPlan(Period.WEEK, 1200, endsOn = java.time.DayOfWeek.SATURDAY)
        val tue = LocalDate.of(2026, 11, 24)
        assertEquals(LocalDate.of(2026, 11, 22)..LocalDate.of(2026, 11, 28), MoneyPlan.window(plan, tue))
        assertEquals(5, MoneyPlan.daysLeft(plan, tue))
    }

    @Test fun safeMidPeriod() = assertEquals(280, MoneyPlan.safeToday(MoneyPlan(Period.WEEK, 2600), 1760, 3))

    @Test fun setAsideIsNotSpendable() = assertEquals(196, MoneyPlan.safeToday(MoneyPlan(Period.WEEK, 2600, setAside = 250), 1760, 3))

    @Test fun overBudgetIsZeroAndSaysHowMuch() {
        val plan = MoneyPlan(Period.WEEK, 2600)
        assertEquals(0, MoneyPlan.safeToday(plan, 2900, 2))
        assertEquals(300, MoneyPlan.over(plan, 2900))
    }

    @Test fun zeroDaysLeftNeverDividesByZero() = assertEquals(840, MoneyPlan.safeToday(MoneyPlan(Period.WEEK, 2600), 1760, 0))

    @Test fun quickPicksFollowThePeriod() {
        assertEquals(listOf(1500, 2600, 3500), MoneyPlan.quickPicks(Period.WEEK))
        assertEquals(listOf(8000, 10000, 12000), MoneyPlan.quickPicks(Period.MONTH))
    }
}
