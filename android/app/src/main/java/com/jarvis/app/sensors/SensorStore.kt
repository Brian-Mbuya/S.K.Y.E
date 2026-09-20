package com.jarvis.app.sensors

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.sensorStore by preferencesDataStore(name = "sensors")

/**
 * The signals the phone can observe (v5 phase 3). Each maps to a source on
 * the context bus. Four, and nothing that needs a coordinate: the place is a
 * category the owner named a Wi-Fi network with, never where the phone is.
 *
 * [key] is the DataStore key and is kept across renames so a toggle set under
 * an earlier build stays set.
 */
enum class Sensor(val key: String, val source: String, val title: String, val detail: String) {
    BATTERY("battery", "device", "Battery", "Level, charging, drain rate"),
    PLACE("wifi", "place", "Place", "Wi-Fi name only"),
    SCREEN("screen", "screen", "Screen", "On/off and how long"),
    MPESA("notifications", "finance", "M-Pesa", "Amounts from notifications, never the message"),
}

/**
 * What the sensors remember between runs: which are on, the last battery
 * reading a rate is computed against, the Wi-Fi → place table, the last place
 * seen, and how often each alert has been dismissed. Small on purpose — the
 * server holds the history; the phone holds enough to publish the next number.
 */
class SensorStore(private val context: Context) {
    private val lastAtKey = longPreferencesKey("battery_last_at")
    private val lastPctKey = intPreferencesKey("battery_last_pct")
    private val lastChargingKey = booleanPreferencesKey("battery_last_charging")
    private val fullSinceKey = longPreferencesKey("battery_full_since")
    private val lastDrainTenthsKey = intPreferencesKey("battery_last_drain_tenths")
    private val placesKey = stringPreferencesKey("wifi_places")
    private val lastPlaceKey = stringPreferencesKey("last_place")
    private val lastPlaceAtKey = longPreferencesKey("last_place_at")
    private val whitelistAskedKey = booleanPreferencesKey("battery_whitelist_asked")

    private fun enabledKey(sensor: Sensor) = booleanPreferencesKey("${sensor.key}_enabled")

    private fun dismissalsKey(action: String) = intPreferencesKey("dismissed_$action")

    fun enabled(sensor: Sensor): Flow<Boolean> =
        context.sensorStore.data.map { it[enabledKey(sensor)] ?: false }

    suspend fun isEnabled(sensor: Sensor): Boolean = enabled(sensor).first()

    suspend fun setEnabled(sensor: Sensor, on: Boolean) {
        context.sensorStore.edit { it[enabledKey(sensor)] = on }
    }

    suspend fun anyEnabled(): Boolean = Sensor.entries.any { isEnabled(it) }

    /** The last reading published, for the settings sheet to show. */
    val lastReading: Flow<BatteryReading?> =
        context.sensorStore.data.map { p ->
            val at = p[lastAtKey] ?: return@map null
            BatteryReading(at, p[lastPctKey] ?: 0, p[lastChargingKey] ?: false)
        }

    val lastDrainPctPerHour: Flow<Double?> =
        context.sensorStore.data.map { p -> p[lastDrainTenthsKey]?.let { it / 10.0 } }

    suspend fun previousReading(): BatteryReading? = lastReading.first()

    suspend fun fullSince(): Long? = context.sensorStore.data.map { it[fullSinceKey] }.first()

    suspend fun remember(reading: BatteryReading, fullSince: Long?, drainPctPerHour: Double?) {
        context.sensorStore.edit { p ->
            p[lastAtKey] = reading.atMillis
            p[lastPctKey] = reading.pct
            p[lastChargingKey] = reading.charging
            if (fullSince == null) p.remove(fullSinceKey) else p[fullSinceKey] = fullSince
            if (drainPctPerHour == null) {
                p.remove(lastDrainTenthsKey)
            } else {
                p[lastDrainTenthsKey] = (drainPctPerHour * 10).toInt()
            }
        }
    }

    // --- places: a Wi-Fi name → one of the server's closed place categories -----

    /** SSID → place category (HOSTEL, CAMPUS, LIBRARY …). Edited in Settings. */
    val places: Flow<Map<String, String>> =
        context.sensorStore.data.map { p -> decodePlaces(p[placesKey]) }

    suspend fun placeFor(ssid: String?): String? = ssid?.let { places.first()[it] }

    suspend fun setPlace(ssid: String, place: String) {
        context.sensorStore.edit { p ->
            val current = decodePlaces(p[placesKey]).toMutableMap()
            current[ssid] = place
            p[placesKey] = encodePlaces(current)
        }
    }

    suspend fun removePlace(ssid: String) {
        context.sensorStore.edit { p ->
            val current = decodePlaces(p[placesKey]).toMutableMap()
            current.remove(ssid)
            p[placesKey] = encodePlaces(current)
        }
    }

    /** The place last published, with when — the kicker on the screen reads it. */
    val lastPlace: Flow<Pair<String, Long>?> =
        context.sensorStore.data.map { p ->
            val place = p[lastPlaceKey] ?: return@map null
            place to (p[lastPlaceAtKey] ?: 0L)
        }

    suspend fun rememberPlace(place: String, atMillis: Long) {
        context.sensorStore.edit { p ->
            p[lastPlaceKey] = place
            p[lastPlaceAtKey] = atMillis
        }
    }

    // --- alerts: three dismissals of the same rule disable it -------------------

    suspend fun dismissals(action: String): Int =
        context.sensorStore.data.map { it[dismissalsKey(action)] ?: 0 }.first()

    /** Count one more dismissal of [action]; returns the new total. */
    suspend fun recordDismissal(action: String): Int {
        var total = 0
        context.sensorStore.edit { p ->
            total = (p[dismissalsKey(action)] ?: 0) + 1
            p[dismissalsKey(action)] = total
        }
        return total
    }

    // --- onboarding -------------------------------------------------------------

    /** Whether the battery-optimisation whitelist has been asked for once. */
    suspend fun whitelistAsked(): Boolean =
        context.sensorStore.data.map { it[whitelistAskedKey] ?: false }.first()

    suspend fun markWhitelistAsked() {
        context.sensorStore.edit { it[whitelistAskedKey] = true }
    }

    private fun decodePlaces(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
                val json = JSONObject(raw)
                json.keys().asSequence().associateWith { json.getString(it) }
            }
            .getOrDefault(emptyMap())
    }

    private fun encodePlaces(map: Map<String, String>): String =
        JSONObject().apply { map.forEach { (k, v) -> put(k, v) } }.toString()
}
