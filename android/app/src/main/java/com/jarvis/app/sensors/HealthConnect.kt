package com.jarvis.app.sensors

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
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

/**
 * Reads the Oraimo watch's sleep / steps / heart rate through Health Connect —
 * the data oraimo health already writes there (docs/JARVIS_ON_WATCH.md, L1).
 * No BLE, no reverse-engineering. Every path is guarded: if Health Connect is
 * absent, not granted, or empty, this reads nothing and never throws.
 *
 * The read is deliberately not on the screen-refresh path — [SensorWorker] runs
 * it on its 15-minute tick and stores a [HealthSnapshot]; the context reads the
 * snapshot, so a screen refresh never hits Health Connect.
 */
object HealthConnect {
    /** What the platform can do here, so the UI knows whether to offer the grant. */
    enum class Status { AVAILABLE, UPDATE_REQUIRED, UNAVAILABLE }

    /** The Play listing for Health Connect, for the "update required" case on Android 13. */
    const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"

    /** The three read scopes we ask for — sleep is the prize, steps and HR confirm. */
    val PERMISSIONS: Set<String> =
        setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(HeartRateRecord::class),
        )

    /** How far back a night's sleep counts toward the rhythm. */
    private const val SLEEP_LOOKBACK_DAYS = 14L

    /** A real night, not a nap: at least three hours, ending in the morning. */
    private const val MIN_SLEEP_MINUTES = 180
    private val WAKE_EARLIEST = LocalTime.of(3, 0)
    private val WAKE_LATEST = LocalTime.of(12, 0)

    fun status(context: Context): Status =
        runCatching {
            when (HealthConnectClient.getSdkStatus(context)) {
                HealthConnectClient.SDK_AVAILABLE -> Status.AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Status.UPDATE_REQUIRED
                else -> Status.UNAVAILABLE
            }
        }.getOrDefault(Status.UNAVAILABLE)

    private fun client(context: Context): HealthConnectClient? =
        if (status(context) != Status.AVAILABLE) null
        else runCatching { HealthConnectClient.getOrCreate(context) }.getOrNull()

    /** Which of [PERMISSIONS] the user has granted, empty if Health Connect is unavailable. */
    suspend fun granted(context: Context): Set<String> =
        runCatching { client(context)?.permissionController?.getGrantedPermissions() }
            .getOrNull()
            .orEmpty()
            .intersect(PERMISSIONS)

    suspend fun hasAny(context: Context): Boolean = granted(context).isNotEmpty()

    /**
     * The current snapshot, or null if there is nothing to read. Only the scopes
     * that are granted are queried; a partial grant still yields what it can.
     */
    suspend fun read(context: Context, zone: ZoneId, now: Instant): HealthSnapshot? {
        val client = client(context) ?: return null
        val granted = granted(context)
        if (granted.isEmpty()) return null

        val sleepGranted = HealthPermission.getReadPermission(SleepSessionRecord::class) in granted
        val stepsGranted = HealthPermission.getReadPermission(StepsRecord::class) in granted
        val hrGranted = HealthPermission.getReadPermission(HeartRateRecord::class) in granted

        val nights = if (sleepGranted) runCatching { readSleep(client, zone, now) }.getOrDefault(emptyList()) else emptyList()
        val steps = if (stepsGranted) runCatching { readStepsToday(client, zone, now) }.getOrNull() else null
        val hr = if (hrGranted) runCatching { readLatestHeartRate(client, now) }.getOrNull() else null

        if (nights.isEmpty() && steps == null && hr == null) return null
        return HealthSnapshot(
            at = now.toEpochMilli(),
            steps = steps,
            heartRate = hr?.first,
            heartRateAt = hr?.second,
            nights = nights,
        )
    }

    /** The main sleep of each of the last [SLEEP_LOOKBACK_DAYS] nights, longest per night. */
    private suspend fun readSleep(client: HealthConnectClient, zone: ZoneId, now: Instant): List<SleepNight> {
        val start = now.minus(Duration.ofDays(SLEEP_LOOKBACK_DAYS))
        val resp =
            client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, now),
                ),
            )
        val byDate = HashMap<LocalDate, SleepNight>()
        for (s in resp.records) {
            val bed = s.startTime.atZone(s.startZoneOffset ?: zone).toLocalTime()
            val endZoned = s.endTime.atZone(s.endZoneOffset ?: zone)
            val wake = endZoned.toLocalTime()
            val date = endZoned.toLocalDate()
            val minutes = Duration.between(s.startTime, s.endTime).toMinutes().toInt()
            if (minutes < MIN_SLEEP_MINUTES) continue
            if (wake < WAKE_EARLIEST || wake > WAKE_LATEST) continue
            val existing = byDate[date]
            if (existing == null || minutes > existing.minutes) {
                byDate[date] = SleepNight(date, bed, wake, minutes)
            }
        }
        return byDate.values.sortedBy { it.date }
    }

    /**
     * Steps between two instants, from whatever app wrote them (phone counter or
     * watch) — the fusion signal for "is he moving during the gym block". Null if
     * Health Connect is unavailable, unpermitted, or has nothing in the window.
     */
    suspend fun stepsBetween(context: Context, start: Instant, end: Instant): Int? {
        if (!end.isAfter(start)) return null
        val client = client(context) ?: return null
        if (HealthPermission.getReadPermission(StepsRecord::class) !in granted(context)) return null
        return runCatching {
            client.aggregate(
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                ),
            )[StepsRecord.COUNT_TOTAL]?.toInt()
        }.getOrNull()
    }

    /** Steps since local midnight, or null if none recorded. */
    private suspend fun readStepsToday(client: HealthConnectClient, zone: ZoneId, now: Instant): Int? {
        val midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        val resp =
            client.aggregate(
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(midnight, now),
                ),
            )
        return resp[StepsRecord.COUNT_TOTAL]?.toInt()
    }

    /** The most recent heart-rate sample in the last 12h: (bpm, when). */
    private suspend fun readLatestHeartRate(client: HealthConnectClient, now: Instant): Pair<Int, Long>? {
        val start = now.minus(Duration.ofHours(12))
        val resp =
            client.readRecords(
                ReadRecordsRequest(
                    recordType = HeartRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, now),
                ),
            )
        val latest = resp.records.flatMap { it.samples }.maxByOrNull { it.time } ?: return null
        return latest.beatsPerMinute.toInt() to latest.time.toEpochMilli()
    }
}
