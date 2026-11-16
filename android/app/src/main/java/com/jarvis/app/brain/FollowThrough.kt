package com.jarvis.app.brain

import java.time.Duration
import java.time.ZonedDateTime

/**
 * When he doesn't follow the plan (2026-11-15, Brian: "if i don't follow the BEST optimal schedule for my day it asks
 * why and more importantly tells me repercussions for not following").
 *
 * An entry Skye placed (or a routine block with a purpose — gym, revision) whose time has passed with no sign of it is
 * not silently pushed round the day again. Skye asks once, with the reasons he would actually give as one-tap answers,
 * and says plainly what letting it go costs — worked out from the plan, not a generic warning:
 *
 *  - coursework: hours left before it is due against the hours it needs, and what is left of the free time to do it in;
 *  - the gym: days since he last trained and what that does to the week's plan;
 *  - revision: the nearest CAT or exam and how much has been sat for it;
 *  - any task: how long it has been waiting, and that it moves to tomorrow's first free slot.
 *
 * His answer is the learning signal: "too tired" moves the next one earlier and shorter, "no time" makes the planner
 * leave more slack, "didn't need to" drops it, "doing it now" starts it. Asked once per entry per day, never at night,
 * never in class. Pure.
 */
object FollowThrough {
    const val PREFIX = "missed:"

    /** How long after its slot ends a missed entry is still worth asking about. */
    const val ASK_WITHIN_MIN = 90L

    /** The answers he can give, each one teaching the planner something different. */
    enum class Why(val label: String, val response: String) {
        NOW("Doing it now", "now"),
        TIRED("Too tired", "tired"),
        NO_TIME("No time", "no_time"),
        FORGOT("Forgot", "forgot"),
        NOT_NEEDED("Not needed", "not_needed"),
    }

    data class Ask(
        val id: String,
        val entryId: String,
        val taskId: String?,
        val title: String,
        /** "You were meant to do this at 14:00." */
        val question: String,
        /** What it costs, concrete: "CAT Thu — 2 h of the 4 it needs are left in your free time before then." */
        val repercussion: String,
        val answers: List<Why> = Why.entries.toList(),
        /** How much is at stake, lowest first: 0 a deadline's work, 1 revision, 2 the gym, 3 any other task. */
        val stake: Int = 3,
    )

    /** At most this many "Skipped: X?" a day: past that Skye is nagging, and he stops answering. */
    const val MAX_ASKS_PER_DAY = 3

    /**
     * The one ask that may be said now, or none: never more than one a tick, never more than [MAX_ASKS_PER_DAY] a day,
     * the costliest first. The rest stay owed and are weighed again at the next tick, while their slot is still fresh.
     */
    fun gate(asks: List<Ask>, askedToday: Int): Ask? =
        if (askedToday >= MAX_ASKS_PER_DAY) null else asks.sortedWith(compareBy<Ask> { it.stake }.thenBy { it.id }).firstOrNull()

    /** What he said about a task the last time its slot passed: the answer, the hour the slot started, the day. */
    data class Learned(val why: Why, val hour: Int, val day: java.time.LocalDate)

    /** Lessons older than this are forgotten: a tired Tuesday is not a rule for life. */
    const val LESSON_DAYS = 7L

    /**
     * [t] as the planner should now see it. "Too tired" at 20:00 → ten minutes shorter and tried before 18:00;
     * "no time" → a quarter hour of room after it. Other answers change nothing. Only ever a nudge: [DayPlan.build]
     * falls back to any free stretch, so a lesson cannot push a task out of the day.
     */
    fun adjust(t: DayPlan.Open, l: Learned?, today: java.time.LocalDate): DayPlan.Open {
        if (l == null || l.day.isAfter(today) || java.time.temporal.ChronoUnit.DAYS.between(l.day, today) > LESSON_DAYS) return t
        val lesson = lesson(l.why)
        if (lesson.minutesDelta == 0L && lesson.hourDelta == 0 && lesson.slackMin == 0L) return t
        val at = "%02d:00".format(l.hour)
        return t.copy(
            minutes = (t.minutes + lesson.minutesDelta).coerceAtLeast(DayPlan.MIN_SLOT_MIN),
            preferBefore = if (lesson.hourDelta != 0) (l.hour + lesson.hourDelta).coerceIn(7, 22) else t.preferBefore,
            slackMin = maxOf(t.slackMin, lesson.slackMin),
            learned = if (lesson.hourDelta != 0) "earlier — you were too tired at $at" else "more room — no time at $at",
        )
    }

