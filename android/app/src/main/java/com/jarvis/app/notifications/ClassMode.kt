package com.jarvis.app.notifications

import android.content.Context
import android.media.AudioManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ClassQuiet

/**
 * Class mode (2026-09-25: "make sure not to ring when in class"). While he is in
 * class:
 *  - the phone goes to vibrate — calls and every app's sounds included — and
 *    back to ring when the class ends, but only if Jarvis was the one that
 *    switched it and he has not changed it since;
 *  - a reminder he set does not ring: the wrist buzzes and says it, and the
 *    shade keeps it without a sound ([quietReminder]);
 *  - Jarvis's own alerts arrive silently on the phone and as a buzz on the wrist
 *    ([com.jarvis.app.sensors.SensorWorker]).
 * The worker runs at each class's start and end (exact alarms), so the switch
 * lands on time; today's windows are kept here for the alarm path, which fires
 * without a context.
 */
object ClassMode {
    private const val TAG = "jarvis.classmode"
    private const val PREFS = "jarvis_class_mode"
    private const val QUIET_ID_BASE = 0x4A4300

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The notification tag of a reminder held quiet: one per reminder, whatever its hash. */
    fun quietTag(id: String): String = "quiet:$id"

    /** On unless he turns it off: he asked for exactly this. */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("on", on).apply()
        if (!on) restore(context)
    }

    /** Today's class windows, kept for the paths that fire without a context. */
    fun remember(context: Context, windows: List<ClassQuiet.Window>) {
        prefs(context).edit().putString("windows", windows.joinToString(";") { "${it.from}-${it.until}" }).apply()
    }

    fun windows(context: Context): List<ClassQuiet.Window> =
        prefs(context).getString("windows", null).orEmpty().split(';').mapNotNull { w ->
            val (from, until) = w.split('-').takeIf { it.size == 2 } ?: return@mapNotNull null
            val a = from.toLongOrNull() ?: return@mapNotNull null
            val b = until.toLongOrNull() ?: return@mapNotNull null
            ClassQuiet.Window(a, b)
        }

    fun inClassNow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean = ClassQuiet.inClass(windows(context), nowMs)

    /**
     * Quiet because of where he is (2026-10-11, [com.jarvis.app.brain.World]): church, the library, a
     * hospital. The worker holds it a little past each tick ([PLACE_HOLD_MS]) and lets it go when he
     * leaves; kept here for the reminder alarms, which fire without a context.
     */
    fun holdQuiet(context: Context, untilMs: Long, why: String?) {
        prefs(context).edit().putLong("placeUntil", untilMs).putString("placeWhy", why).apply()
    }

    /** In class, or somewhere quiet: nothing rings, the wrist says it. */
    fun quietNow(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean = inClassNow(context, nowMs) || prefs(context).getLong("placeUntil", 0L) > nowMs

    /** Why the phone is quiet, for the held reminder's line. */
    fun quietWhy(context: Context, nowMs: Long = System.currentTimeMillis()): String =
        if (inClassNow(context, nowMs)) "you're in class" else prefs(context).getString("placeWhy", null) ?: "you're in class"

    /** A quiet place is held this long past each tick: the worker's next look renews or ends it. */
    const val PLACE_HOLD_MS = 25 * 60_000L

    /**
     * The ringer, each tick: to vibrate as a class starts (only from ring — a
     * phone he silenced stays silenced), back to ring when it ends, and only
     * then if Jarvis switched it and it is still where Jarvis left it.
     */
    fun apply(context: Context, inClass: Boolean): Switched? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val p = prefs(context)
        val ours = p.getBoolean("switched", false)
        var did: Switched? = null
        runCatching {
            if (inClass && enabled(context)) {
                if (!ours && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                    audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    p.edit().putBoolean("switched", true).apply()
                    did = Switched.TO_VIBRATE
                    Log.i(TAG, "class: phone to vibrate")
                }
            } else if (ours) {
                if (audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE) audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                p.edit().putBoolean("switched", false).apply()
                did = Switched.BACK_TO_RING
                Log.i(TAG, "class over: ringer back")
            }
        }.onFailure { Log.w(TAG, "the ringer could not be switched", it) }
        return did
    }

    /** What [apply] did to the ringer just now, so Skye can say it ([com.jarvis.app.brain.SkyeLog]). */
    enum class Switched { TO_VIBRATE, BACK_TO_RING }

    private fun restore(context: Context) {
        apply(context, inClass = false)
    }

    /** A reminder he set, fired in class: the wrist buzzes and says it; the shade keeps it, silently. */
    fun quietReminder(context: Context, id: String, title: String, body: String) {
        NotificationChannels.ensure(context)
        val words = com.jarvis.app.brain.Links.strip(title).ifBlank { "Reminder" }
        val n =
            NotificationCompat.Builder(context, NotificationChannels.IN_CLASS)
                .setSmallIcon(com.jarvis.app.R.drawable.ic_stat_jarvis)
                .setContentTitle(words)
                .setContentText(listOf(body.takeIf { it.isNotBlank() && it != "Reminder" }, "Held quiet — ${quietWhy(context)}").filterNotNull().joinToString(" · "))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
        // Tagged by the reminder's own id (2026-10-07): the old id was one of 256 slots, so two
        // reminders held in the same class could land in one slot and the first one vanished.
        runCatching { NotificationManagerCompat.from(context).notify(quietTag(id), QUIET_ID_BASE, n) }
        runCatching { (context.applicationContext as? JarvisApp)?.container?.wrist?.onAlarmRinging(words, body) }
        Log.i(TAG, "reminder $id held quiet in class")
    }
}
