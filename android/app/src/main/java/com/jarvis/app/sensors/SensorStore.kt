package com.jarvis.app.sensors

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.sensorStore by preferencesDataStore(name = "sensors")

/**
 * What the sensors remember between runs: the toggles the user set on the
 * Signals screen, and the last battery reading a rate is computed against.
 * Small on purpose — the server holds the history; the phone holds enough to
 * publish the next number.
 */
class SensorStore(private val context: Context) {
    private val batteryEnabledKey = booleanPreferencesKey("battery_enabled")
    private val lastAtKey = longPreferencesKey("battery_last_at")
    private val lastPctKey = intPreferencesKey("battery_last_pct")
    private val lastChargingKey = booleanPreferencesKey("battery_last_charging")
    private val fullSinceKey = longPreferencesKey("battery_full_since")
    private val lastDrainTenthsKey = intPreferencesKey("battery_last_drain_tenths")

    val batteryEnabled: Flow<Boolean> = context.sensorStore.data.map { it[batteryEnabledKey] ?: false }

    /** The last reading published, for the Signals screen to show. */
    val lastReading: Flow<BatteryReading?> =
        context.sensorStore.data.map { p ->
            val at = p[lastAtKey] ?: return@map null
            BatteryReading(at, p[lastPctKey] ?: 0, p[lastChargingKey] ?: false)
        }

    val lastDrainPctPerHour: Flow<Double?> =
        context.sensorStore.data.map { p -> p[lastDrainTenthsKey]?.let { it / 10.0 } }

    suspend fun setBatteryEnabled(enabled: Boolean) {
        context.sensorStore.edit { it[batteryEnabledKey] = enabled }
    }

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
}
