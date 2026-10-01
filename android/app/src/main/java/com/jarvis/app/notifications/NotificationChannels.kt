package com.jarvis.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import androidx.core.content.getSystemService

/**
 * The channels, and what each is allowed to do to the phone.
 *
 * Importance lives here, on the device — the server only says which channel
 * an event belongs to. Two channels are loud by design (v5, 2026-09-20):
 * [ALARMS], for a reminder the owner set himself, rings with the alarm sound
 * like a real alarm app; [URGENT], for a phone about to die, sounds once.
 * Everything else is quiet, because reminder fatigue kills the habit the
 * feature exists to build.
 */
object NotificationChannels {

    const val CLASSES = "classes"
    const val DEADLINES = "deadlines"
    const val REMINDERS = "reminders"
    // Suffixed: a channel's sound is fixed the day it is created, so a new
    // sound is a new channel. The old ones are deleted below.
    const val ALARMS = "alarms_v2"
    const val JARVIS = "jarvis_v2"
    const val URGENT = "urgent_v2"
    /** The watch link and a worker's brief foreground moment: present, silent, out of the way. */
    const val QUIET = "jarvis_quiet"

    /** The night's nags: a banner on a lit screen, no sound, no buzz (2026-10-01). */
    const val NIGHT = "jarvis_night"

    /** The live line in the shade and on the lock screen — what is next — silent (2026-09-23). */
    const val HUD = "jarvis_hud"

    /** "This week's watch face is ready" — once per new face, silent (2026-09-25). */
    const val FACE = "watch_face"

    /** In class: shown, never heard — the wrist buzzes instead (2026-09-25). */
    const val IN_CLASS = "in_class"
    private val RETIRED = listOf("alarms", "jarvis", "urgent", "study_plan", "daily_brief", "reviews")

    private enum class Sound { NONE, CHIME, SILENT, SILENT_NO_BYPASS }

    private data class Def(val id: String, val name: String, val importance: Int, val sound: Sound = Sound.NONE)

    private val definitions =
        listOf(
            // The alarm page rings with the ringtone he chose; the channel stays
            // silent so the two never sound together.
            Def(ALARMS, "Alarms", NotificationManager.IMPORTANCE_HIGH, Sound.SILENT),
            Def(URGENT, "Urgent — phone about to die", NotificationManager.IMPORTANCE_HIGH, Sound.CHIME),
            Def(JARVIS, "Jarvis says", NotificationManager.IMPORTANCE_HIGH, Sound.CHIME),
            Def(NIGHT, "Jarvis at night — silent", NotificationManager.IMPORTANCE_HIGH, Sound.SILENT_NO_BYPASS),
            Def(CLASSES, "Classes", NotificationManager.IMPORTANCE_HIGH),
            Def(REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH),
            Def(DEADLINES, "Deadlines", NotificationManager.IMPORTANCE_DEFAULT),
            Def(QUIET, "Jarvis running (watch link)", NotificationManager.IMPORTANCE_MIN, Sound.SILENT_NO_BYPASS),
            Def(HUD, "Jarvis — what's next", NotificationManager.IMPORTANCE_LOW, Sound.SILENT_NO_BYPASS),
            Def(FACE, "Watch face ready", NotificationManager.IMPORTANCE_LOW, Sound.SILENT_NO_BYPASS),
            Def(IN_CLASS, "In class — silent", NotificationManager.IMPORTANCE_DEFAULT, Sound.SILENT_NO_BYPASS),
        )

    /** Idempotent: creating an existing channel does not reset the user's choices. */
    fun ensure(context: Context) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        RETIRED.forEach { runCatching { manager.deleteNotificationChannel(it) } }
        definitions.forEach { def ->
            val channel = NotificationChannel(def.id, def.name, def.importance)
            channel.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            when (def.sound) {
                Sound.CHIME -> {
                    channel.setSound(
                        android.net.Uri.parse("android.resource://${context.packageName}/${com.jarvis.app.R.raw.jarvis_chime}"),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    channel.enableVibration(true)
                    channel.vibrationPattern = longArrayOf(0, 120, 80, 120)
                    if (def.id == URGENT) channel.setBypassDnd(true)
                }
                Sound.SILENT -> {
                    channel.setSound(null, null)
                    channel.enableVibration(false)
                    channel.setBypassDnd(true)
                }
                Sound.SILENT_NO_BYPASS -> {
                    channel.setSound(null, null)
                    channel.enableVibration(false)
                    channel.setShowBadge(false)
                }
                Sound.NONE -> Unit
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** Unknown channels fall back to Reminders rather than being dropped. */
    fun resolve(channel: String): String =
        definitions.firstOrNull { it.id == channel }?.id ?: REMINDERS
}
