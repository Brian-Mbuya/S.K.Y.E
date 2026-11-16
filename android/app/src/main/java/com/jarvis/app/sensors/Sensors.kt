package com.jarvis.app.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Readers for the signals beyond the battery (v5 phase 3). Each returns the
 * feature map for one context-bus event, or null when the reading is
 * unavailable — permission missing, radio off, nothing known — because
 * "unknown" is a real answer and zero is a lie.
 *
 * The place is a category — the one the owner gave a Wi-Fi name or a spot on
 * the map. Under Full Context Mode (ADR 0012) the coordinates go up too: it is
 * the owner's phone reporting to the owner's server, and the map is how a
 * place gets named from where he actually was.
 */
object Sensors {
    // --- Location -----------------------------------------------------------------
    /** The last fix the OS holds, with its age. Null without the permission or a fix. */
    @SuppressLint("MissingPermission")
    fun lastLocation(context: Context): Fix? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers =
            buildList {
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
        // The fix to believe, not merely the newest (FixPick, 2026-11-15): a fresh cell guess at ±2.3 km
        // must not outrank a three-minute-old GPS fix, and the passively heard fixes count too.
        val candidates =
            providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .map { Fix(it.latitude, it.longitude, it.accuracy.toInt(), it.time, it.provider ?: "unknown") } +
                listOfNotNull(Flp.passiveLast(context))
        return FixPick.best(candidates, System.currentTimeMillis())
    }

