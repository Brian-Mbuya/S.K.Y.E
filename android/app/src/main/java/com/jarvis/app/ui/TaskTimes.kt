package com.jarvis.app.ui

import com.jarvis.app.data.local.CachedTask
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * A task with a time is part of the day (2026-11-13, Brian: "i have an online meeting today for TAF yet it shows just
 * wind down and sleep … they should work together"). Tasks lived only in their own list, so the day, the ring on HOME
 * and NEXT never showed them, and thirteen piled up unseen. A task whose time is known is now a commitment like any
 * other, at that time, on that day.
 *
 * Its time is the due time kept for it ([com.jarvis.app.brain.CheckIns.dueTasks]); failing that, a clock in its own
 * title ("Virtual Debate at 8pm"), read as today when that is still ahead. A title clock carries no date, so a task
 * left unticked shows again the next day: said here, because it is a guess. Coursework is not handled here; it has its
 * deadline already.
 */
object TaskTimes {
    private val CLOCK_12 = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)\b""", RegexOption.IGNORE_CASE)
    private val CLOCK_24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")

    /** A clock time said in [text], or null. */
    fun clock(text: String): LocalTime? {
        CLOCK_12.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            if (h !in 1..12) return null
            val pm = m.groupValues[3].equals("pm", ignoreCase = true)
            return LocalTime.of((h % 12) + if (pm) 12 else 0, m.groupValues[2].toIntOrNull() ?: 0)
        }
        return CLOCK_24.find(text)?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
    }

    /** When [task] happens, if that is known and not yet past. */
    fun at(task: CachedTask, due: Map<String, Long>, now: ZonedDateTime): ZonedDateTime? {
        due[task.title]?.let { ms -> return Instant.ofEpochMilli(ms).atZone(now.zone).takeIf { !it.isBefore(now) } }
        val t = clock(task.title) ?: return null
        return now.toLocalDate().atTime(t).atZone(now.zone).takeIf { it.isAfter(now) }
    }

    /** The timed tasks as commitments, for the day, the ring and NEXT. [isCoursework] leaves CATs and assignments out. */
    fun commitments(tasks: List<CachedTask>, due: Map<String, Long>, now: ZonedDateTime, isCoursework: (String) -> Boolean): List<Commitment> =
        tasks.filter { it.status == "pending" && !isCoursework(it.title) }.mapNotNull { t ->
            val at = at(t, due, now) ?: return@mapNotNull null
            Commitment(kind = Commitment.Kind.REMINDER, title = t.title, start = at, end = null, venue = null, note = "task", key = "task:${t.id}")
        }
}
