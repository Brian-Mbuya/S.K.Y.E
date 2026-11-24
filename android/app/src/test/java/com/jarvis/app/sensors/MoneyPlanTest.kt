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

    @Test fun weekStartsSundayAndCountsTodayIn() {
        assertEquals(LocalDate.of(2026, 11, 15)..LocalDate.of(2026, 11, 21), MoneyPlan.window(Period.WEEK, thu))
        assertEquals(3, MoneyPlan.daysLeft(Period.WEEK, thu))
        assertEquals(1, MoneyPlan.daysLeft(Period.DAY, thu))
        assertEquals(12, MoneyPlan.daysLeft(Period.MONTH, thu))
    }

    @Test fun fortnightIsTwoWeeksFromAnchorSunday() {
        val w = MoneyPlan.window(Period.FORTNIGHT, thu)
        assertEquals(14L, java.time.temporal.ChronoUnit.DAYS.between(w.start, w.endInclusive) + 1)
        assertEquals(java.time.DayOfWeek.SUNDAY, w.start.dayOfWeek)
    }

    /** The board: 1,760 of 2,600 spent by Thursday, 3 days left → 280 a day. */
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
