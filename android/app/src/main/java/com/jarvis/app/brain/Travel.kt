package com.jarvis.app.brain

import com.jarvis.app.data.local.TravelRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** How long a trip takes and how Jarvis knows: his own trips, or a default until there are enough. */
data class TravelEstimate(val minutes: Int, val samples: Int, val basis: String) {
    val learned: Boolean
        get() = samples > 0
}

/**
 * Travel time between named places (§10), from the phone's own place log.
 *
 * The estimate is a median, not a mean — one day the matatu took an hour
 * must not move every morning after it — over the trips that look most
 * like this one: the same day of the week and the same hour first, then the
 * same pair at any time, then a default per pair. Recent trips count
 * double, so a term with a new route settles in a fortnight.
 *
 * Pure Kotlin so every rule can be pinned on the JVM.
 */
object TravelTimeEstimator {
    /** Chuka: the hostel is on campus; home and town are a walk or a matatu away. */
    private val DEFAULT_MINUTES =
        mapOf(
            "HOME" to "CAMPUS" to 25, "CAMPUS" to "HOME" to 25,
            "HOSTEL" to "CAMPUS" to 10, "CAMPUS" to "HOSTEL" to 10,
            "TOWN" to "CAMPUS" to 20, "CAMPUS" to "TOWN" to 20,
            "GYM" to "CAMPUS" to 15, "CAMPUS" to "GYM" to 15,
            "HOME" to "GYM" to 20, "GYM" to "HOME" to 20,
        )
    const val FALLBACK_MINUTES = 20
    const val MIN_SAMPLES_FOR_SLOT = 3
    const val MIN_SAMPLES_FOR_PAIR = 2
    private const val RECENT_DAYS = 21L

    /** The trip to expect from [from] to [to] at [at], given his history between them. */
    fun estimate(history: List<TravelRow>, from: String, to: String, at: ZonedDateTime): TravelEstimate {
        val pair = history.filter { it.fromPlace == from && it.toPlace == to && it.minutes in 1..180 }
        val recent = at.toInstant().toEpochMilli() - RECENT_DAYS * 86_400_000L
        fun weighted(rows: List<TravelRow>): List<Int> = rows.flatMap { r -> if (r.departedAt >= recent) listOf(r.minutes, r.minutes) else listOf(r.minutes) }
        val slot = pair.filter { it.dayOfWeek == at.dayOfWeek.value && kotlin.math.abs(it.hour - at.hour) <= 1 }
        if (slot.size >= MIN_SAMPLES_FOR_SLOT) return TravelEstimate(median(weighted(slot)), slot.size, "same day and hour")
        if (pair.size >= MIN_SAMPLES_FOR_PAIR) return TravelEstimate(median(weighted(pair)), pair.size, "your trips")
        return TravelEstimate(DEFAULT_MINUTES[from to to] ?: FALLBACK_MINUTES, 0, "default")
    }

    /**
     * Trips as the place log shows them: the last reading at one place and
     * the first at the next, no more than three hours apart. Readings are
     * every fifteen minutes, so a trip reads long by up to that; the median
     * over many absorbs it, and "leave by" errs on the early side, which is
     * the side to err on.
     */
    fun transitions(places: List<Pair<Long, String>>, zone: ZoneId, after: Long = 0L): List<TravelRow> {
        val out = mutableListOf<TravelRow>()
        var lastAt: Long? = null
        var lastPlace: String? = null
        for ((at, place) in places.sortedBy { it.first }) {
            if (place == "UNKNOWN") continue
            val prevAt = lastAt
            val prevPlace = lastPlace
            if (prevAt != null && prevPlace != null && prevPlace != place) {
                val minutes = ((at - prevAt) / 60_000L).toInt()
                if (minutes in 1..180 && prevAt > after) {
                    val departed = Instant.ofEpochMilli(prevAt).atZone(zone)
                    out += TravelRow(fromPlace = prevPlace, toPlace = place, minutes = minutes, departedAt = prevAt, dayOfWeek = departed.dayOfWeek.value, hour = departed.hour)
                }
            }
            lastAt = at
            lastPlace = place
        }
        return out
    }

    /** Where he usually goes from [from] at this hour on this day, most often first. */
    fun usualNext(history: List<TravelRow>, from: String, day: DayOfWeek, hour: Int): List<Pair<String, Int>> =
        history
            .filter { it.fromPlace == from && it.dayOfWeek == day.value && kotlin.math.abs(it.hour - hour) <= 1 }
            .groupingBy { it.toPlace }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }

    fun median(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }
}
