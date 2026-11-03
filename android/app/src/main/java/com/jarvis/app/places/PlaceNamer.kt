package com.jarvis.app.places

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.util.Log
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.PlaceResolver
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.Geocoded
import com.jarvis.app.brain.PlaceKinds
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Sensors
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Places named by the phone's map service (2026-09-29). Android's [Geocoder] — backed by Google's
 * map data on his phone — turns where he is standing into an address; [PlaceKinds] reads it.
 *
 * Two uses:
 *  - [onTick]: when he has stayed half an hour somewhere none of his places covers, look it up.
 *    A named place is saved by itself (a library as LIBRARY, "Starwoods Garden" under its name),
 *    once, and said in the log; a bare street waits for "where are you?" with the name written.
 *  - [here]: the name for where he stands now, so "name this place" is one tap, not typing or a
 *    Maps link.
 *
 * The lookup needs the network and sends the point to the phone's own map service, as Maps does;
 * nothing goes to the Dell (a place of his own name still reaches it as UNKNOWN). Results are
 * kept on the phone by the ~11 m square, so the same spot is never asked twice. Off in
 * Settings → Places ("Name places from the map").
 */
object PlaceNamer {
    private const val TAG = "jarvis.places"
    private const val PREFS = "jarvis_place_namer"
    private const val TIMEOUT_MS = 8_000L

    /** At most this many places saved by themselves a day: a day of errands is not a dozen new places. */
    const val DAILY_AUTO = 4

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("on", on).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The address at a point, from the cache or the geocoder; null offline, with no geocoder, or on a timeout. */
    suspend fun lookUp(context: Context, lat: Double, lon: Double): Geocoded? {
        val key = "geo:%.4f,%.4f".format(Locale.ROOT, lat, lon)
        prefs(context).getString(key, null)?.let { cached -> runCatching { decode(cached) }.getOrNull()?.let { return it } }
        if (!Geocoder.isPresent()) return null
        val address = withTimeoutOrNull(TIMEOUT_MS) { geocode(context, lat, lon) } ?: return null
        val g =
            Geocoded(
                feature = address.featureName,
                premises = address.premises,
                thoroughfare = address.thoroughfare,
                subLocality = address.subLocality,
                locality = address.locality ?: address.subAdminArea,
                admin = address.adminArea,
                lines = (0..address.maxAddressLineIndex).mapNotNull { runCatching { address.getAddressLine(it) }.getOrNull() },
            )
        prefs(context).edit().putString(key, encode(g)).apply()
        return g
    }

    private suspend fun geocode(context: Context, lat: Double, lon: Double): Address? {
        val geocoder = Geocoder(context, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= 33) {
            suspendCancellableCoroutine { cont ->
                geocoder.getFromLocation(
                    lat, lon, 1,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            Log.i(TAG, "geocoder: $errorMessage")
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            }
        } else {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                runCatching { geocoder.getFromLocation(lat, lon, 1)?.firstOrNull() }.getOrNull()
            }
        }
    }

    /** What the map calls where he stands now — for "name this place" and "where are you?". */
    suspend fun here(context: Context, fix: Sensors.Fix?): PlaceKinds.Guess? {
        if (!enabled(context) || fix == null) return null
        val g = lookUp(context, fix.lat, fix.lon) ?: return null
        val guess = PlaceKinds.classify(g)
        return if (guess.confident) guess else PlaceKinds.withNearby(guess, NearbyPlaces.around(context, fix.lat, fix.lon))
    }

    /** The last looked-up name for where he is while no place of his holds him, for the screen. */
    fun lastHere(context: Context): String? = prefs(context).getString("here_label", null)

