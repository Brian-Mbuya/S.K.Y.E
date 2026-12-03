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
 * suggestion, never a block in his plan: nothing else moves for it.
 *
 * No fixed hour and no fixed day (2026-11-04, Brian: "like you set the static date, then what's Skye supposed to do, what is
 * our prediction algorithmn for, Skye should suggest the best time for a movie, check for my cooperativeness and learn from
 * that"). Every free hour of every day is scored from what Skye knows and the best of each day is the offer; how he answers
 * ([FilmCooperation]) moves the next ones. A week he ignores them, fewer come.
 */
object FilmSlots {
    data class Slot(val date: LocalDate, val start: LocalTime, val minutes: Int, val freeDay: Boolean, val score: Double = 0.0) {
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
    const val MAX_A_WEEK = 7
    private const val LIKELY_CLASS = 0.5
    private const val LIKELY_CLASS_COST = 0.4
    private val OPENS = LocalTime.of(11, 0)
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
     * What Skye knows about an hour on a date, as a score: how he answered offers then ([FilmCooperation]), how often he is home
     * then ([FilmHome]), what he usually does then ([Learner]). [perWeek] is how many offers his cooperation has earned.
     */
    class Learned(
        val score: (LocalDate, Int) -> Double = { _, _ -> 0.0 },
        val perWeek: Int = MAX_A_WEEK,
    )

    /** With nothing learned yet: a film is an evening thing, a morning one is unlikely. His record soon outweighs this. */
    private fun prior(hour: Int) =
        when (hour) {
            in 17..20 -> 0.3
            in 13..16 -> 0.1
            in 21..23 -> -0.1
            else -> -0.3
        }

    private fun busy(day: Day, keepClear: Set<Int>): List<Pair<LocalTime, LocalTime>> =
        day.items.filter { it.key !in OVERLOOKED && it.end != null && it.end.toLocalDate() == day.date }.map { it.start.toLocalTime() to it.end!!.toLocalTime() } +
            keepClear.map { LocalTime.of(it, 0) to if (it == 23) LocalTime.MAX else LocalTime.of(it + 1, 0) }

    /** Something now sits on a slot already offered: a class announced after it was planned. */
    fun clashes(slot: Slot, day: Day): Boolean {
        val end = slot.start.plusMinutes(MIN_MINUTES.toLong())
        return busy(day, emptySet()).any { (s, e) -> s.isBefore(end) && e.isAfter(slot.start) }
    }

    /** The best hour of [day] to offer a film: every stretch long enough, every hour in it, scored; null when none is free. */
    fun gap(day: Day, zone: ZoneId, keepClear: Set<Int>, after: LocalTime? = null, learned: Learned = Learned()): Slot? {
        val bed = day.items.firstOrNull { it.key == "wind_down" || it.key == "sleep" }?.start?.takeIf { it.toLocalDate() == day.date }?.toLocalTime()
        val end = listOfNotNull(bed, LAST_END).min()
        var cursor = listOfNotNull(OPENS, after).max()
        val gaps = mutableListOf<Pair<LocalTime, LocalTime>>()
        for ((s, e) in busy(day, keepClear).sortedBy { it.first }) {
            if (s.isAfter(cursor)) gaps += cursor to minOf(s, end)
            if (e.isAfter(cursor)) cursor = e
        }
        if (cursor.isBefore(end)) gaps += cursor to end
        val free = !day.classHeard && (day.classRate < LIKELY_CLASS || weekend(day.date))
        val slots =
            gaps.flatMap { (from, to) ->
                val first = if (from.minute == 0) from.hour else from.hour + 1
                (listOf(from) + (first..23).map { LocalTime.of(it, 0) }).distinct()
                    .filter { !it.isBefore(from) && java.time.Duration.between(it, to).toMinutes() >= MIN_MINUTES }
                    .map { t -> Slot(day.date, t, java.time.Duration.between(t, to).toMinutes().toInt(), free, prior(t.hour) + learned.score(day.date, t.hour)) }
            }
        // Ties go to the earlier hour: maxBy keeps the first of equals.
        return slots.maxByOrNull { it.score }
    }

    /**
     * The week's offers: the best hour of each day, the best [Learned.perWeek] of the days, in date order. A day ahead that usually
     * has a class counts for less, since the class is only announced the day before. Never a day with something due, or one
     * he has already answered ([done]).
     */
    fun plan(days: List<Day>, zone: ZoneId, now: ZonedDateTime, keepClear: (LocalDate) -> Set<Int> = { emptySet() }, done: Set<LocalDate> = emptySet(), learned: Learned = Learned()): List<Slot> {
        val today = now.toLocalDate()
        return days.filter { !it.deadlineSoon && !it.date.isBefore(today) && it.date !in done }
            .mapNotNull { d ->
                val after = if (d.date == today) now.toLocalTime().withSecond(0).withNano(0) else null
                val cost = if (d.date != today && !d.classHeard && d.classRate >= LIKELY_CLASS && !weekend(d.date)) LIKELY_CLASS_COST else 0.0
                gap(d, zone, keepClear(d.date), after, learned)?.let { it.copy(score = it.score - cost) }
            }
            .sortedByDescending { it.score }.take(learned.perWeek).sortedBy { it.date }
    }
}

/**
 * How he answers film offers: taken, turned down, or ignored until the moment passed (2026-11-04, Brian: "check for my
 * cooperativeness and learn from that"). Old answers count for less, as in [OfferLearning]. Being ignored counts half: the notice
 * may never have been seen, but a run of them still says this is not the time. Pure.
 */
class FilmCooperation(private val bands: Map<Pair<String, Int>, Tally>, private val all: Tally) {
    data class Tally(val taken: Double = 0.0, val declined: Double = 0.0, val ignored: Double = 0.0) {
        val weight: Double get() = taken + declined + ignored
        fun plus(decision: String, w: Double) =
            when (decision) {
                OfferLearning.TAKEN -> copy(taken = taken + w)
                OfferLearning.DECLINED -> copy(declined = declined + w)
                IGNORED -> copy(ignored = ignored + w)
                else -> this
            }
    }

    /** -1..1 for this kind of day at this hour: positive where he takes them, negative where he refuses or ignores them. */
    fun at(dayType: String, hour: Int): Double {
        val t = bands[dayType to OfferLearning.band(hour)] ?: return 0.0
        return (t.taken - t.declined - t.ignored * 0.5) / (t.weight + 1.0)
    }

    /** The offers a week he has earned: one a day until the record says otherwise; never none, since his time changes. */
    val perWeek: Int
        get() {
            if (all.weight < MIN_WEIGHT) return FilmSlots.MAX_A_WEEK
            val rate = all.taken / all.weight
            return when {
                rate >= 0.4 -> FilmSlots.MAX_A_WEEK
                rate >= 0.2 -> 4
                // Three, not two (2026-12-02, Brian: two days and no film heard of): an ignored offer may never have been seen.
                else -> 3
            }
        }

    companion object {
        const val IGNORED = "ignored"
        const val KIND = "film"
        private const val MIN_WEIGHT = 3.0

        fun of(rows: List<com.jarvis.app.data.local.EventRow>, nowMs: Long): FilmCooperation {
            val bands = HashMap<Pair<String, Int>, Tally>()
            var all = Tally()
            for (row in rows.filter { it.type == EventType.SUGGESTION_DECIDED && EventFields.string(it, "kind") == KIND }) {
                val dayType = EventFields.string(row, "dayType") ?: continue
                val band = EventFields.long(row, "band")?.toInt() ?: continue
                val decision = EventFields.string(row, "decision") ?: continue
                val w = Math.pow(0.5, (nowMs - row.at).coerceAtLeast(0) / 86_400_000.0 / OfferLearning.HALF_LIFE_DAYS)
                bands[dayType to band] = (bands[dayType to band] ?: Tally()).plus(decision, w)
                all = all.plus(decision, w)
            }
            return FilmCooperation(bands, all)
        }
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
