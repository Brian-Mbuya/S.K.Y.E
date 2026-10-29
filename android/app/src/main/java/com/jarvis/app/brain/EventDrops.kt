package com.jarvis.app.brain

import android.content.Context

/**
 * Calendar events he said he is not going to (2026-10-19, Brian's pack, brief 01 D: "clashing-event cancellation that
 * does not work"). TODAY's clash card asks him to keep one; for an event from his calendar the other had no way to go
 * (it opened nothing). Skye cannot delete it from his calendar, and should not: it drops that one occurrence from his
 * day, by its stable key (`calendar:<event id>:<start>`), never by title, and Undo puts it back. Classes and his own
 * commitments are never dropped this way.
 */
object EventDrops {
    private const val PREFS = "event_drops"
    private const val KEEP_MS = 30L * 24 * 60 * 60_000L

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The key of a calendar occurrence, as [com.jarvis.app.ui.Headlines.calendar] gives it. */
    fun calendarKey(id: Long, startEpochSecond: Long) = "calendar:$id:$startEpochSecond"

    /** The key in a TODAY row's id ("EVENT:calendar:19:1792443600:1792443600"), or null for anything else. */
    fun keyOfRow(rowId: String): String? = rowId.takeIf { it.startsWith("EVENT:calendar:") }?.removePrefix("EVENT:")?.substringBeforeLast(':')

    fun drop(context: Context, key: String, now: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val edit = p.edit().putLong(key, now)
        p.all.forEach { (k, v) -> if (now - ((v as? Long) ?: 0L) > KEEP_MS) edit.remove(k) }
        edit.apply()
    }

    fun undo(context: Context, key: String) = prefs(context).edit().remove(key).apply()

    fun has(context: Context, key: String): Boolean = runCatching { prefs(context).contains(key) }.getOrDefault(false)
}
