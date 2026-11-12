package com.jarvis.app.sensors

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
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.jarvis.app.JarvisApp
import com.jarvis.app.notifications.goAsyncBounded

/**
 * Real motion, OBSERVED (2026-09-22, §25): the Activity Recognition Transition
 * API turns "he left home" from a place-log guess into an actual still /
 * walking / vehicle signal, so [com.jarvis.app.brain.Assessor] reads movement
 * from evidence instead of inferring it. It needs Play Services; where that is
 * absent the app simply keeps the inferred proxy — nothing else depends on it.
 *
 * The label is a plain string (the Movement enum name) so this stays out of the
 * brain package; the context maps it back to a Movement.
 */
object MotionSensor {
    private const val TAG = "jarvis.motion"

    /** The Movement names the brain understands. */
    fun label(activityType: Int): String? =
        when (activityType) {
            DetectedActivity.STILL -> "STATIONARY"
            DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> "WALKING"
            DetectedActivity.RUNNING -> "EXERCISE"
            DetectedActivity.IN_VEHICLE -> "VEHICLE"
            DetectedActivity.ON_BICYCLE -> "VEHICLE"
            else -> null
        }

    private fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    /** Ask Play Services for still/walking/vehicle transitions. Idempotent; a no-op without permission. */
    @SuppressLint("MissingPermission")
    fun register(context: Context) {
        if (!granted(context)) return
        val types = intArrayOf(DetectedActivity.STILL, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.IN_VEHICLE, DetectedActivity.ON_BICYCLE)
        val transitions = ArrayList<ActivityTransition>()
        for (type in types) {
            transitions.add(
                ActivityTransition.Builder()
                    .setActivityType(type)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build(),
            )
        }
        val request = ActivityTransitionRequest(transitions)
        val intent = Intent(context, MotionReceiver::class.java).setAction(ACTION)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
        runCatching {
            ActivityRecognition.getClient(context)
                .requestActivityTransitionUpdates(request, pending)
                .addOnFailureListener { Log.i(TAG, "AR unavailable: ${it.message}") }
        }
    }

    const val ACTION = "com.jarvis.app.MOTION_TRANSITION"
}

/** Receives Activity Recognition transitions and files the latest movement. */
class MotionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val latest = result.transitionEvents.lastOrNull() ?: return
        val label = MotionSensor.label(latest.activityType) ?: return
        val app = context.applicationContext as? JarvisApp ?: return
        goAsyncBounded("jarvis.motion") {
            app.container.sensors.setMotion(label, System.currentTimeMillis())
            // Started or stopped moving: a moment to look (2026-11-04), so a place changes when he does.
            // Shared with whatever else asks in the next few minutes (2026-11-12): walking and standing flap, and a
            // place that changes has its own fence.
            SensorWorker.enqueueSoon(app, app.container.ticks.value)
        }
    }
}
