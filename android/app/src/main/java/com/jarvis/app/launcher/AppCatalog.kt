package com.jarvis.app.launcher

import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One app on the phone, as the launcher shows it. */
data class AppEntry(
    val label: String,
    val packageName: String,
    val component: ComponentName,
    val user: UserHandle,
    val icon: ImageBitmap?,
    /** Minutes in the foreground over the last fortnight — what "you use" means. */
    val minutes: Long,
    /** Last time it was in the foreground, or 0. */
    val lastUsed: Long,
) {
    val key: String
        get() = component.flattenToShortString()
}

/**
 * Every launchable app, ranked by what he actually uses (2026-09-23: "make
 * Jarvis a launcher … there's a lot of stuff I don't use"). Usage comes from
 * the same usage access Jarvis already reads for the screen signal; without
 * it, the list is alphabetical. What he pins to the dock and hides are kept on
 * the phone.
 */
object AppCatalog {
    private const val PREFS = "jarvis_launcher"
    private const val DAY = 24 * 60 * 60_000L

    /** Unused for this long, the drawer tucks it under "rarely used". */
    const val RARE_DAYS = 21L

    suspend fun load(context: Context, iconPx: Int): List<AppEntry> =
        withContext(Dispatchers.IO) {
            val launcher = context.getSystemService(LauncherApps::class.java) ?: return@withContext emptyList()
            val usage = usage(context)
            val own = context.packageName
            val activities = runCatching { launcher.getActivityList(null, Process.myUserHandle()) }.getOrDefault(emptyList())
            activities
                .filter { it.componentName.packageName != own || it.componentName.className.endsWith("MainActivity") }
                .map { info ->
                    val pkg = info.componentName.packageName
                    val icon = runCatching { info.getBadgedIcon(0).toBitmap(iconPx, iconPx).asImageBitmap() }.getOrNull()
                    val (minutes, last) = usage[pkg] ?: (0L to 0L)
                    AppEntry(info.label.toString(), pkg, info.componentName, info.user, icon, minutes, last)
                }
                .sortedBy { it.label.lowercase() }
        }

    /** Minutes in the foreground and the last use, per package, over the last fortnight. */
    private fun usage(context: Context): Map<String, Pair<Long, Long>> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return emptyMap()
        val end = System.currentTimeMillis()
        return runCatching {
            manager.queryAndAggregateUsageStats(end - 14 * DAY, end).mapValues { (_, s) -> (s.totalTimeInForeground / 60_000L) to s.lastTimeUsed }
        }.getOrDefault(emptyMap())
    }

    fun launch(context: Context, app: AppEntry) {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return
        runCatching { launcher.startMainActivity(app.component, app.user, null, null) }
    }

    fun details(context: Context, app: AppEntry) {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return
        runCatching { launcher.startAppDetailsActivity(app.component, app.user, null, null) }
    }

    fun uninstall(context: Context, app: AppEntry) {
        runCatching {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:${app.packageName}"))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    // --- what he chose ------------------------------------------------------------------

    fun dock(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("dock", null)?.split('|')?.filter { it.isNotBlank() } ?: emptyList()

    fun setDock(context: Context, keys: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("dock", keys.take(DOCK_SIZE).joinToString("|")).apply()
    }

    fun hidden(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("hidden", emptySet()).orEmpty()

    fun setHidden(context: Context, keys: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet("hidden", keys).apply()
    }

    const val DOCK_SIZE = 5

    /**
     * The dock: what he pinned, else his five most-used apps — so the first day
     * already has the right ones without being set up.
     */
    fun dockApps(apps: List<AppEntry>, pinned: List<String>, hidden: Set<String>): List<AppEntry> {
        val byKey = apps.associateBy { it.key }
        val chosen = pinned.mapNotNull { byKey[it] }
        if (chosen.isNotEmpty()) return chosen.take(DOCK_SIZE)
        // Jarvis itself is the home screen: it has no place in its own dock.
        val used = apps.filter { it.key !in hidden && it.minutes > 0 && !it.packageName.startsWith("com.jarvis.app") }.sortedByDescending { it.minutes }.take(DOCK_SIZE)
        if (used.size >= DOCK_SIZE) return used
        // No usage yet (a new phone, or usage access off): the apps every phone is for.
        val staples =
            STAPLES.mapNotNull { hint -> apps.firstOrNull { it.key !in hidden && it !in used && (it.packageName.contains(hint) || it.label.lowercase().contains(hint)) } }
        return (used + staples).distinct().take(DOCK_SIZE)
    }

    /** Fallback dock, in order: calls, messages, WhatsApp, camera, a browser. */
    private val STAPLES = listOf("dialer", "messaging", "whatsapp", "camera", "chrome")

    /** The drawer, sectioned: what he uses most, the rest, what he has not opened in weeks, what he hid. */
    data class Sections(val used: List<AppEntry>, val rest: List<AppEntry>, val rare: List<AppEntry>, val hidden: List<AppEntry>)

    fun sections(apps: List<AppEntry>, hidden: Set<String>, now: Long, query: String = ""): Sections {
        val q = query.trim().lowercase()
        val match = apps.filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
        val shown = match.filter { it.key !in hidden }
        val used = if (q.isEmpty()) shown.filter { it.minutes > 0 }.sortedByDescending { it.minutes }.take(8) else emptyList()
        val usage = shown.any { it.lastUsed > 0 }
        val rare = if (q.isEmpty() && usage) shown.filter { it !in used && now - it.lastUsed > RARE_DAYS * DAY } else emptyList()
        val rest = shown.filter { it !in used && it !in rare }
        return Sections(used, rest, rare, match.filter { it.key in hidden })
    }
}
