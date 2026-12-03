package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * His money period, learned from when his money comes in (Brian, 2026-12-01: "Skye should learn by himself where money
 * comes in"). A fixed Monday or Sunday week never matched him: his money arrives from one person on no fixed day
 * (27 Oct, 31 Oct, 9-11 Nov, 14-16 Nov, 28-30 Nov). So the period starts the day that money came in and runs for his
 * usual gap between arrivals; the budget he set is spread over that many days.
 *
 * - Money in = a receive or a deposit, never a loan, a reversal or savings coming back.
 * - His main source = whoever sent him the most over [LOOKBACK_DAYS]. Only their sends of at least [threshold] count
 *   as a pay-in; a friend paying back KSh 50 starts nothing.
 * - Pay-ins within [MERGE_DAYS] of the first are one arrival, dated at the first.
 * - With fewer than [MIN_ARRIVALS] arrivals there is nothing to learn from yet: his plan's own window stands.
 * - When the next arrival is overdue the period runs on day by day ([late]) until money comes in.
 *
 * Pure: the ledger in, the period out, so the page, HOME and the alerts all count the same days ([MoneyPeriodTest]).
 */
data class MoneyPeriod(
    val start: LocalDate,
    /** The last day, inclusive; today when the next money is late. */
    val end: LocalDate,
    /** His budget for these days. */
    val budget: Int,
    /** Learned from his pay-ins, not his plan's fixed window. */
    val learned: Boolean,
    /** Who his money comes from, as M-Pesa names them ("John Kamau"), when learned. */
    val source: String? = null,
    /** His usual days between arrivals, when learned. */
    val gapDays: Int = 0,
    /** The next arrival is overdue. */
    val late: Boolean = false,
    /** Arrivals it learned from. */
    val arrivals: Int = 0,
    /** What came in at the start of this period. */
    val cameIn: Int = 0,
) {
    val days: Int get() = (ChronoUnit.DAYS.between(start, end) + 1).toInt()

    fun daysLeft(today: LocalDate): Int = (ChronoUnit.DAYS.between(today, end) + 1).toInt().coerceAtLeast(1)

    fun contains(day: LocalDate): Boolean = !day.isBefore(start) && !day.isAfter(end)

    /** One sentence on where these days come from, for "How does Skye know?". */
    fun why(): String =
        if (!learned) "Your plan's week, until Skye has seen money come in a few times."
        else buildString {
            append("Money came in ${start.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${start.dayOfMonth}")
            source?.let { append(" from $it") }
            if (cameIn > 0) append(" (KSh ${"%,d".format(cameIn)})")
            append(". It usually comes every $gapDays days, so this money is spread over $days days")
            if (late) append("; the next is late, so the period runs on until it lands")
            append(".")
        }
}

object MoneyPeriods {
    const val LOOKBACK_DAYS = 90L
    const val MERGE_DAYS = 2L
    const val MIN_ARRIVALS = 3
    const val MIN_GAP = 3
    const val MAX_GAP = 31

    private val IN_KINDS = setOf("receive", "deposit")

    /** A pay-in is at least half his weekly budget, and never under KSh 500. */
    fun threshold(plan: MoneyPlan): Double = maxOf(500.0, plan.budget * 7.0 / plan.period.days / 2.0)

    /** "JOHN KAMAU 0700***000" and "JOHN KAMAU 0700**" are one person. */
    fun who(counterparty: String?): String? =
        counterparty?.uppercase()?.split(Regex("\\s+"))?.filter { w -> w.isNotBlank() && w.none { it.isDigit() || it == '*' } }
            ?.take(3)?.joinToString(" ")?.takeIf { it.isNotBlank() }

    private fun title(name: String): String = name.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    fun of(plan: MoneyPlan, rows: List<LedgerRow>, today: LocalDate, zone: ZoneId): MoneyPeriod {
        val fallback = MoneyPlan.window(plan, today).let { MoneyPeriod(it.start, it.endInclusive, plan.budget, learned = false) }
        if (plan.period == MoneyPlan.Period.DAY) return fallback
        fun day(r: LedgerRow): LocalDate = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
        val reversed = Money.reversedCodes(rows)
        val incoming = rows.filter { it.direction == "in" && it.kind in IN_KINDS && it.code !in reversed && !day(it).isAfter(today) && !day(it).isBefore(today.minusDays(LOOKBACK_DAYS)) }
        val bySender = incoming.mapNotNull { r -> who(r.counterparty)?.let { it to r } }.groupBy({ it.first }, { it.second })
        val (main, theirs) = bySender.maxByOrNull { (_, list) -> list.sumOf { it.amountKes } } ?: return fallback
        val payIns = theirs.filter { it.amountKes >= threshold(plan) }.sortedBy { it.at }
        // Arrivals: (first day, total that came in).
        val arrivals = mutableListOf<Pair<LocalDate, Double>>()
        for (r in payIns) {
            val d = day(r)
            val last = arrivals.lastOrNull()
            if (last != null && ChronoUnit.DAYS.between(last.first, d) <= MERGE_DAYS) arrivals[arrivals.lastIndex] = last.first to last.second + r.amountKes
            else arrivals += d to r.amountKes
        }
        if (arrivals.size < MIN_ARRIVALS) return fallback
        val gaps = arrivals.zipWithNext { a, b -> ChronoUnit.DAYS.between(a.first, b.first).toInt() }.takeLast(6).sorted()
        val median = if (gaps.size % 2 == 1) gaps[gaps.size / 2].toDouble() else (gaps[gaps.size / 2 - 1] + gaps[gaps.size / 2]) / 2.0
        val gap = median.roundToInt().coerceIn(MIN_GAP, MAX_GAP)
        val (start, cameIn) = arrivals.last()
        val due = start.plusDays(gap.toLong() - 1)
        val late = due.isBefore(today)
        val end = if (late) today else due
        val budget = ((plan.budget.toDouble() * gap / plan.period.days) / 10.0).roundToInt() * 10
        return MoneyPeriod(start, end, budget, learned = true, source = title(main), gapDays = gap, late = late, arrivals = arrivals.size, cameIn = cameIn.toInt())
    }
}
