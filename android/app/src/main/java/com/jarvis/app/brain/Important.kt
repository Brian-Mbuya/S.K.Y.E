package com.jarvis.app.brain

import java.time.Duration
import java.time.ZonedDateTime

/**
 * What is TRULY important today (2026-11-15, Brian: "except deadlines, and THOSE that are TRULY important … those that
 * are truly important are showed in the home screen as need you"; 2026-11-13: "always display important stuff in the
 * home page, the circle").
 *
 * Most of the day is just the day ([DayPlan]). A handful of things are not: missing them costs something real. Those —
 * and only those — reach HOME, as NEEDS YOU and as marks on the circle. The test is the cost of missing it, never how
 * loud the source was:
 *
 *  - a deadline (coursework, a CAT, an exam) inside 48 hours, or overdue and still open;
 *  - a class or event starting within the next 3 hours;
 *  - a placed piece of work for a deadline inside 48 hours that has not started by its slot;
 *  - anything he starred himself.
 *
 * At most [MAX] at once, the soonest consequence first, so it can never turn back into a list.
 */
object Important {
    const val MAX = 3

    /** A deadline the day can't hold as an entry: a line in the sand. */
    data class Deadline(val id: String, val title: String, val due: ZonedDateTime, val taskId: String? = null, val done: Boolean = false)

    data class Item(
        val id: String,
        val title: String,
        /** What happens if he lets it go, in a few words: "CAT in 2 days — 0 h sat for it". */
        val stakes: String,
        val at: ZonedDateTime,
        /** What Done ticks, when it is a task. */
        val taskId: String? = null,
        val kind: DayPlan.Kind,
    )

    fun of(plan: DayPlan.Plan, deadlines: List<Deadline>, now: ZonedDateTime, starred: Set<String> = emptySet()): List<Item> {
        val out = mutableListOf<Item>()
        for (d in deadlines.filterNot { it.done }) {
            val h = Duration.between(now, d.due).toHours()
            if (h > 48) continue
            val stakes =
                when {
                    h < 0 -> "Overdue since ${clock(d.due, now)} — still open"
                    h < 24 -> "Due ${clock(d.due, now)} — today"
                    else -> "Due tomorrow ${"%02d:%02d".format(d.due.hour, d.due.minute)}"
                }
            out += Item("deadline:${d.id}", d.title, stakes, d.due, d.taskId, DayPlan.Kind.DEADLINE)
        }
        for (e in plan.entries) {
            if (!e.end.isAfter(now)) continue
            val mins = Duration.between(now, e.start).toMinutes()
            val important =
                ((e.kind == DayPlan.Kind.CLASS || e.kind == DayPlan.Kind.EVENT) && mins in 0..180) ||
                    (e.kind == DayPlan.Kind.DEADLINE && e.placed && e.alarm && mins <= 0) ||
                    e.id in starred || e.taskId in starred
            if (!important) continue
            if (out.any { it.taskId != null && it.taskId == e.taskId }) continue
            val stakes =
                when {
                    mins <= 0 && e.placed -> "Its slot started ${-mins} min ago — ${e.why}"
                    mins <= 0 -> "On now, until ${"%02d:%02d".format(e.end.hour, e.end.minute)}"
                    else -> "In $mins min${e.place?.let { " · ${it.lowercase().replace('_', ' ')}" } ?: ""}"
                }
            out += Item("entry:${e.id}", e.title, stakes, e.start, e.taskId, e.kind)
        }
        return out.sortedBy { it.at }.distinctBy { it.id }.take(MAX)
    }

    private fun clock(t: ZonedDateTime, now: ZonedDateTime): String =
        if (t.toLocalDate() == now.toLocalDate()) "%02d:%02d".format(t.hour, t.minute)
        else "${t.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} %02d:%02d".format(t.hour, t.minute)

    /**
     * The marks on HOME's circle: each important item as an angle on the 24-hour dial (0° = midnight, clockwise), so
     * the ring shows *where* in the day the things that matter sit, not only how much of the day is gone.
     */
    fun marks(items: List<Item>, now: ZonedDateTime): List<Pair<Float, String>> =
        items.filter { it.at.toLocalDate() == now.toLocalDate() }.map { ((it.at.hour * 60 + it.at.minute) / 1440f * 360f) to it.title }
}
