package com.jarvis.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.getSystemService

/**
 * The five channels the spec defines. Importance lives here, on the device —
 * the server only says which channel an event belongs to.
 *
 * Importance is deliberately low for everything except a class about to start
 * and a reminder the user set themselves. Reminder fatigue kills the habit the
 * feature exists to build.
 */
object NotificationChannels {

    const val CLASSES = "classes"
    const val DEADLINES = "deadlines"
    const val REMINDERS = "reminders"
    const val STUDY_PLAN = "study_plan"
    const val DAILY_BRIEF = "daily_brief"
    const val REVIEWS = "reviews"

    private val definitions =
        listOf(
            Triple(CLASSES, "Classes", NotificationManager.IMPORTANCE_HIGH),
            Triple(REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH),
            Triple(DEADLINES, "Deadlines", NotificationManager.IMPORTANCE_DEFAULT),
            Triple(STUDY_PLAN, "Study plan", NotificationManager.IMPORTANCE_DEFAULT),
            Triple(DAILY_BRIEF, "Daily brief", NotificationManager.IMPORTANCE_LOW),
            Triple(REVIEWS, "Reviews", NotificationManager.IMPORTANCE_LOW),
        )

    /** Idempotent: creating an existing channel does not reset the user's choices. */
    fun ensure(context: Context) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        definitions.forEach { (id, name, importance) ->
            manager.createNotificationChannel(NotificationChannel(id, name, importance))
        }
    }

    /** Unknown channels fall back to Reminders rather than being dropped. */
    fun resolve(channel: String): String =
        definitions.firstOrNull { it.first == channel }?.first ?: REMINDERS
}
