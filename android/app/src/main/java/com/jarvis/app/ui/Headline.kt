package com.jarvis.app.ui

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.remote.LearningLogDto
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * The sentence at the top of the one screen (v5 phase 4), computed on the
 * phone from what is already in Room. No network, no model: "Nothing until
 * Monday 13:00." is arithmetic over the timetable, the reminders and the
 * deadlines, and it is correct with the Dell switched off.
 *
 * Pure Kotlin so the wording can be tested on the JVM.
 */
data class Headline(
    /** The words before the highlight — "Nothing until ". */
    val lead: String,
    /** The part that carries the answer — "Monday 13:00". */
    val highlight: String,
    /** The words after it — ".". */
    val tail: String,
    /** The consequence: "COSC 434 at SRP R403. Leave by 12:40." */
    val consequence: String?,
    /** True only while a commitment is happening right now — the one coral case. */
    val live: Boolean,
) {
    val sentence: String
        get() = lead + highlight + tail
}

/** One thing Brian committed to, resolved to an instant. */
data class Commitment(
    val kind: Kind,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime?,
    val venue: String?,
    /** A routine item's aside — "after COSC 472", "phone down, tomorrow ready". */
    val note: String? = null,
    /** The gym's exercises for the day, in order; the checklist on the screen. */
    val exercises: List<String> = emptyList(),
    /** The routine item's key — "gym", "revision" — so a day can pick which to show; a reminder's row id. */
    val key: String? = null,
    /** A calendar event with no hours (a birthday, a holiday): on its day, never the thing "now". */
    val allDay: Boolean = false,
) {
    enum class Kind {
        CLASS,
        REMINDER,
        DEADLINE,
        /** From the routine: gym, meals, revision, wind-down, sleep. */
        ROUTINE,
        /** From his calendars (Google, synced to the phone): what someone else put in his day. */
        EVENT,
    }

    /** Happening at this moment: started, and not yet over. */
    fun isLive(now: ZonedDateTime): Boolean = end != null && !start.isAfter(now) && end.isAfter(now)
}

/**
 * The card at the top of the screen: the next thing, as fields rather than
 * one sentence, so the time can sit apart from the title and the place under it.
 */
data class NextUp(
    /** "NOW" while it is happening; "NEXT UP" otherwise. */
    val label: String,
    /** "COSC 434", "Gym — Push", a reminder in his own words. */
    val title: String,
    /** "until 16:00" / "in 34 min" / "at 13:00" / "tomorrow 13:00" / "Monday 13:00". */
    val whenText: String,
    /** "SRP R403 · 13:00–16:00" */
    val meta: String,
    /** "Leave by 12:40. Then supper at 17:30." */
    val consequence: String,
    /** True only while it is happening — the one coral case. */
    val live: Boolean,
    val kind: Commitment.Kind?,
    /** The class intervention's answers, when the card is one: I'm going / Skip. */
    val actions: List<com.jarvis.app.brain.InterventionAction> = emptyList(),
)

object Headlines {
    /** Minutes before a class by which he should have left. */
    const val LEAVE_LEAD_MINUTES = 20L

