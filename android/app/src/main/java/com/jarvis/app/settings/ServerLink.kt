package com.jarvis.app.settings

import android.content.Context

/**
 * Whether this phone is linked to a home server (the Dell and its P4), readable without waiting (2026-12-01).
 *
 * A fresh phone is not: Skye runs on the phone alone and never mentions a server, Tailscale or the P4. It becomes linked
 * when a sign-in token is saved, and stays "ever linked" so a token that is lost later is still said.
 */
object ServerLink {
    private const val PREFS = "jarvis_link"

    fun linked(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("linked", false)

    fun everLinked(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("ever", false)

    fun set(context: Context, linked: Boolean) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean("linked", false) == linked && (!linked || p.getBoolean("ever", false))) return
        p.edit().putBoolean("linked", linked).apply { if (linked) putBoolean("ever", true) }.apply()
    }
}
