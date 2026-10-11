package com.jarvis.app.places

import android.content.Context
import com.jarvis.app.sensors.Geo
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Where he is, from the map itself (2026-10-11, Brian: "locations — just get them from the map, I've got data").
 * The phone's geocoder names streets, not the gym; OpenStreetMap knows the gym, the library, the church, the
 * university as places with a kind. A sharp fix in none of his saved places is looked up here once per ~110 m
 * square (kept 30 days), and the nearest place of a kind Jarvis knows becomes where he is — and a saved spot,
 * so the next time needs no network. He no longer has to make places by hand.
 */
object OsmPlaces {
    data class Poi(val name: String, val kind: String, val lat: Double, val lon: Double)

    private const val PREFS = "jarvis_osm"
    private const val TTL_MS = 30L * 24 * 60 * 60_000L
    private const val ENDPOINT = "https://overpass-api.de/api/interpreter"
    const val RADIUS_M = 150

    /** A university is wide and mapped by its middle (Chuka's "CHUKA UNI" point): its grounds reach this far. */
    const val CAMPUS_REACH_M = 500

    /** The kind of an OSM place, in Jarvis's vocabulary; null for kinds that do not change his day. */
    fun kindOf(tags: Map<String, String>): String? {
        val amenity = tags["amenity"]
        val leisure = tags["leisure"]
        return when {
            leisure == "fitness_centre" || amenity == "gym" || tags["sport"] == "fitness" -> "GYM"
            amenity == "library" -> "LIBRARY"
            amenity == "place_of_worship" -> "CHURCH"
            amenity == "university" || amenity == "college" -> "CAMPUS"
            amenity == "marketplace" -> "MARKET"
            // The rest of a town's life (2026-10-11, World): where he would be quiet, eat, travel, play.
            amenity in setOf("hospital", "clinic", "doctors", "pharmacy") -> "HOSPITAL"
            amenity in setOf("restaurant", "cafe", "fast_food", "food_court") -> "EATERY"
            amenity == "bus_station" -> "STAGE"
            leisure in setOf("stadium", "pitch", "sports_centre") -> "FIELD"
            else -> null
        }
    }

    /** The Overpass question: every place of those kinds within [radius] metres. */
    fun query(lat: Double, lon: Double, radius: Int = CAMPUS_REACH_M): String {
        val at = "around:$radius,%.6f,%.6f".format(Locale.ROOT, lat, lon)
        // The small places are asked for nearby only: a café 400 m away says nothing about where he is.
        val near = "around:${minOf(radius, NEAR_M)},%.6f,%.6f".format(Locale.ROOT, lat, lon)
        return "[out:json][timeout:20];(" +
            "nwr($at)[leisure=fitness_centre];nwr($at)[amenity=gym];nwr($at)[amenity=library];" +
            "nwr($at)[amenity=place_of_worship];nwr($at)[amenity=university];nwr($at)[amenity=college];nwr($at)[amenity=marketplace];" +
            "nwr($near)[amenity~\"^(hospital|clinic|doctors|pharmacy|restaurant|cafe|fast_food|food_court|bus_station)$\"];" +
            "nwr($near)[leisure~\"^(stadium|pitch|sports_centre)$\"];" +
            ");out center tags;"
    }

    /** How far the small places (clinics, cafés, stages, pitches) are asked for. */
    const val NEAR_M = 150

    fun parse(body: String): List<Poi> {
        val elements = JSONObject(body).optJSONArray("elements") ?: return emptyList()
        return (0 until elements.length()).mapNotNull { i ->
            val e = elements.getJSONObject(i)
            val tagsObj = e.optJSONObject("tags") ?: return@mapNotNull null
            val tags = tagsObj.keys().asSequence().associateWith { tagsObj.optString(it) }
            val kind = kindOf(tags) ?: return@mapNotNull null
            val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: return@mapNotNull null
            val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: return@mapNotNull null
            Poi(tags["name"] ?: kind.lowercase(), kind, lat, lon)
        }
    }

    /**
     * The place he is at: the nearest within 60 m (plus a fix's error, at most 50). A campus is wide, so its
     * centre may be far — it counts within [CAMPUS_REACH_M]; a gym or a library must be close, they are buildings.
     * (On 2026-10-11 the map around Chuka had the university and the churches, not the gym or the library: those
     * are learned from his word, once, at the place.)
     */
    fun at(pois: List<Poi>, lat: Double, lon: Double, accuracyM: Int): Poi? {
        val slack = accuracyM.coerceIn(0, 50)
        return pois
            .map { it to Geo.distanceM(lat, lon, it.lat, it.lon) }
            // Each kind's own reach (World): a campus is wide, a café is a doorway.
            .filter { (p, d) -> d <= (com.jarvis.app.brain.World.kind(p.kind)?.reachM ?: 60) + slack }
            // The places of his life before the ones around them: a gym with a café downstairs is the gym.
            .sortedWith(compareBy({ rank(it.first.kind) }, { it.second }))
            .firstOrNull()?.first
    }

    /** Which of two places in reach he is more likely at: the purposeful ones first, the wide campus last. */
    fun rank(kind: String): Int =
        when (kind) {
            "GYM", "LIBRARY", "CHURCH", "HOSPITAL" -> 0
            "MARKET", "FIELD", "STAGE" -> 1
            "EATERY" -> 2
            else -> 3
        }

    /** The places around a point, from the ~110 m square's cache or the map; empty offline. */
    suspend fun near(context: Context, lat: Double, lon: Double, nowMs: Long = System.currentTimeMillis()): List<Poi> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "sq:%.3f,%.3f".format(Locale.ROOT, lat, lon)
        prefs.getString(key, null)?.let { cached ->
            val at = cached.substringBefore('|').toLongOrNull() ?: 0L
            if (nowMs - at < TTL_MS) return runCatching { parse(cached.substringAfter('|')) }.getOrDefault(emptyList())
        }
        val body =
            withContext(Dispatchers.IO) {
                runCatching {
                    // GET: the public servers time a POSTed union out (2026-10-11, 504s from the Dell).
                    val conn = (URL("$ENDPOINT?data=" + URLEncoder.encode(query(lat, lon), "UTF-8")).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 25_000
                        setRequestProperty("User-Agent", "Jarvis/1 (personal assistant; one user)")
                    }
                    if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
                }.getOrNull()
            } ?: return emptyList()
        prefs.edit().putString(key, "$nowMs|$body").apply()
        return runCatching { parse(body) }.getOrDefault(emptyList())
    }
}
