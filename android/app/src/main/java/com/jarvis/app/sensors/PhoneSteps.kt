package com.jarvis.app.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.core.content.ContextCompat

/**
 * The phone's own step counter (the TECNO's hardware pedometer, `TYPE_STEP_COUNTER`), so the hours the
 * watch was off his wrist still have steps (2026-10-09). The counter only speaks when a step is taken
 * (on his MTK sensor hub a fresh listener gets nothing while he sits still), so one listener stays
 * registered while the process lives — Jarvis is the launcher, so that is nearly always — with the
 * events batched in the hub for up to ten minutes, and a reading is kept every five.
 */
object PhoneSteps {
    private const val KEEP_EVERY_MS = 5 * 60_000L
    private const val BATCH_US = 10 * 60 * 1_000_000

    @Volatile private var started = false

    /** The newest reading: when, and steps since boot. */
    @Volatile var last: Pair<Long, Long>? = null
        private set

    @Volatile private var keptAt = 0L

    fun start(context: Context) {
        if (started) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val app = context.applicationContext
        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val count = event.values.firstOrNull()?.toLong() ?: return
                    val now = System.currentTimeMillis()
                    last = now to count
                    if (now - keptAt >= KEEP_EVERY_MS) {
                        keptAt = now
                        runCatching { BodyLog.phoneSample(app, now, count) }
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
        started = runCatching { manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, BATCH_US) }.getOrDefault(false)
    }

    /**
     * A reading for the log now (each worker tick, each look at the launcher): the newest count the
     * listener has, so a still hour still has its sample — the same count again, no steps in it.
     */
    fun sample(context: Context, nowMs: Long = System.currentTimeMillis()) {
        start(context)
        val (_, count) = last ?: return
        keptAt = nowMs
        BodyLog.phoneSample(context, nowMs, count)
    }
}
