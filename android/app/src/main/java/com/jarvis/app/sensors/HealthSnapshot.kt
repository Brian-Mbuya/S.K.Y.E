package com.jarvis.app.sensors

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** One night of real sleep, as the watch recorded it: bedtime, wake, length. */
data class SleepNight(val date: LocalDate, val bed: LocalTime, val wake: LocalTime, val minutes: Int)

/**
 * The last read of the watch's health data — what Jarvis keeps between ticks.
 * Stored as a small JSON blob in [SensorStore]; the sensor worker refreshes it,
 * the context and the watch provider read it. Everything nullable: the watch may
 * have synced sleep but not HR, or nothing at all.
 */
data class HealthSnapshot(
    val at: Long,
    val steps: Int?,
    val heartRate: Int?,
    val heartRateAt: Long?,
    val nights: List<SleepNight>,
) {
    /** Last night's sleep length, for the settings readout. */
    val lastSleepMinutes: Int?
        get() = nights.maxByOrNull { it.date }?.minutes

    fun toJson(): String =
        buildJsonObject {
            put("at", at)
            steps?.let { put("steps", it) }
            heartRate?.let { put("hr", it) }
            heartRateAt?.let { put("hrAt", it) }
            put(
                "nights",
                buildJsonArray {
                    for (n in nights) {
                        add(
                            buildJsonObject {
                                put("d", n.date.toString())
                                put("bed", n.bed.toString())
                                put("wake", n.wake.toString())
                                put("min", n.minutes)
                            },
                        )
                    }
                },
            )
        }.toString()

    companion object {
        fun fromJson(text: String): HealthSnapshot? =
            runCatching {
                val o: JsonObject = Json.parseToJsonElement(text).jsonObject
                val nights =
                    o["nights"]?.jsonArray?.mapNotNull { el ->
                        val n = el.jsonObject
                        runCatching {
                            SleepNight(
                                date = LocalDate.parse(n["d"]!!.jsonPrimitive.content),
                                bed = LocalTime.parse(n["bed"]!!.jsonPrimitive.content),
                                wake = LocalTime.parse(n["wake"]!!.jsonPrimitive.content),
                                minutes = n["min"]!!.jsonPrimitive.int,
                            )
                        }.getOrNull()
                    }.orEmpty()
                HealthSnapshot(
                    at = o["at"]!!.jsonPrimitive.long,
                    steps = o["steps"]?.jsonPrimitive?.int,
                    heartRate = o["hr"]?.jsonPrimitive?.int,
                    heartRateAt = o["hrAt"]?.jsonPrimitive?.long,
                    nights = nights,
                )
            }.getOrNull()
    }
}
