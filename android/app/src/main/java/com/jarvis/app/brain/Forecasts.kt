package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.WorkoutRow
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * How he actually sets off for classes: how many minutes before the start,
 * learned from the classes he travelled to — never assumed.
 */
data class DepartureHabit(
    /** Median minutes before the start that he set off. */
    val leadMinutes: Int,
    /** How much that varies: the median absolute deviation, in minutes. */
    val spreadMinutes: Int,
    val samples: Int,
    /** What it was learned over: "COSC 464", "Tuesdays around 16:00", "your classes". */
    val scope: String,
)

/** One past departure for a class: which class, when it started, when he set off. */
data class Departure(val classId: String, val code: String, val start: ZonedDateTime, val leftAt: Long) {
    val leadMinutes: Int
        get() = ((start.toInstant().toEpochMilli() - leftAt) / 60_000L).toInt()
}

/** How a recurring commitment tends to go, from its own outcomes. */
data class CommitmentRecord(val code: String, val attended: Int, val missed: Int, val skipped: Int, val late: Int) {
    val decided: Int get() = attended + missed + skipped
}

/** How a routine block (the gym) tends to go, from its states and the session log. */
data class RoutineHabit(
    val started: Int,
    val missed: Int,
    /** Median minutes from the planned start to the first tick, where both are known. */
    val startDelayMinutes: Int?,
    /** Median session length, first tick to last. */
    val durationMinutes: Int?,
    /** The planned hour that most often got started, when two hours can be compared. */
    val bestHour: Int?,
    /** When it actually tends to start ([Recurring.usualWindow]); null when the starts are scattered. */
    val usualWindow: Pair<java.time.LocalTime, java.time.LocalTime>? = null,
) {
    val decided: Int get() = started + missed
}

/**
 * The PREDICT step, past next-place (2026-09-24, §5): deterministic
 * forecasts from what the log actually holds. Each is a [Provenance.PREDICTED]
 * read with its sample count and evidence, each has a floor below which it
 * says nothing, and none of them changes a fact — a forecast moves *when
 * Jarvis speaks* (the heads-up comes earlier for a man who habitually leaves
 * late), never the class's start or the travel time.
 *
 * Pure Kotlin: the same log gives the same forecast.
 */
object Forecasts {
    /** A habit is not quoted on fewer departures than this. */
    const val MIN_DEPARTURES = 3

    /** The heads-up moves at most this much earlier for a habitual late start. */
    const val MAX_SLIP_MINUTES = 20

    /** A departure-time forecast within this many minutes of reality counts as right. */
    const val DEPARTURE_TOLERANCE_MIN = 10

    /** How far back a habit reaches: a term's routine, not last year's. */
    const val HABIT_LOOKBACK = 12

    /**
     * Every class he set off for, read from the class-state log: the first
     * moment each class went TRAVELLING. [startOf] names when a class id
     * started (the event's own "start" where recorded, else the timetable).
     */
    fun departures(classStates: List<EventRow>, startOf: (EventRow) -> ZonedDateTime?): List<Departure> =
        classStates
            .filter { it.type == EventType.CLASS_STATE && it.refId?.startsWith("class:") == true && EventFields.string(it, "state") == ClassState.TRAVELLING.name }
            .groupBy { it.refId!! }
            .mapNotNull { (id, rows) ->
                val first = rows.minByOrNull { it.at } ?: return@mapNotNull null
                val start = startOf(first) ?: return@mapNotNull null
                Departure(id, id.split(':').getOrNull(1) ?: return@mapNotNull null, start, departedAt(first)).takeIf { it.leadMinutes in 0..180 }
            }
            .sortedBy { it.leftAt }

    /** When he left, by a TRAVELLING row: its refined "leftAt" where recorded (from 2026-09-24), else the tick. */
    fun departedAt(row: EventRow): Long = EventFields.long(row, "leftAt") ?: row.at

