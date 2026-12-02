package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * ONE OPTIMAL DAY (2026-11-15, Brian: "please remove those to do checklist stuff, just put them in one section so that
 * is just one optimized day, except deadlines, and THOSE that are TRULY important").
 *
 * Until now a thing he had to do lived in one of three places and only one of them had a time: the routine (wake, gym,
 * revision, wind-down), the day's commitments (classes, timed tasks, events) and a flat TO DO list at the bottom of
 * TODAY that nothing ever scheduled. Thirteen tasks piled up there unseen (2026-11-13). A task with no time was a task
 * that never happened.
 *
 * This is the one list. Everything he has to do today is an entry with a start and an end:
 *
 *  - **fixed** — a class, an event, a task with its own time, a block he moved by hand. It is where it is.
 *  - **placed** — a task with no time of its own, put in the best free stretch left, by [score]: how soon it is due,
 *    how long it has been waiting, and whether its unit has a CAT coming. Each one says why it is there.
 *  - **unplaced** — what the day had no room for, and the reason, so it is never silently dropped.
 *
 * A deadline is not an entry: it is a line in the sand ([Important]), and the *work* for it is placed like any task.
 *
 * Pure: the same day, tasks and clock always give the same plan. Nothing here writes, rings or nags — [DayAlarms] arms
 * what this returns, and [FollowThrough] judges it afterwards.
 */
object DayPlan {
    /** A stretch shorter than this is not worth placing anything in. */
    const val MIN_SLOT_MIN = 20L

    /** A placed task runs this long when nothing says otherwise. */
    const val DEFAULT_MIN = 30L

    /** At most this many placed in one day: a plan, not a wall. */
    const val MAX_PLACED = 6

    /**
     * Coursework due further off than this is "not urgent": one piece of it a day, in the daytime (2026-11-17, Brian on
     * 691's evening: three hours of undated group work and a 9-days-off assignment stacked after the gym, "illogical").
     */
    const val URGENT_HOURS = 72L

    /** Not-urgent pieces of coursework placed in one day. */
    const val NOT_URGENT_PER_DAY = 1

    /**
     * Study is a daytime trip to the library or Hillside, the only places he studies (2026-10-11): coursework that is not
     * due within a day ends by this hour, never the evening at home.
     */
    val STUDY_UNTIL: LocalTime = LocalTime.of(19, 0)

    /** What an entry is, which decides how it is said, edited and rung (2026-11-12: a Task has a type). */
    enum class Kind {
        /** A class, lecture or lab. */
        CLASS,

        /** Something at a time with other people in it: a meeting, church, Rotaract, an online call. */
        EVENT,

        /** Work with a due date: coursework, an assignment, a CAT to sit. */
        DEADLINE,

        /** A thing to do, placed or timed. */
        TASK,

        /** A nudge at a moment, nothing to do after it. */
        REMINDER,

        /** His own rhythm: wake, meals, gym, revision, wind-down, sleep. */
        ROUTINE,
    }

    /** One thing in the day. */
    data class Entry(
        val id: String,
        val kind: Kind,
        val title: String,
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        val place: String? = null,
        /** Why it is at this time, in a few words. Empty for something that was always at this time. */
        val why: String = "",
        /** True when Skye chose this time (so it may be moved again); false for a time he or the world set. */
        val placed: Boolean = false,
        /** It rings. A class, a deadline's last sitting and anything he asked to be rung for. */
        val alarm: Boolean = false,
        /** The task this stands for, when there is one: what Done ticks. */
        val taskId: String? = null,
        /** How important, 0..1 — [Important] reads this to decide what reaches HOME. */
        val weight: Double = 0.0,
    ) {
        val minutes: Long get() = Duration.between(start, end).toMinutes()

        fun overlaps(other: Entry): Boolean = start < other.end && other.start < end
    }

    /** Something the day had no room for, and why. */
    data class Unplaced(val id: String, val title: String, val why: String)

    /** A task with no time of its own, waiting to be placed. */
    data class Open(
        val id: String,
        val title: String,
        /** When it must be done by, if that is known. */
        val due: ZonedDateTime? = null,
        /** How long it takes; [DEFAULT_MIN] when unknown. */
        val minutes: Long = DEFAULT_MIN,
        /** Where it has to happen ("LIBRARY", "TOWN"); null for anywhere. */
        val place: String? = null,
        /** It is coursework — a CAT, an assignment, a project. */
        val coursework: Boolean = false,
        /** When it was first seen, for the age part of the score. */
        val firstSeen: ZonedDateTime? = null,
        /** He marked it important himself. */
        val starred: Boolean = false,
        /** Hours it must not be placed in (his gaming hours, a protected morning). */
        val avoidHours: Set<Int> = emptySet(),
        /** Tried first before this hour (he was too tired for it later); any free stretch if that fails. */
        val preferBefore: Int? = null,
        /** Free minutes wanted after it (he had no time last go): the stretch must be this much longer. */
        val slackMin: Long = 0,
        /** What his last answer about it changed, for the row: "earlier — you were too tired at 20:00". */
        val learned: String = "",
    ) {
        /** Due soon enough that tonight counts. */
        fun urgent(now: ZonedDateTime): Boolean = due != null && Duration.between(now, due).toHours() <= URGENT_HOURS

        /** Coursework not due within a day is study: daytime only ([STUDY_UNTIL]). */
        fun daytimeOnly(now: ZonedDateTime): Boolean = coursework && (due == null || Duration.between(now, due).toHours() > 24)
    }

    data class Plan(
        val entries: List<Entry>,
        val unplaced: List<Unplaced>,
    ) {
        /** What is on now. */
        fun now(at: ZonedDateTime): Entry? = entries.firstOrNull { !it.start.isAfter(at) && it.end.isAfter(at) }

        /** What is next after [at]. */
        fun next(at: ZonedDateTime): Entry? = entries.firstOrNull { it.start.isAfter(at) }

        /** The day's shape for the ring on HOME: each entry as a fraction of the waking day. */
        fun done(at: ZonedDateTime): Int = entries.count { !it.end.isAfter(at) }
    }

    /**
     * How much a task wants the next free stretch, 0..1. Deliberately a few named parts, each capped, so a reason can
     * be read back off it ("due tomorrow · waiting 6 days") — no weights nobody can explain.
     */
    fun score(t: Open, now: ZonedDateTime): Double {
        val hours = t.due?.let { Duration.between(now, it).toHours() }
        val urgency =
            when {
                hours == null -> 0.30
                hours < 0 -> 1.00 // overdue
                hours <= 6 -> 0.95
                hours <= 24 -> 0.85
                hours <= 72 -> 0.65
                hours <= 24 * 7 -> 0.45
                else -> 0.30
            }
        val age = t.firstSeen?.let { (Duration.between(it, now).toDays().coerceAtLeast(0) * 0.03).coerceAtMost(0.15) } ?: 0.0
        val weight = (if (t.coursework) 0.12 else 0.0) + (if (t.starred) 0.20 else 0.0)
        return (urgency + age + weight).coerceIn(0.0, 1.0)
    }

    /** Why it was placed where it was, in his words. */
    fun reason(t: Open, now: ZonedDateTime): String {
        val bits = mutableListOf<String>()
        val hours = t.due?.let { Duration.between(now, it).toHours() }
        when {
            hours == null -> Unit
            hours < 0 -> bits += "overdue"
            hours <= 24 -> bits += "due today"
            hours <= 48 -> bits += "due tomorrow"
            else -> bits += "due in ${hours / 24} days"
        }
        t.firstSeen?.let { seen ->
            val days = Duration.between(seen, now).toDays()
            if (days >= 3) bits += "waiting $days days"
        }
        if (t.starred) bits += "you marked it important"
        if (t.learned.isNotBlank()) bits += t.learned
        if (bits.isEmpty()) bits += "the day had room"
        return bits.joinToString(" · ")
    }

    /**
     * The day, as one list.
     *
     * [fixed] is everything already pinned to a time — classes, events, routine blocks, timed tasks, taken offers.
     * [open] is everything else he has to do. [from] is now (nothing is placed in the past), [until] the end of the
     * usable day (wind-down).
     */
    fun build(
        fixed: List<Entry>,
        open: List<Open>,
        from: ZonedDateTime,
        until: ZonedDateTime,
        /** Ids he has already dealt with today: done, skipped, or put off. */
        settled: Set<String> = emptySet(),
        /**
         * Times already given today ([DayPins]): a placed task keeps its slot, so the plan does not slide every tick and
         * the alarm armed for it stays true. A pin that now clashes with something fixed is placed again.
         */
        pins: Map<String, Pair<ZonedDateTime, ZonedDateTime>> = emptyMap(),
    ): Plan {
        val pinned = oneOfEach(fixed.filterNot { it.id in settled }).sortedBy { it.start }
        val unplaced = mutableListOf<Unplaced>()
        if (!until.isAfter(from)) {
            return Plan(pinned, open.filterNot { it.id in settled }.map { Unplaced(it.id, it.title, "the day is over — it moves to tomorrow") })
        }
        // The way there and back is taken too (2026-12-02, Brian: "there's time for going there … walking to there is like
        // 15 min, so how is that going to work"): a class, an event or a block somewhere keeps [TRAVEL_MIN] clear on each
        // side, so a task is never squeezed up against something he has to walk to.
        val taken = pinned.map { e -> if (away(e)) e.start.minusMinutes(TRAVEL_MIN) to e.end.plusMinutes(TRAVEL_MIN) else e.start to e.end }.toMutableList()
        val placed = mutableListOf<Entry>()
        val pinnedOpen = mutableSetOf<String>()
        for (t in open.filterNot { it.id in settled }) {
            val pin = pins[t.id] ?: continue
            if (taken.any { (s, e) -> pin.first < e && s < pin.second }) continue
            // A slot given before these rules (691 and earlier) that breaks them is placed again, or let go.
            if (t.daytimeOnly(from) && pin.second.isAfter(from.toLocalDate().atTime(STUDY_UNTIL).atZone(from.zone))) continue
            if (t.coursework && !t.urgent(from) && open.any { it.id in pinnedOpen && it.coursework && !it.urgent(from) }) continue
            taken += pin
            pinnedOpen += t.id
            placed += entryFor(t, pin, from)
        }
        val wanted = open.filterNot { it.id in settled || it.id in pinnedOpen }.sortedWith(compareByDescending<Open> { score(it, from) }.thenBy { it.title })
        // Not-urgent coursework already given a slot today (a pin counts): one piece a day, so the day is not a wall of it.
        var notUrgent = open.count { it.id in pinnedOpen && it.coursework && !it.urgent(from) }
        for (t in wanted) {
            if (placed.size >= MAX_PLACED) {
                unplaced += Unplaced(t.id, t.title, "today is full — it is first in line tomorrow")
                continue
            }
            val light = t.coursework && !t.urgent(from)
            if (light && notUrgent >= NOT_URGENT_PER_DAY) {
                unplaced += Unplaced(t.id, t.title, if (t.due == null) "no date yet — one piece of coursework a day, another day" else "not due for days — one piece of coursework a day")
                continue
            }
            // Study is in the day, at the library or Hillside; the evening is not for work that can wait.
            val end = if (t.daytimeOnly(from)) minOf(until, from.toLocalDate().atTime(STUDY_UNTIL).atZone(from.zone)) else until
            if (!end.isAfter(from)) {
                unplaced += Unplaced(t.id, t.title, "study is for the day — tomorrow, at the library or Hillside")
                continue
            }
            // What he taught last time is tried first; a lesson never costs a task its place in the day.
            val early = t.preferBefore?.let { h -> from.toLocalDate().atTime(h.coerceIn(0, 23), 0).atZone(from.zone) }?.takeIf { it.isAfter(from) && it.isBefore(end) }
            val slot = early?.let { fit(t, from, it, taken) } ?: fit(t, from, end, taken) ?: if (t.slackMin > 0) fit(t.copy(slackMin = 0), from, end, taken) else null
            if (slot == null) {
                unplaced += Unplaced(t.id, t.title, if (t.due != null && t.due.isBefore(end)) "no free stretch before it is due" else if (end < until) "no free stretch left in the day — tomorrow" else "no free stretch left today")
                continue
            }
            if (light) notUrgent++
            taken += slot
            placed += entryFor(t, slot, from)
        }
        return Plan((pinned + placed).sortedBy { it.start }, unplaced)
    }

    private fun entryFor(t: Open, slot: Pair<ZonedDateTime, ZonedDateTime>, from: ZonedDateTime): Entry =
        Entry(
            id = t.id,
            kind = if (t.coursework) Kind.DEADLINE else Kind.TASK,
            title = t.title,
            start = slot.first,
            end = slot.second,
            place = t.place,
            why = reason(t, from),
            placed = true,
            // Every placed task rings at its slot (2026-11-13: "every task needs a reminder"); it is his only cue.
            alarm = true,
            taskId = t.id,
            weight = score(t, from),
        )

    /** The first stretch [t] fits in, clear of everything taken; quarter-hour aligned. */
    private fun fit(t: Open, from: ZonedDateTime, until: ZonedDateTime, taken: List<Pair<ZonedDateTime, ZonedDateTime>>): Pair<ZonedDateTime, ZonedDateTime>? {
        val length = t.minutes.coerceAtLeast(MIN_SLOT_MIN)
        var cursor = align(from.plusMinutes(5))
        var guard = 0
        while (cursor.plusMinutes(length) <= until && guard++ < 200) {
            val end = cursor.plusMinutes(length)
            val clear = end.plusMinutes(t.slackMin.coerceAtLeast(0))
            val clash = taken.firstOrNull { (s, e) -> cursor < e && s < clear }
            if (clash != null) {
                cursor = align(clash.second)
                continue
            }
            if (cursor.hour in t.avoidHours) {
                cursor = align(cursor.toLocalDate().atTime(cursor.hour, 0).atZone(cursor.zone).plusHours(1))
                continue
            }
            // Never past the day's end, and never over a due time it is meant to beat.
            if (t.due != null && end.isAfter(t.due) && t.due.isAfter(from)) return null
            return cursor to end
        }
        return null
    }

    /** Minutes kept clear before and after something he has to go to. */
    const val TRAVEL_MIN = 15L

    private val BUILDING = Regex("""\b([A-Za-z]{2,4})\s?[A-Za-z]?\d{2,4}\b""")

    /**
     * One thing told twice is one row (2026-12-03, his Friday: the exhibition from his calendar, "ECCU Engineering Exhibition
     * 2026" 08:30 at BSL001, and from a group poster, "Free entry" 08:30 at BSL 003). A class or event starting within five
     * minutes of another in the same building, or with the same words, folds into it: the calendar's or the longer one's
     * name, and the later end.
     */
    fun oneOfEach(entries: List<Entry>): List<Entry> {
        val out = mutableListOf<Entry>()
        for (e in entries) {
            val i = out.indexOfFirst { o -> sameThing(o, e) }
            if (i < 0) {
                out += e
                continue
            }
            val o = out[i]
            val keep = if (o.kind == Kind.EVENT && e.kind != Kind.EVENT) o else if (e.kind == Kind.EVENT && o.kind != Kind.EVENT) e else if (o.title.length >= e.title.length) o else e
            out[i] = keep.copy(end = maxOf(o.end, e.end))
        }
        return out
    }

    private fun sameThing(a: Entry, b: Entry): Boolean {
        if (a.kind !in setOf(Kind.CLASS, Kind.EVENT) || b.kind !in setOf(Kind.CLASS, Kind.EVENT)) return false
        if (java.time.Duration.between(a.start, b.start).abs().toMinutes() > 5) return false
        val ba = a.place?.let { BUILDING.find(it)?.groupValues?.get(1)?.uppercase() }
        val bb = b.place?.let { BUILDING.find(it)?.groupValues?.get(1)?.uppercase() }
        if (ba != null && ba == bb) return true
        return a.title.equals(b.title, ignoreCase = true)
    }

    /** Somewhere he walks to: a class, an event, or a block with a place that is not home (an online one is not). */
    fun away(e: Entry): Boolean {
        val where = e.place?.uppercase()
        if (where != null && (where == "HOME" || where.contains("ONLINE") || where.contains("ZOOM") || where.contains("MEET"))) return false
        return e.kind == Kind.CLASS || e.kind == Kind.EVENT || (where != null && e.kind == Kind.ROUTINE)
    }

    /** 14:07 reads worse than 14:15. */
    private fun align(t: ZonedDateTime): ZonedDateTime =
        t.plusMinutes(((15 - t.minute % 15) % 15).toLong()).withSecond(0).withNano(0)

    // --- turning what the engine already has into entries ------------------------------------------

    /** A routine block ([RoutineItem]) as an entry. */
    fun of(item: RoutineItem, date: LocalDate): Entry =
        Entry(
            id = "routine:${item.key}:$date",
            kind = if (item.key.startsWith("pick:")) Kind.TASK else Kind.ROUTINE,
            title = item.title,
            start = item.start,
            end = item.end ?: item.start.plusMinutes(30),
            place = item.place,
            why = item.note.orEmpty(),
            // The wake alarm and the gym are the routine's own rings; the rest is quiet.
            alarm = item.key == "wake" || item.key == "gym",
            weight = if (item.key == "sleep" || item.key == "wake") 0.5 else 0.2,
        )

    /** A commitment with a clock (a class, an event, a timed task) as an entry. */
    fun of(id: String, kind: Kind, title: String, start: ZonedDateTime, end: ZonedDateTime?, place: String? = null, taskId: String? = null): Entry =
        Entry(
            id = id,
            kind = kind,
            title = title,
            start = start,
            end = end ?: start.plusMinutes(if (kind == Kind.CLASS) 60 else 30),
            place = place,
            // A class and a meeting are not optional: they ring.
            alarm = kind == Kind.CLASS || kind == Kind.EVENT,
            taskId = taskId,
            weight = if (kind == Kind.CLASS) 0.8 else 0.6,
        )

    /**
     * Nothing he has to do is placed or moved after this, whatever bedtime is stored (2026-11-19, Brian: "I'm asked to revise
     * at midnight"). His sleep target is 23:00 (11-03); the routine on the phone still says bed 02:30, which let wind-down
     * fall after midnight and work follow it there.
     */
    val LATEST_END: LocalTime = LocalTime.of(22, 30)

    /** Before this, after midnight, it is still last night: the new day has no room yet. */
    val NIGHT_UNTIL: LocalTime = LocalTime.of(5, 0)

    /** The usable end of the day: wind-down, else bedtime, else 22:00; never past [LATEST_END], never before [from]. */
    fun dayEnd(from: ZonedDateTime, windDown: LocalTime?, bedtime: LocalTime?): ZonedDateTime {
        if (from.toLocalTime() < NIGHT_UNTIL) return from
        val t = (windDown ?: bedtime ?: LocalTime.of(22, 0)).let { if (it < LocalTime.NOON || it > LATEST_END) LATEST_END else it }
        val end = from.toLocalDate().atTime(t).atZone(from.zone)
        return if (end.isBefore(from)) from else end
    }
}
