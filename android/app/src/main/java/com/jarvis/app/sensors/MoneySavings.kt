package com.jarvis.app.sensors

import android.content.Context
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * What he chose to save from the money that started a period (Brian, 2026-12-01: "it asks for the amount you want to
 * save and even looks for the amount you should save"). Asked once per arrival on HOME; his answer is set aside from that
 * period's safe-to-spend. The suggestion is the 50/30/20 rule's 20 % of what came in (a common personal-finance
 * guideline: half on needs, 30 % on wants, 20 % saved), with 10 % as the gentler choice. Skye never moves the money.
 */
object MoneySavings {
    private const val PREFS = "money_savings"

    /** The suggested share of what came in. */
    const val SUGGESTED = 0.20
    const val GENTLE = 0.10

    fun suggest(cameIn: Int, share: Double = SUGGESTED): Int = ((cameIn * share) / 50.0).roundToInt() * 50

    /** His answer for the period that began on [start]: an amount (0 = "not this time"), or null when not asked yet. */
    fun amount(context: Context, start: LocalDate): Int? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(start.toString(), -1).takeIf { it >= 0 }

    fun answer(context: Context, start: LocalDate, amount: Int?) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (amount == null) e.remove(start.toString()) else e.putInt(start.toString(), amount.coerceAtLeast(0))
        e.apply()
    }
}
