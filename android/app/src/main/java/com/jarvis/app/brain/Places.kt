package com.jarvis.app.brain

import com.jarvis.app.data.local.PlaceCandidateRow
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Geo
import com.jarvis.app.sensors.Sensors

/** Where the phone is, as a category, and how it knows. */
data class ResolvedPlace(val place: String, val basis: String, val at: Long)

/**
 * Places inside places (Brian, 2026-09-23: "Library is in campus"). The
 * library and the lecture halls are *on* campus: being there means no trip to
 * a class, a move between them is a walk across a courtyard rather than a
 * journey, and neither is a separate destination for "leave by".
 */
object PlaceAreas {
    val CAMPUS_PARTS = setOf("CAMPUS", "LECTURE_HALL", "LIBRARY")

    /** The area a place belongs to: CAMPUS for the library and the halls, itself otherwise. */
    fun area(place: String?): String? = place?.uppercase()?.let { if (it in CAMPUS_PARTS) "CAMPUS" else it }

    fun onCampus(place: String?): Boolean = area(place) == "CAMPUS"

    /** Minutes to walk between two parts of campus — the library to a lecture hall. */
    const val ON_CAMPUS_WALK_MINUTES = 5

    /**
     * Walking minutes between two named spots, from the map: a straight line
     * at 70 m a minute, a third again for paths that are not straight, and a
     * couple of minutes to get out of the door. Home to Chuka's main gate
     * (~460 m) is 12 minutes — which is why a learned "47" was wrong.
     */
    fun walkMinutes(distanceM: Double): Int = kotlin.math.ceil(distanceM / 70.0 * 1.3).toInt() + 3

    /**
     * A map prior for every pair of areas both of which have a named spot: the
     * shortest spot-to-spot distance between them, as walking minutes.
     */
    fun priors(spots: List<NamedSpot>): Map<Pair<String, String>, Int> {
        val byArea = spots.groupBy { area(it.place) ?: it.place }
        val out = mutableMapOf<Pair<String, String>, Int>()
        for ((a, sa) in byArea) for ((b, sb) in byArea) {
            if (a == b) continue
            val d = sa.flatMap { x -> sb.map { y -> Geo.distanceM(x.lat, x.lon, y.lat, y.lon) } }.minOrNull() ?: continue
            out[a to b] = walkMinutes(d)
        }
        return out
    }
}

/**
 * The place, by rule (§2), in this order:
 *
 *  1. a Wi-Fi name he has named;
 *  2. a spot he has named, by the last fix;
 *  3. the last place the phone confirmed, if it was recent — a walk out
 *     of Wi-Fi range does not make him nowhere;
 *
 * and nothing asks him to type a location. A network the phone has not
 * seen before becomes a *candidate* once he has stayed on it a while, and
 * one tap names it; until then the fix and the history stand in.
 *
 * Pure Kotlin except for the one call that reads the OS.
 */
object PlaceResolver {
    /** How long a Wi-Fi has to be around before it is worth asking about. */
    const val DWELL_MINUTES = 30L

    /** How long a confirmed place is still believed with no fresh signal. */
    const val HISTORY_MINUTES = 45L

    /** How old a fix may be and still place him. */
    const val FIX_MINUTES = 30L

    /** A fix good enough to say "he is at that building": ±[SPOT_ACCURACY_M] or better, and fresh. */
    const val SPOT_ACCURACY_M = 100

    /**
     * A fix may place him at a spot only if it is fine-grained enough to tell
     * one building from the next. A network fix good to ±2.9 km (Tuesday
     * 16:28) is not evidence of anything a 150 m spot can say.
     */
    fun goodForSpot(fix: Sensors.Fix, now: Long): Boolean =
        fix.accuracyM in 1..SPOT_ACCURACY_M && now - fix.atMillis <= FIX_MINUTES * 60_000L

    fun resolve(
        now: Long,
        wifi: String?,
        wifiPlaces: Map<String, String>,
        fix: Sensors.Fix?,
        spots: List<NamedSpot>,
        lastPlace: Pair<String, Long>?,
    ): ResolvedPlace? {
        wifi?.let { name -> wifiPlaces[name]?.let { return ResolvedPlace(it, "wifi", now) } }
        if (fix != null && now - fix.atMillis <= FIX_MINUTES * 60_000L && fix.accuracyM <= 2 * SPOT_ACCURACY_M) {
            // The nearest spot the fix falls in — not the first one named. Two
            // spots on one campus (CAMPUS, LIBRARY) overlap; the closer is the one.
            spots
                .map { it to Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) }
                .filter { (spot, d) -> d <= spot.radiusM + fix.accuracyM.coerceAtMost(50) }
                .minByOrNull { it.second }
                ?.let { return ResolvedPlace(it.first.place, "spot", fix.atMillis) }
        }
        lastPlace?.let { (place, at) -> if (now - at <= HISTORY_MINUTES * 60_000L) return ResolvedPlace(place, "history", at) }
        return null
    }

    /**
     * A Wi-Fi he has not named, seen again: the candidate row to keep. It is
     * worth asking about once it has been around for [DWELL_MINUTES]. The
     * fix is remembered so the spot can be named with it in one tap.
     */
    fun candidate(existing: PlaceCandidateRow?, wifi: String, fix: Sensors.Fix?, now: Long): PlaceCandidateRow {
        val useFix = fix?.takeIf { now - it.atMillis <= FIX_MINUTES * 60_000L && it.accuracyM <= 150 }
        return if (existing == null) {
            PlaceCandidateRow(ssid = wifi, lat = useFix?.lat, lon = useFix?.lon, firstSeenAt = now, lastSeenAt = now, samples = 1, declined = false)
        } else {
            // A gap of a day starts the dwell over: the same café twice is not a home.
            val fresh = now - existing.lastSeenAt > 24 * 60 * 60_000L
            existing.copy(
                lat = useFix?.lat ?: existing.lat,
                lon = useFix?.lon ?: existing.lon,
                firstSeenAt = if (fresh) now else existing.firstSeenAt,
                lastSeenAt = now,
                samples = if (fresh) 1 else existing.samples + 1,
            )
        }
    }

    fun worthAsking(row: PlaceCandidateRow, now: Long): Boolean =
        !row.declined && row.samples >= 2 && row.lastSeenAt - row.firstSeenAt >= DWELL_MINUTES * 60_000L && now - row.lastSeenAt <= 2 * 24 * 60 * 60_000L
}
