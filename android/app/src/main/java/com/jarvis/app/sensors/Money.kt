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
    /** How long what he has lasts at his own pace — a forecast; null on too few days. */
    val runway: Runway? = null,
)

/**
 * What he has after Fuliza, at his usual day's spending (2026-09-25): a
 * forecast from his own ledger, never a budget he was given. [perDayKes] is the
 * median of what the budget counts on each of the last [Money.RUNWAY_LOOKBACK_DAYS]
 * days the ledger holds a message ([samples] of them) — a gap in the SMS
 * history is not a day he spent nothing.
 */
data class Runway(val perDayKes: Double, val haveKes: Double, val samples: Int) {
    /** Days it lasts at that pace. */
    val days: Double
        get() = if (perDayKes <= 0) Double.POSITIVE_INFINITY else haveKes / perDayKes

    /** The day it runs out, counting today as the first. */
    fun until(today: java.time.LocalDate): java.time.LocalDate = today.plusDays(kotlin.math.floor(days).toLong())
}

object Money {
    const val ONE_OFF_MULTIPLE = 10.0
    private val NOT_SPEND = setOf("fuliza", "fuliza_repay", "reversal", "deposit", "mshwari")

    /**
     * Spending (2026-10-29, Brian: "till and pay bill do count as spending, even to people but if it's exceeded a certain
     * amount … like if it's frequently or a large amount is sent maybe above 100ksh"): a till, a paybill, airtime and the
     * rest always; money sent to a person only above [SEND_COUNTS_ABOVE] KSh, or when he sends to them often
     * ([SEND_OFTEN] times in seven days, read from [rows]). Small one-off sends are passing money, not spending.
     */
    fun isSpend(row: LedgerRow, rows: List<LedgerRow> = emptyList()): Boolean {
        if (row.direction != "out" || row.kind in NOT_SPEND) return false
        // Every payment eats the budget, small sends to people too (Brian, 2026-11-24: "everything even small payments
        // eat up the budget"; replaces "only sends above KSh 100, or a third to the same person in a week").
        return true
    }

