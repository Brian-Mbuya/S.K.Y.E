package com.jarvis.app.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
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
 * No coordinates, ever: the place is the category the owner gave a Wi-Fi
 * name, and the network name itself stays on the phone.
 */
object Sensors {
    // --- Place --------------------------------------------------------------------
    /** The current network's name, or null when Android will not say. */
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
     */
    fun readUsage(context: Context, windowMinutes: Int = 30): JsonObject? {
        if (!usageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val start = end - windowMinutes * 60_000L
        val stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_BEST, start, end) ?: return null
        val byCategory = mutableMapOf<String, Long>()
        var foreground: String? = null
        var latest = 0L
        for (row in stats) {
            val used = row.totalTimeInForeground
            if (used <= 0) continue
            val category = categoryOf(row.packageName)
            byCategory[category] = (byCategory[category] ?: 0L) + used
            if (row.lastTimeUsed > latest) {
                latest = row.lastTimeUsed
                foreground = row.packageName
            }
        }
        val minutes = { key: String -> ((byCategory[key] ?: 0L) / 60_000L).toInt() }
        val map = mutableMapOf<String, JsonPrimitive>()
        map["screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("social") + minutes("study") + minutes("other"))
        map["social_screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("social"))
        map["study_screen_minutes_${windowMinutes}m"] = JsonPrimitive(minutes("study"))
        foreground?.let {
            map["foreground_app"] = JsonPrimitive(it)
            map["foreground_category"] = JsonPrimitive(categoryOf(it))
        }
        return JsonObject(map)
    }

    private val SOCIAL =
        listOf(
            "whatsapp", "instagram", "facebook", "tiktok", "twitter", "com.twitter", "x.android",
            "snapchat", "telegram", "reddit", "youtube", "netflix", "discord", "threads",
        )
    private val STUDY =
        listOf(
            "moodle", "docs.editors", "com.google.android.apps.docs", "drive", "pdf", "acrobat",
            "xodo", "notion", "obsidian", "anki", "com.jarvis.app", "classroom", "readera",
        )

    /** A coarse category by package name. Deterministic and editable in one place. */
    fun categoryOf(packageName: String): String {
        val p = packageName.lowercase()
        if (SOCIAL.any { p.contains(it) }) return "social"
        if (STUDY.any { p.contains(it) }) return "study"
        return "other"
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

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