    /** Motion this long before the tick that noticed the move can still be the move. */
    const val MOTION_LOOKBACK_MS = 30 * 60_000L

    private val MOVING = setOf("WALKING", "VEHICLE", "EXERCISE")

    /**
     * When he really left, for a class he is now on his way to (2026-09-24). The
     * tick that notices a move can be fifteen minutes after it, which made every
     * departure look late and the habit with it. Activity Recognition stamps the
     * moment he started moving: that moment is the departure when it falls after
     * the last tick that still had him at the old place ([stillThereAt]) and
     * within [MOTION_LOOKBACK_MS]. Otherwise the tick, as before. Returns the
     * time and its basis ("motion" / "tick").
     */
    fun leftAt(tickAt: Long, stillThereAt: Long?, motion: Pair<String, Long>?): Pair<Long, String> {
        val (label, at) = motion ?: return tickAt to "tick"
        val fits = label in MOVING && stillThereAt != null && at > stillThereAt && at <= tickAt && tickAt - at <= MOTION_LOOKBACK_MS
        return if (fits) at to "motion" else tickAt to "tick"
    }

    /**
     * When a logged class started: the event's own "start" where it was recorded
     * (from 2026-09-24), else the timetable slot for that unit on that day.
     */
    fun startOf(row: EventRow, slots: List<com.jarvis.app.data.local.CachedSlot>, zone: ZoneId): ZonedDateTime? {
        EventFields.long(row, "start")?.let { return Instant.ofEpochMilli(it).atZone(zone) }
        val parts = row.refId?.split(':') ?: return null
        if (parts.size < 3 || parts[0] != "class") return null
        val date = runCatching { java.time.LocalDate.parse(parts[2]) }.getOrNull() ?: return null
        val slot = slots.firstOrNull { it.courseCode == parts[1] && it.weekday == date.dayOfWeek.value - 1 } ?: return null
        val time = runCatching { java.time.LocalTime.parse(slot.startTime) }.getOrNull() ?: return null
        val slotZone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: zone
        return date.atTime(time).atZone(slotZone).withZoneSameInstant(zone)
    }

    /**
     * When he sets off for a class at [start]: the most specific history with
     * enough departures — this class, then this weekday and hour, then every
     * class. Null until [MIN_DEPARTURES] back one of them.
     */
    fun habit(departures: List<Departure>, code: String, start: ZonedDateTime): DepartureHabit? {
        val day = start.dayOfWeek
        val scopes =
            listOf(
                departures.filter { it.code == code } to code,
                departures.filter { it.start.dayOfWeek == day && abs(it.start.hour - start.hour) <= 1 } to
                    "${day.name.lowercase().replaceFirstChar { it.uppercase() }}s around ${"%02d:00".format(start.hour)}",
                departures to "your classes",
            )
        for ((rows, scope) in scopes) {
            val recent = rows.takeLast(HABIT_LOOKBACK)
            if (recent.size < MIN_DEPARTURES) continue
            val leads = recent.map { it.leadMinutes }
            val median = TravelTimeEstimator.median(leads)
            return DepartureHabit(median, mad(leads), recent.size, scope)
        }
        return null
    }

    /** How much later than planned he habitually sets off, as minutes to bring the heads-up forward. */
    fun slipMinutes(habit: DepartureHabit?, travelMinutes: Int, marginMinutes: Int): Int {
        if (habit == null || habit.samples < MIN_DEPARTURES) return 0
        return (travelMinutes + marginMinutes - habit.leadMinutes).coerceIn(0, MAX_SLIP_MINUTES)
    }

    /** When he will probably set off for [event], by his habit — a forecast, never the plan. */
    fun departure(event: ClassEvent): Assessed<ZonedDateTime>? {
        val h = event.habit ?: return null
        return Assessed(
            event.start.minusMinutes(h.leadMinutes.toLong()),
            confidence = confidence(h.samples, h.spreadMinutes),
            basis = Provenance.PREDICTED,
            why = listOf("you set off ${h.leadMinutes} min before the start (±${h.spreadMinutes}) for ${h.scope}, over ${h.samples} classes"),
            samples = h.samples,
        )
    }

