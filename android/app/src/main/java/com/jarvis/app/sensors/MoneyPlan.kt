package com.jarvis.app.sensors

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/**
 * His money plan, chosen by him on MoneySetup (v3 T3, 2026-11-24): how often money comes, how much to spend each period,
 * and a daily target worked out from it unless he sets his own. Skye never changes these by itself; after four full
 * periods it may only suggest. Exact code: every sum here is a pure function with tests ([MoneyPlanTest]).
 */
data class MoneyPlan(
    val period: Period = Period.WEEK,
    val budget: Int = 2600,
    /** His own daily target; null means "worked out from the budget". */
    val dailyOverride: Int? = null,
    /** Money he set aside this period (e.g. 250 for Monday's data): not his to spend. */
    val setAside: Int = 0,
    /** A daily cap he set from the money heads-up (v3 T5); Skye warns when today passes it. Null = no cap. */
    val dailyCap: Int? = null,
    /** He saved the plan at least once (MoneySetup's START TRACKING). */
    val chosen: Boolean = false,
    /**
     * The day a weekly budget lasts until (Brian, 2026-11-24: "budget was 1200 till Saturday"): the period runs from the
     * day after it to it. Null: Monday to Sunday, his week. Never set: Saturday, his word (2026-11-24).
     */
    val endsOn: DayOfWeek? = null,
) {
    enum class Period(val label: String, val unit: String, val days: Int) {
        DAY("Daily", "day", 1),
        WEEK("Weekly", "week", 7),
        FORTNIGHT("Every 2 weeks", "2 weeks", 14),
        MONTH("Monthly", "month", 30),
        /** "It varies" plans by the week. */
        VARIES("It varies", "week", 7),
    }

    /** The daily target: his own, else the budget over the period's days, to the nearest 10. */
    val dailyTarget: Int get() = dailyOverride ?: autoDaily(budget, period)

    companion object {
        fun autoDaily(budget: Int, period: Period): Int = ((budget.toDouble() / period.days) / 10.0).roundToInt() * 10

        /** The three quick picks for a period, as on the board. */
        fun quickPicks(period: Period): List<Int> =
            when (period) {
                Period.DAY -> listOf(300, 400, 500)
                Period.MONTH -> listOf(8000, 10000, 12000)
                Period.FORTNIGHT -> listOf(4000, 5000, 6000)
                else -> listOf(1500, 2600, 3500)
            }

        /** The budget a period starts at when he picks it. */
        fun defaultBudget(period: Period): Int =
            when (period) {
                Period.DAY -> 400
                Period.MONTH -> 10000
                Period.FORTNIGHT -> 5000
                else -> 2600
            }

        /**
         * The period [today] falls in: a day; a week from Monday (his week, Brian 2026-11-24: "my week starts on monday"); two weeks
         * from a Monday counted from 5 Jan 2026; a calendar month.
         */
        fun window(plan: MoneyPlan, today: LocalDate): ClosedRange<LocalDate> {
            val ends = plan.endsOn
            if (ends != null && (plan.period == Period.WEEK || plan.period == Period.VARIES)) {
                val end = today.with(TemporalAdjusters.nextOrSame(ends))
                return end.minusDays(6)..end
            }
            return window(plan.period, today)
        }

        fun daysLeft(plan: MoneyPlan, today: LocalDate): Int = (ChronoUnit.DAYS.between(today, window(plan, today).endInclusive) + 1).toInt().coerceAtLeast(1)

        fun window(period: Period, today: LocalDate): ClosedRange<LocalDate> =
            when (period) {
                Period.DAY -> today..today
                Period.WEEK, Period.VARIES -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).let { it..it.plusDays(6) }
                Period.FORTNIGHT -> {
                    val anchor = LocalDate.of(2026, 1, 5)
                    val start = anchor.plusDays(Math.floorDiv(ChronoUnit.DAYS.between(anchor, today), 14L) * 14)
                    start..start.plusDays(13)
                }
                Period.MONTH -> today.withDayOfMonth(1)..today.withDayOfMonth(today.lengthOfMonth())
            }

        /** Days left in the period, today included (at least 1 while the period runs). */
        fun daysLeft(period: Period, today: LocalDate): Int = (ChronoUnit.DAYS.between(today, window(period, today).endInclusive) + 1).toInt().coerceAtLeast(1)

        /**
         * Safe to spend today = max(0, (budget − spent this period − set aside) ÷ days left including today). Over budget it
         * is 0, never a misleading positive number; [over] says by how much.
         */
        /**
         * Safe to spend: what is left of the period's budget before it is done (Brian, 2026-11-24: "safe spend is what is
         * left to spend before your budget is done"), budget − spent this period − set aside, never below 0.
         */
        fun left(plan: MoneyPlan, spentThisPeriod: Int): Int = (plan.budget - spentThisPeriod - plan.setAside).coerceAtLeast(0)

        /** Today's even share of what is left (the daily cap's ceiling). */
        fun safeToday(plan: MoneyPlan, spentThisPeriod: Int, daysLeft: Int): Int =
            ((plan.budget - spentThisPeriod - plan.setAside).toDouble() / daysLeft.coerceAtLeast(1)).toInt().coerceAtLeast(0)

        fun over(plan: MoneyPlan, spentThisPeriod: Int): Int = (spentThisPeriod + plan.setAside - plan.budget).coerceAtLeast(0)

        private const val PREFS = "money_plan"

        fun load(context: Context): MoneyPlan {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val period = runCatching { Period.valueOf(p.getString("period", Period.WEEK.name)!!) }.getOrDefault(Period.WEEK)
            return MoneyPlan(period, p.getInt("budget", defaultBudget(period)), p.getInt("daily", -1).takeIf { it > 0 }, p.getInt("aside", 0), p.getInt("cap", -1).takeIf { it > 0 }, p.getBoolean("chosen", false), (if (p.contains("ends")) p.getInt("ends", 0) else DayOfWeek.SATURDAY.value).takeIf { it in 1..7 }?.let { DayOfWeek.of(it) })
        }

        fun save(context: Context, plan: MoneyPlan) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("period", plan.period.name).putInt("budget", plan.budget).putInt("daily", plan.dailyOverride ?: -1)
                .putInt("aside", plan.setAside).putInt("cap", plan.dailyCap ?: -1).putBoolean("chosen", plan.chosen).putInt("ends", plan.endsOn?.value ?: 0).apply()
        }
    }
}