    /**
     * One fresh fix, asked for now, when a class is close enough that a
     * stale one would mislead — never a continuous stream. Waits at most
     * [timeoutMs]; falls back to the last known fix.
     */
    @SuppressLint("MissingPermission")
    suspend fun freshLocation(context: Context, timeoutMs: Long = 12_000L, moving: Boolean = false): Fix? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val bar = if (moving) MOVING_M else SHARP_M
        // Play Services' fused engine first (2026-11-15): GPS, Wi-Fi, cell and the motion sensors blended,
        // the engine the ±2.3 km framework guesses never had. Null where Play is absent; the framework then.
        val fused =
            Flp.current(context, timeoutMs)
                ?.let { Fix(it.latitude, it.longitude, it.accuracy.toInt(), it.time, "flp") }
        if (fused != null && fused.accuracyM in 1..bar.toInt()) return fused
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return fused ?: lastLocation(context)
        if (Build.VERSION.SDK_INT < 30) return fused ?: lastLocation(context)
        val provider =
            when {
                Build.VERSION.SDK_INT >= 31 && manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                else -> return lastLocation(context)
            }
        // Ask for the sharp kind (2026-09-23): the default request on this Tecno
        // came back as the cell tower's ±2.3 km guess all afternoon in the library.
        // When the fused engine already answered (roughly), its radios were just asked: skip straight to GPS.
        val first = if (fused != null) null else current(context, manager, provider, timeoutMs)
        // Still rough, and the sky is reachable: one try on GPS itself.
        // Half of a week's fixes sat at exactly ±100 m, which counted as sharp (2026-11-04): while he moves, past ±50 m tries
        // GPS too, at most every three minutes. Still, the old bar holds, so no constant GPS.
        val now = System.currentTimeMillis()
        val better =
            if ((first == null || first.accuracy > bar) && (!moving || now - lastGpsTry >= GPS_EVERY_MS) && provider != LocationManager.GPS_PROVIDER && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lastGpsTry = now
                current(context, manager, LocationManager.GPS_PROVIDER, GPS_TIMEOUT_MS)
            } else null
        val best =
            (listOfNotNull(first, better).map { Fix(it.latitude, it.longitude, it.accuracy.toInt(), it.time, it.provider ?: provider) } + listOfNotNull(fused))
                .minByOrNull { it.accuracyM }
        return best ?: lastLocation(context)
    }

    /** Sharp enough to name a building; anything rougher is worth one more try. */
    const val SHARP_M = 100f
    private const val MOVING_M = 50f
    private const val GPS_TIMEOUT_MS = 20_000L
    private const val GPS_EVERY_MS = 3 * 60_000L
    @Volatile private var lastGpsTry = 0L

    @SuppressLint("MissingPermission")
    private suspend fun current(context: Context, manager: LocationManager, provider: String, timeoutMs: Long): android.location.Location? =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
                val signal = android.os.CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    val executor = ContextCompat.getMainExecutor(context)
                    val done: (android.location.Location?) -> Unit = { location -> if (cont.isActive) cont.resume(location) {} }
                    if (Build.VERSION.SDK_INT >= 31) {
                        val request =
                            android.location.LocationRequest.Builder(0L)
                                .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                                .setDurationMillis(timeoutMs)
                                .build()
                        manager.getCurrentLocation(provider, request, signal, executor) { done(it) }
                    } else {
                        manager.getCurrentLocation(provider, signal, executor) { done(it) }
                    }
                }.onFailure { if (cont.isActive) cont.resume(null) {} }
            }
        }

    data class Fix(val lat: Double, val lon: Double, val accuracyM: Int, val atMillis: Long, val provider: String) {
        fun features(nowMillis: Long): JsonObject =
            JsonObject(
                mapOf(
                    "location_known" to JsonPrimitive(true),
                    "lat" to JsonPrimitive(lat),
                    "lon" to JsonPrimitive(lon),
                    "accuracy_m" to JsonPrimitive(accuracyM),
                    "fix_age_minutes" to JsonPrimitive(((nowMillis - atMillis) / 60_000L).toInt().coerceAtLeast(0)),
                    "provider" to JsonPrimitive(provider),
                )
            )
    }

    // --- Place --------------------------------------------------------------------
    /** The current network's name, or null when Android will not say. */
    /** The access point he is joined to and those the phone last saw around him, strongest first ([com.jarvis.app.brain.WifiPrints]). */
    data class WifiSeen(val connected: String?, val around: List<String>)

    /** The access points around him, from the phone's own last scan. They stay on the phone. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun wifiSeen(context: Context, ask: Boolean = false): WifiSeen? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        if (!wifi.isWifiEnabled) return null
        // Android throttles this; the answer lands in the next read. Only while he is moving or looking.
        if (ask) runCatching { wifi.startScan() }
        val connected = wifi.connectionInfo?.bssid?.lowercase()?.takeUnless { it.isBlank() || it == "02:00:00:00:00:00" }
        val around = runCatching { wifi.scanResults }.getOrNull().orEmpty().filter { it.level >= -85 }.sortedByDescending { it.level }.take(20).mapNotNull { it.BSSID?.lowercase() }
        return WifiSeen(connected, around)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun currentSsid(context: Context): String? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        if (!wifi.isWifiEnabled) return null
        return wifi.connectionInfo?.ssid?.trim('"')?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
    }

    // --- Usage --------------------------------------------------------------------
    /** The special-access grant, checked the way the OS checks it. */
    fun usageAccessGranted(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode =
            if (Build.VERSION.SDK_INT >= 29) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Minutes per category in the last [windowMinutes], plus the foreground
     * app. Published on the `screen` source next to the on/off reading.
     *
     * Cut from the usage *events* ([UsageWindow]): `queryUsageStats` returned
     * today's whole daily bucket, so until 2026-09-24 these "30 minute" numbers
     * were minutes since about 03:00. `usage_basis = events` marks the readings
     * that are real windows, for the phone and the Dell alike.
     */
    fun readUsage(context: Context, windowMinutes: Int = 30, nowMillis: Long = System.currentTimeMillis()): JsonObject? {
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val start = nowMillis - windowMinutes * 60_000L
        val marks = usageMarks(manager, start, nowMillis) ?: return null
        val byCategory = UsageWindow.millisByPackage(marks, start, nowMillis).entries.groupBy({ categoryOf(it.key) }, { it.value }).mapValues { it.value.sum() }
        val minutes = { key: String -> ((byCategory[key] ?: 0L) / 60_000L).toInt() }
        val map = mutableMapOf<String, JsonPrimitive>()
        map["screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("social") + minutes("study") + minutes("other"))
        map["social_screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("social"))
        map["study_screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("study"))
        map["usage_basis"] = JsonPrimitive(USAGE_BASIS_EVENTS)
        UsageWindow.lastInFront(marks, start, nowMillis)?.let {
            map["foreground_app"] = JsonPrimitive(it)
            map["foreground_category"] = JsonPrimitive(categoryOf(it))
        }
        return JsonObject(map)
    }

    /**
     * The front-of-screen changes from well before [from] to [to]: an app already
     * in front when the window opened was resumed earlier, and must be seen.
     */
    private fun usageMarks(manager: UsageStatsManager, from: Long, to: Long): List<UsageMark>? {
        val events = runCatching { manager.queryEvents(from - USAGE_LOOKBACK_MILLIS, to) }.getOrNull() ?: return null
        val marks = mutableListOf<UsageMark>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> marks += UsageMark(event.timeStamp, event.packageName, front = true)
                UsageEvents.Event.MOVE_TO_BACKGROUND -> marks += UsageMark(event.timeStamp, event.packageName, front = false)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> marks += UsageMark(event.timeStamp, null, front = false)
            }
        }
        return marks
    }

    /**
     * Minutes in front of apps per day, today and the [days] before, as (total, social) — cut
     * from the usage events like [readUsage] (2026-09-28: "too much phone usage"). Computed on
     * demand and kept for [DAILY_TTL_MS]; null without usage access.
     */
    fun dailyScreen(context: Context, days: Int = 7, nowMillis: Long = System.currentTimeMillis()): Map<java.time.LocalDate, Pair<Int, Int>>? {
        dailyCache?.takeIf { nowMillis - it.first < DAILY_TTL_MS }?.let { return it.second }
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val out = mutableMapOf<java.time.LocalDate, Pair<Int, Int>>()
        for (d in 0..days) {
            val day = today.minusDays(d.toLong())
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = minOf(nowMillis, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            val marks = usageMarks(manager, start, end) ?: continue
            val byPackage = UsageWindow.millisByPackage(marks, start, end)
            if (byPackage.isEmpty() && d > 0) continue
            val total = (byPackage.values.sum() / 60_000L).toInt()
            val social = (byPackage.filterKeys { categoryOf(it) == "social" }.values.sum() / 60_000L).toInt()
            out[day] = total to social
            if (d == 0) topToday = byPackage.maxByOrNull { it.value }?.let { (pkg, ms) -> appLabel(context, pkg) to (ms / 60_000L).toInt() }
        }
        dailyCache = nowMillis to out
        return out
    }

    private var dailyCache: Pair<Long, Map<java.time.LocalDate, Pair<Int, Int>>>? = null

    /** Today's most-used app and its minutes, as of the last [dailyScreen]. */
    @Volatile var topToday: Pair<String, Int>? = null
        private set

    private fun appLabel(context: Context, pkg: String): String =
        runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg.substringAfterLast('.'))
    private const val DAILY_TTL_MS = 20 * 60_000L

    /** Marks a usage reading cut from the events — a real window, not a day's bucket. */
    const val USAGE_BASIS_EVENTS = "events"
    private const val USAGE_LOOKBACK_MILLIS = 4 * 60 * 60_000L

    /**
     * A coarse category by package name, from the same list the attention
     * model reads ([com.jarvis.app.brain.AttentionModel.focusOf]) so "study" means
     * one thing. Video counts as social here, as it always has for the Dell.
     * Jarvis itself is the launcher, not a study app (it was one until 2026-09-24,
     * from the study-tower days, so every look at the home screen was "study").
     */
    fun categoryOf(packageName: String): String =
        when (com.jarvis.app.brain.AttentionModel.focusOf(packageName)) {
            com.jarvis.app.brain.AppFocus.SOCIAL, com.jarvis.app.brain.AppFocus.VIDEO -> "social"
            com.jarvis.app.brain.AppFocus.STUDY -> "study"
            else -> "other"
        }

    // --- Screen -------------------------------------------------------------------
    /** How far back to look for the last time the screen went dark. */
    private const val SCREEN_LOOKBACK_MILLIS = 12 * 60 * 60 * 1000L

    /**
     * Whether the screen is on and, when the OS will say, for how long
     * without a break. `screen_on_minutes` is what the server's break rule
     * reads (v5 3c); it is left out rather than guessed when usage access is
     * not granted or no on/off event is on record.
     */
    fun readScreen(context: Context, nowMillis: Long = System.currentTimeMillis()): JsonObject {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val on = power?.isInteractive ?: true
        val map = mutableMapOf<String, JsonPrimitive>("screen_on" to JsonPrimitive(on))
        if (on) {
            screenOnSince(context, nowMillis)?.let { since ->
                map["screen_on_minutes"] = JsonPrimitive(((nowMillis - since) / 60_000L).toInt().coerceAtLeast(0))
            }
        }
        return JsonObject(map)
    }

    /**
     * When the screen was last interactive — now if it is on, else the last
     * time it went dark. Null without usage access. What "untouched since
     * the night" and "still lit after bedtime" are measured from.
     */
    fun lastInteractiveAt(context: Context, nowMillis: Long = System.currentTimeMillis()): Long? {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive == true) return nowMillis
        if (Build.VERSION.SDK_INT < 28 || !usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = runCatching { manager.queryEvents(nowMillis - 24 * 60 * 60 * 1000L, nowMillis) }.getOrNull() ?: return null
        val event = UsageEvents.Event()
        var lastOff: Long? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE) lastOff = event.timeStamp
        }
        return lastOff
    }

    /**
     * When an app last came to the front in the last half hour: a hand on the phone. With his screen set
     * never to sleep (2026-10-01), "the screen is on" says nothing about being up; this does (2026-10-09).
     */
    fun lastAppUseAt(context: Context, nowMillis: Long = System.currentTimeMillis()): Long? {
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = runCatching { manager.queryEvents(nowMillis - 30 * 60_000L, nowMillis) }.getOrNull() ?: return null
        val event = UsageEvents.Event()
        var last: Long? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last = event.timeStamp
        }
        return last
    }

    /** When the current screen-on session began, from the usage event log. */
    private fun screenOnSince(context: Context, nowMillis: Long): Long? {
        if (Build.VERSION.SDK_INT < 28 || !usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = runCatching { manager.queryEvents(nowMillis - SCREEN_LOOKBACK_MILLIS, nowMillis) }.getOrNull() ?: return null
        val event = UsageEvents.Event()
        var onSince: Long? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> if (onSince == null) onSince = event.timeStamp
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> onSince = null
            }
        }
        return onSince
    }

    /**
     * The cheap passive signals the phone can read with no extra permission
     * (2026-09-22: "collect as much data as possible, even the useless ones").
     * None of it decides anything today; it is dataset for the brain later —
     * ringer and volumes, the active radio, headset/bluetooth, power-save.
     * "Useless" is the brain's call to make, not the body's.
     */
    fun extras(context: Context): JsonObject {
        val map = mutableMapOf<String, JsonPrimitive>()
        runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (audio != null) {
                map["ringer"] = JsonPrimitive(when (audio.ringerMode) {
                    android.media.AudioManager.RINGER_MODE_SILENT -> "silent"
                    android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    else -> "normal"
                })
                map["vol_music"] = JsonPrimitive(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
                map["vol_alarm"] = JsonPrimitive(audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM))
                @Suppress("DEPRECATION")
                map["headset"] = JsonPrimitive(audio.isWiredHeadsetOn || audio.isBluetoothA2dpOn)
                map["music_active"] = JsonPrimitive(audio.isMusicActive)
            }
        }
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            map["net"] = JsonPrimitive(when {
                caps == null -> "none"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                else -> "other"
            })
        }
        runCatching {
            val bt = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
            map["bluetooth"] = JsonPrimitive(bt?.isEnabled == true)
        }
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            map["power_save"] = JsonPrimitive(pm?.isPowerSaveMode == true)
        }
        return JsonObject(map)
    }

    /**
     * What the attention read needs from the device (2026-09-24): the app in
     * front while the screen is on, a live call, audio and the ringer. All of
     * it stays on the phone. Cheap: the usage query spans ten minutes.
     */
    fun device(context: Context, screenOn: Boolean?, nowMillis: Long = System.currentTimeMillis()): com.jarvis.app.brain.DeviceSignals {
        val audio = runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager }.getOrNull()
        val inCall = audio?.let { runCatching { it.mode == android.media.AudioManager.MODE_IN_CALL || it.mode == android.media.AudioManager.MODE_IN_COMMUNICATION }.getOrNull() }
        @Suppress("DEPRECATION")
        val headset = audio?.let { runCatching { it.isWiredHeadsetOn || it.isBluetoothA2dpOn }.getOrNull() }
        val ringer =
            audio?.let {
                runCatching {
                    when (it.ringerMode) {
                        android.media.AudioManager.RINGER_MODE_SILENT -> "silent"
                        android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                        else -> "normal"
                    }
                }.getOrNull()
            }
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return com.jarvis.app.brain.DeviceSignals(
            foregroundApp = if (screenOn == true) foregroundApp(context, nowMillis) else null,
            inCall = inCall,
            musicActive = audio?.let { runCatching { it.isMusicActive }.getOrNull() },
            headset = headset,
            ringer = ringer,
            powerSave = power?.let { runCatching { it.isPowerSaveMode }.getOrNull() },
            screenTodayMinutes = screenToday(context, nowMillis),
        )
    }

    /**
     * Minutes the screen was on since local midnight, from the system's own interactive / non-interactive
     * events (API 28+, usage access). Null when that cannot be read.
     */
    fun screenToday(context: Context, nowMillis: Long = System.currentTimeMillis()): Int? {
        val midnight = java.time.Instant.ofEpochMilli(nowMillis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val marks = screenMarks(context, midnight - 6 * 60 * 60_000L, nowMillis) ?: return null
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return ScreenTime.minutes(marks, midnight, nowMillis, onNow = power?.isInteractive == true)
    }

    /**
     * His hand on the phone, as on/off marks between [from] and [to] (2026-10-09): the screen going on and off,
     * an app brought up or put away, the phone unlocked ([com.jarvis.app.brain.BodySense.handMarks]). His screen never times out, so the screen alone never
     * goes dark at night and last night could not be read from it; the apps he opens still can.
     */
    fun activityMarks(context: Context, from: Long, to: Long): List<Pair<Long, Boolean>>? {
        if (Build.VERSION.SDK_INT < 28 || !usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = runCatching { manager.queryEvents(from, to) }.getOrNull() ?: return null
        val screen = mutableListOf<Pair<Long, Boolean>>()
        val hands = mutableListOf<Long>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> screen += event.timeStamp to true
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> screen += event.timeStamp to false
                UsageEvents.Event.MOVE_TO_FOREGROUND, UsageEvents.Event.MOVE_TO_BACKGROUND, UsageEvents.Event.KEYGUARD_HIDDEN -> hands += event.timeStamp
            }
        }
        return com.jarvis.app.brain.BodySense.handMarks(screen, hands)
    }

    /** The screen going on (true) and off (false) between [from] and [to]; null without usage access. */
    fun screenMarks(context: Context, from: Long, to: Long): List<Pair<Long, Boolean>>? {
        if (Build.VERSION.SDK_INT < 28 || !usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = runCatching { manager.queryEvents(from, to) }.getOrNull() ?: return null
        val marks = mutableListOf<Pair<Long, Boolean>>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> marks += event.timeStamp to true
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> marks += event.timeStamp to false
            }
        }
        return marks
    }

    /** The front-of-screen changes between [from] and [to], for [com.jarvis.app.brain.Learner]; null without usage access. */
    fun usageMarksBetween(context: Context, from: Long, to: Long): List<UsageMark>? {
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        return usageMarks(manager, from, to)
    }

    /** The package that last came to the front in the last ten minutes; null without usage access. */
    /**
     * The app in front now: the one in front during the last minute, however
     * long ago it opened. It was the last app *opened* in the past ten minutes
     * until 2026-09-24, so a game started twelve minutes earlier read as nothing
     * and the attention model thought he was free.
     */
    private fun foregroundApp(context: Context, nowMillis: Long): String? {
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val marks = usageMarks(manager, nowMillis - 60_000L, nowMillis) ?: return null
        return UsageWindow.lastInFront(marks, nowMillis - 60_000L, nowMillis)
    }

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
