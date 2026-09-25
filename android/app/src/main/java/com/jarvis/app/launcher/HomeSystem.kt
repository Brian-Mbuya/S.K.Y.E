package com.jarvis.app.launcher

import android.annotation.SuppressLint
import android.app.SearchManager
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings

/**
 * The phone's own pieces a home screen reaches for (v8): the notification shade
 * on a swipe down, the wallpaper sliding with the pages, the clock app behind
 * the time and the calendar behind the date, the wallpaper picker. Each is
 * best-effort — a phone that refuses one loses that one gesture, never the
 * home screen.
 */
object HomeSystem {
    /**
     * Pull the notification shade down, as a swipe down on the phone's own home
     * does. Android has no public call for it; every third-party launcher uses
     * this one (with the ordinary EXPAND_STATUS_BAR permission). False if the
     * phone refused.
     */
    @SuppressLint("WrongConstant")
    fun expandShade(context: Context): Boolean =
        runCatching {
            val service = context.getSystemService("statusbar") ?: return false
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(service)
            true
        }.getOrDefault(false)

    /** The wallpaper follows the pages: [position] runs from 0 (the first page) to [pages] − 1. */
    fun scrollWallpaper(context: Context, token: IBinder?, position: Float, pages: Int) {
        if (token == null || pages < 2) return
        runCatching {
            val wallpaper = WallpaperManager.getInstance(context)
            wallpaper.setWallpaperOffsetSteps(1f / (pages - 1), 1f)
            wallpaper.setWallpaperOffsets(token, (position / (pages - 1)).coerceIn(0f, 1f), 0.5f)
        }
    }

    /** The time opens the clock (his alarms), as it does on the phone's own home. */
    fun openClock(context: Context): Boolean = start(context, Intent(AlarmClock.ACTION_SHOW_ALARMS))

    /** The date opens his calendar on today. */
    fun openCalendar(context: Context): Boolean {
        val today = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(System.currentTimeMillis().toString()).build()
        return start(context, Intent(Intent.ACTION_VIEW, today)) ||
            start(context, Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR))
    }

    fun pickWallpaper(context: Context): Boolean = start(context, Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper"))

    /** Settings → Default apps → Home app: the way back to the phone's own launcher, always one tap away. */
    fun chooseHomeApp(context: Context): Boolean = start(context, Intent(Settings.ACTION_HOME_SETTINGS))

    /** Nothing on the phone is called that: look for it on the web. */
    fun webSearch(context: Context, query: String): Boolean =
        start(context, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)) ||
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))

    /** …or an app by that name in the Play Store. */
    fun playStore(context: Context, query: String): Boolean =
        start(context, Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(query) + "&c=apps"))) ||
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(query) + "&c=apps")))

    private fun start(context: Context, intent: Intent): Boolean =
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
}
