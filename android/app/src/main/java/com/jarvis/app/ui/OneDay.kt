package com.jarvis.app.ui

import com.jarvis.app.brain.Coursework
import com.jarvis.app.brain.DayPlan
import com.jarvis.app.brain.FollowThrough
import com.jarvis.app.brain.Important
import com.jarvis.app.data.local.CachedTask
import java.time.ZonedDateTime

/**
 * The one optimal day, read off what HOME already has (2026-11-15). [HomeViewModel] passes the day's commitments (classes,
 * events, routine, timed tasks — the same list the timeline and NEXT read), the open tasks and the coursework; this turns
 * them into [DayPlan]'s single list, the few [Important] things for NEEDS YOU and the circle, and the [FollowThrough]
 * questions for anything he let pass. Pure, so the screen can be drawn from it in a test.
 */
data class OneDay(
    val plan: DayPlan.Plan,
    val important: List<Important.Item>,
    /** Angles on HOME's 24 h circle for today's important items. */
    val marks: List<Pair<Float, String>>,
    val asks: List<FollowThrough.Ask>,
) {
    /** Where Skye put this task today, as its row says it: "PLANNED 14:15–14:45"; with no room, why not. */
    fun label(vararg ids: String?): String? {
        val keys = ids.filterNotNull().toSet()
        entry(keys)?.let { e -> return "PLANNED %02d:%02d–%02d:%02d".format(e.start.hour, e.start.minute, e.end.hour, e.end.minute) }
        return plan.unplaced.firstOrNull { it.id in keys }?.why?.replaceFirstChar { it.uppercase() }
    }

    private fun entry(keys: Set<String>): DayPlan.Entry? = plan.entries.firstOrNull { it.placed && (it.id in keys || (it.taskId != null && it.taskId in keys)) }

    /**
     * The rows with the plan written on them: a task with no clock time of its own carries its slot (or why it has
     * none) at the front of its small line. [sort] puts the placed ones first, in the order of the day.
     */
    fun planned(rows: List<Row>, sort: Boolean = false): List<Row> {
        val out =
            rows.map { r ->
                if (r.at != null) return@map r
                val l = label(r.taskId, r.id, "coursework:${r.id}") ?: return@map r
                r.copy(meta = listOf(l, r.meta).filter { it.isNotBlank() }.joinToString(" · "))
            }
        if (!sort) return out
        return out.sortedBy { r -> entry(setOfNotNull(r.taskId, r.id, "coursework:${r.id}"))?.start?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE }
    }

    companion object {
        private val CAT_WORD = Regex("""(?i)\b(cat|test|quiz|exam)\b""")

        val EMPTY = OneDay(DayPlan.Plan(emptyList(), emptyList()), emptyList(), emptyList(), emptyList())

        fun of(
            commitments: List<Commitment>,
            tasks: List<CachedTask>,
            coursework: List<Coursework>,
            now: ZonedDateTime,
            until: ZonedDateTime,
            /** Ids done, skipped or answered today: not placed or asked again. */
            settled: Set<String> = emptySet(),
            asked: Set<String> = emptySet(),
            firstSeen: Map<String, ZonedDateTime> = emptyMap(),
            facts: FollowThrough.Facts = FollowThrough.Facts(),
            pins: Map<String, Pair<ZonedDateTime, ZonedDateTime>> = emptyMap(),
            /** What he answered the last time each task's slot passed ([FollowThrough.adjust]). */
            lessons: Map<String, FollowThrough.Learned> = emptyMap(),
        ): OneDay {
            val today = now.toLocalDate()
            val fixed =
                commitments
                    .filter { it.start.toLocalDate() == today && !it.allDay && it.kind != Commitment.Kind.DEADLINE }
                    .map { c ->
                        val kind =
                            when (c.kind) {
                                Commitment.Kind.CLASS -> DayPlan.Kind.CLASS
                                Commitment.Kind.EVENT -> DayPlan.Kind.EVENT
                                Commitment.Kind.ROUTINE -> DayPlan.Kind.ROUTINE
                                Commitment.Kind.REMINDER -> if (c.key?.startsWith("task:") == true) DayPlan.Kind.TASK else DayPlan.Kind.REMINDER
                                Commitment.Kind.DEADLINE -> DayPlan.Kind.DEADLINE
                            }
                        val id = if (c.kind == Commitment.Kind.ROUTINE) "routine:${c.key ?: c.title}:$today" else c.key ?: "${c.kind}:${c.title}:${c.start}"
                        DayPlan.of(id, kind, c.title, c.start, c.end, c.venue, c.key?.takeIf { it.startsWith("task:") }?.removePrefix("task:"))
                            .let { e -> if (kind == DayPlan.Kind.ROUTINE) e.copy(alarm = c.key == "wake" || c.key == "gym", weight = 0.2) else e }
                    }
            val timedIds = fixed.mapNotNull { it.taskId }.toSet()
            val cwTaskIds = coursework.mapNotNull { it.taskId }.toSet()
            val open =
                // "going to the gym right now" is the gym, which the routine holds with its workout: never a work block
                // of its own (2026-11-17, 691: it was placed at 00:00 and rung hourly).
                tasks.filter { it.status == "pending" && it.id !in timedIds && it.id !in cwTaskIds && !com.jarvis.app.brain.SkyeRings.gym(it.title) }.map { t ->
                    DayPlan.Open(t.id, com.jarvis.app.brain.SkyeRings.short(t.title), firstSeen = firstSeen[t.id], place = com.jarvis.app.brain.TaskWhere.infer(t.title, t.detail).place)
                } +
                    coursework.map { cw ->
                        DayPlan.Open(
                            id = cw.taskId ?: "coursework:${cw.assessmentId}",
                            // Short, in Skye's words: never a chat's whole line with where it was posted (2026-11-17).
                            // A CAT is revision (2026-11-24: "COSC 464 — CAT/test Wednesday" got no block the day before it).
                            title = if (CAT_WORD.containsMatchIn(cw.title)) "Revise ${cw.unit} for the CAT" else com.jarvis.app.brain.SkyeRings.work(cw.title),
                            // With no date, the weekday its words say ("…Wednesday"): due then, so the planner ranks it.
                            // Its date as known (the CAT's own date, set by the class's message — DayTick); never a guess from a
                            // weekday in its words (2026-11-25: "CAT/test Wednesday" read as today made a 2 Dec CAT overdue).
                            due = cw.due?.atZone(now.zone),
                            // Revision for a CAT is two hours; writing an assignment one; the planner splits nothing yet.
                            minutes = if (CAT_WORD.containsMatchIn(cw.title)) 120 else 60,
                            coursework = true,
                            firstSeen = cw.taskId?.let { firstSeen[it] },
                        )
                    }
            val plan = DayPlan.build(fixed, open.map { FollowThrough.adjust(it, lessons[it.id], today) }, now, until, settled, pins)
            val deadlines =
                coursework.mapNotNull { cw ->
                    cw.due?.let { Important.Deadline(cw.taskId ?: "coursework:${cw.assessmentId}", cw.title, it.atZone(now.zone), cw.taskId) }
                }
            val important = Important.of(plan, deadlines, now)
            val free = freeBefore(plan, deadlines, now, until)
            return OneDay(plan, important, Important.marks(important, now), FollowThrough.asks(plan, now, settled, asked, facts.copy(freeBefore = free, firstSeen = firstSeen + facts.firstSeen)))
        }

        /** Free minutes left today between now and each deadline — what a skip of its work really costs. */
        private fun freeBefore(plan: DayPlan.Plan, deadlines: List<Important.Deadline>, now: ZonedDateTime, until: ZonedDateTime): Map<String, Long> =
            deadlines.associate { d ->
                val end = minOf(d.due, until)
                var free = java.time.Duration.between(now, end).toMinutes().coerceAtLeast(0)
                plan.entries.filter { !it.placed && it.end.isAfter(now) && it.start.isBefore(end) }.forEach { e ->
                    free -= java.time.Duration.between(maxOf(e.start, now), minOf(e.end, end)).toMinutes().coerceAtLeast(0)
                }
                d.id to free.coerceAtLeast(0)
            }
    }
}
