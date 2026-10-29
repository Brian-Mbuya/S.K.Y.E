package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.SleepNight
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One number per day about him, from the log. [binary] features are 0/1 and
 * [low] names what happened ("you started the gym"); a measured one names its
 * low and high end ("a shorter night" / "a longer night"). A [sameDay] measure
 * is told "on days with …": a night comes before the day it ends on, a spend
 * does not.
 */
data class DailyFeature(
    val name: String,
    val values: Map<LocalDate, Double>,
    val low: String,
    val high: String,
    val binary: Boolean = false,
    val sameDay: Boolean = false,
)

/** Two daily features that move together, on enough days to say so — never a cause. */
data class Association(val a: String, val b: String, val rho: Double, val days: Int, val statement: String)

/**
 * Relationship learning without an ML framework (2026-09-24, §22): which of
 * his days' numbers move together — a short night and a skipped gym, a late
 * wake and a late departure — by Spearman's rank correlation over at least
 * [MIN_DAYS] days both were measured, kept only when it is strong ([MIN_RHO])
 * and unlikely to be noise (|t| ≥ [MIN_T], roughly p < 0.05). Every statement
 * says it is an association; none claims a cause, and nothing medical is
 * inferred from a sleep length.
 *
 * Pure: the same days give the same associations.
 */
object Associations {
    const val MIN_DAYS = 14
    const val MIN_RHO = 0.4
    const val MIN_T = 2.1

    // --- the daily features ------------------------------------------------------------------

    /** Minutes slept, by the morning it ended (the watch's nights). */
    fun sleep(nights: List<SleepNight>): DailyFeature = DailyFeature("sleep", nights.associate { it.date to it.minutes.toDouble() }, "a shorter night", "a longer night")

    /** Minute of the day he woke, by date (the watch's nights). */
    fun wake(nights: List<SleepNight>): DailyFeature = DailyFeature("wake", nights.associate { it.date to (it.wake.toSecondOfDay() / 60).toDouble() }, "an earlier wake", "a later wake")

    /** Whether the planned gym session was started (1) or missed (0), by date. */
    fun gym(states: List<EventRow>): DailyFeature {
        val byDate =
            states.filter { it.refId?.startsWith("routine:gym:") == true && (it.outcome == "in_progress" || it.outcome == "missed") }
                .groupBy { it.refId!!.removePrefix("routine:gym:") }
                .mapNotNull { (d, rows) -> runCatching { LocalDate.parse(d) }.getOrNull()?.let { it to if (rows.any { r -> r.outcome == "in_progress" }) 1.0 else 0.0 } }
                .toMap()
        return DailyFeature("gym", byDate, "you started the gym", "you started the gym", binary = true)
    }

    /** Whether he ran late to any class that day (1) or not (0), on days with a decided class. */
    fun lateness(classStates: List<EventRow>, zone: ZoneId): DailyFeature {
        val byDate =
            classStates.filter { it.type == EventType.CLASS_STATE && it.refId?.startsWith("class:") == true }
                .groupBy { it.refId!!.split(':').getOrNull(2)?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() } ?: Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
                .filterValues { rows -> rows.any { it.outcome in setOf("in_class", "completed", "missed") } }
                .mapValues { (_, rows) -> if (rows.any { EventFields.string(it, "state") == ClassState.RUNNING_LATE.name }) 1.0 else 0.0 }
        return DailyFeature("late", byDate, "you ran late to class", "you ran late to class", binary = true)
    }

    /** How many minutes before the day's first class he set off. */
    fun departureLead(departures: List<Departure>): DailyFeature =
        DailyFeature(
            "lead",
            departures.groupBy { it.start.toLocalDate() }.mapValues { (_, d) -> d.minByOrNull { it.start }!!.leadMinutes.toDouble() },
            "less time to spare leaving for class",
            "more time to spare leaving for class",
            sameDay = true,
        )

    /**
     * What he spent over M-Pesa that day, in KES, as his budget counts it:
     * reversals given back, rent-sized one-offs (≥ [oneOffAbove]) left out.
     * Only days the ledger holds a message for are measured — a gap in the SMS
     * history is not a day he spent nothing — and today waits until it is over.
     */
    fun spend(ledger: List<LedgerRow>, zone: ZoneId, today: LocalDate, oneOffAbove: Double? = null): DailyFeature {
        fun day(row: LedgerRow) = Instant.ofEpochMilli(row.at).atZone(zone).toLocalDate()
        val reversed = Money.reversedCodes(ledger)
        val spent =
            ledger.filter { Money.isSpend(it, ledger) && it.code !in reversed && (oneOffAbove == null || it.amountKes < oneOffAbove) }
                .groupBy { day(it) }
                .mapValues { (_, rows) -> rows.sumOf { it.amountKes } }
        val measured = ledger.map { day(it) }.filter { it.isBefore(today) }.toSortedSet()
        return DailyFeature("spend", measured.associateWith { spent[it] ?: 0.0 }, "a lighter spend", "a bigger spend", sameDay = true)
    }

