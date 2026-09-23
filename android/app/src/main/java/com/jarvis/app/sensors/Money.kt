package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.time.ZonedDateTime

/**
 * The position and the pace, from the ledger on the phone (v5, 2026-09-20).
 *
 * Brian's budgets: about KSh 150 a day and KSh 1,000 a week. A large one-off
 * — fees to a paybill, a Sacco withdrawal — is not "spending" in that sense
 * and would make every budget line meaningless the week it lands, so
 * anything over [ONE_OFF_MULTIPLE] × the daily budget is set aside and named
 * rather than counted against the day. Fuliza draws and repayments are not
 * spend either: the payment they cover is reported on its own.
 *
 * Pure Kotlin so the numbers can be pinned on the JVM.
 */
data class Budgets(val dailyKes: Double = 150.0, val weeklyKes: Double = 1000.0)

data class Position(
    val balanceKes: Double?,
    val balanceAt: Long?,
    val fulizaOutstandingKes: Double,
    val fulizaDue: String?,
) {
    val effectiveKes: Double?
        get() = balanceKes?.let { it - fulizaOutstandingKes }
}

data class Pace(
    val spentKes: Double,
    val budgetKes: Double,
    /** How far through the period we are, 0..1. */
    val elapsed: Double,
) {
    val ratio: Double
        get() = if (budgetKes <= 0) 0.0 else spentKes / budgetKes

    /** Spending as if the period were already over, at this rate. */
    val projectedKes: Double
        get() = if (elapsed <= 0.05) spentKes else spentKes / elapsed

    val over: Boolean
        get() = spentKes > budgetKes

    /** Not over yet, but on course to be, with most of the period still ahead. */
    val onCourseToOverstep: Boolean
        get() = !over && elapsed < 0.85 && projectedKes > budgetKes * 1.15 && ratio >= 0.5
}

data class MoneySummary(
    val position: Position,
    val today: Pace,
    val week: Pace,
    /** Large one-offs this week, newest first: (kind, counterparty, amount). */
    val oneOffs: List<Triple<String, String?, Double>>,
    val byKindThisWeek: Map<String, Double>,
    val transactionsKnown: Int,
)

object Money {
    const val ONE_OFF_MULTIPLE = 10.0
    private val NOT_SPEND = setOf("fuliza", "fuliza_repay", "reversal", "deposit", "mshwari")

    fun isSpend(row: LedgerRow): Boolean = row.direction == "out" && row.kind !in NOT_SPEND

    fun position(rows: List<LedgerRow>): Position {
        var balance: Double? = null
        var balanceAt: Long? = null
        var fuliza = 0.0
        var due: String? = null
        for (row in rows.sortedBy { it.at }) {
            row.balanceKes?.let {
                balance = it
                balanceAt = row.at
            }
            row.fulizaOutstandingKes?.let {
                fuliza = it
                due = row.fulizaDue
            }
            if (row.kind == "fuliza" && row.amountKes > 0) {
                balance = 0.0
                balanceAt = row.at
            }
        }
        return Position(balance, balanceAt, fuliza, due)
    }