    /**
     * Each tick, with a sharp fix and no place of his holding him: fold the fix into the stay; once
     * he has stayed [PlaceKinds.STAY_MINUTES], look it up, and save a named place by itself.
     * Returns what it did, for the log, or null.
     */
    suspend fun onTick(context: Context, container: AppContainer, fix: Sensors.Fix, placed: Boolean, nowMs: Long): String? {
        if (!enabled(context)) return null
        val p = prefs(context)
        if (placed) {
            p.edit().remove("anchor").remove("here_label").apply()
            return null
        }
        val anchor = PlaceKinds.step(p.getString("anchor", null)?.let { runCatching { decodeAnchor(it) }.getOrNull() }, fix.lat, fix.lon, nowMs)
        p.edit().putString("anchor", encodeAnchor(anchor)).apply()
        if (!PlaceKinds.dwelt(anchor)) return null
        val g = lookUp(context, anchor.lat, anchor.lon) ?: return null
        val guess = PlaceKinds.classify(g).let { if (it.confident) it else PlaceKinds.withNearby(it, NearbyPlaces.around(context, anchor.lat, anchor.lon)) }
        p.edit().putString("anchor", encodeAnchor(anchor.copy(done = true))).putString("here_label", guess.label).apply()
        if (!guess.confident) {
            // A street the map cannot name, held through the night, with no home of his yet: where he sleeps is home
            // (2026-10-27, Brian: "why do I have to manually set the location"). Said in the log; one tap renames it.
            val night = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.systemDefault()).hour in 0..5
            val homes = runCatching { container.sensors.spots.first() }.getOrDefault(emptyList()).filter { it.place.uppercase() in PlaceResolver.PRIVATE_NETWORKS }
            if (night && homes.isEmpty()) {
                container.sensors.addSpot(NamedSpot(label = "home · ${guess.label}", lat = anchor.lat, lon = anchor.lon, radiusM = 150, place = "HOME"))
                EventLog.record(container.database, EventType.PLACE_NAMED, "HOME", mapOf("label" to guess.label, "via" to "slept here"), at = nowMs)
                Log.i(TAG, "named home from the night: ${guess.label}")
                return "named ${guess.label} as HOME (slept here)"
            }
            return "stayed at ${guess.label}; no place name on the map — ask when he says where he is"
        }
        val day = java.time.LocalDate.now().toString()
        val count = if (p.getString("auto_day", null) == day) p.getInt("auto_count", 0) else 0
        if (count >= DAILY_AUTO) return "stayed at ${guess.label}; ${DAILY_AUTO} places named today already"
        val spots = runCatching { container.sensors.spots.first() }.getOrDefault(emptyList())
        if (spots.any { it.label.equals(guess.label, ignoreCase = true) }) return null
        val place = PlaceKinds.placeOf(guess)
        container.sensors.addSpot(NamedSpot(label = guess.label, lat = anchor.lat, lon = anchor.lon, radiusM = 150, place = place))
        p.edit().putString("auto_day", day).putInt("auto_count", count + 1).apply()
        EventLog.record(container.database, EventType.PLACE_NAMED, place, mapOf("label" to guess.label, "via" to "map", "kind" to (guess.category ?: "own")), at = nowMs)
        Log.i(TAG, "named from the map: ${guess.label} as $place")
        return "named ${guess.label} as $place"
    }

    private fun encode(g: Geocoded): String =
        JSONObject()
            .put("f", g.feature)
            .put("p", g.premises)
            .put("t", g.thoroughfare)
            .put("s", g.subLocality)
            .put("l", g.locality)
            .put("a", g.admin)
            .put("lines", JSONArray(g.lines))
            .toString()

    private fun decode(s: String): Geocoded {
        val o = JSONObject(s)
        fun str(k: String) = o.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
        val lines = o.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return Geocoded(str("f"), str("p"), str("t"), str("s"), str("l"), str("a"), lines)
    }

    private fun encodeAnchor(a: PlaceKinds.Anchor): String =
        JSONObject().put("lat", a.lat).put("lon", a.lon).put("since", a.since).put("last", a.lastAt).put("done", a.done).toString()

    private fun decodeAnchor(s: String): PlaceKinds.Anchor {
        val o = JSONObject(s)
        return PlaceKinds.Anchor(o.getDouble("lat"), o.getDouble("lon"), o.getLong("since"), o.getLong("last"), o.optBoolean("done"))
    }
}