    const val SEND_COUNTS_ABOVE = 100.0
    const val SEND_OFTEN = 3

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
            val stated = row.fulizaOutstandingKes
            if (stated != null) {
                fuliza = stated
                due = row.fulizaDue
            } else if (row.kind == "fuliza_repay" && fuliza > 0) {
                // A partial repayment's message does not restate what is owed: take off what was paid.
                fuliza = maxOf(0.0, fuliza - row.amountKes)
                if (fuliza < 0.01) {
                    fuliza = 0.0
                    due = null
                }
            }
            if (row.kind == "fuliza" && row.amountKes > 0) {
                balance = 0.0
                balanceAt = row.at
            }
        }
        return Position(balance, balanceAt, fuliza, due)
    }

    /**
     * The fallback week, Monday first (Brian, 2026-11-24: "my week starts on monday"), used only until his money
     * period is learned from his pay-ins ([MoneyPeriods]). It was a rolling seven days once, so on a Wednesday the
     * "week" still held last Thursday's rent-sized paybills and read 338 %.
     */
    fun weekStart(now: ZonedDateTime): ZonedDateTime =
        now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(now.zone)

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

    /**
     * [period] is his money period ([MoneyPeriods]): when given, "week" is that period, from the day his money came in,
     * with its budget, so the alerts count the same days as the Money page and HOME (2026-12-01; they had counted a
     * Monday week while the page counted from Sunday).
     */
    fun summary(rows: List<LedgerRow>, now: ZonedDateTime, budgets: Budgets, period: MoneyPeriod? = null): MoneySummary {
        val dayStart = now.toLocalDate().atStartOfDay(now.zone)
        val weekStart = period?.start?.atStartOfDay(now.zone) ?: weekStart(now)
        val periodMs = (period?.days ?: 7) * 86_400_000.0
        val oneOffAbove = budgets.dailyKes * ONE_OFF_MULTIPLE
        val reversed = reversedCodes(rows)
        val spend = rows.filter { isSpend(it, rows) && it.code !in reversed }
        val week = spend.filter { it.at >= weekStart.toInstant().toEpochMilli() }
        val oneOffs = week.filter { it.amountKes >= oneOffAbove }.sortedByDescending { it.at }
        val counted = week.filter { it.amountKes < oneOffAbove }
        val todayRows = counted.filter { it.at >= dayStart.toInstant().toEpochMilli() }
        val dayElapsed = (now.toInstant().toEpochMilli() - dayStart.toInstant().toEpochMilli()) / 86_400_000.0
        val weekElapsed = (now.toInstant().toEpochMilli() - weekStart.toInstant().toEpochMilli()) / periodMs
        val byKind = counted.groupBy { it.kind }.mapValues { (_, v) -> v.sumOf { it.amountKes } }
        val position = position(rows)
        return MoneySummary(
            position = position,
            today = Pace(todayRows.sumOf { it.amountKes }, budgets.dailyKes, dayElapsed.coerceIn(0.0, 1.0)),
            week = Pace(counted.sumOf { it.amountKes }, period?.budget?.toDouble() ?: budgets.weeklyKes, weekElapsed.coerceIn(0.0, 1.0)),
            oneOffs = oneOffs.map { Triple(it.kind, it.counterparty, it.amountKes) },
            byKindThisWeek = byKind.entries.sortedByDescending { it.value }.associate { it.key to it.value },
            transactionsKnown = rows.size,
            runway = runway(rows, now, budgets, position),
        )
    }

    /** Days looked back on for his usual day's spending. */
    const val RUNWAY_LOOKBACK_DAYS = 14L

    /** Days with an M-Pesa message needed before the runway is said. */
    const val RUNWAY_MIN_DAYS = 7

    /**
     * How long what he has after Fuliza lasts at his usual day's spending, from
     * the whole days before today the ledger holds a message. Null when he has
     * nothing left (the balance floor says that), on fewer than [RUNWAY_MIN_DAYS]
     * days, or when his usual day costs nothing.
     */
    fun runway(rows: List<LedgerRow>, now: ZonedDateTime, budgets: Budgets, position: Position = position(rows)): Runway? {
        val have = position.effectiveKes?.takeIf { it > 0 } ?: return null
        val today = now.toLocalDate()
        val from = today.minusDays(RUNWAY_LOOKBACK_DAYS)
        fun day(row: LedgerRow) = java.time.Instant.ofEpochMilli(row.at).atZone(now.zone).toLocalDate()
        val days = rows.map { day(it) }.filter { !it.isBefore(from) && it.isBefore(today) }.toSet()
        if (days.size < RUNWAY_MIN_DAYS) return null
        val reversed = reversedCodes(rows)
        val oneOffAbove = budgets.dailyKes * ONE_OFF_MULTIPLE
        val counted = rows.filter { isSpend(it, rows) && it.code !in reversed && it.amountKes < oneOffAbove }.groupBy { day(it) }
        val perDay = days.map { d -> counted[d].orEmpty().sumOf { it.amountKes } }.sorted()
        val median = if (perDay.size % 2 == 1) perDay[perDay.size / 2] else (perDay[perDay.size / 2 - 1] + perDay[perDay.size / 2]) / 2
        if (median <= 0) return null
        return Runway(median, have, days.size)
    }

    /**
     * "At your usual KSh 180 a day, KSh 1,240 lasts to about Wednesday (12 days of M-Pesa)."
     * Past a fortnight it says only that it lasts the fortnight.
     */
    fun runwayLine(r: Runway, today: java.time.LocalDate): String {
        val until = r.until(today)
        val day =
            when {
                r.days < 1 -> "today"
                until == today.plusDays(1) -> "tomorrow"
                r.days < 7 -> until.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                else -> "${until.dayOfMonth} ${until.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
            }
        val lasts = if (r.days >= 14) "lasts more than two weeks" else "lasts to about $day"
        return "At your usual ${format(r.perDayKes)} a day, ${format(r.haveKes)} $lasts (${r.samples} days of M-Pesa)."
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