    /**
     * The week he budgets by starts on Sunday (Brian, 2026-09-23 evening: "a
     * week starts on Sunday, my mistake" — the morning's Monday is corrected).
     * It was a rolling seven days, so on a Wednesday the "week" still held last
     * Thursday's rent-sized paybills and read 338 %.
     */
    fun weekStart(now: ZonedDateTime): ZonedDateTime =
        now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).atStartOfDay(now.zone)

    /**
     * The codes a reversal gave back. Safaricom names the original in the
     * reversal ("Reversal of transaction UIH896NYZX ..."), which the parser
     * keeps as the reversal's counterparty; failing that, the reversal cancels
     * the latest spend of the same amount in the day before it.
     */
    fun reversedCodes(rows: List<LedgerRow>): Set<String> {
        val out = mutableSetOf<String>()
        for (rev in rows.filter { it.kind == "reversal" }) {
            val named = rev.counterparty?.takeIf { c -> rows.any { it.code == c } }
            val match =
                named
                    ?: rows
                        .filter { it.direction == "out" && it.code !in out && it.at <= rev.at && rev.at - it.at <= 24 * 60 * 60_000L && kotlin.math.abs(it.amountKes - rev.amountKes) < 0.01 }
                        .maxByOrNull { it.at }
                        ?.code
            match?.let { out += it }
        }
        return out
    }

    /**
     * One M-Pesa code can arrive in two messages (2026-09-23): Safaricom sends
     * the purchase ("Ksh112.00 paid to …") and the Fuliza notice ("Fuliza
     * M-PESA amount is Ksh82.97 …") under the same code. The ledger kept the
     * first and ignored the second, so when the Fuliza notice won the race
     * the purchase vanished — spending undercounted, every Fuliza day.
     *
     * The merged row is the purchase, carrying the debt the Fuliza notice
     * named. Returns the row to store, or null when nothing changes.
     */
    fun merge(existing: LedgerRow?, incoming: LedgerRow): LedgerRow? {
        if (existing == null) return incoming
        if (existing == incoming) return null
        val existingIsDraw = existing.kind == "fuliza"
        val incomingIsDraw = incoming.kind == "fuliza"
        return when {
            existingIsDraw && !incomingIsDraw && incoming.direction == "out" ->
                incoming.copy(
                    balanceKes = incoming.balanceKes ?: 0.0,
                    fulizaOutstandingKes = incoming.fulizaOutstandingKes ?: existing.fulizaOutstandingKes,
                    fulizaDue = incoming.fulizaDue ?: existing.fulizaDue,
                    feeKes = incoming.feeKes ?: existing.feeKes,
                )
            !existingIsDraw && incomingIsDraw && existing.direction == "out" -> {
                val merged =
                    existing.copy(
                        balanceKes = existing.balanceKes ?: 0.0,
                        fulizaOutstandingKes = existing.fulizaOutstandingKes ?: incoming.fulizaOutstandingKes,
                        fulizaDue = existing.fulizaDue ?: incoming.fulizaDue,
                    )
                merged.takeIf { it != existing }
            }
            else -> null
        }
    }

    fun summary(rows: List<LedgerRow>, now: ZonedDateTime, budgets: Budgets): MoneySummary {
        val dayStart = now.toLocalDate().atStartOfDay(now.zone)
        val weekStart = weekStart(now)
        val oneOffAbove = budgets.dailyKes * ONE_OFF_MULTIPLE
        val reversed = reversedCodes(rows)
        val spend = rows.filter { isSpend(it) && it.code !in reversed }
        val week = spend.filter { it.at >= weekStart.toInstant().toEpochMilli() }
        val oneOffs = week.filter { it.amountKes >= oneOffAbove }.sortedByDescending { it.at }
        val counted = week.filter { it.amountKes < oneOffAbove }
        val todayRows = counted.filter { it.at >= dayStart.toInstant().toEpochMilli() }
        val dayElapsed = (now.toInstant().toEpochMilli() - dayStart.toInstant().toEpochMilli()) / 86_400_000.0
        val weekElapsed = (now.toInstant().toEpochMilli() - weekStart.toInstant().toEpochMilli()) / (7 * 86_400_000.0)
        val byKind = counted.groupBy { it.kind }.mapValues { (_, v) -> v.sumOf { it.amountKes } }
        return MoneySummary(
            position = position(rows),
            today = Pace(todayRows.sumOf { it.amountKes }, budgets.dailyKes, dayElapsed.coerceIn(0.0, 1.0)),
            week = Pace(counted.sumOf { it.amountKes }, budgets.weeklyKes, weekElapsed.coerceIn(0.0, 1.0)),
            oneOffs = oneOffs.map { Triple(it.kind, it.counterparty, it.amountKes) },
            byKindThisWeek = byKind.entries.sortedByDescending { it.value }.associate { it.key to it.value },
            transactionsKnown = rows.size,
        )
    }

    /** A ledger row from a parsed transaction. */
    fun row(transaction: Transaction, fallbackMillis: Long): LedgerRow =
        LedgerRow(
            code = transaction.code,
            at = Mpesa.occurredAt(transaction, fallbackMillis).toEpochMilli(),
            kind = transaction.kind,
            direction = transaction.direction,
            amountKes = transaction.amountKes,
            feeKes = transaction.feeKes,
            balanceKes = transaction.balanceKes,
            fulizaOutstandingKes = transaction.fulizaOutstandingKes,
            fulizaDue = transaction.fulizaDue,
            counterparty = transaction.counterparty,
        )

    fun format(kes: Double): String = "KSh " + "%,.0f".format(kes)
}