    /**
     * When he will probably get there, once he has set off: the departure he
     * made plus his usual trip time. Before he leaves, the plan's own
     * expected arrival stands; this is only for a trip under way.
     */
    fun arrival(event: ClassEvent, departedAt: Long?): Assessed<ZonedDateTime>? {
        if (departedAt == null) return null
        val at = Instant.ofEpochMilli(departedAt).atZone(event.start.zone).plusMinutes(event.travel.minutes.toLong())
        val spread = event.travel.spreadMinutes
        return Assessed(
            at,
            confidence = if (event.travel.learned) confidence(event.travel.samples, spread ?: 10) else 0.4,
            basis = Provenance.PREDICTED,
            why = listOfNotNull("set off ${Instant.ofEpochMilli(departedAt).atZone(event.start.zone).toLocalTime().withSecond(0).withNano(0)}", "trip ${event.travel.minutes} min (${event.travel.basis})", spread?.let { "±$it" }),
            at = departedAt,
            samples = event.travel.samples,
        )
    }

    /** The class outcomes for [code], by class id, as a record. Class ids only; one outcome per class. */
    fun record(classStates: List<EventRow>, code: String): CommitmentRecord {
        val byClass = classStates.filter { it.type == EventType.CLASS_STATE && it.refId?.startsWith("class:$code:") == true }.groupBy { it.refId!! }
        var attended = 0
        var missed = 0
        var skipped = 0
        var late = 0
        for ((_, rows) in byClass) {
            val outcomes = rows.mapNotNull { it.outcome }.toSet()
            when {
                // He said it never happened (a class Jarvis had at the wrong time): no evidence either way.
                "cancelled" in outcomes -> Unit
                "in_class" in outcomes || "completed" in outcomes -> {
                    attended++
                    if (rows.any { EventFields.string(it, "state") == ClassState.RUNNING_LATE.name }) late++
                }
                "missed" in outcomes -> missed++
                "skipped" in outcomes -> skipped++
            }
        }
        return CommitmentRecord(code, attended, missed, skipped, late)
    }

    /**
     * How likely he is to make [code], from how its own classes went — a
     * prediction with its record, never a verdict on him. Null under
     * [MIN_DEPARTURES] decided classes.
     */
    fun attendance(record: CommitmentRecord): Assessed<Double>? {
        if (record.decided < MIN_DEPARTURES) return null
        val p = ResponseModel.rate(record.attended, record.decided)
        return Assessed(
            p,
            confidence = record.decided / (record.decided + 4.0),
            basis = Provenance.PREDICTED,
            why =
                listOfNotNull(
                    "attended ${record.attended} of the last ${record.decided}",
                    record.late.takeIf { it > 0 }?.let { "late to $it of those" },
                ),
            samples = record.decided,
        )
    }

