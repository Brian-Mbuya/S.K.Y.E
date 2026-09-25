package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.RoutineItem
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Today's revision block against what the phone observed: [seen] is the first
 * sitting that counts for it; [judgeAt] is when the day is done enough to
 * record the verdict. [measurable] is false when the phone could not have seen
 * a sitting at all (no usage access, the screen sensor off) — such a day is
 * never judged, because "not seen" would be a number made of nothing.
 */
data class RevisionToday(val planned: RoutineItem, val seen: Session?, val judgeAt: ZonedDateTime, val measurable: Boolean = true)

/**
 * A recurring task, learned from what was observed — never from a tap he is
 * asked for (2026-09-24, §5.5).
 *
 * Revision is planned most days; whether it happened is read off the phone:
 * a sitting in study apps, or a long stay at the library, from an hour before
 * the block until the day ends. That observation does two things:
 *
 * - **Now:** a block that was sat is done, so the replan stops chasing it
 *   around the evening ([AdaptivePlan] moves only what is undone).
 * - **Later:** once the day is over the block is judged — seen or not, when,
 *   for how long — as one [EventType.BLOCK_JUDGED] row, and the habit is read
 *   from those rows: how often it is seen, how late it starts against the plan,
 *   how long it runs, and when it actually happens. That last one goes back
 *   into the plan: the planner puts revision where he really revises
 *   ([com.jarvis.app.sensors.RoutinePlanner.revisionWindow]).
 *
 * The phone cannot see revision on paper, so the rate is "seen", not "done",
 * and every line that quotes it says so. Nothing is said before [MIN_JUDGED]
 * days are on record.
 */
object Recurring {
    const val KEY_REVISION = "revision"

    /** A sitting from up to an hour before the block counts for it. */
    const val LEAD_MINUTES = 60L

    /** Shorter than this is a look, not a sitting. */
    const val MIN_MINUTES = 25

    /** A start this long after the plan says nothing about being a little late. */
    const val MAX_DELAY_MINUTES = 180

    /** Judged this long after the day's end, so the last sitting has finished. */
    const val JUDGE_AFTER_MINUTES = 60L

    /** Days judged before anything is said about the habit. */
    const val MIN_JUDGED = 5

    /** Sittings needed for a median or a usual window. */
    const val MIN_SITTINGS = 3

    /** How wide "when it usually happens" is. */
    const val WINDOW_MINUTES = 90

    fun minutes(s: Session, nowMs: Long): Int = (((s.end ?: nowMs) - s.start) / 60_000L).toInt()

    /** The first sitting that counts for [planned]: study from an hour before it until [dayEnd], long enough. */
    fun studyFor(planned: RoutineItem, study: List<Session>, dayEnd: ZonedDateTime, nowMs: Long): Session? {
        val from = planned.start.minusMinutes(LEAD_MINUTES).toInstant().toEpochMilli()
        val until = dayEnd.toInstant().toEpochMilli()
        return study.filter { it.kind == SessionKind.STUDY && it.start >= from && it.start < until && minutes(it, nowMs) >= MIN_MINUTES }.minByOrNull { it.start }
    }

    /**
     * Today's revision against today's study. A day end past midnight (a late
     * bedtime) is read as 23:00, so the verdict is still today's.
     */
    fun today(planned: RoutineItem?, study: List<Session>, dayEnd: ZonedDateTime, nowMs: Long, measurable: Boolean = true): RevisionToday? {
        planned ?: return null
        val end = if (!dayEnd.isAfter(planned.end ?: planned.start)) planned.start.toLocalDate().atTime(23, 0).atZone(planned.start.zone) else dayEnd
        val lastCall = planned.start.toLocalDate().atTime(23, 50).atZone(planned.start.zone)
        val judgeAt = end.plusMinutes(JUDGE_AFTER_MINUTES).let { if (it.isAfter(lastCall)) lastCall else it }
        return RevisionToday(planned, studyFor(planned, study, end, nowMs), judgeAt, measurable)
    }

