package com.jarvis.app.sensors

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

private val Context.sensorStore by preferencesDataStore(
    name = "sensors",
    // A file half-written when the phone died (seen 2026-11-23: "invalid tag (zero)") starts fresh; never a crash at every open.
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { androidx.datastore.preferences.core.emptyPreferences() },
)

/**
 * The signals the phone can observe (v5 phase 3, widened 2026-09-20). Each
 * maps to a source on the context bus. The place is a category the owner
 * named — a Wi-Fi network or a spot on the map — and, under Full Context
 * Mode, the coordinates go up too so the map can be named from history.
 *
 * [key] is the DataStore key and is kept across renames so a toggle set under
 * an earlier build stays set.
 */
enum class Sensor(val key: String, val source: String, val title: String, val detail: String) {
    BATTERY("battery", "device", "Battery", "Level, charging, drain rate"),
    PLACE("wifi", "place", "Place", "Wi-Fi name or a named spot on the map"),
    LOCATION("location", "location", "Location", "Actual coordinates, from the OS"),
    SCREEN("screen", "screen", "Screen", "On/off and how long"),
    MPESA("notifications", "finance", "M-Pesa", "Every transaction, parsed; the message stays here"),
    MESSAGES("messages", "notifications", "Messages", "WhatsApp, SMS, Telegram — for what matters"),
}

/**
 * What the sensors remember between runs: which are on, the last battery
 * reading a rate is computed against, the place tables, the last place seen,
 * which nudges have already been shown, and how often each alert has been
 * dismissed. Small on purpose — the server holds the history; the phone holds
 * enough to publish the next number.
 */
class SensorStore(private val context: Context) {
    private val lastAtKey = longPreferencesKey("battery_last_at")
    private val lastPctKey = intPreferencesKey("battery_last_pct")
    private val lastChargingKey = booleanPreferencesKey("battery_last_charging")
    private val fullSinceKey = longPreferencesKey("battery_full_since")
    private val lastDrainTenthsKey = intPreferencesKey("battery_last_drain_tenths")
    private val placesKey = stringPreferencesKey("wifi_places")
    private val spotsKey = stringPreferencesKey("map_places")
    private val lastPlaceKey = stringPreferencesKey("last_place")
    private val lastPlaceAtKey = longPreferencesKey("last_place_at")
    private val saidPlaceKey = stringPreferencesKey("said_place")
    private val saidPlaceAtKey = longPreferencesKey("said_place_at")
    private val whitelistAskedKey = booleanPreferencesKey("battery_whitelist_asked")
    // v2 (2026-09-23): a new key, so the first run after the ledger learned to
    // merge a purchase with its Fuliza notice re-reads the inbox and repairs them.
    private val backfillAtKey = longPreferencesKey("mpesa_backfill_at_v2")
    private val dailyBudgetKey = doublePreferencesKey("budget_daily_kes")
    private val weeklyBudgetKey = doublePreferencesKey("budget_weekly_kes")
    private val ringtoneKey = stringPreferencesKey("alarm_ringtone")
    // New key deliberately ignores the old seeded routine stored by earlier builds.
    // Future routine input is opt-in and must be written through setRoutineJson().
    private val routineKey = stringPreferencesKey("user_routine_json")
    private val nagsKey = booleanPreferencesKey("nags_enabled")
    private val signalsDefaultedKey = booleanPreferencesKey("signals_defaulted_v1")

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

    // --- spots: a point on the map → a place category ------------------------------

    val spots: Flow<List<NamedSpot>> = context.sensorStore.data.map { p -> decodeSpots(p[spotsKey]) }

    suspend fun addSpot(spot: NamedSpot) {
        context.sensorStore.edit { p ->
            val current = decodeSpots(p[spotsKey]).filterNot { it.label == spot.label }
            p[spotsKey] = encodeSpots(current + spot)
        }
    }

    suspend fun removeSpot(label: String) {
        context.sensorStore.edit { p -> p[spotsKey] = encodeSpots(decodeSpots(p[spotsKey]).filterNot { it.label == label }) }
    }

    /** The place last published, with when — the kicker on the screen reads it. */
    val lastPlace: Flow<Pair<String, Long>?> =
        context.sensorStore.data.map { p ->
            val place = p[lastPlaceKey] ?: return@map null
            place to (p[lastPlaceAtKey] ?: 0L)
        }

