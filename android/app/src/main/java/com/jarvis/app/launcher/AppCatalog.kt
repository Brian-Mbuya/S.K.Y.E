package com.jarvis.app.launcher

import android.app.ActivityOptions
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Rect
import android.os.Process
import android.os.UserHandle
import android.view.View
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
    /** Part of the phone's system: it cannot be uninstalled, so the menu does not offer to. */
    val system: Boolean = false,
) {
    val key: String
        get() = component.flattenToShortString()
}

/**
 * Every launchable app, ranked by what he actually uses (2026-09-23: "make
 * Jarvis a launcher … there's a lot of stuff I don't use"). Usage comes from
 * the same usage access Jarvis already reads for the screen signal; without
 * it, the drawer is alphabetical. What he pins to the dock, hides and how he
 * likes the home laid out are kept on the phone.
 */
object AppCatalog {
    private const val PREFS = "jarvis_launcher"
    private const val DAY = 24 * 60 * 60_000L

    /** Unused for this long, an app counts as rarely used. */
    const val RARE_DAYS = 21L

    /** As many shortcuts as a long-press shows — Android's own launcher shows four. */
    const val MAX_SHORTCUTS = 4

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
                    // Uploaded to the GPU now, off the gesture, not on the first frame a drawer page shows it (device audit D11).
                    val icon = runCatching { info.getBadgedIcon(0).toBitmap(iconPx, iconPx).asImageBitmap().also { it.prepareToDraw() } }.getOrNull()
                    val (minutes, last) = usage[pkg] ?: (0L to 0L)
                    val system = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    AppEntry(info.label.toString(), pkg, info.componentName, info.user, icon, minutes, last, system)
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

    /**
     * Open [app]. Given where its icon is ([from], in the window) and the view it
     * is drawn in, the app grows out of its own icon, as it does from any
     * phone's launcher.
     */
    fun launch(context: Context, app: AppEntry, from: Rect? = null, view: View? = null) {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return
        val options =
            if (from != null && view != null && !from.isEmpty) {
                runCatching { ActivityOptions.makeClipRevealAnimation(view, from.left, from.top, from.width(), from.height()).toBundle() }.getOrNull()
            } else {
                null
            }
        runCatching { launcher.startMainActivity(app.component, app.user, from, options) }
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

    // --- an app's own shortcuts ("New chat", "Scan QR") ----------------------------------

    /** One of an app's shortcuts, as its long-press shows it. */
    data class Shortcut(val label: String, val icon: ImageBitmap?, val info: ShortcutInfo)

    /**
     * Up to [MAX_SHORTCUTS] of [app]'s shortcuts — its fixed ones first, then the
     * ones it made lately — the way every launcher's long-press shows them.
     * Android lets only the phone's current home app read them, so while Jarvis
     * is not the home app there are none.
     */
    suspend fun shortcuts(context: Context, app: AppEntry, iconPx: Int): List<Shortcut> =
        withContext(Dispatchers.IO) {
            val launcher = context.getSystemService(LauncherApps::class.java) ?: return@withContext emptyList()
            if (!runCatching { launcher.hasShortcutHostPermission() }.getOrDefault(false)) return@withContext emptyList()
            val query =
                LauncherApps.ShortcutQuery()
                    .setPackage(app.packageName)
                    .setActivity(app.component)
                    .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
            val found = runCatching { launcher.getShortcuts(query, app.user) }.getOrNull().orEmpty()
            val density = context.resources.displayMetrics.densityDpi
            found
                .filter { it.isEnabled }
                .sortedWith(compareBy<ShortcutInfo>({ !it.isDeclaredInManifest }, { it.rank }))
                .mapNotNull { s ->
                    val label = (s.shortLabel ?: s.longLabel)?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val icon = runCatching { launcher.getShortcutIconDrawable(s, density)?.toBitmap(iconPx, iconPx)?.asImageBitmap() }.getOrNull()
                    Shortcut(label, icon, s)
                }
                .take(MAX_SHORTCUTS)
        }

    fun startShortcut(context: Context, shortcut: Shortcut) {
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return
        runCatching { launcher.startShortcut(shortcut.info, null, null) }
    }

    // --- what he chose ------------------------------------------------------------------

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun dock(context: Context): List<String> = prefs(context).getString("dock", null)?.split('|')?.filter { it.isNotBlank() } ?: emptyList()

    fun setDock(context: Context, keys: List<String>) {
        prefs(context).edit().putString("dock", keys.take(DOCK_SIZE).joinToString("|")).apply()
    }

    fun hidden(context: Context): Set<String> = prefs(context).getStringSet("hidden", emptySet()).orEmpty()

    fun setHidden(context: Context, keys: Set<String>) {
        prefs(context).edit().putStringSet("hidden", keys).apply()
    }

    /**
     * How the drawer is ordered: by name (the default since 2026-10-27, audit 2 N19 and his brief: "A to Z") or by use.
     * A BY_USE saved before then was the old default, not his choice, so it is reset once; one he picks after stays.
     */
    fun order(context: Context): DrawerPages.Order {
        val p = prefs(context)
        if (!p.getBoolean("order_v2", false)) p.edit().remove("order").putBoolean("order_v2", true).apply()
        return runCatching { DrawerPages.Order.valueOf(p.getString("order", null) ?: DrawerPages.Order.A_TO_Z.name) }.getOrDefault(DrawerPages.Order.A_TO_Z)
    }

    fun setOrder(context: Context, order: DrawerPages.Order) {
        prefs(context).edit().putString("order", order.name).apply()
    }

    /** What a swipe down on the home screen does. */
    enum class SwipeDown {
        /** The notification shade — what the phone's own launcher does. */
        SHADE,

        /** The search, keyboard up — what an iPhone does. */
        SEARCH,
    }

    fun swipeDown(context: Context): SwipeDown =
        runCatching { SwipeDown.valueOf(prefs(context).getString("swipe_down", null) ?: SwipeDown.SHADE.name) }.getOrDefault(SwipeDown.SHADE)

    fun setSwipeDown(context: Context, action: SwipeDown) {
        prefs(context).edit().putString("swipe_down", action.name).apply()
    }

    /** Whether the home screen shows FOR NOW, the apps for this moment. */
    // Off unless he turns it on (roadmap M2, the canvas: HOME has no app row; the switch stays under the wallpaper).
    fun forNow(context: Context): Boolean = prefs(context).getBoolean("for_now", false)

    fun setForNow(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("for_now", on).apply()
    }

    /** The one-time guide to the gestures, v8: shown until he has read it once. */
    fun guideSeen(context: Context): Boolean = prefs(context).getBoolean("guide_v8", false)

    fun markGuideSeen(context: Context) {
        prefs(context).edit().putBoolean("guide_v8", true).apply()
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

    /** The drawer's apps: everything he has not hidden, in his order. */
    fun drawerApps(apps: List<AppEntry>, hidden: Set<String>, order: DrawerPages.Order): List<AppEntry> =
        DrawerPages.order(apps.filter { it.key !in hidden }, order, { it.label }, { it.minutes })
}
