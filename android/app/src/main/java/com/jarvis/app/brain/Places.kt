package com.jarvis.app.brain

import com.jarvis.app.data.local.PlaceCandidateRow
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Geo
import com.jarvis.app.sensors.Sensors

/** Where the phone is, as a category, and how it knows. */
data class ResolvedPlace(val place: String, val basis: String, val at: Long)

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

    fun resolve(
        now: Long,
        wifi: String?,
        wifiPlaces: Map<String, String>,
        fix: Sensors.Fix?,
        spots: List<NamedSpot>,
        lastPlace: Pair<String, Long>?,
    ): ResolvedPlace? {
        wifi?.let { name -> wifiPlaces[name]?.let { return ResolvedPlace(it, "wifi", now) } }
        if (fix != null && now - fix.atMillis <= FIX_MINUTES * 60_000L) {
            spots.firstOrNull { Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) <= it.radiusM + fix.accuracyM.coerceAtMost(100) }
                ?.let { return ResolvedPlace(it.place, "spot", fix.atMillis) }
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
