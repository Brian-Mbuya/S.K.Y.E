package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.sensors.SensorWorker
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first

/**
 * Turning a message into the right thing (2026-09-22, hardened 2026-09-23):
 * reads [MessageIntel]'s notices and creates each as what it actually is — a
 * timetable-change proposal, an assessment, a task, or a reminder — instead
 * of one lossy reminder. Used by the capture bar (a pasted message) and by the
 * notification listener (the class group, read as it arrives).
 *
 * What the 23 Sep screen taught:
 *  - units are *his courses*, not only the timetable's slots, and a unit he
 *    does not take is nobody's business here;
 *  - a reminder for something that starts (an online class, a form that
 *    closes) rings *before* it, with the link — at 09:00 for a 09:00 class is
 *    late by definition;
 *  - WhatsApp re-posts a conversation's notification as it grows, so the same
 *    message arrives more than once: nothing is created twice;
 *  - a class rep's listing is checked, not saved ([ClassListing]); what it
 *    found is said back as a note.
 */
object MessageIntake {
    private const val TAG = "jarvis.intake"

    /** What a message became, and what Jarvis read in it that needed nothing doing. */
    data class Result(val captured: List<String>, val notes: List<String>) {
        val isEmpty: Boolean
            get() = captured.isEmpty() && notes.isEmpty()
    }

    /** The last meeting link each conversation posted, and when — "the link, then 'we start at 11'". */
    private val recentLinks = ConcurrentHashMap<String, Pair<String, Long>>()
    private const val LINK_MEMORY_MS = 30 * 60_000L

    /** "EB1/CS/23: Silvia" and "EB1/CS/23" are one conversation. */
    fun conversation(title: String): String = title.substringBefore(':').trim().lowercase(Locale.ROOT)

    suspend fun handle(app: JarvisApp, title: String, text: String, today: LocalDate = LocalDate.now(), nowMs: Long = System.currentTimeMillis()): Result {
        val container = app.container
        val db = container.database
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        if (slots.isEmpty() && courses.isEmpty()) return Result(emptyList(), emptyList())
        val zone = ZoneId.systemDefault()
        val convo = conversation(title)
        val remembered = recentLinks[convo]?.takeIf { nowMs - it.second <= LINK_MEMORY_MS }?.first
        MessageIntel.LINK.find(text)?.value?.let { recentLinks[convo] = it to nowMs }
        val notices = MessageIntel.read(title, text, slots, today, myUnits = courses.map { it.code }.toSet(), recentLink = remembered)
        if (notices.isEmpty()) return Result(emptyList(), emptyList())

        val done = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var scheduleHandled = false
        val pendingTasks = runCatching { db.taskDao().pending().map { it.title } }.getOrDefault(emptyList()).toMutableSet()
        val upcoming = runCatching { db.reminderDao().upcoming(nowMs) }.getOrDefault(emptyList())
        val assessments = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())

        for (n in notices) {
            when (n.action) {
                MessageIntel.Action.NOTE -> notes += n.title
                MessageIntel.Action.SCHEDULE_CHANGE -> {
                    val change = n.change
                    if (change != null) {
                        ClassChangeIntake.propose(app, change)?.let { done += it.headline.removeSuffix("?") }
                    } else if (!scheduleHandled) {
                        ClassChangeIntake.handle(app, title, text, today)?.let { done += it.headline.removeSuffix("?") }
                        scheduleHandled = true
                    }
                }
                MessageIntel.Action.ASSESSMENT -> {
                    val courseId = courses.firstOrNull { it.code.equals(n.unit, ignoreCase = true) }?.id
                        ?: slots.firstOrNull { it.courseCode.equals(n.unit, ignoreCase = true) }?.courseId
                    val date = (n.at?.toLocalDate() ?: today).toString()
                    val known = assessments.any { it.courseCode.equals(n.unit, ignoreCase = true) && it.assessmentDate == date }
                    if (courseId != null && !known) {
                        container.outbox.queueAssessment(
                            AssessmentCreate(
                                courseId = courseId,
                                kind = "CAT",
                                title = n.title,
                                assessmentDate = date,
                                dueTime = n.at?.toLocalTime()?.toString(),
                                notes = n.detail.take(200),
                            ),
                        )
                        done += n.title
                    } else if (courseId == null && n.title !in pendingTasks) {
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
                    val now = ZonedDateTime.now(zone)
                    if (at != null && at.isAfter(now)) {
                        // Ring before the thing starts; if that moment has passed, now.
                        val fireAt = at.minusMinutes(n.leadMinutes).let { if (it.isAfter(now.plusSeconds(30))) it else now.plusMinutes(1) }
                        val title = reminderTitle(n.title, n.link)
                        val already = upcoming.any { it.kind == "reminder" && LocalReminders.displayTitle(it.title) == LocalReminders.displayTitle(title) && kotlin.math.abs(it.fireAt - fireAt.toInstant().toEpochMilli()) < 30 * 60_000L }
                        if (!already) {
                            LocalReminders.add(container, app, title, fireAt)
                            done += "${n.title} · rings ${"%02d:%02d".format(fireAt.hour, fireAt.minute)}"
                        }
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
        if (notes.isNotEmpty()) Log.i(TAG, "read, nothing to do: ${notes.joinToString(" · ")}")
        return Result(done, notes)
    }

    /** The reminder's words, with the link riding along so the alarm can offer Join (the Dell keeps the text). */
    fun reminderTitle(title: String, link: String?): String = if (link == null) title else "$title · $link"
}
