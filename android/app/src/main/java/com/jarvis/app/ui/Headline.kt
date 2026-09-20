package com.jarvis.app.ui

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.remote.LearningLogDto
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
) {
    enum class Kind {
        CLASS,
        REMINDER,
        DEADLINE,
        /** From the routine: gym, meals, revision, wind-down, sleep. */
        ROUTINE,
    }

    val note: String?
        get() = _note

    internal var _note: String? = null
}

object Headlines {
    /** Minutes before a class by which he should have left. */
    const val LEAVE_LEAD_MINUTES = 20L

    /** Places from which there is no trip to make. */
    private val ON_CAMPUS = setOf("CAMPUS", "LECTURE_HALL", "LIBRARY")

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** The next occurrence of every timetable slot, each in its own zone. */
    fun classes(slots: List<CachedSlot>, now: ZonedDateTime): List<Commitment> =
        slots.mapNotNull { slot ->
            val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: now.zone
            val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: start.plusHours(1)
            val local = now.withZoneSameInstant(zone)
            val daysAhead = Math.floorMod(slot.weekday - (local.dayOfWeek.value - 1), 7)
            var day = local.toLocalDate().plusDays(daysAhead.toLong())
            // A class that ended earlier today is next week's; one running now is now.
            if (daysAhead == 0 && !day.atTime(end).atZone(zone).isAfter(local)) day = day.plusWeeks(1)
            Commitment(
                kind = Commitment.Kind.CLASS,
                title = slot.courseCode,
                start = day.atTime(start).atZone(zone),
                end = day.atTime(end).atZone(zone),
                venue = slot.venue,
            )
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
                    title = it.title,
                    start = Instant.ofEpochMilli(it.fireAt).atZone(now.zone),
                    end = null,
                    venue = null,
                )
            }

    fun deadlines(rows: List<CachedAssessment>, now: ZonedDateTime): List<Commitment> =
        rows.mapNotNull { row ->
            val date = runCatching { LocalDate.parse(row.assessmentDate) }.getOrNull() ?: return@mapNotNull null
            val time = row.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() } ?: LocalTime.of(23, 59)
            val at = date.atTime(time).atZone(now.zone)
            if (at.isBefore(now)) return@mapNotNull null
            Commitment(
                kind = Commitment.Kind.DEADLINE,
                title = listOfNotNull(row.courseCode, row.kind, row.title?.takeIf { it.isNotBlank() }).joinToString(" "),
                start = at,
                end = null,
                venue = null,
            )
        }

    /** The routine's items for today and the next two days, still to come. */
    fun routine(routine: Routine, slots: List<CachedSlot>, now: ZonedDateTime): List<Commitment> =
        (0L..2L).flatMap { offset ->
            RoutinePlanner.day(routine, slots, now.toLocalDate().plusDays(offset), now.zone).map { item ->
                Commitment(Commitment.Kind.ROUTINE, item.title, item.start, item.end, item.place).also { it._note = item.note }
            }
        }
            .filter { it.end?.isAfter(now) ?: it.start.isAfter(now) }

    /** Every commitment from now on, soonest first. */
    fun upcoming(
        slots: List<CachedSlot>,
        reminders: List<ReminderEventEntity>,
        deadlines: List<CachedAssessment>,
        now: ZonedDateTime,
        routine: Routine? = null,
    ): List<Commitment> =
        (classes(slots, now) + reminders(reminders, now) + deadlines(deadlines, now) + (routine?.let { routine(it, slots, now) } ?: emptyList()))
            .sortedBy { it.start }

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
                consequence = "Tell Jarvis anything below — a class, a deadline, a reminder.",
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

    /** The line under the headline: where, when to leave, and what comes after. */
    private fun consequence(next: Commitment, rest: List<Commitment>, now: ZonedDateTime, place: String?): String {
        val first =
            when (next.kind) {
                Commitment.Kind.CLASS -> {
                    val where = next.venue?.let { "At $it." } ?: ""
                    val onCampus = place != null && place.uppercase(Locale.ROOT) in ON_CAMPUS
                    val leaveBy = next.start.minusMinutes(LEAVE_LEAD_MINUTES).withZoneSameInstant(now.zone)
                    if (onCampus || !leaveBy.isAfter(now)) where else "$where Leave by ${leaveBy.format(CLOCK)}.".trim()
                }
                Commitment.Kind.ROUTINE -> next.note?.let { it.replaceFirstChar { c -> c.uppercase() } + "." } ?: ""
                Commitment.Kind.DEADLINE -> "Due ${whenLabel(next.start, now)}."
                Commitment.Kind.REMINDER -> ""
            }
        // Then: the next two things on the same day, so the day has a shape.
        val day = next.start.withZoneSameInstant(now.zone).toLocalDate()
        val sameDay = rest.filter { it.start.withZoneSameInstant(now.zone).toLocalDate() == day }.take(2)
        val then =
            if (sameDay.isEmpty()) ""
            else "Then " + sameDay.joinToString(", ") { "${phrase(it).replaceFirstChar { c -> c.lowercase() }} at ${it.start.withZoneSameInstant(now.zone).format(CLOCK)}" } + "."
        return listOf(first, then).filter { it.isNotBlank() }.joinToString(" ")
    }

    /** "SUNDAY · 10:26 · HOSTEL" — the kicker above the headline. */
    fun kicker(now: ZonedDateTime, place: String?): String =
        listOfNotNull(
                now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH).uppercase(Locale.ENGLISH),
                now.format(CLOCK),
                place?.uppercase(Locale.ROOT)?.replace('_', ' '),
            )
            .joinToString(" · ")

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
            return if (heard == null) "Jarvis hasn't checked in yet."
            else "Can't reach Jarvis — last heard ${whenLabelPast(heard, now)}."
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

    /**
     * The same line, from the phone's own decision log — which is the log
     * now: Jarvis decides here, and the Dell is told afterwards.
     */
    fun jarvisLineLocal(decisions: List<DecisionRow>, now: ZonedDateTime): String {
        val spoken =
            decisions
                .filter { it.spoke }
                .map { Instant.ofEpochMilli(it.at).atZone(now.zone) }
                .filter { it.toLocalDate() == now.toLocalDate() }
                .sortedDescending()
        val checks = decisions.count { Instant.ofEpochMilli(it.at).atZone(now.zone).toLocalDate() == now.toLocalDate() }
        val evening = now.hour >= 21
        return when {
            checks == 0 -> "Jarvis runs on this phone. No check yet today — the next is within 15 minutes."
            spoken.isEmpty() -> if (evening) "Quiet all day — nothing needed you." else "Quiet so far — nothing has needed you today."
            spoken.size == 1 -> "Quiet so far — one thing said today, at ${spoken.first().format(CLOCK)}."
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

    /** Short day label for a list row: "Mon", or "" when it is today. */
    fun dayChip(at: ZonedDateTime, now: ZonedDateTime): String {
        val local = at.withZoneSameInstant(now.zone)
        if (local.toLocalDate() == now.toLocalDate()) return ""
        return local.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    }

    fun clock(at: ZonedDateTime, now: ZonedDateTime): String = at.withZoneSameInstant(now.zone).format(CLOCK)
}