    /** Where he said he is ("I'm here", "I'm at the library"), and when: it outranks a guess for a while. */
    val manualPlace: Flow<Pair<String, Long>?> =
        context.sensorStore.data.map { p ->
            val place = p[saidPlaceKey] ?: return@map null
            place to (p[saidPlaceAtKey] ?: 0L)
        }

    suspend fun setManualPlace(place: String, atMillis: Long) {
        context.sensorStore.edit { p ->
            p[saidPlaceKey] = place
            p[saidPlaceAtKey] = atMillis
        }
        rememberPlace(place, atMillis)
    }

    /** "Not sure" (2026-10-29): forget where he was said or seen to be, so nothing claims a place on old evidence. */
    suspend fun forgetPlace() {
        context.sensorStore.edit { p ->
            p.remove(saidPlaceKey)
            p.remove(saidPlaceAtKey)
            p.remove(lastPlaceKey)
            p.remove(lastPlaceAtKey)
            p.remove(pendingPlaceKey)
            p.remove(pendingPlaceAtKey)
        }
    }

    private val pendingPlaceKey = stringPreferencesKey("pending_place")
    private val pendingPlaceAtKey = longPreferencesKey("pending_place_at")

    /** A place seen but not yet held long enough to count ([com.jarvis.app.brain.PlaceDwell]). */
    val pendingPlace: Flow<Pair<String, Long>?> =
        context.sensorStore.data.map { p -> p[pendingPlaceKey]?.let { it to (p[pendingPlaceAtKey] ?: 0L) } }

