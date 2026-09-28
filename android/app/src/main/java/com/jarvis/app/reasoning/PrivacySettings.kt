package com.jarvis.app.reasoning

import android.content.Context

/**
 * His say over what leaves the phone for a model to read (pre-LLM hardening §7). Today
 * there is one such path: a message the rules cannot place goes, with the six lines before
 * it and his timetable, to the Dell, whose model may be a hosted one. It is on, as it was
 * before this switch existed. Off keeps every message on the phone, and the rules alone read
 * them.
 */
object PrivacySettings {
    private const val PREFS = "jarvis_privacy"

    fun dellReadsMessages(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("dell_reads_messages", true)

    fun setDellReadsMessages(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("dell_reads_messages", on).apply()
    }
}