    /** Places from which there is no trip to make. */
    private val ON_CAMPUS = setOf("CAMPUS", "LECTURE_HALL", "LIBRARY")

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /**
     * The next occurrence of every timetable slot, each in its own zone,
     * with the changes he accepted applied day by day: a cancelled class
     * is next week's, a moved one starts when the message said, an extra
     * one appears on its day.
     */
    fun classes(slots: List<CachedSlot>, now: ZonedDateTime, changes: List<ScheduleChangeRow> = emptyList()): List<Commitment> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Commitment>()
        for (offset in 0L..7L) {
            val day = now.toLocalDate().plusDays(offset)
            for (slot in ClassChanges.apply(slots, day, changes)) {
                if (slot.weekday != day.dayOfWeek.value - 1 || slot.id in seen) continue
                val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: now.zone
                val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: continue
                val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: start.plusHours(1)
                val endsAt = day.atTime(end).atZone(zone)
                // A class that ended earlier today is next week's; one running now is now.
                if (!endsAt.isAfter(now)) continue
                seen += slot.id
                // An event read from a chat carries its change's id ("event:82"), so a clash card can take it off his day
                // (2026-12-01: "Kept COSC 472. Skye declined the other." moved nothing, and the clash came back).
                out += Commitment(kind = Commitment.Kind.CLASS, title = slot.courseCode, start = day.atTime(start).atZone(zone), end = endsAt, venue = slot.venue, key = slot.id.takeIf { it.startsWith("event:") })
            }
        }
        return out
    }

    /**
     * Classes that overlap another, by key, with what they clash with ("COSC 434 at 13:00")
     * (2026-09-28: an extra class read at the wrong time sat on top of his 13:00 class, and
     * nothing said so). Two rows for the same unit at the same time are one class said twice.
     */
    fun clashes(commitments: List<Commitment>): Map<Commitment, String> {
        val classes = commitments.filter { it.kind == Commitment.Kind.CLASS && it.end != null }
        val out = mutableMapOf<Commitment, String>()
        for (c in classes) {
            val other =
                classes.firstOrNull { d ->
                    d !== c && d.start.isBefore(c.end) && c.start.isBefore(d.end) && !(d.title == c.title && d.start == c.start)
                } ?: continue
            out[c] = "${other.title} at ${other.start.format(CLOCK)}"
        }
        return out
    }

    /** The day's classes with a class said twice (same unit, same start) kept once. */
    fun distinctClasses(commitments: List<Commitment>): List<Commitment> =
        commitments.filterIndexed { i, c ->
            c.kind != Commitment.Kind.CLASS || commitments.subList(0, i).none { d -> d.kind == Commitment.Kind.CLASS && d.title == c.title && d.start == c.start }
        }

    /**
     * Only the reminders he set. The window also holds the class and deadline
     * alarms the Dell arms on the phone; those are notifications, and the class
     * itself is already a row.
     */
    fun reminders(rows: List<ReminderEventEntity>, now: ZonedDateTime): List<Commitment> =
        rows
            .filter { it.kind == "reminder" && it.fireAt >= now.toInstant().toEpochMilli() }
            .map {
                Commitment(
                    kind = Commitment.Kind.REMINDER,
                    // An online class's Meet link rides in the words; the row shows the words.
                    // "due tomorrow" in a reminder's words is said as its date, the way Tasks says it (v3 T1).
                    title = com.jarvis.app.brain.DueLabel.absolutise(com.jarvis.app.brain.Links.strip(it.title), Instant.ofEpochMilli(it.fireAt).atZone(now.zone), now),
                    start = Instant.ofEpochMilli(it.fireAt).atZone(now.zone),
                    end = null,
                    venue = null,
                    key = it.id,
                )
            }

    fun deadlines(rows: List<CachedAssessment>, now: ZonedDateTime): List<Commitment> =
        com.jarvis.app.brain.CourseworkBook.oneEach(rows, now.toLocalDate()).mapNotNull { row ->
            val date = runCatching { LocalDate.parse(row.assessmentDate) }.getOrNull() ?: return@mapNotNull null
            val time = row.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() } ?: LocalTime.of(23, 59)
            val at = date.atTime(time).atZone(now.zone)
            if (at.isBefore(now)) return@mapNotNull null
            Commitment(
                kind = Commitment.Kind.DEADLINE,
                title = deadlineTitle(row),
                start = at,
                end = null,
                venue = null,
            )
        }

    /**
     * "COSC 451 CAT 1", once (2026-09-23). A title that already names its unit
     * is the title — prefixing the code and the kind again made "COSC 451 cat
     * COSC 451 CAT/t…". A kind reads as people write it: CAT, Exam, Quiz.
     */
    fun deadlineTitle(row: CachedAssessment): String {
        val kind = row.kind.trim().let { k -> if (k.equals("cat", ignoreCase = true)) "CAT" else k.replaceFirstChar { it.uppercase() } }
        val title = row.title?.trim()?.removeSuffix("?")?.takeIf { it.isNotBlank() }
        val code = row.courseCode.trim()
        return when {
            title == null -> listOf(code, kind).filter { it.isNotBlank() }.joinToString(" ")
            code.isNotBlank() && title.contains(code, ignoreCase = true) -> title
            kind.isNotBlank() && title.contains(kind, ignoreCase = true) -> listOf(code, title).filter { it.isNotBlank() }.joinToString(" ")
            else -> listOf(code, kind, title).filter { it.isNotBlank() }.joinToString(" ")
        }
    }

    /**
     * The routine's items for today and the next two days, still to come.
     * The routine says "hostel" for meals and sleep; when the phone says he
     * is at home, that is where they are.
     */
    fun routine(
        routine: Routine,
        slots: List<CachedSlot>,
        now: ZonedDateTime,
        home: String? = null,
        plan: PlanInputs = PlanInputs(),
        changes: List<ScheduleChangeRow> = emptyList(),
        today: List<com.jarvis.app.sensors.RoutineItem>? = null,
        awake: Boolean = false,
    ): List<Commitment> =
        (-1L..2L).flatMap { offset ->
            val date = now.toLocalDate().plusDays(offset)
            // Today as the context replanned it: a block moved by an overrun or a passed
            // window shows where it went and why (until 2026-09-24 every surface planned
            // today afresh here, and the moves reached none of them).
            val daySlots = ClassChanges.apply(slots, date, changes)
            val items =
                if (offset == 0L && today != null) today
                else RoutinePlanner.day(
                    routine, daySlots, date, now.zone, plan.focusOn?.invoke(date) ?: plan.focus, plan.choreDoneOn, plan.gymDoneDates, now.toLocalDate(),
                    assessments = plan.assessments, busyExtra = plan.busy[date].orEmpty(), revisionAt = plan.revisionAt,
                    alarms = plan.alarms, usualWake = plan.usualWake, lateWake = plan.lateWake,
                ).let { planned ->
                    // A day ahead with no class holds revision as an offer, as today does (ContextEngine, 2026-10-28); his gym
                    // days stand (2026-11-17).
                    val classDay = daySlots.any { it.weekday == date.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                    if (classDay) planned else planned.filterNot { it.key == "revision" }
                }
            // Yesterday counts only for its night: after midnight the sleep he is in (or about to be
            // in) is yesterday's, and without it the screen skipped straight to the morning (2026-10-01).
            // Up inside last night: the night starts now (2026-10-09), as today's does in the context.
            (if (offset < 0L) RoutinePlanner.sleepNow(items.filter { it.key == "sleep" || it.key == "wind_down" }, now, awake) else items).map { item ->
                val place = if (item.place == "HOSTEL" && home == "HOME") "HOME" else item.place
                Commitment(Commitment.Kind.ROUTINE, item.title, item.start, item.end, place, item.note, item.exercises, item.key)
            }
        }
            .filter { it.end?.isAfter(now) ?: it.start.isAfter(now) }

    /**
     * Every commitment from now on, from the one context: the home screen, the
     * wrist and the widget all read this, so they cannot disagree about the day.
     */
    fun upcoming(ctx: com.jarvis.app.brain.JarvisContext): List<Commitment> =
        (
            upcoming(ctx.slots, withoutPickCopies(ctx), ctx.deadlines, ctx.now, ctx.routine, ctx.place, ctx.changes, ctx.plan, today = ctx.routineToday, awake = ctx.upNow) +
                calendar(ctx.calendar, ctx.slots, ctx.now) + fuliza(ctx.money?.position, ctx.now)
        ).sortedBy { it.start }

    /** His reminders less the ones that only ring a taken offer already on the day as a block ("two gym", 2026-10-10). */
    private fun withoutPickCopies(ctx: com.jarvis.app.brain.JarvisContext) =
        ctx.reminders.filterNot { r ->
            ctx.routineToday.any { it.key.startsWith("pick:") && com.jarvis.app.brain.DayOptimizer.madeFor(r, it.title, it.start.toInstant().toEpochMilli()) } ||
                gymSaid(ctx, r.title, r.fireAt)
        }

    /** How near his own "going to the gym" must be to today's session to be that session, not a thing of its own. */
    private const val GYM_SAID_MS = 3 * 60 * 60_000L

    /**
     * His own words for today's session ("going to the gym", a task "gym right now"): the session's block already holds
     * it, with the workout, so the bare line is not shown beside it (2026-11-17, Brian: "wtf will I be doing with
     * 'going to the gym'"). The reminder still rings; only the row goes.
     */
    fun gymSaid(ctx: com.jarvis.app.brain.JarvisContext, title: String, atMs: Long): Boolean =
        com.jarvis.app.brain.SkyeRings.gym(title) &&
            ctx.routineToday.any { (it.key == "gym" || it.key.startsWith("pick:gym")) && kotlin.math.abs(it.start.toInstant().toEpochMilli() - atMs) <= GYM_SAID_MS }

    /**
     * Fuliza owed, on the day Safaricom's own message says it is due: a deadline
     * like any other, so the day and the week are planned knowing it. Nothing
     * owed, or no date in the messages, is no deadline.
     */
    fun fuliza(position: com.jarvis.app.sensors.Position?, now: ZonedDateTime): List<Commitment> {
        val owed = position?.fulizaOutstandingKes?.takeIf { it >= 0.01 } ?: return emptyList()
        val due = position.fulizaDue?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return emptyList()
        val at = due.atTime(23, 59).atZone(now.zone)
        if (at.isBefore(now)) return emptyList()
        return listOf(
            Commitment(kind = Commitment.Kind.DEADLINE, title = "Repay Fuliza ${com.jarvis.app.sensors.Money.format(owed)}", start = at, end = null, venue = null, key = "fuliza:$due"),
        )
    }

    /**
     * His calendars' events as commitments: what someone else put in his day.
     * A class his calendar repeats is left to the timetable; an all-day event
     * sits on its day without hours, so it is never the thing "now".
     */
    fun calendar(events: List<com.jarvis.app.brain.CalendarEvent>, slots: List<CachedSlot>, now: ZonedDateTime): List<Commitment> =
        com.jarvis.app.brain.CalendarEvents.relevant(events, slots, now).map { e ->
            Commitment(
                kind = Commitment.Kind.EVENT,
                title = e.title.ifBlank { "(no title)" },
                start = e.start,
                end = if (e.allDay) null else e.end,
                venue = e.location?.takeIf { it.isNotBlank() },
                note = e.calendar,
                key = "calendar:${e.id}:${e.start.toEpochSecond()}",
                allDay = e.allDay,
            )
        }

    /** Every commitment from now on, soonest first. */
    fun upcoming(
        slots: List<CachedSlot>,
        reminders: List<ReminderEventEntity>,
        deadlines: List<CachedAssessment>,
        now: ZonedDateTime,
        routine: Routine? = null,
        home: String? = null,
        changes: List<ScheduleChangeRow> = emptyList(),
        plan: PlanInputs = PlanInputs(),
        today: List<com.jarvis.app.sensors.RoutineItem>? = null,
        awake: Boolean = false,
    ): List<Commitment> =
        distinctClasses((classes(slots, now, changes) + reminders(reminders, now) + deadlines(deadlines, now) + (routine?.let { routine(it, slots, now, home, plan, changes, today, awake) } ?: emptyList())).sortedBy { it.start })

    /**
     * The headline for this moment: what is next, said as a fact.
     *
     * A class in progress is the only live state. Otherwise the next
     * commitment, with its time — "Wind down at 21:30." today, "Tomorrow:
     * COSC 434 at 13:00." — and the consequence names what follows it. Never
     * "nothing": with a routine there is always a next thing.
     */
    fun compose(commitments: List<Commitment>, now: ZonedDateTime, place: String?): Headline {
        val live = commitments.firstOrNull { it.kind == Commitment.Kind.CLASS && !it.start.isAfter(now) && it.end != null && it.end.isAfter(now) }
        if (live != null) {
            return Headline(
                lead = "${live.title} ",
                highlight = "now",
                tail = ", until ${live.end!!.format(CLOCK)}.",
                consequence = live.venue?.let { "At $it." },
                live = true,
            )
        }
        val ahead = commitments.filter { it.start.isAfter(now) }
        val next = ahead.firstOrNull()
            ?: return Headline(
                lead = "Nothing ",
                highlight = "planned",
                tail = ".",
                consequence = "Tell Skye anything below — a class, a deadline, a reminder.",
                live = false,
            )
        val local = next.start.withZoneSameInstant(now.zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), local.toLocalDate())
        val dayWord =
            when {
                days == 0L -> null
                days == 1L -> "Tomorrow"
                days < 7L -> local.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                else -> "${local.dayOfMonth} ${local.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}"
            }
        val title = phrase(next)
        return Headline(
            lead = if (dayWord == null) "$title at " else "$dayWord: $title at ",
            highlight = local.format(CLOCK),
            tail = ".",
            consequence = consequence(next, ahead.drop(1), now, place),
            live = false,
        )
    }

    /**
     * The card at the top: what is happening, or what is next, in fields.
     *
     * Anything timed and in progress — a class, the gym, revision — is live
     * and coral; otherwise the next commitment with a countdown that reads
     * "in 34 min" inside the hour and "at 13:00" beyond it. The consequence
     * is the same line [compose] writes: where, when to leave, what follows.
     */
    /**
     * The commitment every surface leads with: the one under way, else the next.
     * One rule for the home screen, the wrist, the widget and the watch face.
     */
    fun lead(commitments: List<Commitment>, now: ZonedDateTime): Commitment? =
        commitments.firstOrNull { it.isLive(now) } ?: commitments.firstOrNull { it.start.isAfter(now) }

    fun nextUp(commitments: List<Commitment>, now: ZonedDateTime, place: String?, leaveAt: ZonedDateTime? = null): NextUp {
        val live = lead(commitments, now)?.takeIf { it.isLive(now) }
        if (live != null) {
            val day = live.start.withZoneSameInstant(now.zone).toLocalDate()
            val rest = commitments.filter { it.start.isAfter(now) }
            return NextUp(
                label = "NOW",
                title = live.title,
                whenText = "until ${clock(live.end!!, now)}",
                meta = meta(live, now),
                consequence =
                    listOf(if (live.kind == Commitment.Kind.ROUTINE) exerciseLine(live.exercises) else "", thenLine(rest.take(1), day, now))
                        .filter { it.isNotBlank() }
                        .joinToString(" "),
                live = true,
                kind = live.kind,
            )
        }
        val ahead = commitments.filter { it.start.isAfter(now) }
        val next = ahead.firstOrNull()
            ?: return NextUp(
                label = "NEXT UP",
                title = "Nothing planned",
                whenText = "",
                meta = "",
                consequence = "Tell Skye anything below — a class, a deadline, a reminder.",
                live = false,
                kind = null,
            )
        return NextUp(
            label = "NEXT UP",
            title = if (next.kind == Commitment.Kind.REMINDER) "“${next.title}”" else next.title,
            whenText = countdown(next.start, now),
            meta = meta(next, now),
            consequence = consequence(next, ahead.drop(1), now, place, leaveAt),
            live = false,
            kind = next.kind,
        )
    }

    /** "SRP R403 · 13:00–16:00", "06:00–07:00 · gym", "Reminder", "Due Wednesday 23:59". */
    private fun meta(c: Commitment, now: ZonedDateTime): String {
        val span = c.end?.let { "${clock(c.start, now)}–${clock(it, now)}" }
        return when (c.kind) {
            Commitment.Kind.CLASS -> listOfNotNull(c.venue, span).joinToString(" · ")
            Commitment.Kind.ROUTINE -> listOfNotNull(span, c.venue?.lowercase()?.replace('_', ' ')).joinToString(" · ")
            Commitment.Kind.REMINDER -> "Reminder"
            Commitment.Kind.DEADLINE -> "Due ${whenLabel(c.start, now)}"
            Commitment.Kind.EVENT -> listOfNotNull(c.venue, if (c.allDay) "all day" else span).joinToString(" · ")
        }
    }

    /** "Bench press, incline dumbbell press and 3 more." */
    private fun exerciseLine(exercises: List<String>): String {
        if (exercises.isEmpty()) return ""
        val named = exercises.take(2).mapIndexed { i, e -> if (i == 0) e else e.replaceFirstChar { it.lowercase() } }
        val more = exercises.size - named.size
        return named.joinToString(", ") + (if (more > 0) " and $more more" else "") + "."
    }

    /**
     * "in 34 min" inside the hour, "at 13:00" later today, "tomorrow 13:00",
     * then the day name, then the date.
     */
    fun countdown(at: ZonedDateTime, now: ZonedDateTime): String {
        val local = at.withZoneSameInstant(now.zone)
        val minutes = java.time.temporal.ChronoUnit.MINUTES.between(now, local)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), local.toLocalDate())
        return when {
            days == 0L && minutes < 1 -> "now"
            // Inside the hour reads the same either side of midnight: 23:40 → 00:10 is "in 30 min".
            minutes in 1 until 60 -> "in $minutes min"
            days == 0L -> "at ${local.format(CLOCK)}"
            // The small hours still belong to tonight: a 02:00 bedtime seen at 23:58 is "tonight 02:00".
            days == 1L && local.toLocalTime() < LocalTime.of(6, 0) -> "tonight ${local.format(CLOCK)}"
            days == 1L -> "tomorrow ${local.format(CLOCK)}"
            else -> whenLabel(local, now)
        }
    }

    /** "in 3 days" for the list of what is ahead; "tomorrow" and "today" when it is that close. */
    fun inDays(at: ZonedDateTime, now: ZonedDateTime): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.withZoneSameInstant(now.zone).toLocalDate())
        return when (days) {
            0L -> "today"
            1L -> "tomorrow"
            else -> "in $days days"
        }
    }

    // --- what each section of the screen shows ------------------------------------------

    /** Still to come today, with anything in progress: the day's timeline. */
    fun today(commitments: List<Commitment>, now: ZonedDateTime): List<Commitment> {
        val endOfDay = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        // Tonight's sleep is today's even when it starts after midnight (a 02:15 bedtime fell off the day, 2026-10-09).
        val tonight = endOfDay.plusHours(6)
        return commitments.filter { it.start.isBefore(endOfDay) || ((it.key == "sleep" || it.key == "wind_down") && it.start.isBefore(tonight) && now.hour >= 12) }
    }

    /** The routine items worth seeing a day early: the workout, and the revision window. */
    private val TOMORROW_ROUTINE = setOf("gym", "revision")

    /**
     * Tomorrow: its classes, reminders and deadlines, and from the routine
     * only the gym and the revision — breakfast and bedtime happen every day
     * and are said when they come, not the night before.
     */
    fun tomorrow(commitments: List<Commitment>, now: ZonedDateTime): List<Commitment> {
        val day = now.toLocalDate().plusDays(1)
        return commitments.filter {
            it.start.withZoneSameInstant(now.zone).toLocalDate() == day && (it.kind != Commitment.Kind.ROUTINE || it.key in TOMORROW_ROUTINE)
        }
    }

    /**
     * Beyond tomorrow, inside [days]: deadlines and the reminders he set. A
     * class on Friday is the timetable, not news, and does not belong here.
     */
    fun ahead(commitments: List<Commitment>, now: ZonedDateTime, days: Long = 14L): List<Commitment> {
        val from = now.toLocalDate().plusDays(2)
        val until = now.toLocalDate().plusDays(days + 1)
        return commitments.filter {
            val day = it.start.withZoneSameInstant(now.zone).toLocalDate()
            !day.isBefore(from) && day.isBefore(until) && (it.kind == Commitment.Kind.DEADLINE || it.kind == Commitment.Kind.REMINDER || it.kind == Commitment.Kind.EVENT)
        }
    }

    /** Lowercase the first letter for a sentence — but never a class code like "COSC 472". */
    private fun lower(phrase: String): String =
        if (phrase.take(4).all { it.isUpperCase() }) phrase else phrase.replaceFirstChar { it.lowercase() }

    /** How a commitment reads in a sentence: "COSC 434", "Gym — Push", a reminder in his own words. */
    private fun phrase(c: Commitment): String =
        when (c.kind) {
            Commitment.Kind.REMINDER -> "“${c.title}”"
            Commitment.Kind.DEADLINE -> "${c.title} due"
            else -> c.title
        }

    /** "13:00" today, "Monday 13:00" inside the week, "3 Oct 09:00" beyond it. */
    fun whenLabel(at: ZonedDateTime, now: ZonedDateTime): String {
        val local = at.withZoneSameInstant(now.zone)
        val clock = local.format(CLOCK)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), local.toLocalDate())
        return when {
            days == 0L -> clock
            days < 7L -> "${local.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $clock"
            else -> "${local.dayOfMonth} ${local.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} $clock"
        }
    }

    /**
     * The line under the headline: where, when to leave, and what comes after.
     * [leaveAt] is the schedule engine's leave time for the class, from his
     * own travel history; without one the flat lead stands in.
     */
    private fun consequence(next: Commitment, rest: List<Commitment>, now: ZonedDateTime, place: String?, leaveAt: ZonedDateTime? = null): String {
        val first =
            when (next.kind) {
                // Short (2026-10-08, "why is it so wordy"): the room, and when to go — the rest of the day is a swipe away.
                Commitment.Kind.CLASS -> {
                    val where = next.venue?.let { com.jarvis.app.brain.ClassChanges.eventVenue(it) } ?: ""
                    val onCampus = place != null && place.uppercase(Locale.ROOT) in ON_CAMPUS
                    val leaveBy = (leaveAt ?: next.start.minusMinutes(LEAVE_LEAD_MINUTES)).withZoneSameInstant(now.zone)
                    if (onCampus || !leaveBy.isAfter(now)) where else listOf(where, "leave ${leaveBy.format(CLOCK)}").filter { it.isNotBlank() }.joinToString(" · ")
                }
                Commitment.Kind.ROUTINE ->
                    if (next.exercises.isNotEmpty()) exerciseLine(next.exercises)
                    else next.note?.let { it.replaceFirstChar { c -> c.uppercase() } + "." } ?: ""
                Commitment.Kind.DEADLINE -> "Due ${whenLabel(next.start, now)}."
                Commitment.Kind.REMINDER -> ""
                Commitment.Kind.EVENT -> next.venue?.let { com.jarvis.app.brain.ClassChanges.eventVenue(it) } ?: ""
            }
        val day = next.start.withZoneSameInstant(now.zone).toLocalDate()
        // One "then", at most — the next thing, short.
        return listOf(first, thenLine(rest.take(1), day, now)).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /** "Then supper at 17:30, wind down at 21:30." — the next two things on the same day, so it has a shape. */
    private fun thenLine(rest: List<Commitment>, day: LocalDate, now: ZonedDateTime): String {
        val sameDay = rest.filter { it.start.withZoneSameInstant(now.zone).toLocalDate() == day }.take(2)
        if (sameDay.isEmpty()) return ""
        return "then " + sameDay.joinToString(", ") { "${it.start.withZoneSameInstant(now.zone).format(CLOCK)} ${com.jarvis.app.brain.Links.strip(phrase(it).trim('“', '”')).let { t -> if (it.kind == Commitment.Kind.ROUTINE) lower(t) else t }}" }
    }

    /**
     * "SUN 20 SEP · HOSTEL · GETTING READY" — the rail under the clock: the day,
     * the place, what he is doing. The clock stands on its own line at the edge;
     * this line has the width to itself, so nothing in it is cut short (v7 first
     * rendered with the clock in it, and "Getting ready" read "GE…").
     */
    fun kicker(now: ZonedDateTime, place: String?, doing: String? = null): String =
        listOfNotNull(
                now.format(RAIL_DAY).uppercase(Locale.ENGLISH),
                place?.uppercase(Locale.ROOT)?.replace('_', ' '),
                doing?.takeIf { it.isNotBlank() }?.uppercase(Locale.ENGLISH),
            )
            .joinToString(" · ")

    private val RAIL_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE dd MMM", Locale.ENGLISH)

    private val WORDS = listOf("no", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")

    private fun words(n: Int): String = if (n in WORDS.indices) WORDS[n] else n.toString()

    /**
     * The one line under JARVIS. Never a per-check log: how many times he
     * spoke today and when the last was, or that he has not been reachable.
     */
    fun jarvisLine(log: List<LearningLogDto>?, now: ZonedDateTime, lastHeardMillis: Long?): String {
        if (log == null) {
            val heard =
                lastHeardMillis?.let { Instant.ofEpochMilli(it).atZone(now.zone) }
            return if (heard == null) "Skye hasn't checked in yet."
            else "Can't reach Skye — last heard ${whenLabelPast(heard, now)}."
        }
        val spoken =
            log.filter { it.spoke }
                .mapNotNull { entry -> runCatching { OffsetDateTime.parse(entry.at).atZoneSameInstant(now.zone) }.getOrNull() }
                .filter { it.toLocalDate() == now.toLocalDate() }
                .sortedDescending()
        val evening = now.hour >= 21
        return when (spoken.size) {
            0 -> if (evening) "Quiet all day — nothing needed you." else "Quiet so far — nothing has needed you today."
            1 -> "Quiet so far — one thing said today, at ${spoken.first().format(CLOCK)}."
            else -> "${words(spoken.size).replaceFirstChar { it.uppercase() }} things said today, the last at ${spoken.first().format(CLOCK)}."
        }
    }

    private fun whenLabelPast(at: ZonedDateTime, now: ZonedDateTime): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(at.toLocalDate(), now.toLocalDate())
        return when {
            days == 0L -> "at ${at.format(CLOCK)}"
            days == 1L -> "yesterday at ${at.format(CLOCK)}"
            else -> "on ${at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
        }
    }

    fun clock(at: ZonedDateTime, now: ZonedDateTime): String = at.withZoneSameInstant(now.zone).format(CLOCK)
}
