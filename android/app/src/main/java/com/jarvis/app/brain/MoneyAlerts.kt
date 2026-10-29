package com.jarvis.app.brain

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * The two money warnings the pace bands did not give (2026-10-19, Brian's pack, brief 01 E: "no timely, meaningful
 * high-spend warning"): one large spend, said as soon as its M-Pesa message is read, and money about to run out at his
 * own pace. The daily and weekly pace stay [InterventionEngine.forBudget]'s. Each says why with the ledger's own
 * numbers, and each fires once: a spend by its transaction code, the runway once a day. No model does any of the sums.
 *
 * "Large" is his, not a constant: at least his daily budget (which he sets), and, once 10 days of spending are known,
 * at least [OUTLIER] times his usual single spend. Fuliza, its repayments, deposits and reversals are never spends
 * ([Money.isSpend]); a reversed payment is not counted.
 */
object MoneyAlerts {
    const val OUTLIER = 4.0

    /** How recent a spend must be to be news. */
    const val FRESH_MS = 3 * 60 * 60_000L

    /** Runway that ends within this many days is a warning. */
    const val RUNWAY_DAYS = 2.0

    fun bigSpend(ledger: List<LedgerRow>, now: ZonedDateTime, budgets: Budgets, today: MoneySummary?): Intervention? {
        val nowMs = now.toInstant().toEpochMilli()
        val reversed = Money.reversedCodes(ledger)
        val spends = ledger.filter { Money.isSpend(it, ledger) && it.code !in reversed }
        val usual = spends.filter { it.at < nowMs - FRESH_MS && it.at >= nowMs - 30L * 86_400_000L }.map { it.amountKes }.sorted()
        val usualOne = usual.takeIf { it.size >= 10 }?.let { it[it.size / 2] }
        val bar = maxOf(budgets.dailyKes, (usualOne ?: 0.0) * OUTLIER)
        val big = spends.filter { it.at in (nowMs - FRESH_MS)..nowMs && it.amountKes >= bar }.maxByOrNull { it.at } ?: return null
        val at = Instant.ofEpochMilli(big.at).atZone(now.zone)
        val why =
            buildList {
                add("${Money.format(big.amountKes)} ${kindWord(big.kind)} at %02d:%02d".format(at.hour, at.minute))
                usualOne?.let { add("your usual single spend is ${Money.format(it)}") }
                add("your daily budget is ${Money.format(budgets.dailyKes)}")
                today?.today?.let { add("today so far ${Money.format(it.spentKes)}") }
            }
        return Intervention(
            id = "spend:${big.code}",
            type = Intervention.TYPE_BUDGET,
            eventId = "spend:${big.code}",
            status = "LARGE",
            level = 2,
            urgency = Urgency.HIGH,
            title = "A large spend: ${Money.format(big.amountKes)}",
            body = why.joinToString(" · ") + ".",
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = emptyList(),
            outcome = null,
            why = listOf("one M-Pesa spend at or over your daily budget" + (usualOne?.let { " and ${OUTLIER.toInt()}× your usual" } ?: "")),
        )
    }

    fun lowRunway(summary: MoneySummary?, now: ZonedDateTime): Intervention? {
        val r = summary?.runway?.takeIf { it.samples >= 3 && it.days.isFinite() && it.haveKes > 0 && it.days < RUNWAY_DAYS } ?: return null
        val today = now.toLocalDate()
        val until = r.until(today)
        val day = if (until == today) "today" else until.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return Intervention(
            id = "runway:$today",
            type = Intervention.TYPE_BUDGET,
            eventId = "runway",
            status = "LOW",
            level = 2,
            urgency = Urgency.HIGH,
            title = "Money runs out $day at this pace",
            body = "${Money.format(r.haveKes)} left after Fuliza · you usually spend ${Money.format(r.perDayKes)} a day (median of ${r.samples} days).",
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = emptyList(),
            outcome = null,
            why = listOf("what you have, at your own usual day's spending, lasts under ${RUNWAY_DAYS.toInt()} days"),
        )
    }

    private fun kindWord(kind: String): String =
        when (kind) {
            "buygoods" -> "at a shop"
            "paybill" -> "on a bill"
            "send" -> "sent"
            "withdraw" -> "withdrawn"
            "airtime" -> "on airtime"
            else -> kind.replace('_', ' ')
        }
}
