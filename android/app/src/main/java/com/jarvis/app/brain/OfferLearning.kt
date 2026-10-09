package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.pow

/**
 * What his answers to the day's offers teach (dual brain M3, 2026-10-09). Until now a "not now" was a
 * line in a preferences file, gone after three days, and the next week Jarvis offered the gym at 17:00
 * on a Tuesday again. Every take and decline is now an event ([EventType.SUGGESTION_DECIDED]) with the
 * hour band and the kind of day, and this reads them back: a band he keeps declining is avoided — the
 * offer moves to a band he takes, or is not made there — and a band he takes is preferred.
 *
 * Learning is slow on purpose: nothing changes on fewer than [MIN_DECISIONS] answers for that kind
 * and kind of day, and old answers count for less (a half-life of [HALF_LIFE_DAYS]). Pure.
 */
object OfferLearning {
    const val MIN_DECISIONS = 3
    const val HALF_LIFE_DAYS = 14.0
    /** A band declined this often (weighted) is avoided. */
    const val AVOID_AT = 0.7
    /** The weighted answers a band needs before it is avoided (decay lets an old "no" lapse). */
    const val MIN_WEIGHT = 1.5
    /** Bands are three hours: 06–09, 09–12, 12–15, 15–18, 18–21, 21–24. */
    const val BAND_HOURS = 3

    const val TAKEN = "taken"
    const val DECLINED = "declined"

    fun band(hour: Int): Int = hour / BAND_HOURS

    /** Weekend, a day with a class, or a free weekday: he lives them differently. */
    fun dayType(date: LocalDate, slots: List<CachedSlot>): String =
        when {
            date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY -> "weekend"
            slots.any { it.weekday == date.dayOfWeek.value - 1 } -> "classday"
            else -> "free"
        }

    /** The context a decision is logged with. */
    fun logged(kind: String, hour: Int, dayType: String, decision: String, title: String): Map<String, Any?> =
        mapOf("kind" to kind, "hour" to hour, "band" to band(hour), "dayType" to dayType, "decision" to decision, "title" to title)

    /** One band's weighted record. */
    data class Record(val taken: Double, val declined: Double, val n: Int) {
        val declineRate: Double get() = if (taken + declined == 0.0) 0.0 else declined / (taken + declined)
    }

    /** What the answers say, per (offer kind, kind of day, band). */
    class Model(private val records: Map<Triple<String, String, Int>, Record>) {
        private fun total(kind: String, dayType: String) = records.filterKeys { it.first == kind && it.second == dayType }.values.sumOf { it.n }

        /** He keeps declining [kind] at [hour] on days like this: don't offer it there. */
        fun avoid(kind: String, dayType: String, hour: Int): Boolean {
            if (total(kind, dayType) < MIN_DECISIONS) return false
            val r = records[Triple(kind, dayType, band(hour))] ?: return false
            // Old answers fade: three declines two months ago weigh less than one this week.
            return r.n >= 2 && r.taken + r.declined >= MIN_WEIGHT && r.declineRate >= AVOID_AT
        }

        /** The band he takes [kind] in most on days like this, as its first hour; null when the record is thin. */
        fun preferredHour(kind: String, dayType: String): Int? {
            if (total(kind, dayType) < MIN_DECISIONS) return null
            return records.filterKeys { it.first == kind && it.second == dayType }
                .filter { (_, r) -> r.taken >= 0.5 && r.declineRate < 0.5 }
                .maxByOrNull { (_, r) -> r.taken - r.declined }
                ?.key?.third?.let { it * BAND_HOURS }
        }

        fun summary(): String = records.entries.sortedBy { it.key.toString() }.joinToString("; ") { (k, r) -> "${k.first}/${k.second}/${k.third * BAND_HOURS}h: ${"%.1f".format(r.taken)} took, ${"%.1f".format(r.declined)} declined" }

        companion object {
            val EMPTY = Model(emptyMap())
        }
    }

    fun model(rows: List<EventRow>, nowMs: Long): Model {
        val records = HashMap<Triple<String, String, Int>, Record>()
        for (row in rows.filter { it.type == EventType.SUGGESTION_DECIDED }) {
            val kind = EventFields.string(row, "kind") ?: continue
            val dayType = EventFields.string(row, "dayType") ?: continue
            val band = EventFields.long(row, "band")?.toInt() ?: continue
            val decision = EventFields.string(row, "decision") ?: continue
            val ageDays = (nowMs - row.at).coerceAtLeast(0) / 86_400_000.0
            val w = 0.5.pow(ageDays / HALF_LIFE_DAYS)
            val key = Triple(kind, dayType, band)
            val r = records[key] ?: Record(0.0, 0.0, 0)
            records[key] =
                when (decision) {
                    TAKEN -> r.copy(taken = r.taken + w, n = r.n + 1)
                    DECLINED -> r.copy(declined = r.declined + w, n = r.n + 1)
                    else -> r
                }
        }
        return Model(records)
    }

    /** The local hour of [ms]. */
    fun hourOf(ms: Long, zone: ZoneId): Int = Instant.ofEpochMilli(ms).atZone(zone).hour
}
