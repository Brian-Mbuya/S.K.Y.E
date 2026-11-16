package com.jarvis.app.brain

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * What he chose to do about his body or his money, kept for the day it is for (2026-11-15): "Cap today" makes today's
 * budget the cap [LifeSignals] worked out, so the pace bands, the runway and Home all go by it; "Bed early" pulls
 * tonight's bedtime (and with it wind-down and the planner's evening) to the time [LifeSignals] gave. A small file, not
 * Room: the date and the value, nothing else. Yesterday's choice is never read today.
 */
object LifeActions {
    private const val PREFS = "life_actions"

    fun capFor(context: Context, day: LocalDate): Double? =
        prefs(context).getString("cap", null)?.split('=')?.takeIf { it.size == 2 && it[0] == day.toString() }?.get(1)?.toDoubleOrNull()

    fun bedFor(context: Context, day: LocalDate): LocalTime? =
        prefs(context).getString("bed", null)?.split('=')?.takeIf { it.size == 2 && it[0] == day.toString() }?.get(1)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

    fun setCap(context: Context, day: LocalDate, kes: Double) = prefs(context).edit().putString("cap", "$day=$kes").apply()

    fun setBed(context: Context, day: LocalDate, at: LocalTime) = prefs(context).edit().putString("bed", "$day=$at").apply()

    /** Today's budgets with his cap in place: the cap only ever lowers the day. */
    fun capped(budgets: com.jarvis.app.sensors.Budgets, cap: Double?): com.jarvis.app.sensors.Budgets =
        if (cap == null || cap >= budgets.dailyKes) budgets else budgets.copy(dailyKes = cap)

    /** Tonight's bed with his choice in place: only ever earlier, and a pull past midnight is no pull. */
    fun earlier(bed: LocalTime?, chosen: LocalTime?): LocalTime? =
        when {
            chosen == null -> bed
            bed == null -> chosen
            // A bed after midnight (00:30) is later than any evening choice.
            bed < LocalTime.NOON -> chosen
            else -> minOf(bed, chosen)
        }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
