package com.jarvis.app.sensors

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Battery arithmetic (ambient pivot 3a), kept free of Android so it can be
 * tested on the JVM. What the phone publishes is four numbers on the `device`
 * source — level, charging, drain per hour, minutes sat at full — and the
 * server's rules do the rest. Nothing here is a judgement.
 */
data class BatteryReading(
    val atMillis: Long,
    /** 0–100. */
    val pct: Int,
    val charging: Boolean,
)

object Battery {
    /** Readings closer than this cannot give a rate worth publishing. */
    const val MIN_INTERVAL_MILLIS: Long = 5 * 60 * 1000L

    /**
     * How fast the battery is going down, in percent per hour, from two readings.
     *
     * Null when there is no previous reading, when the phone was charging at
     * either end (a rise is not a drain), when the readings are too close to
     * say, or when the level went *up* without charging (a swapped battery, a
     * clock jump — not a rate). Zero while charging is published as zero by
     * the caller so the row still says "charging".
     */
    fun drainPctPerHour(previous: BatteryReading?, current: BatteryReading): Double? {
        if (previous == null) return null
        if (previous.charging || current.charging) return null
        val elapsed = current.atMillis - previous.atMillis
        if (elapsed < MIN_INTERVAL_MILLIS) return null
        val dropped = previous.pct - current.pct
        if (dropped < 0) return null
        return dropped / (elapsed / 3_600_000.0)
    }

    /**
     * Minutes the phone has sat at 100 % on the charger: [fullSinceMillis] is
     * when it first read full-and-charging, or null when it is not.
     */
    fun pluggedFullMinutes(fullSinceMillis: Long?, nowMillis: Long): Int? =
        fullSinceMillis?.let { ((nowMillis - it) / 60_000L).toInt().coerceAtLeast(0) }

    /** The feature map the context bus accepts for this source. Numbers and booleans only. */
    fun features(
        current: BatteryReading,
        drainPctPerHour: Double?,
        pluggedFullMinutes: Int?,
    ): JsonObject {
        val map = mutableMapOf<String, JsonPrimitive>()
        map["battery_pct"] = JsonPrimitive(current.pct)
        map["charging"] = JsonPrimitive(current.charging)
        val drain = if (current.charging) 0.0 else drainPctPerHour
        if (drain != null) map["drain_pct_per_hour"] = JsonPrimitive(round1(drain))
        if (pluggedFullMinutes != null) map["plugged_full_minutes"] = JsonPrimitive(pluggedFullMinutes)
        return JsonObject(map)
    }

    private fun round1(value: Double): Double = kotlin.math.round(value * 10.0) / 10.0
}
