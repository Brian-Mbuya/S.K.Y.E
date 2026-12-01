package com.jarvis.app.ui.skye

import android.content.Context

/**
 * The first week on a phone: Skye watches and learns, and makes no offers or plans of its own (2026-12-01, fresh-phone
 * run: day 1 planned "Gym 15:00 · free after class" for someone with no gym and no classes).
 */
object FirstWeek {
    /** 1..7 during the first week since install; null after it. */
    fun day(context: Context, nowMs: Long = System.currentTimeMillis()): Int? =
        // Not on a phone that already knows him: his own build, or one ever linked to his server (2026-12-01: a reinstall
        // on his phone hid his plan as if he were new).
        if (com.jarvis.app.BuildConfig.SERVER_URL.isNotBlank() || com.jarvis.app.settings.ServerLink.everLinked(context)) null else runCatching {
            val first = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
            (((nowMs - first) / 86_400_000L).toInt() + 1).takeIf { it in 1..7 }
        }.getOrNull()
}
