package com.jarvis.app.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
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
 * Readers for the sensors beyond the battery (ambient pivot 3b–3c, under
 * Full Context Mode). Each returns the feature map for one context-bus
 * event, or null when the reading is unavailable — permission missing, radio
 * off, nothing known — because "unknown" is a real answer and zero is a lie.
 *
 * Location and the network name go up raw now (ADR 0012, accepted): this is
 * the owner's own phone reporting to the owner's own server.
 */
object Sensors {
    // --- Wi-Fi ----------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun readWifi(context: Context, placeFor: (String) -> String?): JsonObject? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        if (!wifi.isWifiEnabled) return JsonObject(mapOf("wifi_on" to JsonPrimitive(false)))
        val ssid = wifi.connectionInfo?.ssid?.trim('"')?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
        val map = mutableMapOf<String, JsonPrimitive>("wifi_on" to JsonPrimitive(true))
        if (ssid != null) {
            map["ssid"] = JsonPrimitive(ssid)
            placeFor(ssid)?.let { map["place"] = JsonPrimitive(it) }
        }
        return JsonObject(map)
    }

    // --- Location -------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    fun readLocation(context: Context): JsonObject? {
        if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers =
            buildList {
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
        val best =
            providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
                ?: return JsonObject(mapOf("location_known" to JsonPrimitive(false)))
        val ageMinutes = ((System.currentTimeMillis() - best.time) / 60_000L).toInt()
        return JsonObject(
            mapOf(
                "location_known" to JsonPrimitive(true),
                "lat" to JsonPrimitive(best.latitude),
                "lon" to JsonPrimitive(best.longitude),
                "accuracy_m" to JsonPrimitive(best.accuracy.toInt()),
                "fix_age_minutes" to JsonPrimitive(ageMinutes),
                "provider" to JsonPrimitive(best.provider ?: "unknown"),
            )
        )
    }

    // --- Usage -------------------------------------------------------------------------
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
     * app. `social_screen_minutes_30m` is the name the server's distraction
     * rule already reads (DISTRACTION_MINUTES in candidates.py).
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

    // --- Screen ----------------------------------------------------------------------
    fun readScreen(context: Context): JsonObject {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return JsonObject(mapOf("screen_on" to JsonPrimitive(power?.isInteractive ?: true)))
    }

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