    /** Facts the consequence is worked out from; all optional, all from things the engine already knows. */
    data class Facts(
        /** Free minutes left between now and each deadline, by entry or task id. */
        val freeBefore: Map<String, Long> = emptyMap(),
        /** Days since he last trained. */
        val daysSinceGym: Long? = null,
        /** The nearest assessment: what, and when. */
        val nextAssessment: Pair<String, ZonedDateTime>? = null,
        /** Minutes of study sat this week. */
        val studiedThisWeekMin: Long = 0,
        /** When each task was first seen. */
        val firstSeen: Map<String, ZonedDateTime> = emptyMap(),
        /** He is in class or asleep: nothing is asked. */
        val quiet: Boolean = false,
    )

    /**
     * The entries he let pass. [done] holds entry ids and task ids he finished or answered today. Only entries Skye
     * placed, and the routine blocks with a purpose, are asked about — a meal or a wind-down is not a failure.
     */
    fun asks(plan: DayPlan.Plan, now: ZonedDateTime, done: Set<String>, asked: Set<String>, facts: Facts = Facts()): List<Ask> {
        if (facts.quiet) return emptyList()
        if (now.hour >= 23 || now.hour < 6) return emptyList()
        return plan.entries
            .filter { e -> e.placed || purposeful(e) }
            .filter { e -> !e.end.isAfter(now) && Duration.between(e.end, now).toMinutes() <= ASK_WITHIN_MIN }
            .filterNot { e -> e.id in done || (e.taskId != null && e.taskId in done) }
            .map { e -> e to "$PREFIX${e.id}:${now.toLocalDate()}" }
            .filterNot { (_, id) -> id in asked }
            .map { (e, id) ->
                Ask(
                    id = id,
                    entryId = e.id,
                    taskId = e.taskId,
                    title = "Skipped: ${e.title}?",
                    question = "It was planned for %02d:%02d–%02d:%02d. What happened?".format(e.start.hour, e.start.minute, e.end.hour, e.end.minute),
                    repercussion = repercussion(e, now, facts),
                    stake =
                        when {
                            e.kind == DayPlan.Kind.DEADLINE -> 0
                            e.id.startsWith("routine:revision:") -> 1
                            e.id.startsWith("routine:gym:") -> 2
                            else -> 3
                        },
                )
            }
    }

    private fun purposeful(e: DayPlan.Entry): Boolean =
        e.kind == DayPlan.Kind.ROUTINE && (e.id.startsWith("routine:gym:") || e.id.startsWith("routine:revision:"))

    /** What letting [e] go costs, in one or two plain sentences. */
    fun repercussion(e: DayPlan.Entry, now: ZonedDateTime, f: Facts): String {
        if (e.id.startsWith("routine:gym:")) {
            val d = f.daysSinceGym
            return when {
                d == null -> "No gym on record this week. Skipping keeps it that way — the week's plan loses a session."
                d >= 4 -> "That's $d days without training. Strength and the habit both drop off after about four; the next slot is tomorrow."
                else -> "$d days since your last session. One skip is fine; two in a row and the week's plan falls behind."
            }
        }
        if (e.id.startsWith("routine:revision:")) {
            val a = f.nextAssessment
            val h = f.studiedThisWeekMin / 60
            return if (a != null) {
                val days = Duration.between(now, a.second).toDays()
                "${a.first} is in ${if (days <= 0) "under a day" else "$days days"}, and you've sat ${h} h this week. Every skipped sitting lands on the night before."
            } else {
                "You've sat $h h this week. Exams start 9 Dec — a skipped sitting now is two later."
            }
        }
        if (e.kind == DayPlan.Kind.DEADLINE) {
            val free = f.freeBefore[e.id] ?: f.freeBefore[e.taskId]
            val need = e.minutes
            return when {
                free == null -> "It's coursework with a due date. Skipping it pushes the work closer to the deadline."
                free < need -> "Only ${free} min of free time left before it's due — less than the ${need} min it needs. This one is now at risk."
                else -> "${free / 60} h of free time left before it's due. Skip again and it starts eating your sleep."
            }
        }
        val waited = (f.firstSeen[e.taskId] ?: f.firstSeen[e.id])?.let { Duration.between(it, now).toDays() }
        return when {
            waited != null && waited >= 3 -> "It has waited $waited days. It moves to tomorrow's first free slot — the pile grows by one."
            else -> "It moves to tomorrow's first free slot."
        }
    }

    /**
     * What his answer teaches, as an adjustment the planner reads next time it places that kind of thing. Kept small
     * and readable: a minutes change and a shift in the hour, never a model.
     */
    data class Lesson(val minutesDelta: Long = 0, val hourDelta: Int = 0, val drop: Boolean = false, val slackMin: Long = 0)

    fun lesson(why: Why): Lesson =
        when (why) {
            Why.NOW -> Lesson()
            Why.TIRED -> Lesson(minutesDelta = -10, hourDelta = -2)
            Why.NO_TIME -> Lesson(slackMin = 15)
            Why.FORGOT -> Lesson()
            Why.NOT_NEEDED -> Lesson(drop = true)
        }
}
