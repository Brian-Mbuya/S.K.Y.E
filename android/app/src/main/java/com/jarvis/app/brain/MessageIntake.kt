package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.sensors.SensorWorker
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.first

/**
 * Turning a message into the right thing (2026-09-22): reads [MessageIntel]'s
 * notices and creates each as what it actually is — a timetable-change proposal,
 * an assessment, a task, or a reminder — instead of one lossy reminder. Used by
 * the capture bar (a pasted message) and by the notification listener (the class
 * group, read as it arrives). Returns a short list of what it captured, so the
 * user sees "COSC 435 online class · COSC 434 assignment", not silence.
 */
object MessageIntake {
    private const val TAG = "jarvis.intake"

    suspend fun handle(app: JarvisApp, title: String, text: String, today: LocalDate = LocalDate.now()): List<String> {
        val container = app.container
        val db = container.database
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        if (slots.isEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        val notices = MessageIntel.read(title, text, slots, today)
        if (notices.isEmpty()) return emptyList()

        val done = mutableListOf<String>()
        var scheduleHandled = false
        val pendingTasks = runCatching { db.taskDao().pending().map { it.title } }.getOrDefault(emptyList()).toMutableSet()

        for (n in notices) {
            when (n.action) {
                MessageIntel.Action.SCHEDULE_CHANGE -> {
                    if (!scheduleHandled) {
                        ClassChangeIntake.handle(app, title, text, today)?.let { done += it.headline.removeSuffix("?") }
                        scheduleHandled = true
                    }
                }
                MessageIntel.Action.ASSESSMENT -> {
                    val courseId = slots.firstOrNull { it.courseCode.equals(n.unit, ignoreCase = true) }?.courseId
                    if (courseId != null) {
                        container.outbox.queueAssessment(
                            AssessmentCreate(
                                courseId = courseId,
                                kind = "CAT",
                                title = n.title,
                                assessmentDate = (n.at?.toLocalDate() ?: today).toString(),
                                dueTime = n.at?.toLocalTime()?.toString(),
                                notes = n.detail.take(200),
                            ),
                        )
                        done += n.title
                    } else if (n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        done += n.title
                    }
                }
                MessageIntel.Action.TASK -> {
                    if (n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        EventLog.record(db, EventType.TASK_CREATED, null, mapOf("title" to n.title, "from" to "message"))
                        done += n.title
                    }
                }
                MessageIntel.Action.REMINDER -> {
                    val at = n.at?.atZone(zone)
                    if (at != null && at.isAfter(ZonedDateTime.now(zone))) {
                        LocalReminders.add(container, app, n.title, at)
                        done += "${n.title} · ${at.toLocalTime()}"
                    } else if (at == null && n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        done += n.title
                    }
                }
            }
        }

        if (done.isNotEmpty()) {
            runCatching {
                val token = container.settings.token.first()
                if (token.isNotBlank()) container.outbox.drain(container.api(container.settings.baseUrl.first()), "Bearer $token")
            }
            SensorWorker.enqueue(app)
            Log.i(TAG, "captured from message: ${done.joinToString(" · ")}")
        }
        return done
    }
}