    /** The row to record once [RevisionToday.judgeAt] has passed: its ref and context. Null before then, or on a day nothing could be seen. */
    fun verdict(r: RevisionToday, nowMs: Long): Pair<String, Map<String, Any?>>? {
        if (!r.measurable || nowMs < r.judgeAt.toInstant().toEpochMilli()) return null
        val s = r.seen
        return "$KEY_REVISION:${r.planned.start.toLocalDate()}" to
            mapOf(
                "key" to KEY_REVISION,
                "plannedStart" to r.planned.start.toInstant().toEpochMilli(),
                "plannedEnd" to r.planned.end?.toInstant()?.toEpochMilli(),
                "seen" to (s != null),
                "startedAt" to s?.start,
                "minutes" to s?.let { minutes(it, nowMs) },
                "basis" to s?.basis?.name,
            )
    }

    /** Each judged day of the block [key], as (day, seen), oldest first — one per day. */
    fun days(judged: List<EventRow>, key: String = KEY_REVISION): List<Pair<java.time.LocalDate, Boolean>> =
        judged
            .filter { it.type == EventType.BLOCK_JUDGED && EventFields.string(it, "key") == key }
            .distinctBy { it.refId }
            .mapNotNull { e ->
                val day = e.refId?.substringAfterLast(':')?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
                day to (EventFields.string(e, "seen") == "true")
            }
            .sortedBy { it.first }

    /** How the recurring block [key] tends to go, from its verdicts; null before [MIN_JUDGED] days. */
    fun habit(judged: List<EventRow>, zone: ZoneId, key: String = KEY_REVISION): RoutineHabit? {
        val days = judged.filter { it.type == EventType.BLOCK_JUDGED && EventFields.string(it, "key") == key }.distinctBy { it.refId }
        if (days.size < MIN_JUDGED) return null
        val seen = days.filter { EventFields.string(it, "seen") == "true" }
        val delays =
            seen.mapNotNull { e ->
                val planned = EventFields.long(e, "plannedStart") ?: return@mapNotNull null
                val started = EventFields.long(e, "startedAt") ?: return@mapNotNull null
                ((started - planned) / 60_000L).toInt().takeIf { it in -LEAD_MINUTES.toInt()..MAX_DELAY_MINUTES }
            }
        val durations = seen.mapNotNull { e -> EventFields.long(e, "minutes")?.toInt()?.takeIf { it in MIN_MINUTES..300 } }
        val starts = seen.mapNotNull { e -> EventFields.long(e, "startedAt")?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } }
        return RoutineHabit(
            started = seen.size,
            missed = days.size - seen.size,
            startDelayMinutes = delays.takeIf { it.size >= MIN_SITTINGS }?.let { TravelTimeEstimator.median(it) },
            durationMinutes = durations.takeIf { it.size >= MIN_SITTINGS }?.let { TravelTimeEstimator.median(it) },
            bestHour = null,
            usualWindow = usualWindow(starts),
        )
    }

    /**
     * When it usually happens: the [WINDOW_MINUTES]-wide stretch holding the
     * most starts — at least [MIN_SITTINGS] of them, and at least half of all —
     * from the quarter hour before its first. Null when the starts are scattered.
     */
    fun usualWindow(starts: List<LocalTime>): Pair<LocalTime, LocalTime>? {
        if (starts.size < MIN_SITTINGS) return null
        val minutes = starts.map { it.toSecondOfDay() / 60 }.sorted()
        val (from, count) = minutes.map { m -> m to minutes.count { it >= m && it < m + WINDOW_MINUTES } }.maxWith(compareBy<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
        if (count < MIN_SITTINGS || count * 2 < starts.size) return null
        val start = from - from % 15
        val end = minOf(start + WINDOW_MINUTES, 23 * 60 + 59)
        return LocalTime.of(start / 60, start % 60) to LocalTime.of(end / 60, end % 60)
    }

    /** One line for LEARNED, with what it rests on; nothing before [MIN_JUDGED] days. */
    fun line(habit: RoutineHabit?): String? {
        val h = habit?.takeIf { it.decided >= MIN_JUDGED } ?: return null
        return buildString {
            append("Revision: seen on ${h.started} of ${h.decided} planned days (study apps or the library)")
            h.startDelayMinutes?.let { append(", usually ${if (it >= 0) "$it min after" else "${-it} min before"} the planned start") }
            h.durationMinutes?.let { append(", about $it min") }
            h.usualWindow?.let { (a, b) -> append(", most often $a–$b") }
        }
    }
}
