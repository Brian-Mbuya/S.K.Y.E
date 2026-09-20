package com.jarvis.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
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
    const val ALARMS = "alarms"
    const val JARVIS = "jarvis"
    const val URGENT = "urgent"

    private data class Def(val id: String, val name: String, val importance: Int, val alarmSound: Boolean = false)

    private val definitions =
        listOf(
            Def(ALARMS, "Alarms", NotificationManager.IMPORTANCE_HIGH, alarmSound = true),
            Def(URGENT, "Urgent — phone about to die", NotificationManager.IMPORTANCE_HIGH, alarmSound = true),
            Def(CLASSES, "Classes", NotificationManager.IMPORTANCE_HIGH),
            Def(REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH),
            Def(JARVIS, "Jarvis says", NotificationManager.IMPORTANCE_HIGH),
            Def(DEADLINES, "Deadlines", NotificationManager.IMPORTANCE_DEFAULT),
        )

    /** Idempotent: creating an existing channel does not reset the user's choices. */
    fun ensure(context: Context) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        definitions.forEach { def ->
            val channel = NotificationChannel(def.id, def.name, def.importance)
            if (def.alarmSound) {
                channel.setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                channel.enableVibration(true)
                channel.vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                channel.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                channel.setBypassDnd(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** Unknown channels fall back to Reminders rather than being dropped. */
    fun resolve(channel: String): String =
        definitions.firstOrNull { it.id == channel }?.id ?: REMINDERS
}
