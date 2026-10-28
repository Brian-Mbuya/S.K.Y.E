package com.jarvis.app.control

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * The phone's own settings Skye may set, each through the Android API made for it and only on his word (2026-10-28,
 * ChatGPT's review: "SetBrightness(35%) is safer and more reliable than asking a model to find and tap a slider"; Brian:
 * "hopefully none of that auto brightness stuff"). Nothing here runs from a rule or a model: [Command.Setting] reaches it
 * through the executor, which audits every attempt.
 *
 * Each needs a grant Android gives only on its own page: "Modify system settings" for brightness and the screen timeout,
 * "Do Not Disturb access" for DND. Without it the page opens and Skye says so; it never claims a change it did not make.
 * A change is read back before it is called done, and its before and after go in the event log.
 */
object PhoneSettings {
    sealed interface Outcome {
        data class Set(val before: Int?, val after: Int) : Outcome

        /** The grant is missing: its page was opened for him. */
        data class NeedsGrant(val what: String) : Outcome

        /** Written, but reading it back gave something else. */
        data class DidNotTake(val asked: Int, val read: Int?) : Outcome
    }

    /** "brightness 30%", "screen timeout 2 min", "Do Not Disturb on". */
    fun label(key: String, value: Int): String =
        when (key) {
            "brightness" -> "brightness $value%"
            "timeout" -> "screen timeout " + if (value % 60 == 0) "${value / 60} min" else "$value s"
            "dnd" -> "Do Not Disturb " + if (value == 1) "on" else "off"
            else -> key
        }

    fun apply(context: Context, key: String, value: Int): Outcome =
        when (key) {
            "brightness", "timeout" -> system(context, key, value)
            "dnd" -> dnd(context, value == 1)
            else -> throw IllegalArgumentException("not a setting: $key")
        }

    /** 0..100% to the 0..255 the setting holds, and back. */
    internal fun toLevel(pct: Int): Int = Math.round(pct.coerceIn(0, 100) * 255 / 100f)

    internal fun toPct(level: Int): Int = Math.round(level.coerceIn(0, 255) * 100 / 255f)

    private fun system(context: Context, key: String, value: Int): Outcome {
        if (!Settings.System.canWrite(context)) {
            open(context, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
            return Outcome.NeedsGrant("Modify system settings")
        }
        val cr = context.contentResolver
        return if (key == "brightness") {
            val before = runCatching { toPct(Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS)) }.getOrNull()
            // A level he names means that level: the phone's auto mode would move it straight off again.
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, toLevel(value))
            val read = runCatching { toPct(Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS)) }.getOrNull()
            if (read != null && kotlin.math.abs(read - value) <= 1) Outcome.Set(before, value) else Outcome.DidNotTake(value, read)
        } else {
            val before = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT) / 1000 }.getOrNull()
            Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, value * 1000)
            val read = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT) / 1000 }.getOrNull()
            if (read == value) Outcome.Set(before, value) else Outcome.DidNotTake(value, read)
        }
    }

    private fun dnd(context: Context, on: Boolean): Outcome {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            open(context, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return Outcome.NeedsGrant("Do Not Disturb access")
        }
        fun now() = if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) 0 else 1
        val before = now()
        // Priority only, not total silence: his alarms and the people he starred still come through.
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        val after = now()
        return if (after == (if (on) 1 else 0)) Outcome.Set(before, after) else Outcome.DidNotTake(if (on) 1 else 0, after)
    }

    private fun open(context: Context, intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
