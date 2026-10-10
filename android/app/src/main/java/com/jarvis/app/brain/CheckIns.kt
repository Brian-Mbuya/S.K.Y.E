package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.sensors.RoutineItem
import java.time.Instant
import java.time.ZonedDateTime

/**
 * "Did you do it?" (2026-10-08, Brian: "knowing the tasks, reminders, moving tasks, asking if they
 * are completed"). After a habit's time has passed, or a dated task's due time, Jarvis asks once,
 * with Done and Not yet. Done ticks it (the task on the Dell too); Not yet on a task moves its
 * due a day on and asks again then. Never more than once per item per day.
 */
object CheckIns {
    const val PREFIX = "check:"

    /** How long after a habit ends it is still worth asking about. */
    const val HABIT_WINDOW_MS = 3 * 60 * 60_000L

    /** How long after a task's due it is still asked about. */
    const val TASK_WINDOW_MS = 2L * 24 * 60 * 60_000L

    fun cards(now: ZonedDateTime, today: List<RoutineItem>, due: Map<String, Long>, answered: Set<String>, overdue: Map<String, Long> = emptyMap()): List<Intervention> {
        val nowMs = now.toInstant().toEpochMilli()
        val date = now.toLocalDate()
        val out = mutableListOf<Intervention>()
        for (h in today.filter { it.key.startsWith("habit:") }) {
            val end = h.end ?: continue
            val endMs = end.toInstant().toEpochMilli()
            if (nowMs < endMs || nowMs - endMs > HABIT_WINDOW_MS) continue
            val id = "$PREFIX${h.key}:$date"
            if (id in answered) continue
            out += card(id, "Did you ${h.title.replaceFirstChar { it.lowercase() }}?", "It was planned for %02d:%02d.".format(h.start.hour, h.start.minute), h.key)
        }
        // Coursework whose due date has passed and is still open: only he knows if it went in — asked once a day, a card.
        for ((title, dueMs) in overdue) {
            if (nowMs < dueMs || title in due) continue
            val id = "${PREFIX}task:$title:$date"
            if (id in answered) continue
            val at = Instant.ofEpochMilli(dueMs).atZone(now.zone)
            out += card(id, "Done: $title?", "It was due ${at.dayOfMonth} ${at.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}. Done takes it off; Not yet keeps it open.", title)
        }
        for ((title, dueMs) in due) {
            if (nowMs < dueMs || nowMs - dueMs > TASK_WINDOW_MS) continue
            val id = "${PREFIX}task:$title:$date"
            if (id in answered) continue
            val at = Instant.ofEpochMilli(dueMs).atZone(now.zone)
            out += card(id, "Done: $title?", "It was due ${if (at.toLocalDate() == date) "at" else at.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} %02d:%02d.".format(at.hour, at.minute), title)
        }
        return out
    }

    private fun card(id: String, title: String, body: String, eventId: String) =
        Intervention(
            id = id,
            type = Intervention.TYPE_ERRAND,
            eventId = eventId,
            status = "ASK",
            level = 1,
            urgency = Urgency.LOW,
            title = title,
            body = body,
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = listOf(InterventionAction.DONE, InterventionAction.DISMISS),
            outcome = null,
            why = listOf("asking once whether it happened"),
        )

    // --- what is stored: dated tasks, and what he has answered ----------------------------------

    private const val PREFS = "jarvis_checkins"

    fun dueTasks(context: Context): Map<String, Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.filterKeys { it.startsWith("due:") }.mapNotNull { (k, v) -> (v as? Long)?.let { k.removePrefix("due:") to it } }.toMap()

    fun setDue(context: Context, title: String, dueMs: Long) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("due:$title", dueMs).apply()

    fun clearDue(context: Context, title: String) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("due:$title").apply()

    fun answered(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("answered", emptySet()).orEmpty()

    fun answer(context: Context, id: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Only the last week's answers are worth keeping.
        val keep = p.getStringSet("answered", emptySet()).orEmpty().toList().takeLast(200).toSet()
        p.edit().putStringSet("answered", keep + id).apply()
    }
}
