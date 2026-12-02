package com.jarvis.app.places

import android.content.Context
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.sensors.Geo
import com.jarvis.app.ui.Row
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Things to do near him in a long free stretch (Brian, 2026-11-29: "recreational activities in the area during free time";
 * the map lookup only ever named where he stood). The leisure places within [RADIUS_M] of home, from OpenStreetMap, are
 * kept on the phone for a week; in a free stretch of two hours or more by day, dry, with money not running low, the
 * nearest one he has not turned down lately is offered beside the other free-time offers. He takes it (a ring at its
 * start) or turns it down (that place rests [REST_DAYS] days). Nothing is booked, nothing is spent.
 */
object Outings {
    data class Venue(val name: String, val kind: String, val lat: Double, val lon: Double)

    private const val PREFS = "jarvis_outings"
    private const val ENDPOINT = "https://overpass-api.de/api/interpreter"
    const val RADIUS_M = 3000
    const val TTL_MS = 7L * 24 * 60 * 60_000L
    const val MIN_FREE_MIN = 120L
    const val REST_DAYS = 14L

    /** What a leisure place is, in his words; null for anything else. */
    fun kindOf(tags: Map<String, String>): String? {
        val leisure = tags["leisure"]
        val amenity = tags["amenity"]
        val tourism = tags["tourism"]
        return when {
            leisure in setOf("park", "garden", "nature_reserve") -> "park"
            leisure == "swimming_pool" || tags["sport"] == "swimming" -> "pool"
            leisure in setOf("sports_centre", "stadium", "pitch") -> "sports"
            amenity == "cinema" -> "cinema"
            amenity in setOf("arts_centre", "theatre") -> "arts"
            tourism in setOf("viewpoint", "attraction", "museum", "zoo") -> "sight"
            amenity == "cafe" -> "café"
            else -> null
        }
    }

    fun query(lat: Double, lon: Double): String {
        val at = "around:$RADIUS_M,%.5f,%.5f".format(Locale.ROOT, lat, lon)
        return "[out:json][timeout:25];(" +
            "nwr($at)[leisure~\"^(park|garden|nature_reserve|swimming_pool|sports_centre|stadium)$\"][name];" +
            "nwr($at)[amenity~\"^(cinema|arts_centre|theatre|cafe)$\"][name];" +
            "nwr($at)[tourism~\"^(viewpoint|attraction|museum|zoo)$\"][name];" +
            ");out center tags;"
    }

    fun parse(body: String): List<Venue> {
        val elements = JSONObject(body).optJSONArray("elements") ?: return emptyList()
        return (0 until elements.length()).mapNotNull { i ->
            val e = elements.getJSONObject(i)
            val tagsObj = e.optJSONObject("tags") ?: return@mapNotNull null
            val tags = tagsObj.keys().asSequence().associateWith { tagsObj.optString(it) }
            val kind = kindOf(tags) ?: return@mapNotNull null
            val name = tags["name"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: return@mapNotNull null
            val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: return@mapNotNull null
            Venue(name, kind, lat, lon)
        }.distinctBy { it.name.lowercase() }
    }

    /** Fetches the places around home once a week, from the worker; offline it keeps the last list. */
    suspend fun refresh(context: Context, homeLat: Double, homeLon: Double, nowMs: Long = System.currentTimeMillis()) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (nowMs - p.getLong("at", 0L) < TTL_MS) return
        val body =
            withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL("$ENDPOINT?data=" + URLEncoder.encode(query(homeLat, homeLon), "UTF-8")).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", "Skye/1 (personal assistant; one user)")
                    }
                    if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
                }.getOrNull()
            } ?: return
        p.edit().putLong("at", nowMs).putString("venues", body).putString("home", "$homeLat,$homeLon").apply()
    }

    private fun venues(context: Context): Pair<List<Venue>, Pair<Double, Double>?> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val home = p.getString("home", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        return (runCatching { parse(p.getString("venues", null) ?: "{}") }.getOrDefault(emptyList())) to home
    }

    /**
     * The one outing to offer now, as a free-time row, or null: a free stretch of [MIN_FREE_MIN] minutes starting within
     * two hours, between 09:00 and 18:00, no rain likely, money not running low, a place not turned down lately.
     */
    fun offer(context: Context, ctx: JarvisContext): Row? {
        val now = ctx.now
        // Money low: only places that cost nothing to be at, a park, a garden, a viewpoint (2026-12-02, Brian: no recreation
        // offered in two days; low money had stopped every outing).
        val freeOnly = ctx.life.lowMoney
        if ((ctx.weather?.rainNext3h ?: 0) >= 50) return null
        val window =
            com.jarvis.app.ai.Advisor.freeWindows(ctx).firstOrNull { w ->
                w.minutes >= MIN_FREE_MIN && w.start.isBefore(now.plusHours(2)) && w.start.hour in 9..17
            } ?: return null
        val (all, home) = venues(context)
        if (all.isEmpty() || home == null) return null
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nowMs = now.toInstant().toEpochMilli()
        val resting = { v: Venue -> nowMs - p.getLong("no:" + v.name, 0L) < REST_DAYS * 86_400_000L }
        val v = all.filterNot(resting).filter { !freeOnly || it.kind in FREE_KINDS }.minByOrNull { Geo.distanceM(home.first, home.second, it.lat, it.lon) } ?: return null
        val km = Geo.distanceM(home.first, home.second, v.lat, v.lon) / 1000.0
        val start = maxOf(window.start, now.plusMinutes(15)).let { it.withMinute(it.minute / 15 * 15).withSecond(0).withNano(0) }
        return Row(
            id = "outing:" + v.name,
            time = start.format(DateTimeFormatter.ofPattern("HH:mm")),
            title = "Go out: ${v.name}",
            meta = listOf(v.kind, "%.1f km from home".format(Locale.ROOT, km), "free for ${window.minutes / 60} h").joinToString(" · "),
            pill = "suggested",
            fixed = true,
            at = start,
            tentative = true,
        )
    }

    /** Kinds of place that cost nothing to visit. */
    val FREE_KINDS = setOf("park", "sight")

    fun answer(context: Context, rowId: String, taken: Boolean) {
        val name = rowId.removePrefix("outing:")
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (!taken) p.putLong("no:$name", System.currentTimeMillis())
        p.putString("last", "$name|${if (taken) "taken" else "declined"}|${System.currentTimeMillis()}").apply()
    }
}
