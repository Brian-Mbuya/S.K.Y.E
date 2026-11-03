package com.jarvis.app.places

import android.content.Context
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The named places around a point, from OpenStreetMap (2026-11-03, Brian: "make the location more accurate, like wtf is
 * Chuka, how does that help with planning, maps has like actual names to places"). The phone's geocoder names a street or
 * the town; OSM names the hostel, the library, the gym, the church and the campus buildings within [RADIUS_M]. Free, no key,
 * and asked only when the geocoder gave no name of its own, with the point rounded to ~11 m and the answer kept on the
 * phone, so the same spot is never asked twice. Under the same switch as the geocoder (Settings → Places).
 */
object NearbyPlaces {
    private const val TAG = "jarvis.places"
    private const val PREFS = "jarvis_nearby_places"
    const val RADIUS_M = 150
    private const val ENDPOINT = "https://overpass-api.de/api/interpreter"

    data class Poi(val name: String, val kind: String?, val metres: Int)

    /** The named places within [RADIUS_M] of the point, nearest first; empty offline or on any failure. */
    suspend fun around(context: Context, lat: Double, lon: Double): List<Poi> {
        val key = "%.4f,%.4f".format(Locale.ROOT, lat, lon)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getString(key, null)?.let { return decode(it) }
        val body =
            withContext(Dispatchers.IO) {
                runCatching {
                    val q = "[out:json][timeout:8];(nwr(around:$RADIUS_M,%.5f,%.5f)[name][~\"^(amenity|building|shop|leisure|office|tourism|club)$\"~\".\"];);out center 30;".format(Locale.ROOT, lat, lon)
                    val c = URL(ENDPOINT).openConnection() as HttpURLConnection
                    c.connectTimeout = 8_000
                    c.readTimeout = 10_000
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("User-Agent", "Skye/1 (personal assistant)")
                    c.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                    c.inputStream.bufferedReader().use { it.readText() }.also { c.disconnect() }
                }.onFailure { Log.i(TAG, "overpass: ${it.javaClass.simpleName}") }.getOrNull()
            } ?: return emptyList()
        val pois = runCatching { parse(body, lat, lon) }.getOrDefault(emptyList())
        p.edit().putString(key, encode(pois)).apply()
        return pois
    }

    /** Overpass JSON → named places, nearest first. Pure, for the JVM tests. */
    fun parse(json: String, lat: Double, lon: Double): List<Poi> {
        val els = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        return (0 until els.length()).mapNotNull { i ->
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: return@mapNotNull null
            val name = tags.optString("name").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val at = if (e.has("lat")) e else e.optJSONObject("center") ?: return@mapNotNull null
            val kind = listOf("amenity", "leisure", "shop", "building", "office", "tourism", "club").firstNotNullOfOrNull { k -> tags.optString(k).takeIf { it.isNotBlank() && it != "yes" } }
            Poi(name, kind, metres(lat, lon, at.getDouble("lat"), at.getDouble("lon")))
        }.distinctBy { it.name.lowercase(Locale.ROOT) }.sortedBy { it.metres }
    }

    /** The one place to call where he stands: the nearest, if it is close enough to be where he is. */
    fun nearest(pois: List<Poi>, within: Int = 60): Poi? = pois.firstOrNull { it.metres <= within }

    private fun metres(a: Double, b: Double, c: Double, d: Double): Int {
        val r = 6_371_000.0
        val dLat = Math.toRadians(c - a)
        val dLon = Math.toRadians(d - b)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(a)) * cos(Math.toRadians(c)) * sin(dLon / 2) * sin(dLon / 2)
        return (2 * r * atan2(sqrt(h), sqrt(1 - h))).toInt()
    }

    private fun encode(pois: List<Poi>) = org.json.JSONArray(pois.map { org.json.JSONObject().put("n", it.name).put("k", it.kind ?: "").put("m", it.metres) }).toString()

    private fun decode(s: String): List<Poi> =
        runCatching {
            val a = org.json.JSONArray(s)
            (0 until a.length()).map { i -> a.getJSONObject(i).let { Poi(it.getString("n"), it.getString("k").ifBlank { null }, it.getInt("m")) } }
        }.getOrDefault(emptyList())
}
