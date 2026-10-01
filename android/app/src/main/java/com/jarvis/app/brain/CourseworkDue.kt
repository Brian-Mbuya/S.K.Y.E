package com.jarvis.app.brain

import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.notifications.LocalReminders
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * One way a due date lands on coursework (2026-10-01). The hold on the home screen ("when is it
 * due?") and a message that says so ("presentations start next week", "the assignment is due Friday
 * 5pm") both come through here: a dated assessment for the work — queued for the Dell and kept here
 * at once, so it shows with the Dell down — and the evening before and the day itself ring
 * ([CourseworkBook.reminderMoments]). [CourseworkBook] then reads the task and the assessment as one.
 */
object CourseworkDue {
    /**
     * [c] is due at [due] ([LocalTime] 23:59 for "that day"). Returns false when that date was already on
     * record for it, so a word said twice — or read again by the catch-up — rings once.
     */
    suspend fun attach(app: JarvisApp, c: Coursework, due: LocalDateTime, why: String? = null): Boolean {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val date = due.toLocalDate().toString()
        val known = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())
        if (known.any { it.courseCode.equals(c.unit, ignoreCase = true) && it.assessmentDate == date && it.title == c.title }) return false

        val timed = due.toLocalTime() != LocalTime.of(23, 59)
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val courseId =
            courses.firstOrNull { it.code.equals(c.unit, ignoreCase = true) }?.id
                ?: slots.firstOrNull { it.courseCode.equals(c.unit, ignoreCase = true) }?.courseId
        val kind = if (c.isCat) "CAT" else "assignment"
        val dueTime = if (timed) "%02d:%02d".format(due.hour, due.minute) else null
        if (courseId != null) {
            container.outbox.queueAssessment(
                AssessmentCreate(
                    courseId = courseId,
                    kind = kind,
                    title = c.title,
                    assessmentDate = date,
                    dueTime = dueTime,
                    notes = listOfNotNull(c.brief.take(150).ifBlank { null }, why).joinToString(" · ").take(200),
                ),
            )
        }
        // Here at once, Dell or no Dell; the Dell's own copy replaces it at the next sync.
        runCatching { db.academicDao().putAssessments(listOf(CachedAssessment("local:${c.taskId ?: c.title}", c.unit, kind, c.title, date, dueTime, null))) }
        val now = LocalDateTime.now()
        val clock = dueTime?.let { " at $it" }.orEmpty()
        for (at in CourseworkBook.reminderMoments(due, now)) {
            val words = if (at.toLocalDate() == due.toLocalDate()) "${c.title} is due today$clock" else "${c.title} is due tomorrow$clock"
            runCatching { LocalReminders.add(container, app, words, at.atZone(zone)) }
        }
        EventLog.record(db, EventType.TASK_CREATED, c.taskId, mapOf("due" to due.toString(), "what" to "coursework_due", "why" to why), outcome = "dated")
        return true
    }
}
