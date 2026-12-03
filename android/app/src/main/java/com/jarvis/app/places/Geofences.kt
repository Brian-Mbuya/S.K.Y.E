package com.jarvis.app.places

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.jarvis.app.brain.PlaceCapabilities
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.SensorWorker

/**
 * Wakes the brain on arrival and departure (repair notes, 2026-10-08: errands; 2026-10-22, every place he has, Brian:
 * "takes quite a while to notice location"). The tick runs every ~15 minutes and a place counts once held for five
 * ([com.jarvis.app.brain.PlaceDwell]), so an arrival used to wait for two ticks — up to half an hour. Play Services
 * watches the fences at no extra battery cost; a crossing asks for a tick now and one when the five minutes are up.
 * The brain decides as always.
 */
object Geofences {
    private const val TAG = "jarvis.geofence"
    private const val PREFS = "jarvis_geofences"
    private const val KEY = "registered"

    /** Play Services' limit is 100 per app; leave room. */
    const val MAX = 90

    /** Smaller fences miss: a phone indoors is often 50–80 m off. */
    const val MIN_RADIUS_M = 100

    /** The spots an open errand can be done (or left) at: its kind, or the spot it names. */
    fun wanted(spots: List<NamedSpot>, errandPlaces: List<String?>, everyPlace: Boolean = false): List<NamedSpot> {
        val places = errandPlaces.mapNotNull { it?.removePrefix("LEAVE:")?.trim()?.takeIf(String::isNotEmpty) }.distinct()
        val errands = spots.filter { s -> places.any { p -> p.equals(s.label, ignoreCase = true) || PlaceCapabilities.samePlace(s.place, p) } }
        // An errand's places first, so they are never the ones left out past the limit.
        return (errands + if (everyPlace) spots else emptyList()).distinctBy { it.label }.take(MAX)
    }

    /** How long Play Services may sit on a crossing. A minute, not its lazy default of several. */
    const val RESPONSIVENESS_MS = 60_000

    /** A stay Play Services confirms itself ([com.jarvis.app.brain.PlaceDwell.DWELL_MS]): a wake even when the ticks slept. */
    const val LOITER_MS = 5 * 60_000

    /** One stable string for the set, so the fences are re-registered only when it changes. The v2 marks the dwell fences. */
    fun signature(spots: List<NamedSpot>): String =
        "v2|" + spots.sortedBy { it.label }.joinToString("|") { "${it.label}@${"%.4f".format(it.lat)},${"%.4f".format(it.lon)}:${maxOf(it.radiusM, MIN_RADIUS_M)}" }

    private fun granted(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val background =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine && background
    }

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, GeofenceReceiver::class.java).setAction(ACTION)
        // Play Services fills in the transition, so the intent must stay mutable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 1, intent, flags)
    }

    /** Fences the spots [wanted] picks; a no-op when nothing changed or location is not granted. */
    @SuppressLint("MissingPermission")
    fun sync(context: Context, spots: List<NamedSpot>, errandPlaces: List<String?>, everyPlace: Boolean = false) {
        if (!granted(context)) return
        val want = wanted(spots, errandPlaces, everyPlace)
        val sig = signature(want)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY, null) == sig) return
        val client = LocationServices.getGeofencingClient(context)
        runCatching {
            client.removeGeofences(pending(context)).addOnCompleteListener {
                if (want.isEmpty()) {
                    prefs.edit().putString(KEY, sig).apply()
                    return@addOnCompleteListener
                }
                val fences =
                    want.map { s ->
                        Geofence.Builder()
                            .setRequestId(s.label)
                            .setCircularRegion(s.lat, s.lon, maxOf(s.radiusM, MIN_RADIUS_M).toFloat())
                            .setExpirationDuration(Geofence.NEVER_EXPIRE)
                            // DWELL too (2026-11-15): Play Services itself confirms a five-minute stay, so an
                            // arrival still lands when the quarter-hour ticks were asleep in Doze.
                            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT or Geofence.GEOFENCE_TRANSITION_DWELL)
                            .setLoiteringDelay(LOITER_MS)
                            // A crossing within a minute, not within Play's lazy several (2026-10-22: "takes
                            // quite a while to notice location").
                            .setNotificationResponsiveness(RESPONSIVENESS_MS)
                            .build()
                    }
                val request =
                    GeofencingRequest.Builder()
                        // The place he is already in fires at once after a re-register or a reboot,
                        // instead of waiting for him to leave and come back.
                        .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_DWELL)
                        .addGeofences(fences)
                        .build()
                runCatching {
                    client.addGeofences(request, pending(context))
                        .addOnSuccessListener {
                            prefs.edit().putString(KEY, sig).remove(REFUSED).apply()
                            Log.i(TAG, "watching ${fences.size} place(s)")
                        }
                        .addOnFailureListener { e ->
                            Log.i(TAG, "geofences refused: ${e.message}")
                            // 1000 is Play's "not available": Google Location Accuracy is off, so no place has a fence and an
                            // arrival waits for the quarter-hour tick. Kept so HOME can ask him to turn it on (2026-12-02).
                            if ((e as? com.google.android.gms.common.api.ApiException)?.statusCode == com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) {
                                prefs.edit().putLong(REFUSED, System.currentTimeMillis()).apply()
                            }
                        }
                }
            }
        }.onFailure { Log.i(TAG, "geofencing unavailable: ${it.message}") }
    }

    private const val REFUSED = "refused_at"

    /** Play refused the fences because Google Location Accuracy is off; cleared by the next fences that take. */
    fun refused(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(REFUSED, 0L) > 0L

    /** Fences are dropped on reboot and on a Play Services data clear; forget the signature so the next tick re-adds them. */
    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    const val ACTION = "com.jarvis.app.GEOFENCE"
}

/** An arrival or departure at one of his places: run the brain now, and again when the place has held long enough to count. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("jarvis.geofence", "transition")
        SensorWorker.enqueue(context.applicationContext)
    }
}
