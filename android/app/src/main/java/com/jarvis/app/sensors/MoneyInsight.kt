package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * What MONEY shows beyond the balance (2026-10-28, Brian: "why is the money tab soo bare, where are the spending range,
 * time, hour, tips for better spending"): his own last four weeks from the ledger on the phone, worked out in code. Every
 * tip names its number; one that has no number behind it is not said. Spending is what [Money.isSpend] counts, reversals
 * taken back, large one-offs (fees, rent) left out of the day and the hour as the budget leaves them out.
 */
data class MoneyInsight(
    /** The last seven days, oldest first, today last. */
    val days: List<DaySpend>,
    /** His usual day: the middle half of his spending days over [lookbackDays] ([low]..[high]) and the median. */
    val low: Double,
    val high: Double,
    val median: Double,
    val sampleDays: Int,
    /** When it goes: morning, afternoon, evening, night, each with its share. */
    val bands: List<Band>,
    /** The hour most of it goes in, 0..23; null with too little. */
    val peakHour: Int?,
    /** Where it goes over the four weeks: the biggest few, by who or what (a till, a paybill, a person). */
    val top: List<Pair<String, Double>>,
    val feesKes: Double,
    val tips: List<String>,
) {
    data class DaySpend(val label: String, val kes: Double, val today: Boolean)

    data class Band(val name: String, val hours: String, val kes: Double, val share: Double)
}

object MoneyInsights {
    const val LOOKBACK_DAYS = 28L
    private const val SMALL_KES = 100.0

    private val BANDS = listOf(Triple("Morning", 5, 12), Triple("Afternoon", 12, 17), Triple("Evening", 17, 21), Triple("Night", 21, 29))

    fun of(rows: List<LedgerRow>, now: ZonedDateTime, budgets: Budgets): MoneyInsight? {
        val zone = now.zone
        val today = now.toLocalDate()
        val from = today.minusDays(LOOKBACK_DAYS - 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val reversed = Money.reversedCodes(rows)
        val oneOff = budgets.dailyKes * Money.ONE_OFF_MULTIPLE
        val recent = rows.filter { it.at >= from }
        val spend = recent.filter { Money.isSpend(it, rows) && it.code !in reversed && it.amountKes < oneOff }
        if (spend.isEmpty()) return null
        fun dateOf(r: LedgerRow): LocalDate = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
        fun hourOf(r: LedgerRow): Int = Instant.ofEpochMilli(r.at).atZone(zone).hour

        val byDay = spend.groupBy(::dateOf).mapValues { (_, v) -> v.sumOf { it.amountKes } }
        val days =
            (6 downTo 0).map { back ->
                val d = today.minusDays(back.toLong())
                MoneyInsight.DaySpend(d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), byDay[d] ?: 0.0, d == today)
            }
        // A day the ledger holds a message is a day he spent what it says; a gap in the SMS history is not a zero day.
        val heard = recent.map(::dateOf).toSet().filter { it != today }
        val perDay = heard.map { byDay[it] ?: 0.0 }.sorted()
        fun q(p: Double): Double = if (perDay.isEmpty()) 0.0 else perDay[((perDay.size - 1) * p).toInt()]

        val total = spend.sumOf { it.amountKes }
        val bands =
            BANDS.map { (name, a, b) ->
                val kes = spend.filter { r -> val h = hourOf(r).let { if (it < 5) it + 24 else it }; h in a until b }.sumOf { it.amountKes }
                MoneyInsight.Band(name, "%02d–%02d".format(a % 24, b % 24), kes, if (total > 0) kes / total else 0.0)
            }
        val byHour = spend.groupBy(::hourOf).mapValues { (_, v) -> v.sumOf { it.amountKes } }
        val peakHour = byHour.maxByOrNull { it.value }?.key?.takeIf { spend.size >= 5 }
        val top =
            spend.groupBy { r -> r.counterparty?.trim()?.takeIf { it.isNotEmpty() }?.let(::shortName) ?: kindName(r.kind) }
                .mapValues { (_, v) -> v.sumOf { it.amountKes } }
                .entries.sortedByDescending { it.value }.take(3).map { it.key to it.value }
        val fees = recent.filter { it.direction == "out" && it.code !in reversed }.sumOf { it.feeKes ?: 0.0 }

        val tips = mutableListOf<String>()
        val peak = bands.maxByOrNull { it.share }
        if (peak != null && peak.share >= 0.45 && spend.size >= 8) {
            tips += "${(peak.share * 100).toInt()}% of your spending is in the ${peak.name.lowercase()} (${peak.hours})" +
                (peakHour?.let { ", most around %02d:00".format(it) } ?: "") + ". Decide that part of the day's money before it starts."
        }
        val small = spend.filter { it.amountKes < SMALL_KES }
        if (small.size >= 10 && small.sumOf { it.amountKes } >= total * 0.25) {
            tips += "${small.size} small buys under KSh 100 came to KSh ${kes(small.sumOf { it.amountKes })} in 4 weeks, ${(small.sumOf { it.amountKes } / total * 100).toInt()}% of it."
        }
        if (fees >= 50) {
            tips += "M-Pesa fees cost you KSh ${kes(fees)} in 4 weeks. Paying at a till (Buy Goods) costs you nothing."
        }
        val fuliza = recent.filter { it.kind == "fuliza" && it.amountKes > 0 }
        if (fuliza.size >= 2) {
            tips += "You used Fuliza ${fuliza.size} times in 4 weeks (KSh ${kes(fuliza.sumOf { it.amountKes })}). It charges a fee every day until it's repaid, so clear it first."
        }
        val todayKes = byDay[today] ?: 0.0
        if (perDay.size >= 7 && todayKes > q(0.75) && todayKes > 0) {
            tips += "Today's KSh ${kes(todayKes)} is above your usual day (KSh ${kes(q(0.25))}–${kes(q(0.75))})."
        }
        top.firstOrNull()?.takeIf { (_, v) -> total > 0 && v / total >= 0.3 && spend.size >= 8 }?.let { (who, v) ->
            tips += "${(v / total * 100).toInt()}% of the 4 weeks went to $who (KSh ${kes(v)})."
        }

        return MoneyInsight(days, q(0.25), q(0.75), q(0.5), perDay.size, bands, peakHour, top, fees, tips)
    }

    fun kes(x: Double): String = "%,d".format(Math.round(x))

    private fun shortName(raw: String): String = raw.split(Regex("""\s+""")).take(3).joinToString(" ").lowercase(Locale.ROOT).split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    private fun kindName(kind: String): String =
        when (kind) {
            "send" -> "Sending money"
            "buygoods" -> "Tills"
            "paybill" -> "Paybills"
            "airtime" -> "Airtime"
            "withdraw" -> "Withdrawals"
            else -> "Other"
        }
}
