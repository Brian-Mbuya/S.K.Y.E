package com.jarvis.app.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.ContextCompat
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's own step counter (the TECNO's hardware pedometer, `TYPE_STEP_COUNTER`): read once each
 * tick and kept in [BodyLog], so the hours the watch was off his wrist still have steps (2026-10-09).
 * One reading costs a listener for a moment; the counter itself runs in the sensor hub all day.
 */
object PhoneSteps {
    /** Steps since the phone booted, or null (no counter, no grant, no answer in two seconds). */
    suspend fun read(context: Context): Long? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return null
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        return withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine { cont ->
                val listener =
                    object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent) {
                            manager.unregisterListener(this)
                            if (cont.isActive) cont.resume(event.values.firstOrNull()?.toLong())
                        }

                        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                    }
                manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                cont.invokeOnCancellation { manager.unregisterListener(listener) }
            }
        }
    }

    /** Read the counter and keep the sample. */
    suspend fun sample(context: Context, nowMs: Long = System.currentTimeMillis()) {
        read(context)?.let { BodyLog.phoneSample(context, nowMs, it) }
    }
}
