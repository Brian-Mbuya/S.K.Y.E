package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * When to watch, this week (2026-11-04, Brian: "when i have a free day, when there're no classes from the learned pattern,
 * to just watch a full movie or binge watch an entire series"). There is no timetable to read: a class is what the class
 * group announced, usually the day before, so the week ahead is read from how often each weekday has had a class lately
 * ([classRate]), and a slot on a day that then gets a class simply stops being a slot at the next tick. A slot is a
 * suggestion on TODAY, never a block in his plan: nothing else moves for it.
 */
object FilmSlots {
    data class Slot(val date: LocalDate, val start: LocalTime, val minutes: Int, val freeDay: Boolean) {
        val id: String get() = "$date@$start"
    }

    /** What a day holds. */
    data class Day(
        val date: LocalDate,
        val items: List<RoutineItem>,
        /** A class was announced for this day. */
        val classHeard: Boolean,
        /** How often this weekday had a class in the last four weeks, 0..1. */
        val classRate: Double,
        /** Something is due today or tomorrow. */
        val deadlineSoon: Boolean = false,
    )

    const val MIN_MINUTES = 120
    const val MAX_A_WEEK = 3
    private const val LIKELY_CLASS = 0.5
    private const val HOME_LIKELY = 0.5
    private val OPENS = LocalTime.of(11, 0)
    private val PREFERRED = LocalTime.of(16, 0)
    private val LAST_END = LocalTime.of(23, 30)

    // A meal is eaten in front of a film; the bed is the end of the day, not something in it.
    private val OVERLOOKED = setOf("breakfast", "lunch", "supper", "sleep", "wind_down")

    /** How often each weekday (1..7) had a class, from the class days he heard of in the last [weeks] weeks. */
    fun classRate(classDays: Collection<LocalDate>, today: LocalDate, weeks: Int = 4): Map<DayOfWeek, Double> {
        val from = today.minusWeeks(weeks.toLong())
        return classDays.filter { it.isAfter(from) && !it.isAfter(today) }.distinct()
            .groupingBy { it.dayOfWeek }.eachCount().mapValues { it.value.toDouble() / weeks }
    }

    /** The dates of "class:UNIT:2026-11-04" refs. */
    fun datesOf(refs: Collection<String>): List<LocalDate> =
        refs.mapNotNull { r -> runCatching { LocalDate.parse(r.substringAfterLast(':')) }.getOrNull() }

    private fun weekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    /**
     * What his own record says about when a film lands, from Skye's forecasts: the hours he keeps turning a film down and the
     * hour he takes one ([OfferLearning]), and how often he is home at an hour on days like this ([Learner]'s stays). Thin
     * records say nothing, and the afternoon default stands.
     */
    class Learned(
        val avoid: (LocalDate, Int) -> Boolean = { _, _ -> false },
        val preferredHour: (LocalDate) -> Int? = { null },
        val homeRate: (LocalDate, Int) -> Double? = { _, _ -> null },
    )

    /** When to start in a free stretch: the hour he takes films if he has one, else the first he is usually home from 16:00, else 16:00. */
    private fun settle(date: LocalDate, from: LocalTime, to: LocalTime, learned: Learned): LocalTime {
        fun fits(t: LocalTime) = !t.isBefore(from) && java.time.Duration.between(t, to).toMinutes() >= MIN_MINUTES
        learned.preferredHour(date)?.let { LocalTime.of(it, 0) }?.takeIf(::fits)?.let { return it }
        val home = (PREFERRED.hour..21).map { LocalTime.of(it, 0) }.filter(::fits).firstOrNull { (learned.homeRate(date, it.hour) ?: 0.0) >= HOME_LIKELY }
        return home ?: if (fits(PREFERRED)) PREFERRED else from
    }

    /** The longest stretch of [day] nothing else wants, with [keepClear] hours (when he games or rests) left alone. */
    fun gap(day: Day, zone: ZoneId, keepClear: Set<Int>, after: LocalTime? = null, learned: Learned = Learned()): Slot? {
        val bed = day.items.firstOrNull { it.key == "wind_down" || it.key == "sleep" }?.start?.takeIf { it.toLocalDate() == day.date }?.toLocalTime()
        val end = listOfNotNull(bed, LAST_END).min()
        val busy =
            day.items.filter { it.key !in OVERLOOKED && it.end != null }.map { it.start.toLocalTime() to it.end!!.toLocalTime() } +
                (keepClear + (0..23).filter { learned.avoid(day.date, it) }).map { LocalTime.of(it, 0) to if (it == 23) LocalTime.MAX else LocalTime.of(it + 1, 0) }
        var cursor = listOfNotNull(OPENS, after).max()
        val gaps = mutableListOf<Pair<LocalTime, LocalTime>>()
        for ((s, e) in busy.sortedBy { it.first }) {
            if (s.isAfter(cursor)) gaps += cursor to minOf(s, end)
            if (e.isAfter(cursor)) cursor = e
        }
        if (cursor.isBefore(end)) gaps += cursor to end
        val best = gaps.maxByOrNull { java.time.Duration.between(it.first, it.second).toMinutes() } ?: return null
        val minutes = java.time.Duration.between(best.first, best.second).toMinutes().toInt()
        if (minutes < MIN_MINUTES) return null
        val start = settle(day.date, best.first, best.second, learned)
        return Slot(day.date, start, java.time.Duration.between(start, best.second).toMinutes().toInt(), freeDay = !day.classHeard && (day.classRate < LIKELY_CLASS || weekend(day.date)))
    }

    /**
     * Up to [MAX_A_WEEK] slots, free days first; a class day's evening only if the week has no free day at all, so a week of
     * classes still gets one. Never on a day with something due, one in exam season. [declined]: slots he said no to.
     */
    fun plan(days: List<Day>, zone: ZoneId, now: ZonedDateTime, keepClear: (LocalDate) -> Set<Int> = { emptySet() }, declined: Set<String> = emptySet(), examSeason: Boolean = false, learned: Learned = Learned()): List<Slot> {
        val limit = if (examSeason) 1 else MAX_A_WEEK
        val open = days.filter { !it.deadlineSoon && !it.date.isBefore(now.toLocalDate()) }
        val found =
            open.mapNotNull { d ->
                val after = if (d.date == now.toLocalDate()) now.toLocalTime().withSecond(0).withNano(0) else null
                gap(d, zone, keepClear(d.date), after, learned)?.takeIf { it.id !in declined }
            }
        val free = found.filter { it.freeDay }.sortedBy { it.date }.take(limit)
        return free.ifEmpty { found.filter { it.start >= LocalTime.of(18, 0) }.sortedBy { it.date }.take(1) }
    }
}

/** How often he was home at each hour on days like this, from his stays; null under [MIN_DAYS] days of record. Pure. */
object FilmHome {
    const val MIN_DAYS = 3

    /** [stays] as (from, to) epoch millis at home. */
    fun rates(stays: List<Pair<Long, Long>>, zone: ZoneId, kindOf: (LocalDate) -> String): (String, Int) -> Double? {
        val atHome = HashMap<Pair<String, Int>, MutableSet<LocalDate>>()
        val days = HashMap<String, MutableSet<LocalDate>>()
        for ((from, to) in stays) {
            var t = java.time.Instant.ofEpochMilli(from).atZone(zone).withMinute(0).withSecond(0).withNano(0)
            val end = java.time.Instant.ofEpochMilli(to).atZone(zone)
            while (t.isBefore(end)) {
                val d = t.toLocalDate()
                days.getOrPut(kindOf(d)) { mutableSetOf() } += d
                atHome.getOrPut(kindOf(d) to t.hour) { mutableSetOf() } += d
                t = t.plusHours(1)
            }
        }
        return { kind, hour ->
            val seen = days[kind]?.size ?: 0
            if (seen < MIN_DAYS) null else (atHome[kind to hour]?.size ?: 0).toDouble() / seen
        }
    }
}
