package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Payments he makes on a rhythm, learned from the ledger, any payee (Brian, 2026-12-01: "if there's a payment that's
 * usually paid after a certain period of time, i.e. Kenya Power, but not necessarily Kenya Power only … let Skye learn
 * that"). On his M-Pesa: KPLC prepaid on 29 Oct, 6, 10, 17, 26 and 30 Nov — about every 7 days, about KSh 140.
 *
 * A payee is a bill when, over [LOOKBACK_DAYS]:
 * - he paid them on at least [MIN_TIMES] different days (several payments in one day are one);
 * - the days between are steady (their spread under [MAX_GAP_SPREAD] of the usual gap);
 * - the amounts are steady (spread under [MAX_AMOUNT_SPREAD] of the usual amount).
 * A shop he drops into whenever (the snack centre: gaps of 0 to 12 days) or a friend he sends money to at random is not.
 *
 * Pure: the ledger in, the bills out ([RecurringBillsTest]).
 */
data class RecurringBill(
    /** As M-Pesa names them, in Title Case ("Kplc Prepaid"). */
    val payee: String,
    /** The usual amount, rounded to KSh 10. */
    val usualKes: Int,
    /** The usual days between payments. */
    val everyDays: Int,
    val lastPaid: LocalDate,
    val times: Int,
) {
    val nextDue: LocalDate get() = lastPaid.plusDays(everyDays.toLong())
}

object RecurringBills {
    const val LOOKBACK_DAYS = 90L
    const val MIN_TIMES = 4
    const val MAX_GAP_SPREAD = 0.45
    const val MAX_AMOUNT_SPREAD = 0.6

    private val BILL_KINDS = setOf("paybill", "buygoods", "airtime", "send", "withdraw")

    fun learn(rows: List<LedgerRow>, today: LocalDate, zone: ZoneId): List<RecurringBill> {
        fun day(r: LedgerRow): LocalDate = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
        val reversed = Money.reversedCodes(rows)
        val out = rows.filter { it.direction == "out" && it.kind in BILL_KINDS && it.code !in reversed && !day(it).isBefore(today.minusDays(LOOKBACK_DAYS)) && !day(it).isAfter(today) }
        return out.mapNotNull { r -> MoneyPeriods.who(r.counterparty)?.let { it to r } }
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (payee, list) ->
                // One payment a day: the day's total (20 then 75 to the internet provider on one day is one bill).
                val byDay = list.groupBy(::day).mapValues { (_, l) -> l.sumOf { it.amountKes } }.toSortedMap()
                if (byDay.size < MIN_TIMES) return@mapNotNull null
                val days = byDay.keys.toList()
                val gaps = days.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b).toDouble() }
                val gap = median(gaps)
                if (gap < 1.0 || spread(gaps, gap) > MAX_GAP_SPREAD) return@mapNotNull null
                val amounts = byDay.values.toList()
                val amount = median(amounts)
                if (amount <= 0 || spread(amounts, amount) > MAX_AMOUNT_SPREAD) return@mapNotNull null
                RecurringBill(title(payee), ((amount / 10).roundToInt() * 10).coerceAtLeast(10), gap.roundToInt().coerceAtLeast(1), days.last(), days.size)
            }
            // A bill a whole round overdue has stopped (he moved, switched, or it was never a bill).
            .filterNot { it.nextDue.plusDays(it.everyDays.toLong()).isBefore(today) }
            .sortedBy { it.nextDue }
    }

    /**
     * Bills to come before [end]: due by then and not paid since. A bill a whole round overdue has stopped (he moved, he
     * switched provider) and is left out.
     */
    fun due(bills: List<RecurringBill>, today: LocalDate, end: LocalDate): List<RecurringBill> =
        bills.filter { b -> !b.nextDue.isAfter(end) && !b.nextDue.isBefore(today.minusDays(b.everyDays.toLong())) }

    private fun median(v: List<Double>): Double = v.sorted().let { s -> if (s.isEmpty()) 0.0 else if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

    /** Standard deviation over the median: how unsteady the values are. */
    private fun spread(v: List<Double>, mid: Double): Double {
        if (v.size < 2 || mid <= 0) return 0.0
        val mean = v.average()
        return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size) / mid
    }

    private fun title(name: String): String = name.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
}