    /**
     * Every daily feature the phone measures, in one list — the settings sheet
     * and the Dell's snapshot read the same relationships. [states] is the event
     * log (class and routine states); spend only when M-Pesa reading is on.
     */
    fun features(
        nights: List<SleepNight>,
        states: List<EventRow>,
        departures: List<Departure>,
        zone: ZoneId,
        today: LocalDate,
        ledger: List<LedgerRow> = emptyList(),
        oneOffAbove: Double? = null,
    ): List<DailyFeature> =
        listOf(sleep(nights), wake(nights), gym(states), lateness(states, zone), departureLead(departures)) +
            listOfNotNull(if (ledger.isNotEmpty()) spend(ledger, zone, today, oneOffAbove) else null)

    // --- the statistics --------------------------------------------------------------------------

    /** Ranks from 1, ties sharing their average rank. */
    fun ranks(v: List<Double>): List<Double> {
        val order = v.indices.sortedBy { v[it] }
        val out = DoubleArray(v.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && v[order[j + 1]] == v[order[i]]) j++
            val avg = (i + j) / 2.0 + 1.0
            for (k in i..j) out[order[k]] = avg
            i = j + 1
        }
        return out.toList()
    }

    /** Spearman's rank correlation: Pearson's over the ranks. 0 when either side does not vary. */
    fun spearman(x: List<Double>, y: List<Double>): Double {
        require(x.size == y.size)
        if (x.size < 3) return 0.0
        val rx = ranks(x)
        val ry = ranks(y)
        val mx = rx.average()
        val my = ry.average()
        var num = 0.0
        var dx = 0.0
        var dy = 0.0
        for (i in rx.indices) {
            num += (rx[i] - mx) * (ry[i] - my)
            dx += (rx[i] - mx) * (rx[i] - mx)
            dy += (ry[i] - my) * (ry[i] - my)
        }
        if (dx == 0.0 || dy == 0.0) return 0.0
        return num / sqrt(dx * dy)
    }

    /** The t statistic of a correlation over n pairs. */
    fun t(rho: Double, n: Int): Double = if (abs(rho) >= 1.0) Double.POSITIVE_INFINITY else rho * sqrt((n - 2) / (1 - rho * rho))

    /** Every pair of features that moves together strongly, on enough shared days. */
    fun find(features: List<DailyFeature>): List<Association> {
        val out = mutableListOf<Association>()
        for (i in features.indices) for (j in i + 1 until features.size) {
            val a = features[i]
            val b = features[j]
            val days = a.values.keys.intersect(b.values.keys).sorted()
            if (days.size < MIN_DAYS) continue
            val x = days.map { a.values.getValue(it) }
            val y = days.map { b.values.getValue(it) }
            val rho = spearman(x, y)
            if (abs(rho) < MIN_RHO || abs(t(rho, days.size)) < MIN_T) continue
            out += Association(a.name, b.name, rho, days.size, describe(a, b, days, rho))
        }
        return out.sortedByDescending { abs(it.rho) }
    }

    /**
     * Plain words, with the numbers behind them. A yes/no feature is told as two
     * rates, split at the other's median; two measures as "one tends to come with
     * the other". Always ends by saying what it is: an association.
     */
    fun describe(a: DailyFeature, b: DailyFeature, days: List<LocalDate>, rho: Double): String {
        val tail = " (${days.size} days, ρ ${"%.2f".format(rho)}) — an association, not a cause."
        val (flag, measure) =
            when {
                b.binary && !a.binary -> b to a
                a.binary && !b.binary -> a to b
                else -> null to null
            }
        if (flag != null && measure != null) {
            val sorted = days.map { measure.values.getValue(it) }.sorted()
            val median = sorted[sorted.size / 2]
            val low = days.filter { measure.values.getValue(it) < median }
            val high = days.filter { measure.values.getValue(it) >= median }
            fun rate(ds: List<LocalDate>) = "${ds.count { flag.values.getValue(it) >= 0.5 }} of ${ds.size} times"
            fun on(x: String) = if (measure.sameDay) "on days with $x" else "after $x"
            return "${on(measure.low).replaceFirstChar { it.uppercase() }}, ${flag.low} ${rate(low)}; ${on(measure.high)}, ${rate(high)}$tail"
        }
        if (a.binary && b.binary) {
            return "${a.low.replaceFirstChar { it.uppercase() }} and ${b.low} tend to go ${if (rho > 0) "together" else "apart"}$tail"
        }
        val other = if (rho > 0) b.high else b.low
        val same = if (a.sameDay && b.sameDay) " on the same day" else ""
        return "${a.high.replaceFirstChar { it.uppercase() }} tends to come with $other$same$tail"
    }
}
