package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Money run from what he should save, not from a budget he types (Brian, 2026-12-01: "rebuild it with the amount i should
 * save based on my finances … it should learn between normal daily spend average, if there's a big spend adjust
 * accordingly that day to something feasible and if not tell me to maybe prepare to be broke").
 *
 * From his own M-Pesa, every number exact code:
 * - his usual day: the median of what each day with an M-Pesa message cost over [LOOKBACK_DAYS] (a quiet day counts);
 * - what came in and when the next money is due ([MoneyPeriods], learned from his pay-ins);
 * - what to save: what came in less his usual days until the next money, at most half of it — or his own choice;
 * - today's money: (balance at the start of today − what is still to save) spread over the days until the next money;
 *   a big day lowers every day after it, because tomorrow starts from a smaller balance;
 * - broke: when the balance does not last, at his usual day, until the next money: said early, with the day.
 */
object MoneyCoach {
    const val LOOKBACK_DAYS = 28L
    const val MIN_DAYS = 7
    const val SAVE_CAP = 0.5

    enum class Status { OK, TIGHT, BROKE }

    data class Read(
        /** His usual day's spending; null on fewer than [MIN_DAYS] days of M-Pesa. */
        val usualDaily: Int?,
        val spentToday: Int,
        /** What he has after Fuliza now. */
        val balance: Int?,
        /** What came in at the start of this period (0 when not learned). */
        val cameIn: Int,
        /** When the next money is expected; null when it is not learned. */
        val nextMoney: LocalDate?,
        /** Days from today until the next money, today counted. */
        val daysLeft: Int,
        /** What to save this period, and whether it is his own figure. */
        val saveTarget: Int,
        /** What can still be put aside now without cutting his usual days (0 when nothing can). */
        val canSave: Int = 0,
        val saveIsHis: Boolean,
        val savedSoFar: Int,
        /** Today's money, all of it; and what is left of it now. */
        val todayAllowance: Int,
        val todayLeft: Int,
        /** From tomorrow, a day. */
        val perDayAfter: Int,
        /** Today cost at least twice a usual day. */
        val bigDay: Boolean,
        /** The day the balance runs out at his usual pace; null when it lasts. */
        val runsOut: LocalDate?,
        val status: Status,
    )

    private fun round50(v: Double): Int = ((v / 50.0).roundToInt() * 50).coerceAtLeast(0)

    /** His usual day: the median over the days the ledger heard from, before [today]. */
    fun usualDaily(rows: List<LedgerRow>, today: LocalDate, zone: ZoneId): Int? {
        fun day(r: LedgerRow) = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
        val from = today.minusDays(LOOKBACK_DAYS)
        val days = rows.map(::day).filter { !it.isBefore(from) && it.isBefore(today) }.toSet()
        if (days.size < MIN_DAYS) return null
        val reversed = Money.reversedCodes(rows)
        val byDay = rows.filter { Money.isSpend(it, rows) && it.code !in reversed }.groupBy(::day)
        val per = days.map { d -> byDay[d].orEmpty().sumOf { it.amountKes } }.sorted()
        val mid = if (per.size % 2 == 1) per[per.size / 2] else (per[per.size / 2 - 1] + per[per.size / 2]) / 2
        return mid.roundToInt().takeIf { it > 0 }
    }

    fun read(rows: List<LedgerRow>, period: MoneyPeriod, today: LocalDate, zone: ZoneId, hisSaving: Int? = null): Read {
        fun day(r: LedgerRow) = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
        val reversed = Money.reversedCodes(rows)
        val usual = usualDaily(rows, today, zone)
        val spentToday = rows.filter { Money.isSpend(it, rows) && it.code !in reversed && day(it) == today }.sumOf { it.amountKes }.roundToInt()
        val balance = Money.position(rows).effectiveKes?.roundToInt()
        val nextMoney = if (period.learned) period.end.plusDays(1).let { if (period.late) today.plusDays(1) else it } else period.end.plusDays(1)
        val daysLeft = ChronoUnit.DAYS.between(today, nextMoney).toInt().coerceAtLeast(1)
        val cameIn = if (period.learned) period.cameIn else 0
        // What to save: what came in, less his usual days until the next money, at most half of it.
        val suggested = if (cameIn > 0 && usual != null) round50(minOf((cameIn - usual.toDouble() * period.days), cameIn * SAVE_CAP)) else 0
        val target = hisSaving ?: suggested
        val savedSoFar = rows.filter { it.kind == "mshwari" && it.direction == "out" && !day(it).isBefore(period.start) }.sumOf { it.amountKes }.roundToInt()
        // What is still to save, but never more than the balance can spare after his usual days: a saving he cannot make
        // is not taken out of today.
        val keep = (target - savedSoFar).coerceAtLeast(0).let { k -> if (usual != null && balance != null) minOf(k, (balance + spentToday - usual * daysLeft).coerceAtLeast(0)) else k }
        val startOfToday = (balance ?: 0) + spentToday
        val allowance = (((startOfToday - keep).coerceAtLeast(0)).toDouble() / daysLeft).roundToInt()
        val after = if (daysLeft <= 1) 0 else ((((balance ?: 0) - keep).coerceAtLeast(0)).toDouble() / (daysLeft - 1)).roundToInt()
        val big = usual != null && spentToday >= 2 * usual && spentToday >= usual + 300
        // Runs out: the balance at his usual day, today counted, against the days until the next money.
        val lasts = if (usual != null && usual > 0 && balance != null) floor(balance.toDouble() / usual).toInt() else null
        val runsOut = lasts?.takeIf { it + 1 < daysLeft }?.let { today.plusDays(it.toLong()) }
        val status =
            when {
                balance != null && balance <= 0 -> Status.BROKE
                runsOut != null -> Status.BROKE
                usual != null && after in 1 until (usual * 8 / 10) -> Status.TIGHT
                else -> Status.OK
            }
        return Read(usual, spentToday, balance, cameIn, nextMoney.takeIf { period.learned }, daysLeft, target, keep, hisSaving != null, savedSoFar, allowance, (allowance - spentToday), after, big, runsOut, status)
    }
}
