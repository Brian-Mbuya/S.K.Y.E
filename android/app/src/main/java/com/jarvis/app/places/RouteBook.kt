package com.jarvis.app.places

import android.content.Context
import android.util.Log
import com.jarvis.app.sensors.NamedSpot
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Walking time between his places as the map routes it (2026-10-27, Brian: "stop trying to approximate something that's
 * already in the map, like distance, time taken, as it's default and Skye learns and adjusts from that"). Until now the
 * default was a straight line between two spots turned into minutes; now it is the walking route OpenStreetMap's router
 * gives (the paths and roads as they are), the same map the place names come from. His own trips still adjust it: the
 * estimator takes his median once he has made the trip, with the route as the ceiling's anchor.
 *
 * Only the two points go to the router (as the map lookup already does); results are kept on the phone for 60 days.
 * Offline or refused: the straight-line estimate stays, as before.
 */
object RouteBook {
    private const val TAG = "jarvis.routes"
    private const val PREFS = "jarvis_routes"
    private const val TTL_MS = 60L * 24 * 60 * 60_000L
    private const val ENDPOINT = "https://routing.openstreetmap.de/routed-foot/route/v1/foot/"

    /** At most this many new routes asked for in one tick. */
    const val PER_TICK = 6

    /** Getting out of the door and into the room, on top of the walk itself. */
    const val DOOR_MINUTES = 2

    data class Route(val minutes: Int, val metres: Int)

    fun key(a: NamedSpot, b: NamedSpot): String = "r:%.4f,%.4f>%.4f,%.4f".format(Locale.ROOT, a.lat, a.lon, b.lat, b.lon)

    /** The routed walk from [a] to [b], if the map has been asked; never the network. */
    fun cached(context: Context, a: NamedSpot, b: NamedSpot, nowMs: Long = System.currentTimeMillis()): Route? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(a, b), null) ?: return null
        val parts = raw.split('|')
        if (parts.size < 3 || nowMs - (parts[0].toLongOrNull() ?: 0L) > TTL_MS) return null
        return Route(parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: 0)
    }

    /** Pure: an OSRM answer as a route, or null. */
    fun parse(body: String): Route? =
        runCatching {
            val r = JSONObject(body).getJSONArray("routes").getJSONObject(0)
            Route(kotlin.math.ceil(r.getDouble("duration") / 60.0).toInt() + DOOR_MINUTES, r.getDouble("distance").toInt())
        }.getOrNull()

    /** Ask the map for the routes between [pairs] it does not know yet, a few a tick. Returns how many were learned. */
    suspend fun fetchMissing(context: Context, pairs: List<Pair<NamedSpot, NamedSpot>>, nowMs: Long = System.currentTimeMillis()): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var learned = 0
        for ((a, b) in pairs.filter { (a, b) -> cached(context, a, b, nowMs) == null }.take(PER_TICK)) {
            val url = ENDPOINT + "%.6f,%.6f;%.6f,%.6f?overview=false".format(Locale.ROOT, a.lon, a.lat, b.lon, b.lat)
            val body =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 8_000
                            readTimeout = 12_000
                            setRequestProperty("User-Agent", "Skye/1 (personal assistant; one user)")
                        }
                        if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
                    }.getOrNull()
                } ?: break
            val route = parse(body) ?: continue
            prefs.edit().putString(key(a, b), "$nowMs|${route.minutes}|${route.metres}").apply()
            Log.i(TAG, "${a.place}→${b.place}: ${route.metres} m, ${route.minutes} min on foot")
            learned++
        }
        return learned
    }
}
