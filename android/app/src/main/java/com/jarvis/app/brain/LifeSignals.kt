package com.jarvis.app.brain

import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime

/**
 * What his body and his money say the day should DO differently (2026-11-15, Brian: "body and money data don't do a
 * thing and the recommendations are hidden"; 2026-11-12: "Money and body must DRIVE actions, not be decoration").
 * Pure: readings in, one [Effects] out, every field with the number behind it in [why]. The planner
 * ([DayOptimizer.Inputs.life]) and the actions ("Cap today", "Bed early") read this one object — no second
 * calculation of what a short night or a thin M-Pesa means. The shape follows the JITAI literature (Nahum-Shani
 * 2016, docs/research): a signal is only worth raising at a decision point, with one concrete act attached.
 */
object LifeSignals {
    /** A night this far under the bar is short ([com.jarvis.app.brain.BodySense.anomalies]' own bar). */
    const val SHORT_UNDER_USUAL_MIN = 120

    /** Under this, the day goes easy: the gym becomes a walk. */
    const val VERY_SHORT_MIN = 4 * 60 + 30

    /** Runway under this many days is thin money (MoneyAlerts.RUNWAY_DAYS). */
    const val LOW_RUNWAY_DAYS = 2.0

    /** "Cap today" never goes under this. */
    const val CAP_FLOOR_KES = 50.0

    data class Effects(
        /** Last night, when read: the minutes, his usual, and whether it was short. */
        val sleptMin: Int? = null,
        val usualSleepMin: Int? = null,
        val shortNight: Boolean = false,
        /** Short enough that the day itself bends: no gym offer, a walk instead. */
        val veryShortNight: Boolean = false,
        /** Tonight's earlier bed after a short night (his target pulled forward), for the planner and "Bed early". */
        val bedTonight: LocalTime? = null,
        /** Money thin: runway under [LOW_RUNWAY_DAYS] days, or the week's budget gone. */
        val lowMoney: Boolean = false,
        /** What "Cap today" would set as today's budget, from what he has, never under [CAP_FLOOR_KES]. */
        val dayCapKes: Double? = null,
        /** He already took today's cap / earlier bed: shown as done, never offered again. */
        val capChosen: Boolean = false,
        val bedChosen: Boolean = false,
        /** Each true field's number, one line each: "slept 3h40, usual 6h50", "KSh 212 left, ~KSh 180/day". */
        val why: List<String> = emptyList(),
    ) {
        val any: Boolean get() = shortNight || lowMoney

        companion object {
            val NONE = Effects()
        }
    }

    /**
     * The one reading. [night] is last night only when it is [today]'s; [statedBed] is his bedtime target (23:00 by
     * default); [capAlready] is a cap he already took today, so the effects don't re-propose it.
     */
    fun of(
        night: SleepNight?,
        usualMin: Int?,
        today: LocalDate,
        summary: MoneySummary?,
        budgets: Budgets,
        statedBed: LocalTime?,
        capAlready: Double? = null,
        bedAlready: LocalTime? = null,
    ): Effects {
        val slept = night?.takeIf { it.date == today }?.minutes
        val usual = usualMin ?: 7 * 60
        val short = slept != null && slept < maxOf(5 * 60, usual - SHORT_UNDER_USUAL_MIN)
        val veryShort = slept != null && slept < VERY_SHORT_MIN
        val bed = (statedBed ?: LocalTime.of(23, 0))
        // The debt pulls the target forward, half of it up to an hour, on the quarter hour, never before 21:30.
        val bedTonight =
            if (bedAlready != null) bedAlready
            else if (!short || slept == null) null
            else {
                val pull = ((usual - slept) / 2).coerceIn(15, 60).let { it - it % 15 }
                maxOf(LocalTime.of(21, 30), bed.minusMinutes(pull.toLong()))
            }

        val runway = summary?.runway?.takeIf { it.samples >= 3 && it.days.isFinite() && it.haveKes > 0 }
        val runwayLow = runway != null && runway.days < LOW_RUNWAY_DAYS
        val weekGone = summary != null && summary.week.budgetKes > 0 && summary.week.spentKes >= summary.week.budgetKes
        val lowMoney = runwayLow || weekGone
        // The cap stretches what he has over three days, never under the floor, never above his own daily budget.
        val cap =
            if (!lowMoney || capAlready != null) null
            else (runway?.haveKes?.let { maxOf(CAP_FLOOR_KES, it / 3.0) } ?: maxOf(CAP_FLOOR_KES, budgets.dailyKes / 2.0))
                .coerceAtMost(budgets.dailyKes)
                .let { it - it % 10 }.coerceAtLeast(CAP_FLOOR_KES)

        val why =
            buildList {
                if (short && slept != null) add("slept ${hm(slept)}, usual ${hm(usual)}")
                if (bedTonight != null) add("tonight's bed pulled to $bedTonight")
                if (runwayLow && runway != null) add("KSh ${kes(runway.haveKes)} left at ~KSh ${kes(runway.perDayKes)} a day (${"%.1f".format(runway.days)} days)")
                if (weekGone && summary != null) add("week's budget gone: KSh ${kes(summary.week.spentKes)} of ${kes(summary.week.budgetKes)}")
                if (cap != null) add("a day capped at KSh ${kes(cap)} stretches it")
            }
        return Effects(slept, usualMin, short, veryShort, bedTonight, lowMoney, cap ?: capAlready, capAlready != null, bedAlready != null, why)
    }

    /**
     * The interventions with what body and money can DO attached (they were "Dismiss" only): a short night gets
     * "Bed early" and tonight's time; a large spend, thin runway or a used-up budget gets "Cap today" and the amount.
     * One already taken says so instead.
     */
    fun attach(interventions: List<Intervention>, e: Effects): List<Intervention> =
        interventions.map { i ->
            when {
                i.id.startsWith("body:sleep-short:") && e.bedTonight != null ->
                    if (e.bedChosen) i.copy(body = i.body + " Bed tonight set for ${e.bedTonight}.", actions = listOf(InterventionAction.DISMISS))
                    else i.copy(body = i.body + " Skye suggests bed at ${e.bedTonight} tonight.", actions = listOf(InterventionAction.EARLY_BED, InterventionAction.DISMISS), level = maxOf(i.level, 2))
                i.type == Intervention.TYPE_BUDGET && i.status in MONEY_ACTS && e.dayCapKes != null ->
                    if (e.capChosen) i.copy(body = i.body + " Today is capped at KSh ${kes(e.dayCapKes)}.", actions = listOf(InterventionAction.DISMISS))
                    else i.copy(body = i.body + " Cap today at KSh ${kes(e.dayCapKes)}?", actions = listOf(InterventionAction.CAP_TODAY, InterventionAction.DISMISS))
                else -> i
            }
        }

    /** The money states worth a cap: a large spend, money running out, the budget used up or over. */
    val MONEY_ACTS = setOf("LARGE", "LOW", "EXHAUSTED", "OVER")

    /** A place whose kind takes money ([World.Kind.spends]): skipped from offers while money is thin. */
    fun spendy(place: String?): Boolean = World.kind(place)?.spends == true

    private fun hm(minutes: Int): String = "${minutes / 60}h%02d".format(minutes % 60)

    private fun kes(x: Double): String = "%,d".format(Math.round(x))
}
