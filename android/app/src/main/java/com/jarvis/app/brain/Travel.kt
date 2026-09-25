package com.jarvis.app.brain

import com.jarvis.app.data.local.TravelRow
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * How long a trip takes and how Jarvis knows: his own trips, or a default until
 * there are enough. [spreadMinutes] is how much his trips vary (median absolute
 * deviation), when they are what the estimate rests on.
 */
data class TravelEstimate(val minutes: Int, val samples: Int, val basis: String, val spreadMinutes: Int? = null) {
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

    /**
     * The trip to expect from [from] to [to] at [at], given his history between them.
     *
     * [priors] are walking minutes read off the map between his named spots
     * ([PlaceAreas.priors]). A "trip" in the place log is the gap between the
     * last reading at one place and the first at the next — readings every
     * fifteen minutes, and campus Wi-Fi that only joins inside a building — so
     * it runs long, never short: home to campus (~460 m) learned 47 minutes and
     * the card said "leave by 12:03" for 13:00. With a prior, no learned value
     * may exceed twice it; without one, the default plus ten minutes.
     */
    fun estimate(history: List<TravelRow>, from: String, to: String, at: ZonedDateTime, priors: Map<Pair<String, String>, Int> = emptyMap()): TravelEstimate {
        val fromArea = PlaceAreas.area(from) ?: from
        val toArea = PlaceAreas.area(to) ?: to
        // The library to a lecture hall is a walk across campus, not a journey.
        if (fromArea == toArea) return TravelEstimate(PlaceAreas.ON_CAMPUS_WALK_MINUTES, 0, "same area")
        val prior = priors[fromArea to toArea]
        val ceiling = prior?.let { 2 * it } ?: ((DEFAULT_MINUTES[fromArea to toArea] ?: FALLBACK_MINUTES) + 10)
        val pair = history.filter { PlaceAreas.area(it.fromPlace) == fromArea && PlaceAreas.area(it.toPlace) == toArea && it.minutes in 1..180 }
        val recent = at.toInstant().toEpochMilli() - RECENT_DAYS * 86_400_000L
        fun weighted(rows: List<TravelRow>): List<Int> = rows.flatMap { r -> if (r.departedAt >= recent) listOf(r.minutes, r.minutes) else listOf(r.minutes) }
        fun capped(minutes: Int, samples: Int, basis: String, spread: Int): TravelEstimate =
            if (minutes > ceiling) TravelEstimate(prior ?: ceiling, samples, if (prior != null) "map (your log read ${minutes} min)" else "capped (your log read ${minutes} min)")
            else TravelEstimate(minutes, samples, basis, spread)
        val slot = pair.filter { it.dayOfWeek == at.dayOfWeek.value && kotlin.math.abs(it.hour - at.hour) <= 1 }
        if (slot.size >= MIN_SAMPLES_FOR_SLOT) return capped(median(weighted(slot)), slot.size, "same day and hour", Forecasts.mad(slot.map { it.minutes }))
        if (pair.size >= MIN_SAMPLES_FOR_PAIR) return capped(median(weighted(pair)), pair.size, "your trips", Forecasts.mad(pair.map { it.minutes }))
        if (prior != null) return TravelEstimate(prior, 0, "map")
        return TravelEstimate(DEFAULT_MINUTES[fromArea to toArea] ?: FALLBACK_MINUTES, 0, "default")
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
            // The library to the lecture hall is one campus, not a trip.
            if (prevAt != null && prevPlace != null && PlaceAreas.area(prevPlace) == PlaceAreas.area(place)) {
                lastAt = at
                lastPlace = place
                continue
            }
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

    fun median(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }
}
