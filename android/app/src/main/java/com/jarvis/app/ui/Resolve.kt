package com.jarvis.app.ui

import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.ResolvedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * One status for everything in his days (Brian's spec §5, step 3, 2026-10-29). A past time alone is never "missed":
 * with no evidence it is UNCONFIRMED.
 */
enum class CommitStatus {
    /** Something says it is on: he set it, he said he is going, a message confirmed or changed it, he is there. */
    CONFIRMED,

    /** Only predicted: the timetable, the routine, a chat's event nobody confirmed. */
    PREDICTED,

    /** Its time has passed and nothing says whether it happened. */
    UNCONFIRMED,
    COMPLETED,
    CANCELLED,
}

/** What part of his life it is, its own field (spec §5: "Nothing defaults to SCHOOL"). */
enum class Category { SCHOOL, PERSONAL, SOCIAL, WORK, ROUTINE, OTHER }

/** A commitment on a day as it stands: the timetable, his changes and the evidence, resolved. */
data class ResolvedCommitment(
    /** Stable for the occurrence: "class:COSC 428:2026-10-28", "reminder:<row id>", "routine:gym:2026-10-29". */
    val id: String,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime?,
    val place: String?,
    val kind: Commitment.Kind,
    val category: Category,
    val status: CommitStatus,
    /** Why this status, in a few words: "you said it is off", "timetable", "you were there". */
    val why: String,
    /** The change that set it (moved, venue, off), for Undo. */
    val changeId: Long? = null,
)

/**
 * `resolveRange(from, to)`, pure (spec §5): what TODAY and WEEK both read, so an edit in one shows in the other.
 * Precedence: an explicit change (his or a message's, accepted) beats a confirmed commitment, which beats a prediction
 * (the timetable, the routine, a learned pattern). The timetable predicts; it is not the authority.
 */
object Resolve {
    private val UNIT = Regex("""\b[A-Z]{3,4}\s?\d{3}\b""")

    fun range(ctx: JarvisContext, from: LocalDate, to: LocalDate, classLog: List<EventRow>): List<ResolvedCommitment> {
        val out = mutableListOf<ResolvedCommitment>()
        val outcomes = classLog.filter { it.type == EventType.CLASS_STATE }.groupBy { it.refId }.mapValues { (_, v) -> v.mapNotNull { it.outcome }.toSet() }
        var d = from
        while (!d.isAfter(to)) {
            out += classes(ctx, d, outcomes)
            out += routine(ctx, d)
            d = d.plusDays(1)
        }
        out += reminders(ctx, from, to)
        out += calendar(ctx, from, to)
        return oneEach(out).sortedBy { it.start }
    }

    private val STOP = setOf("the", "a", "an", "at", "on", "in", "of", "for", "to", "and", "with", "my", "our", "pm", "am", "reminder", "due")

    private fun words(title: String): Set<String> =
        Regex("""[a-z0-9]+""").findAll(title.lowercase()).map { it.value }.filter { it !in STOP && it.length > 1 }.toSet()

    /** The same thing, heard twice: the same day, within 45 minutes, and most of the shorter title's words in the other. */
    internal fun same(a: ResolvedCommitment, b: ResolvedCommitment): Boolean {
        if (a.start.toLocalDate() != b.start.toLocalDate()) return false
        if (kotlin.math.abs(java.time.Duration.between(a.start, b.start).toMinutes()) > 45) return false
        val wa = words(a.title)
        val wb = words(b.title)
        val small = if (wa.size <= wb.size) wa else wb
        if (small.isEmpty()) return false
        val shared = wa.intersect(wb).size
        return shared * 10 >= small.size * 6
    }

    /** Which copy speaks for both: his own word first, then the calendar, the timetable, a reminder, a chat's event, the routine. */
    private fun rank(c: ResolvedCommitment): Int =
        when {
            c.status == CommitStatus.CANCELLED || c.status == CommitStatus.COMPLETED -> 0
            c.id.startsWith("calendar:") -> 1
            c.kind == Commitment.Kind.CLASS -> 2
            c.kind == Commitment.Kind.REMINDER -> 3
            c.kind == Commitment.Kind.EVENT -> 4
            else -> 5
        }

    /**
     * One row per thing (2026-11-17, the "one list" step): a chat's event, his reminder for it and the calendar entry were three
     * rows for one debate. The best-ranked copy stays and takes a place from the others when it has none.
     */
    fun oneEach(items: List<ResolvedCommitment>): List<ResolvedCommitment> {
        val kept = mutableListOf<ResolvedCommitment>()
        for (c in items.sortedBy(::rank)) {
            val i = kept.indexOfFirst { same(it, c) }
            if (i < 0) kept += c
            else if (kept[i].place.isNullOrBlank() && !c.place.isNullOrBlank()) kept[i] = kept[i].copy(place = c.place)
        }
        return kept
    }

    /** A class or a chat's event on [date], resolved. */
    internal fun classes(ctx: JarvisContext, date: LocalDate, outcomes: Map<String?, Set<String>>): List<ResolvedCommitment> =
        ClassChanges.resolveDay(ctx.slots, date, ctx.changes).map { r ->
            val s = r.slot
            val start = date.atTime(LocalTime.parse(s.startTime)).atZone(ctx.now.zone)
            val end = runCatching { date.atTime(LocalTime.parse(s.endTime)).atZone(ctx.now.zone) }.getOrNull()
            val event = s.id.startsWith("event:")
            val weekly = s.id.startsWith("weekly:")
            val id = "class:${s.courseCode}:$date"
            val seen = outcomes[id].orEmpty()
            val over = (end ?: start.plusHours(1)).isBefore(ctx.now)
            val (status, why) =
                when {
                    r.cancelled -> CommitStatus.CANCELLED to (r.source?.let { if (it == "You") "you said it is off" else "off · $it" } ?: "off")
                    "skipped" in seen -> CommitStatus.CANCELLED to "you skipped it"
                    "completed" in seen -> CommitStatus.COMPLETED to "you were there"
                    "in_class" in seen -> (if (over) CommitStatus.COMPLETED else CommitStatus.CONFIRMED) to "you were there"
                    r.changeId != null -> (if (over) CommitStatus.UNCONFIRMED else CommitStatus.CONFIRMED) to ("changed · " + (r.source ?: "a message"))
                    id in ctx.confirmedClasses -> (if (over) CommitStatus.UNCONFIRMED else CommitStatus.CONFIRMED) to "confirmed in the group"
                    over -> CommitStatus.UNCONFIRMED to "time passed, no evidence"
                    else -> CommitStatus.PREDICTED to if (event) "from a chat, not confirmed" else if (weekly) "your week" else "timetable"
                }
            ResolvedCommitment(
                id, s.courseCode, start, end, s.venue, if (event) Commitment.Kind.EVENT else Commitment.Kind.CLASS,
                category = when {
                    weekly -> Category.PERSONAL
                    event -> Category.SOCIAL
                    else -> Category.SCHOOL
                },
                status, why, r.changeId,
            )
        }

    /** The routine's blocks on [date]: predicted; past, done (the gym on record) or unconfirmed. */
    internal fun routine(ctx: JarvisContext, date: LocalDate): List<ResolvedCommitment> {
        val items =
            if (date == ctx.now.toLocalDate()) ctx.routineToday
            else {
                val daySlots = ClassChanges.apply(ctx.slots, date, ctx.changes)
                val plan = ctx.plan
                val planned =
                    RoutinePlanner.day(
                        ctx.routine, daySlots, date, ctx.now.zone, plan.focusOn?.invoke(date) ?: plan.focus, plan.choreDoneOn, plan.gymDoneDates, ctx.now.toLocalDate(),
                        assessments = plan.assessments, busyExtra = plan.busy[date].orEmpty(), revisionAt = plan.revisionAt,
                        alarms = plan.alarms, usualWake = plan.usualWake, lateWake = plan.lateWake,
                    )
                // A day with no class holds revision as an offer (2026-10-28); his gym days stand (2026-11-17).
                val classDay = daySlots.any { it.weekday == date.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                if (classDay) planned else planned.filterNot { it.key == "revision" }
            }
        return items.filter { it.key != "sleep" && it.key != "wind_down" }.map { item ->
            val over = (item.end ?: item.start).isBefore(ctx.now)
            val gym = item.key == "gym" || item.key.startsWith("pick:gym")
            // Where he is counts (2026-10-29, Brian at the gym: "Does she even know that am in the gym?"): at the gym while
            // its block runs is on; a gym visit on record (a held stay his pulse agrees with, or ticked sets) is done.
            val live = !item.start.isAfter(ctx.now) && (item.end ?: item.start.plusHours(1)).isAfter(ctx.now)
            val there = gym && live && com.jarvis.app.brain.PlaceCapabilities.samePlace(ctx.place, "GYM")
            val done = gym && date in ctx.plan.gymDoneDates
            val (status, why) =
                when {
                    done -> CommitStatus.COMPLETED to "you went"
                    there -> CommitStatus.CONFIRMED to "you are at the gym"
                    item.key.startsWith("pick:") -> (if (over) CommitStatus.UNCONFIRMED else CommitStatus.CONFIRMED) to "you took it"
                    over -> CommitStatus.UNCONFIRMED to "time passed, no evidence"
                    else -> CommitStatus.PREDICTED to "your routine"
                }
            ResolvedCommitment("routine:${item.key}:$date", item.title, item.start, item.end, item.place, Commitment.Kind.ROUTINE, Category.ROUTINE, status, why)
        }
    }

    /** His reminders: he set them, so they are on; a past one has rung. */
    internal fun reminders(ctx: JarvisContext, from: LocalDate, to: LocalDate): List<ResolvedCommitment> =
        ctx.reminders.mapNotNull { r ->
            val at = java.time.Instant.ofEpochMilli(r.fireAt).atZone(ctx.now.zone)
            if (at.toLocalDate().isBefore(from) || at.toLocalDate().isAfter(to)) return@mapNotNull null
            val title = com.jarvis.app.notifications.LocalReminders.displayTitle(r.title)
            ResolvedCommitment(
                "reminder:${r.id}", title, at, null, null, Commitment.Kind.REMINDER,
                if (UNIT.containsMatchIn(title)) Category.SCHOOL else Category.OTHER,
                if (at.isBefore(ctx.now)) CommitStatus.COMPLETED else CommitStatus.CONFIRMED,
                if (at.isBefore(ctx.now)) "rang" else "you set it",
            )
        }

    /** His calendars: someone put it there, so it is on. */
    internal fun calendar(ctx: JarvisContext, from: LocalDate, to: LocalDate): List<ResolvedCommitment> =
        ctx.calendar.filter { !it.allDay && !it.start.toLocalDate().isBefore(from) && !it.start.toLocalDate().isAfter(to) }.map { e ->
            val over = e.end.isBefore(ctx.now)
            ResolvedCommitment(
                "calendar:${e.id}:${e.start.toLocalDate()}", e.title, e.start, e.end, e.location, Commitment.Kind.EVENT,
                if (UNIT.containsMatchIn(e.title)) Category.SCHOOL else Category.OTHER,
                if (over) CommitStatus.UNCONFIRMED else CommitStatus.CONFIRMED, "your calendar",
            )
        }
}
