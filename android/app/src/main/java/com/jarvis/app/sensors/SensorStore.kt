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

/** The sensors the phone can run. Each maps to a source on the context bus. */
enum class Sensor(val key: String, val source: String, val title: String, val detail: String) {
    BATTERY("battery", "device", "Battery", "Level, charge state, drain rate"),
    WIFI("wifi", "wifi", "Wi-Fi network", "Network name — becomes a place"),
    LOCATION("location", "location", "Location", "Where the phone is, from the OS"),
    USAGE("usage", "app_usage", "Screen time", "Which app, how long"),
    SCREEN("screen", "screen", "Screen", "On or off"),
    NOTIFICATIONS("notifications", "notifications", "Notifications", "M-Pesa first; every app once granted"),
}

/**
 * What the sensors remember between runs: which are on, the last battery
 * reading a rate is computed against, and the Wi-Fi → place table. Small on
 * purpose — the server holds the history; the phone holds enough to publish
 * the next number.
 */
class SensorStore(private val context: Context) {
    private val lastAtKey = longPreferencesKey("battery_last_at")
    private val lastPctKey = intPreferencesKey("battery_last_pct")
    private val lastChargingKey = booleanPreferencesKey("battery_last_charging")
    private val fullSinceKey = longPreferencesKey("battery_full_since")
    private val lastDrainTenthsKey = intPreferencesKey("battery_last_drain_tenths")
    private val placesKey = stringPreferencesKey("wifi_places")

    private fun enabledKey(sensor: Sensor) = booleanPreferencesKey("${sensor.key}_enabled")

    fun enabled(sensor: Sensor): Flow<Boolean> =
        context.sensorStore.data.map { it[enabledKey(sensor)] ?: false }

    suspend fun isEnabled(sensor: Sensor): Boolean = enabled(sensor).first()

    suspend fun setEnabled(sensor: Sensor, on: Boolean) {
        context.sensorStore.edit { it[enabledKey(sensor)] = on }
    }

    /** Kept for the callers that only ever asked about the first sensor. */
    val batteryEnabled: Flow<Boolean> = enabled(Sensor.BATTERY)

    suspend fun setBatteryEnabled(enabled: Boolean) = setEnabled(Sensor.BATTERY, enabled)

    /** The last reading published, for the Signals screen to show. */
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

    /** SSID → place category (HOSTEL, CAMPUS, LIBRARY …). Edited on Signals. */
    val places: Flow<Map<String, String>> =
        context.sensorStore.data.map { p -> decodePlaces(p[placesKey]) }

    suspend fun placeFor(ssid: String?): String? =
        ssid?.let { places.first()[it] }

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