    suspend fun setPendingPlace(pending: Pair<String, Long>?) {
        context.sensorStore.edit { p ->
            if (pending == null) {
                p.remove(pendingPlaceKey)
                p.remove(pendingPlaceAtKey)
            } else {
                p[pendingPlaceKey] = pending.first
                p[pendingPlaceAtKey] = pending.second
            }
        }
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

    // --- M-Pesa backfill --------------------------------------------------------

    suspend fun backfillAt(): Long? = context.sensorStore.data.map { it[backfillAtKey] }.first()

    suspend fun setBackfillAt(millis: Long) {
        context.sensorStore.edit { it[backfillAtKey] = millis }
    }

    // --- money: his budgets ---------------------------------------------------------

    val budgets: Flow<Budgets> =
        context.sensorStore.data.map { p ->
            Budgets(dailyKes = p[dailyBudgetKey] ?: 150.0, weeklyKes = p[weeklyBudgetKey] ?: 1000.0)
        }

    suspend fun setBudgets(budgets: Budgets) {
        context.sensorStore.edit { p ->
            p[dailyBudgetKey] = budgets.dailyKes
            p[weeklyBudgetKey] = budgets.weeklyKes
        }
    }

    // --- alarms: the ringtone he chose ------------------------------------------------

    /** A content URI, or null for the system's default alarm sound. */
    val alarmRingtone: Flow<String?> = context.sensorStore.data.map { it[ringtoneKey] }

    suspend fun setAlarmRingtone(uri: String?) {
        context.sensorStore.edit { p -> if (uri == null) p.remove(ringtoneKey) else p[ringtoneKey] = uri }
    }

    // --- the routine, and whether to nag ------------------------------------------------

    /** No personal routine is assumed. Only an explicit user-supplied JSON value enables it. */
    val routine: Flow<Routine> = context.sensorStore.data.map { p -> p[routineKey]?.let { Routine.fromJson(it) } ?: Routine() }

    suspend fun setRoutineJson(json: String) {
        context.sensorStore.edit { it[routineKey] = json }
    }

    /** What he told Skye and named, as stored: his week, his places, his Wi-Fi names, his budgets (PhoneMemory). */
    suspend fun memory(): Map<String, String> {
        val p = context.sensorStore.data.first()
        return buildMap {
            p[routineKey]?.let { put("routine", it) }
            p[spotsKey]?.let { put("spots", it) }
            p[placesKey]?.let { put("places", it) }
            p[dailyBudgetKey]?.let { put("budget_daily", it.toString()) }
            p[weeklyBudgetKey]?.let { put("budget_weekly", it.toString()) }
            // Which signals he turned on or off: a reinstall keeps his privacy choices (2026-10-27).
            Sensor.entries.forEach { s -> p[enabledKey(s)]?.let { put("signal:${s.key}", it.toString()) } }
        }
    }

    /** Put back what [memory] gave, for each key the phone has nothing for yet: a reinstall never overwrites what he set since. */
    suspend fun restoreMemory(saved: Map<String, String>) {
        context.sensorStore.edit { p ->
            saved["routine"]?.let { if (p[routineKey] == null) p[routineKey] = it }
            saved["spots"]?.let { if (p[spotsKey] == null) p[spotsKey] = it }
            saved["places"]?.let { if (p[placesKey] == null) p[placesKey] = it }
            saved["budget_daily"]?.toDoubleOrNull()?.let { if (p[dailyBudgetKey] == null) p[dailyBudgetKey] = it }
            saved["budget_weekly"]?.toDoubleOrNull()?.let { if (p[weeklyBudgetKey] == null) p[weeklyBudgetKey] = it }
            Sensor.entries.forEach { s -> saved["signal:${s.key}"]?.toBooleanStrictOrNull()?.let { if (p[enabledKey(s)] == null) p[enabledKey(s)] = it } }
        }
    }

    /**
     * Put back what a saved copy has and the phone lost (2026-11-25: a store that started fresh on 23 Nov lost his home,
     * the gym, Hillside, church and Rotaract, so Skye said "PLACE UNKNOWN" at home and never saw him at the gym). Fills
     * empty keys as [restoreMemory] does, and adds each saved spot with no spot of the same place within 100 m, and each
     * saved Wi-Fi name not named here. Nothing he named since is changed. Returns how many places came back.
     */
    suspend fun mergeMemory(saved: Map<String, String>): Int {
        restoreMemory(saved)
        var added = 0
        context.sensorStore.edit { p ->
            saved["spots"]?.let { old ->
                val have = runCatching { JSONArray(p[spotsKey] ?: "[]") }.getOrElse { JSONArray() }
                val mine = (0 until have.length()).map { have.getJSONObject(it) }
                val theirs = runCatching { JSONArray(old) }.getOrElse { JSONArray() }
                for (i in 0 until theirs.length()) {
                    val o = theirs.getJSONObject(i)
                    val near = mine.any { m -> m.optString("place") == o.optString("place") && metres(m.optDouble("lat"), m.optDouble("lon"), o.optDouble("lat"), o.optDouble("lon")) < 100.0 }
                    val same = mine.any { m -> m.optString("label").equals(o.optString("label"), ignoreCase = true) }
                    if (!near && !same) { have.put(o); added++ }
                }
                if (added > 0) p[spotsKey] = have.toString()
            }
            saved["places"]?.let { old ->
                val have = runCatching { JSONObject(p[placesKey] ?: "{}") }.getOrElse { JSONObject() }
                val theirs = runCatching { JSONObject(old) }.getOrElse { JSONObject() }
                var n = 0
                theirs.keys().forEach { k -> if (!have.has(k)) { have.put(k, theirs.getString(k)); n++ } }
                if (n > 0) { p[placesKey] = have.toString(); added += n }
            }
        }
        return added
    }

    private fun metres(a: Double, b: Double, c: Double, d: Double): Double {
        val x = Math.toRadians(d - b) * Math.cos(Math.toRadians((a + c) / 2))
        val y = Math.toRadians(c - a)
        return Math.sqrt(x * x + y * y) * 6_371_000.0
    }

    /**
     * A fresh install turns every signal on (2026-10-27, Brian: "when you just put it in the phone it can run
     * autonomously"; ADR 0012, Full Context Mode). Only a signal never set is turned on, once: one he turned off stays off.
     */
    suspend fun signalsOnByDefault() {
        context.sensorStore.edit { p ->
            if (p[signalsDefaultedKey] == true) return@edit
            Sensor.entries.forEach { s -> if (p[enabledKey(s)] == null) p[enabledKey(s)] = true }
            p[signalsDefaultedKey] = true
        }
    }

    /** When he last said "Keep" to a rhythm adjustment for a field, so it is not re-proposed at once. */
    private fun adjustKeptKey(field: String) = longPreferencesKey("adjust_kept_$field")

    suspend fun adjustKeptAt(field: String): Long? =
        context.sensorStore.data.map { it[adjustKeptKey(field)] }.first()

    suspend fun keepAdjust(field: String) {
        context.sensorStore.edit { it[adjustKeptKey(field)] = System.currentTimeMillis() }
    }

    val nagsEnabled: Flow<Boolean> = context.sensorStore.data.map { it[nagsKey] ?: true }

    // --- the wrist (2026-09-23) -------------------------------------------------------

    private val brainUploadKey = longPreferencesKey("brain_upload_at")
    private val homeSeenKey = longPreferencesKey("home_seen_at")
    private val placeFixesKey = stringPreferencesKey("place_fixes")

    /**
     * Where each named place actually is, learned (2026-09-23): a sharp fix taken
     * while the phone is on a Wi-Fi he named. Up to twelve per place; the mean is
     * the place's centre. Nothing is assumed — only what the phone saw. It gives
     * the walking-time ceiling ([com.jarvis.app.brain.PlaceAreas.priors]) for
     * places he never pinned on a map.
     */
    suspend fun learnedPlaces(): List<NamedSpot> =
        decodePlaceFixes(context.sensorStore.data.map { it[placeFixesKey] }.first()).mapNotNull { (place, fixes) ->
            if (fixes.size < 2) return@mapNotNull null
            NamedSpot("learned · ${place.lowercase()}", fixes.map { it.first }.average(), fixes.map { it.second }.average(), 120, place)
        }

    suspend fun learnPlaceFix(place: String, lat: Double, lon: Double) {
        context.sensorStore.edit { p ->
            val all = decodePlaceFixes(p[placeFixesKey]).toMutableMap()
            all[place] = ((all[place] ?: emptyList()) + (lat to lon)).takeLast(12)
            p[placeFixesKey] =
                JSONObject().apply {
                    all.forEach { (k, v) -> put(k, JSONArray().apply { v.forEach { (a, b) -> put(JSONArray().apply { put(a); put(b) }) } }) }
                }.toString()
        }
    }

    private val venueFixesKey = stringPreferencesKey("venue_fixes")
    private val venueLearnedKey = stringPreferencesKey("venue_learned_on")

    /**
     * Where each lecture room is, learned (2026-09-23): one sharp fix per class
     * occurrence, taken while it runs ([com.jarvis.app.brain.VenueBook]). Keyed
     * by the room's normalised name; twelve per room at most.
     */
    suspend fun learnedVenues(): Map<String, NamedSpot> =
        decodePlaceFixes(context.sensorStore.data.map { it[venueFixesKey] }.first()).mapNotNull { (key, fixes) ->
            com.jarvis.app.brain.VenueBook.centre(key, fixes)?.let { key to it }
        }.toMap()

    /** Record one fix for [venueKey], at most once per [occurrence] (the class id). */
    suspend fun learnVenueFix(venueKey: String, occurrence: String, lat: Double, lon: Double) {
        context.sensorStore.edit { p ->
            val seen = p[venueLearnedKey].orEmpty().split('|').filter { it.isNotBlank() }
            if (occurrence in seen) return@edit
            val all = decodePlaceFixes(p[venueFixesKey]).toMutableMap()
            all[venueKey] = ((all[venueKey] ?: emptyList()) + (lat to lon)).takeLast(12)
            p[venueFixesKey] =
                JSONObject().apply {
                    all.forEach { (k, v) -> put(k, JSONArray().apply { v.forEach { (a, b) -> put(JSONArray().apply { put(a); put(b) }) } }) }
                }.toString()
            p[venueLearnedKey] = (seen + occurrence).takeLast(60).joinToString("|")
        }
    }

    private fun decodePlaceFixes(raw: String?): Map<String, List<Pair<Double, Double>>> =
        runCatching {
            val o = JSONObject(raw ?: return emptyMap())
            o.keys().asSequence().associateWith { k ->
                val arr = o.getJSONArray(k)
                (0 until arr.length()).map { i -> arr.getJSONArray(i).let { it.getDouble(0) to it.getDouble(1) } }
            }
        }.getOrDefault(emptyMap())

    suspend fun brainUploadAt(): Long? = context.sensorStore.data.map { it[brainUploadKey] }.first()

    suspend fun setBrainUploadAt(millis: Long) {
        context.sensorStore.edit { it[brainUploadKey] = millis }
    }

    /** When Jarvis was last seen as the default home app — the watchdog's launcher check. */
    suspend fun homeSeenAt(): Long? = context.sensorStore.data.map { it[homeSeenKey] }.first()

    suspend fun setHomeSeenAt(millis: Long) {
        context.sensorStore.edit { it[homeSeenKey] = millis }
    }

    private val wristStatusKey = booleanPreferencesKey("wrist_status_line")
    private val watchLinkKey = booleanPreferencesKey("watch_link_service")

    /** Whether the watch's music screen carries Jarvis's status line. On unless he turns it off. */
    suspend fun wristStatusOn(): Boolean = context.sensorStore.data.map { it[wristStatusKey] ?: true }.first()

    suspend fun setWristStatus(on: Boolean) {
        context.sensorStore.edit { it[wristStatusKey] = on }
    }

    /** Whether a quiet foreground service keeps the watch link (and Jarvis) alive. On unless he turns it off. */
    val watchLinkOn: Flow<Boolean> = context.sensorStore.data.map { it[watchLinkKey] ?: true }

    suspend fun setWatchLink(on: Boolean) {
        context.sensorStore.edit { it[watchLinkKey] = on }
    }

    suspend fun setNagsEnabled(on: Boolean) {
        context.sensorStore.edit { it[nagsKey] = on }
    }

    // --- the watch's health data, via Health Connect --------------------------------

    private val healthKey = stringPreferencesKey("health_snapshot")

    /** The last read of the watch's sleep/steps/HR, or null if nothing has been read. */
    val healthSnapshot: Flow<HealthSnapshot?> =
        context.sensorStore.data.map { p -> p[healthKey]?.let { HealthSnapshot.fromJson(it) } }

    suspend fun setHealthSnapshot(snapshot: HealthSnapshot) {
        context.sensorStore.edit { it[healthKey] = snapshot.toJson() }
    }

    // --- the watch's BLE address (once he pairs it in settings) ----------------------

    private val watchMacKey = stringPreferencesKey("watch_mac")

    /** The chosen watch's Bluetooth MAC, or null until he connects one. */
    val watchMac: Flow<String?> = context.sensorStore.data.map { it[watchMacKey] }

    suspend fun setWatchMac(mac: String?) {
        context.sensorStore.edit { p -> if (mac == null) p.remove(watchMacKey) else p[watchMacKey] = mac }
    }

    /** A one-shot synchronous read for the BLE layer, which starts outside a coroutine. */
    fun watchMacBlocking(): String? = runBlocking { watchMac.first() }

    // --- observed motion, from Activity Recognition ---------------------------------

    private val motionKey = stringPreferencesKey("motion")
    private val motionAtKey = longPreferencesKey("motion_at")

    /** The last observed movement (a Movement name) and when, or null if none. */
    val motion: Flow<Pair<String, Long>?> =
        context.sensorStore.data.map { p -> p[motionKey]?.let { it to (p[motionAtKey] ?: 0L) } }

    suspend fun setMotion(name: String, atMillis: Long) {
        context.sensorStore.edit { it[motionKey] = name; it[motionAtKey] = atMillis }
    }

    // --- the gym checklist -----------------------------------------------------

    private fun gymDoneKey(date: java.time.LocalDate) = stringPreferencesKey("gym_done_$date")

    /** Which of the day's exercises he ticked, by index into the workout. */
    fun gymDone(date: java.time.LocalDate): Flow<Set<Int>> =
        context.sensorStore.data.map { p -> p[gymDoneKey(date)]?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet() ?: emptySet() }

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

    private fun decodeSpots(raw: String?): List<NamedSpot> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
                val array = JSONArray(raw)
                (0 until array.length()).map { i ->
                    val o = array.getJSONObject(i)
                    NamedSpot(o.getString("label"), o.getDouble("lat"), o.getDouble("lon"), o.optInt("radius", 150), o.getString("place"))
                }
            }
            .getOrDefault(emptyList())
    }

    private fun encodeSpots(spots: List<NamedSpot>): String =
        JSONArray().apply {
                spots.forEach { s ->
                    put(JSONObject().apply { put("label", s.label); put("lat", s.lat); put("lon", s.lon); put("radius", s.radiusM); put("place", s.place) })
                }
            }
            .toString()
}
