package com.jarvis.app.notifications

import android.content.Context

/**
 * Where a snoozed reminder's new time is written down (2026-10-07). The snooze used to exist
 * only as an AlarmManager entry, and a reboot or Jarvis updating itself (MY_PACKAGE_REPLACED →
 * rebuild) emptied it: he hit snooze and the alarm never came back. A small preferences file,
 * not a Room column, because the Dell's window sync rewrites reminder rows and would undo it.
 */
class SnoozeBook(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun put(id: String, at: Long) {
        prefs.edit().putLong(id, at).apply()
    }

    fun remove(id: String) {
        prefs.edit().remove(id).apply()
    }

    /** Snoozes still to ring; ones long past are forgotten here. */
    fun live(now: Long): Map<String, Long> {
        val all = prefs.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
        val stale = all.filterValues { it < now - STALE_MS }.keys
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach { remove(it) } }.apply()
        return all.filterValues { it > now }
    }

    companion object {
        private const val FILE = "jarvis_snoozes"
        private const val STALE_MS = 60 * 60_000L
    }
}
