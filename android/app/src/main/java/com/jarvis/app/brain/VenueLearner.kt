package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.sensors.Geo
import com.jarvis.app.sensors.NamedSpot

/**
 * Where a building is, learned from being there when a task or class said so (2026-12-02, Brian: "learn exact locations
 * from tasks, coz sometimes they do come with locations, so mark them, for better location learning"). A class in
 * "SRP B01C", a meeting at "SRP L502": while it is on and the phone has a sharp fix, that fix is a sample for the building
 * ("SRP"). Two samples that agree make it a named spot, so the place reads it from then on and Skye knows how far it is.
 * A spot he named himself is never replaced.
 */
object VenueLearner {
    private const val PREFS = "jarvis_venues"

    /** A fix sharper than this counts. */
    const val MAX_ACCURACY_M = 60

    /** Two samples this close agree on the building. */
    const val AGREE_M = 120.0

    const val RADIUS_M = 80

    /** Something going on now, at a venue. */
    data class OnNow(val venue: String, val startMs: Long, val endMs: Long)

    /** "SRP L502" → "SRP", "SRP. R502" → "SRP", "BSR401" → "BSR"; null for anything that does not name a building. */
    fun building(venue: String): String? =
        Regex("""^\s*([A-Za-z]{2,5})\.?(?=\s*[A-Za-z]?\d{2,4}[A-Za-z]?\b)""").find(venue.trim())?.groupValues?.get(1)?.uppercase()
            ?.takeIf { it !in setOf("ROOM", "HALL", "ONLINE", "ZOOM", "MEET") }

    /** The venue a reminder carries after " · " ("See Mr Saif · SRP L502"), or null. */
    fun venueOf(title: String): String? = title.split(" · ").drop(1).firstOrNull { building(it) != null }

    /** The building this fix stands in, from what is on now; null when nothing is on or the fix is rough. */
    fun sampleFor(on: List<OnNow>, lat: Double, lon: Double, accuracyM: Int, nowMs: Long): String? {
        if (accuracyM > MAX_ACCURACY_M) return null
        return on.firstOrNull { nowMs in (it.startMs - 10 * 60_000L)..it.endMs }?.let { building(it.venue) }
    }

    /**
     * Keeps the sample; returns the spot to save when two samples for the building agree and no spot of his has the name.
     * Pure apart from the prefs it reads and writes.
     */
    fun learn(context: Context, building: String, lat: Double, lon: Double, spots: List<NamedSpot>): NamedSpot? {
        if (spots.any { it.label.equals(building, ignoreCase = true) }) return null
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val samples = (p.getString(building, "") ?: "").split(';').mapNotNull { s -> s.split(',').takeIf { it.size == 2 }?.let { (a, b) -> a.toDoubleOrNull()?.let { x -> b.toDoubleOrNull()?.let { y -> x to y } } } }
        val all = (samples + (lat to lon)).takeLast(6)
        p.edit().putString(building, all.joinToString(";") { "${it.first},${it.second}" }).apply()
        val agreeing = all.filter { s -> all.count { o -> Geo.distanceM(s.first, s.second, o.first, o.second) <= AGREE_M } >= 2 }
        if (agreeing.size < 2) return null
        return NamedSpot(building, agreeing.map { it.first }.average(), agreeing.map { it.second }.average(), RADIUS_M, "CAMPUS")
    }
}
