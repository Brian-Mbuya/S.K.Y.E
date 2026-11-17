package com.jarvis.app.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.jarvis.app.notifications.goAsyncBounded
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Google's fused location, where Play Services has it (2026-11-15, Brian: location "very ACCURATE, u got gps and
 * net to accomplish this"). The framework's own providers are what gave the ±2.3 km cell guesses and the fixes
 * stuck at exactly ±100 m: on this Tecno the `fused` the OS offers is a thin shim, while Play Services' fused
 * provider blends GPS, Wi-Fi round-trips, cell and the motion sensors — the same engine the geofences and the
 * motion transitions already use. Everything here is a plain null where Play Services is absent or says no, and
 * [Sensors] then falls back to the framework exactly as before.
 */
object Flp {
    private const val TAG = "jarvis.flp"

    private fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The freshest fix Play Services holds, free to read. Null without Play, permission, or a fix. */
    @SuppressLint("MissingPermission")
    suspend fun last(context: Context): Location? {
        if (!granted(context)) return null
        return withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                runCatching {
                    LocationServices.getFusedLocationProviderClient(context).lastLocation
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) {} }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) {} }
                }.onFailure { if (cont.isActive) cont.resume(null) {} }
            }
        }
    }

    /**
     * One fix computed now by the fused engine, the sharp kind. Waits at most [timeoutMs];
     * null where Play Services is absent, which hands the ask back to the framework.
     */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context, timeoutMs: Long): Location? {
        if (!granted(context)) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val source = com.google.android.gms.tasks.CancellationTokenSource()
                cont.invokeOnCancellation { source.cancel() }
                runCatching {
                    LocationServices.getFusedLocationProviderClient(context)
                        .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, source.token)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) {} }
                        .addOnFailureListener { e ->
                            Log.i(TAG, "current refused: ${e.message}")
                            if (cont.isActive) cont.resume(null) {}
                        }
                }.onFailure { if (cont.isActive) cont.resume(null) {} }
            }
        }
    }

    // --- Passive fixes ------------------------------------------------------------
    // Every fix any other app computes (the map, the weather) lands here for free: no radio is turned
    // on for it. Between ticks the phone keeps knowing where he is, and a real move wakes the brain
    // minutes before the quarter-hour would have.

    private const val PREFS = "jarvis_passive_fix"

    /** How far from the last passive fix counts as having moved: wakes a tick, never more than once per [MOVED_EVERY_MS]. */
    const val MOVED_M = 150.0
    const val MOVED_EVERY_MS = 3 * 60_000L

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, PassiveFixReceiver::class.java).setAction(ACTION)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 2, intent, flags)
    }

    /** Listen for other apps' fixes. Idempotent; a no-op without Play Services or the grants. */
    @SuppressLint("MissingPermission")
    fun registerPassive(context: Context) {
        if (!granted(context)) return
        val background =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!background) return
        val request =
            LocationRequest.Builder(Priority.PRIORITY_PASSIVE, 60_000L)
                .setMinUpdateDistanceMeters(25f)
                .build()
        runCatching {
            LocationServices.getFusedLocationProviderClient(context)
                .requestLocationUpdates(request, pending(context))
                .addOnFailureListener { Log.i(TAG, "passive unavailable: ${it.message}") }
        }.onFailure { Log.i(TAG, "passive unavailable: ${it.message}") }
    }

    /** The last passively heard fix, as [Sensors.Fix]. */
    fun passiveLast(context: Context): Sensors.Fix? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("at", 0L)
        if (at == 0L) return null
        return Sensors.Fix(
            lat = Double.fromBits(p.getLong("lat", 0L)),
            lon = Double.fromBits(p.getLong("lon", 0L)),
            accuracyM = p.getInt("acc", 9999),
            atMillis = at,
            provider = "passive",
        )
    }

    internal fun keepPassive(context: Context, location: Location): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hadAt = p.getLong("at", 0L)
        val moved =
            hadAt != 0L &&
                Geo.distanceM(Double.fromBits(p.getLong("lat", 0L)), Double.fromBits(p.getLong("lon", 0L)), location.latitude, location.longitude) >
                MOVED_M + location.accuracy
        p.edit()
            .putLong("lat", location.latitude.toRawBits())
            .putLong("lon", location.longitude.toRawBits())
            .putInt("acc", location.accuracy.toInt())
            .putLong("at", location.time)
            .apply()
        val lastWake = p.getLong("woke", 0L)
        if (moved && System.currentTimeMillis() - lastWake >= MOVED_EVERY_MS) {
            p.edit().putLong("woke", System.currentTimeMillis()).apply()
            return true
        }
        return false
    }

    const val ACTION = "com.jarvis.app.PASSIVE_FIX"
}

/** A fix someone else paid for: keep it, and on a real move run the brain now instead of at the quarter hour. */
class PassiveFixReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = runCatching { LocationResult.extractResult(intent) }.getOrNull() ?: return
        val location = result.lastLocation ?: return
        val app = context.applicationContext
        goAsyncBounded("jarvis.passive") {
            if (Flp.keepPassive(app, location)) SensorWorker.enqueue(app)
        }
    }
}
