package com.jarvis.app.ui.skye

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * MONEY's numbers, worked out in code from the ledger on the phone (money sums stay exact code). What counts as spending
 * is [Money.isSpend], Brian's rule of 2026-10-29: tills, paybills and airtime always; a send above KSh 100, or a third
 * send to the same person in seven days. A one-off over ten days' budget is set aside, as on every other money line.
 */
data class MoneyView(
    /** What he can spend today and stay on course; null when nothing is known yet. */
    val safeToday: Int?,
    val balance: Int?,
    val fuliza: Int,
    val monthSpent: Int,
    val monthBudget: Int,
    /** Spending each day of this month so far, the 1st first. */
    val daily: List<Int>,
    val dayOfMonth: Int,
    val daysInMonth: Int,
    val comingUp: List<Coming>,
    val groups: List<DayGroup>,
    val known: Boolean,
    val explain: String,
    /** When the balance was last read; "" when it is from the last day. */
    val balanceAsOf: String = "",
) {
    data class Coming(val what: String, val note: String, val amount: String)

    data class DayGroup(val day: String, val net: String, val rows: List<Line>)

    data class Line(val name: String, val meta: String, val amount: String, val incoming: Boolean)

    val monthFraction: Float get() = if (monthBudget <= 0) 0f else (monthSpent.toFloat() / monthBudget).coerceIn(0f, 1f)
    val todayFraction: Float get() = dayOfMonth.toFloat() / daysInMonth

    companion object {
        private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        fun fmt(n: Number): String = "%,d".format(Locale.US, n.toLong())

        fun of(rows: List<LedgerRow>, budgets: Budgets, now: ZonedDateTime, comingExtra: List<Coming> = emptyList()): MoneyView {
            val zone = now.zone
            val today = now.toLocalDate()
            fun dateOf(r: LedgerRow): LocalDate = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
            val reversed = Money.reversedCodes(rows)
            val oneOff = budgets.dailyKes * Money.ONE_OFF_MULTIPLE
            val counted = rows.filter { it.code !in reversed && Money.isSpend(it, rows) && it.amountKes < oneOff }
            val monthStart = today.withDayOfMonth(1)
            val inMonth = counted.filter { !dateOf(it).isBefore(monthStart) }
            val daily = (1..today.dayOfMonth).map { d -> inMonth.filter { dateOf(it).dayOfMonth == d }.sumOf { it.amountKes }.toInt() }
            val monthSpent = daily.sum()
            val days = today.lengthOfMonth()
            val monthBudget = (budgets.dailyKes * days).toInt()
            val position = Money.position(rows)
            val spentToday = daily.lastOrNull() ?: 0
            val effective = position.effectiveKes
            val left = days - today.dayOfMonth + 1
            // Today's budget, less what today already took; never more than what he has, spread over the days left.
            val byBudget = (budgets.dailyKes - spentToday).toInt()
            // A balance from more than a day ago is old news (M-Pesa alerts missed): it no longer drives today.
            val stale = position.balanceAt?.let { now.toInstant().toEpochMilli() - it > 24 * 3_600_000L } ?: false
            val asOf = position.balanceAt?.takeIf { stale }?.let { "as of " + Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) }.orEmpty()
            val byBalance = effective?.takeIf { !stale }?.let { (it / left).toInt() }
            val safe = if (rows.isEmpty()) null else listOfNotNull(byBudget, byBalance).minOrNull()?.coerceAtLeast(0)
            val coming = buildList {
                if (position.fulizaOutstandingKes > 0.5) add(Coming("Fuliza repay", position.fulizaDue?.let { "· due $it" } ?: "· when money comes in", fmt(position.fulizaOutstandingKes.toInt())))
                addAll(comingExtra)
            }
            val recent = rows.filter { !dateOf(it).isBefore(today.minusDays(6)) }.sortedByDescending { it.at }
            val groups =
                recent.groupBy(::dateOf).entries.sortedByDescending { it.key }.map { (d, list) ->
                    val lines =
                        list.map { r ->
                            val inc = r.direction == "in"
                            val kind =
                                when {
                                    r.code in reversed -> "Reversed"
                                    inc -> "Received"
                                    Money.isSpend(r, rows) -> "Spending"
                                    r.kind == "fuliza" || r.kind == "fuliza_repay" -> "Fuliza · not spending"
                                    else -> "Moved money · not spending"
                                }
                            Line(name(r), "$kind · " + Instant.ofEpochMilli(r.at).atZone(zone).format(CLOCK), (if (inc) "+" else "−") + fmt(r.amountKes.toInt()), inc)
                        }
                    val net = list.filter { it.code !in reversed }.sumOf { if (it.direction == "in") it.amountKes else -it.amountKes - (it.feeKes ?: 0.0) }.toInt()
                    DayGroup(if (d == today) "TODAY" else d.format(DAY).uppercase(), (if (net >= 0) "+" else "−") + fmt(kotlin.math.abs(net)), lines)
                }
            val explain =
                buildString {
                    append("Your daily budget is KSh ${fmt(budgets.dailyKes.toInt())}; today has taken ${fmt(spentToday)}. ")
                    if (effective != null) append("What you have after Fuliza (${fmt(effective.toInt())}) spread over the $left days left is ${fmt(effective.toInt() / left)} a day. ")
                    append("Safe to spend is the smaller. Read from M-Pesa alerts on this phone.")
                }
            val said = if (stale) explain + " No M-Pesa alert has been read since the balance was; the next one corrects it." else explain
            return MoneyView(safe, position.balanceKes?.toInt(), position.fulizaOutstandingKes.toInt(), monthSpent, monthBudget, daily, today.dayOfMonth, days, coming, groups, rows.isNotEmpty(), said, asOf)
        }

        /** Who or what, as he would say it: the till's name, the person, "Airtime". */
        private fun name(r: LedgerRow): String {
            val who = r.counterparty?.trim()?.takeIf { it.isNotBlank() }
            return when (r.kind) {
                "airtime" -> "Airtime" + (who?.let { " · $it" } ?: "")
                "fuliza" -> "Fuliza"
                "fuliza_repay" -> "Fuliza repaid"
                "send" -> if (r.direction == "in") "From ${who ?: "someone"}" else "Sent to ${who ?: "someone"}"
                "deposit" -> "Deposit"
                "withdraw" -> "Withdrawn" + (who?.let { " · $it" } ?: "")
                else -> who ?: r.kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
        }
    }
}