    /**
     * How the gym block tends to go (§5.5): of the planned sessions that were
     * decided, how many started; the usual delay after the planned start; the
     * usual length; and the planned hour that most often got started.
     * [states] are the block's own state events ("routine:gym:<date>").
     */
    fun routine(states: List<EventRow>, workouts: List<WorkoutRow>, zone: ZoneId): RoutineHabit? {
        data class Day(val date: String, val started: Boolean, val plannedStart: Long?)
        val days =
            states.filter { it.refId?.startsWith("routine:gym:") == true }
                .groupBy { it.refId!!.removePrefix("routine:gym:") }
                .mapNotNull { (date, rows) ->
                    val outcomes = rows.mapNotNull { it.outcome }.toSet()
                    val planned = rows.firstNotNullOfOrNull { EventFields.long(it, "start") }
                    when {
                        "in_progress" in outcomes -> Day(date, true, planned)
                        "missed" in outcomes -> Day(date, false, planned)
                        else -> null
                    }
                }
        if (days.isEmpty()) return null
        val sessions = workouts.associateBy { it.date }
        val delays =
            days.mapNotNull { d ->
                val started = sessions[d.date]?.startedAt ?: return@mapNotNull null
                val planned = d.plannedStart ?: return@mapNotNull null
                ((started - planned) / 60_000L).toInt().takeIf { it in -60..180 }
            }
        val durations = workouts.mapNotNull { w -> if (w.startedAt != null && w.endedAt != null) ((w.endedAt - w.startedAt) / 60_000L).toInt().takeIf { it in 5..240 } else null }
        val byHour =
            days.filter { it.plannedStart != null }.groupBy { Instant.ofEpochMilli(it.plannedStart!!).atZone(zone).hour }.filter { it.value.size >= MIN_DEPARTURES }
        val best = if (byHour.size >= 2) byHour.maxByOrNull { (_, r) -> ResponseModel.rate(r.count { it.started }, r.size) }?.key else null
        return RoutineHabit(
            started = days.count { it.started },
            missed = days.count { !it.started },
            startDelayMinutes = delays.takeIf { it.size >= MIN_DEPARTURES }?.let { TravelTimeEstimator.median(it) },
            durationMinutes = durations.takeIf { it.size >= MIN_DEPARTURES }?.let { TravelTimeEstimator.median(it) },
            bestHour = best,
            usualWindow = Recurring.usualWindow(workouts.mapNotNull { w -> w.startedAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } }),
        )
    }

    /** Over every class: the habit the LEARNED line quotes. */
    fun overall(departures: List<Departure>): DepartureHabit? {
        val recent = departures.takeLast(HABIT_LOOKBACK)
        if (recent.size < MIN_DEPARTURES) return null
        val leads = recent.map { it.leadMinutes }
        return DepartureHabit(TravelTimeEstimator.median(leads), mad(leads), recent.size, "your classes")
    }

    /** Lines for LEARNED — only what has samples behind it. */
    fun summary(departures: List<Departure>, records: List<CommitmentRecord>, gym: RoutineHabit?, revision: RoutineHabit? = null): List<String> {
        val lines = mutableListOf<String>()
        overall(departures)?.let {
            lines += "You set off about ${it.leadMinutes} min before a class (±${it.spreadMinutes}, ${it.samples} classes)"
        }
        for (r in records.filter { it.decided >= MIN_DEPARTURES }.sortedByDescending { it.decided }.take(4)) {
            lines += "${r.code}: attended ${r.attended} of ${r.decided}" + (if (r.late > 0) ", late to ${r.late}" else "")
        }
        return lines + gymLines(gym) + listOfNotNull(Recurring.line(revision))
    }

    private fun gymLines(gym: RoutineHabit?): List<String> {
        if (gym == null || gym.decided < MIN_DEPARTURES) return emptyList()
        return listOf(
            buildString {
                append("Gym: started ${gym.started} of ${gym.decided} planned sessions")
                gym.startDelayMinutes?.let { append(", usually ${if (it >= 0) "$it min after" else "${-it} min before"} the planned start") }
                gym.bestHour?.let { append(", best at ${"%02d:00".format(it)}") }
            },
        )
    }

    /** More samples and less scatter, more belief — and never certainty. */
    fun confidence(samples: Int, spreadMinutes: Int): Double {
        val base = samples / (samples + 4.0)
        val scatter = when {
            spreadMinutes <= 5 -> 1.0
            spreadMinutes <= 10 -> 0.85
            else -> 0.7
        }
        return (base * scatter).coerceAtMost(0.95)
    }

    /** Median absolute deviation, in whole minutes. */
    fun mad(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val m = TravelTimeEstimator.median(values)
        return TravelTimeEstimator.median(values.map { abs(it - m) })
    }
}
