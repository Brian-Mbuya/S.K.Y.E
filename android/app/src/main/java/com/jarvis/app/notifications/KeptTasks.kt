package com.jarvis.app.notifications

import android.content.Context

/**
 * The tasks read off a message that he has said are his (2026-10-28, Brian: "stuff that REALLY need my input should be
 * displayed on the screen and not somewhere hidden"). Until kept, such a task waits under HOME's NEEDS YOU; kept, it is
 * an ordinary task on his list. Ids only, on the phone.
 */
object KeptTasks {
    private const val PREFS = "kept_tasks"
    private const val KEY = "ids"

    fun ids(context: Context): Set<String> = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()

    fun keep(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(KEY, prefs.getStringSet(KEY, emptySet()).orEmpty() + id).apply()
    }
}
