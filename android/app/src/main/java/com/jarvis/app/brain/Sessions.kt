package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.SleepNight
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** What a stretch of his day was. */
enum class SessionKind { SLEEP, TRAVEL, CLASS, GYM, STUDY }

/** One step inside a session: arrived, started, an exercise, finished, left. */
data class Phase(val name: String, val at: Long, val detail: String? = null)

/**
 * A stretch of his day with a beginning and an end (§10) — sleep, a trip, a
 * class, a gym session, a study stretch — built from what was observed, not
 * from isolated events. Every session carries where its evidence came from
 * and how sure it is: the watch's night is observed; a night read off the
 * screen log is only inferred.
 */
data class Session(
    val kind: SessionKind,
    val start: Long,
    /** Null while it is still going. */
    val end: Long?,
    val confidence: Double,
    val basis: Provenance,
    val why: List<String>,
    /** Where it happened; for a trip, where it went. */
    val place: String? = null,
    /** A trip's origin. */
    val from: String? = null,
    /** The class id, or the gym session's date. */
    val ref: String? = null,
    val phases: List<Phase> = emptyList(),
) {
    val minutes: Int?
        get() = end?.let { ((it - start) / 60_000L).toInt() }

    /** The token the next-activity model reads: a trip is named by where it went. */
    val token: String
        get() = if (kind == SessionKind.TRAVEL && place != null) "TRAVEL→${place.uppercase()}" else kind.name
}

/** Everything session detection reads — all of it already on the phone. */
data class SessionInputs(
    val nowMs: Long,
    val zone: ZoneId,
    /** CLASS_STATE, INTERVENTION_STATE, GYM_*, ARRIVED_PLACE, LEFT_PLACE, PLACE_CHANGED rows. */
    val events: List<EventRow>,
    val travel: List<TravelRow>,
    val workouts: List<WorkoutRow>,
    /** The watch's nights, through Health Connect. */
    val nights: List<SleepNight> = emptyList(),
    /** Screen readings: (at, screen on). */
    val screen: List<Pair<Long, Boolean>> = emptyList(),
    /** Minutes in study apps in the half hour before each screen reading: (at, minutes). */
    val study: List<Pair<Long, Int>> = emptyList(),
    val slots: List<CachedSlot> = emptyList(),
)

/**
 * Session detection (2026-09-24, §10). Pure: the same log gives the same
 * sessions. Sources, strongest first:
 *
 *  - SLEEP — the watch's night (observed); else the longest stretch with no
 *    screen use across the night, at least three hours (inferred, lower).
 *  - TRAVEL — the trips the place log recorded (last reading at one place,
 *    first at the next); inferred, because readings are fifteen minutes apart.
 *  - CLASS — a class the class log says he was in: its own states as phases.
 *  - GYM — the session he ticked through (observed), with arrived / started /
 *    each exercise / finished / left as phases; or a block the sensors
 *    confirmed under way without a tick (inferred).
 *  - STUDY — half-hours mostly in study apps (observed on the phone), or a
 *    long stay at the library (inferred).
 */
object Sessions {
    /** A night shorter than this is a nap, not the night. */
    const val MIN_NIGHT_MINUTES = 180

    /** Minutes of a half hour in study apps that make it studying. */
    const val STUDY_MINUTES = 15

    /** A library stay this long reads as study. */
    const val LIBRARY_STUDY_MINUTES = 30

    /** Two library stays this close are one: the place flickers (library Wi-Fi, campus Wi-Fi, a fix). */
    const val LIBRARY_GAP_MINUTES = 20L

    /**
     * A gym session nobody finished with a tap is over once nothing has been heard from it for
     * this long (2026-09-29: three sessions from different days sat "under way" at midnight, and
     * the open one kept pushing the evening's blocks). It ends a quarter-hour after its last sign.
     */
    const val GYM_IDLE_CLOSE_MS = 90 * 60_000L

    /** However busy, a session older than this is not "still going". */
    const val GYM_OPEN_MAX_MS = 3 * 60 * 60_000L

    /** An open gym session's end: its own, or a quarter-hour after its last sign once it has gone quiet. */
    fun gymEnd(endedAt: Long?, lastSignAt: Long, startedAt: Long, nowMs: Long): Long? =
        endedAt ?: if (nowMs - lastSignAt > GYM_IDLE_CLOSE_MS || nowMs - startedAt > GYM_OPEN_MAX_MS) minOf(lastSignAt + 15 * 60_000L, nowMs) else null

    fun detect(i: SessionInputs): List<Session> = (sleep(i) + travel(i) + classes(i) + gym(i) + study(i)).sortedBy { it.start }

    // --- sleep ----------------------------------------------------------------------

    fun sleep(i: SessionInputs): List<Session> {
        val watched =
            i.nights.map { n ->
                val wake = n.date.atTime(n.wake).atZone(i.zone)
                val bed = (if (n.bed > n.wake) n.date.minusDays(1) else n.date).atTime(n.bed).atZone(i.zone)
                Session(
                    SessionKind.SLEEP, bed.toInstant().toEpochMilli(), wake.toInstant().toEpochMilli(), 0.85, Provenance.OBSERVED,
                    listOf("the watch recorded ${n.minutes / 60} h ${n.minutes % 60} min"),
                    phases = listOf(Phase("asleep", bed.toInstant().toEpochMilli()), Phase("awake", wake.toInstant().toEpochMilli())),
                )
            }
        val covered = watched.map { it.start to (it.end ?: it.start) }
        // Without the watch: the longest dark stretch of the night, from the screen log.
        val readings = i.screen.sortedBy { it.first }
        val inferred = mutableListOf<Session>()
        var lastOn: Long? = null
        for ((at, on) in readings) {
            if (!on) continue
            val prev = lastOn
            lastOn = at
            if (prev == null) continue
            val gapMin = (at - prev) / 60_000L
            if (gapMin < MIN_NIGHT_MINUTES) continue
            // A night: the dark stretch must take in 03:00 local.
            val startLocal = Instant.ofEpochMilli(prev).atZone(i.zone)
            val threeAm = startLocal.toLocalDate().let { d -> if (startLocal.toLocalTime() < LocalTime.of(3, 0)) d else d.plusDays(1) }.atTime(3, 0).atZone(i.zone).toInstant().toEpochMilli()
            if (threeAm !in prev..at) continue
            // Any overlap with a watched night: the watch saw that night, the screen only guesses.
            if (covered.any { (s, e) -> prev < e && at > s }) continue
            inferred +=
                Session(
                    SessionKind.SLEEP, prev, at, 0.5, Provenance.INFERRED,
                    listOf("no phone use from ${clock(prev, i.zone)} to ${clock(at, i.zone)}"),
                    phases = listOf(Phase("asleep", prev), Phase("awake", at)),
                )
        }
        return watched + inferred
    }

    // --- trips ----------------------------------------------------------------------

    fun travel(i: SessionInputs): List<Session> =
        i.travel.map { t ->
            val end = t.departedAt + t.minutes * 60_000L
            Session(
                SessionKind.TRAVEL, t.departedAt, end, 0.6, Provenance.INFERRED,
                listOf("left ${t.fromPlace.lowercase()} ${clock(t.departedAt, i.zone)}, at ${t.toPlace.lowercase()} by ${clock(end, i.zone)}"),
                place = t.toPlace, from = t.fromPlace,
                phases = listOf(Phase("departed", t.departedAt, t.fromPlace), Phase("arrived", end, t.toPlace)),
            )
        }

    // --- classes ----------------------------------------------------------------------

    fun classes(i: SessionInputs): List<Session> =
        i.events.filter { it.type == EventType.CLASS_STATE && it.refId?.startsWith("class:") == true }
            .groupBy { it.refId!! }
            .mapNotNull { (id, rows) ->
                val sorted = rows.sortedBy { it.at }
                val attended = sorted.any { it.outcome == "in_class" || it.outcome == "completed" }
                if (!attended) return@mapNotNull null
                val first = sorted.first()
                val start = Forecasts.startOf(first, i.slots, i.zone)?.toInstant()?.toEpochMilli() ?: sorted.first { it.outcome == "in_class" || it.outcome == "completed" }.at
                val end = endOf(id, i) ?: sorted.lastOrNull { EventFields.string(it, "state") == ClassState.DONE.name }?.at
                val onCampus = sorted.any { EventFields.string(it, "state") == ClassState.IN_CLASS.name && PlaceAreas.onCampus(EventFields.string(it, "place")) }
                Session(
                    SessionKind.CLASS, start, end?.takeIf { it <= i.nowMs }, if (onCampus) 0.85 else 0.6,
                    if (onCampus) Provenance.OBSERVED else Provenance.INFERRED,
                    listOf(if (onCampus) "on campus when it ran" else "the class log has it attended"),
                    place = EventFields.string(sorted.last { EventFields.string(it, "state") == ClassState.IN_CLASS.name || it.outcome != null }, "place"),
                    ref = id,
                    phases = sorted.mapNotNull { r -> EventFields.string(r, "state")?.let { Phase(it.lowercase(), r.at) } }.distinctBy { it.name },
                )
            }

    private fun endOf(classId: String, i: SessionInputs): Long? {
        val parts = classId.split(':')
        if (parts.size < 3) return null
        val date = runCatching { java.time.LocalDate.parse(parts[2]) }.getOrNull() ?: return null
        val slot = i.slots.firstOrNull { it.courseCode == parts[1] && it.weekday == date.dayOfWeek.value - 1 } ?: return null
        val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: return null
        val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: i.zone
        return date.atTime(end).atZone(zone).toInstant().toEpochMilli()
    }

    // --- the gym ----------------------------------------------------------------------

    fun gym(i: SessionInputs): List<Session> {
        val out = mutableListOf<Session>()
        val arrivals = i.events.filter { it.type == EventType.ARRIVED_PLACE && it.refId?.contains("GYM", ignoreCase = true) == true }
        val lefts = i.events.filter { it.type == EventType.LEFT_PLACE && it.refId?.contains("GYM", ignoreCase = true) == true }
        for (w in i.workouts) {
            val started = w.startedAt ?: continue
            val ticks = i.events.filter { it.type == EventType.GYM_EXERCISE && it.refId == w.date }.sortedBy { it.at }
            val ended = gymEnd(w.endedAt, maxOf(started, ticks.lastOrNull()?.at ?: started), started, i.nowMs)
            val phases = mutableListOf<Phase>()
            arrivals.lastOrNull { it.at in (started - 60 * 60_000L)..started }?.let { phases += Phase("arrived", it.at) }
            phases += Phase("started", started, w.name)
            var previous: Long? = null
            for (t in ticks) {
                // A gap of more than three minutes between ticks is rest between sets.
                previous?.let { p -> if (t.at - p > 3 * 60_000L) phases += Phase("rest", p, "${(t.at - p) / 60_000L} min") }
                phases += Phase(if (t.outcome == "skipped") "skipped" else "exercise", t.at, EventFields.string(t, "exercise"))
                previous = t.at
            }
            ended?.let { phases += if (w.endedAt != null) Phase("finished", it) else Phase("went quiet", it, "never finished with a tap") }
            lefts.firstOrNull { it.at >= (ended ?: started) && it.at - (ended ?: started) <= 60 * 60_000L }?.let { phases += Phase("left", it.at) }
            out +=
                Session(
                    SessionKind.GYM, started, ended, 0.9, Provenance.OBSERVED,
                    listOf("${w.completed.split(',').count { it.isNotBlank() }} of ${w.exerciseCount} exercises ticked"),
                    place = if (phases.any { it.name == "arrived" }) "GYM" else null,
                    ref = w.date,
                    phases = phases,
                )
        }
        // Under way by the sensors (the place, the pulse, the steps) with no tick: inferred.
        val ticked = i.workouts.filter { it.startedAt != null }.map { it.date }.toSet()
        i.events.filter { it.refId?.startsWith("routine:gym:") == true && it.outcome == "in_progress" }
            .groupBy { it.refId!!.removePrefix("routine:gym:") }
            .filterKeys { it !in ticked }
            .forEach { (date, rows) ->
                val at = rows.minOf { it.at }
                val end = gymEnd(null, rows.maxOf { it.at }, at, i.nowMs)
                out += Session(SessionKind.GYM, at, end, 0.55, Provenance.INFERRED, listOf("the sensors had the gym block under way"), ref = date, phases = listOf(Phase("started", at)))
            }
        return out
    }

    // --- study --------------------------------------------------------------------------

    fun study(i: SessionInputs): List<Session> {
        val out = mutableListOf<Session>()
        // Half-hours mostly in study apps, merged when they touch.
        var runStart: Long? = null
        var runEnd: Long? = null
        var runMinutes = 0
        fun close() {
            val s = runStart
            val e = runEnd
            if (s != null && e != null) {
                out += Session(SessionKind.STUDY, s, e, 0.6, Provenance.OBSERVED, listOf("$runMinutes min in study apps"))
            }
            runStart = null
            runEnd = null
            runMinutes = 0
        }
        for ((at, minutes) in i.study.sortedBy { it.first }) {
            if (minutes < STUDY_MINUTES) {
                close()
                continue
            }
            val windowStart = at - 30 * 60_000L
            if (runEnd == null || windowStart > runEnd!!) {
                close()
                runStart = windowStart
            }
            runEnd = at
            runMinutes += minutes
        }
        close()
        // A long stay at the library (2026-09-28: a Friday's two hours were cut in pieces each time
        // the place flickered library → campus → library, and a piece under half an hour was dropped).
        // Stays split by a short gap are one stay; a study-app run inside or beside one joins it.
        val changes = i.events.filter { it.type == EventType.PLACE_CHANGED }.sortedBy { it.at }
        val stays = mutableListOf<Pair<Long, Long?>>()
        // Which study place each stay was (2026-10-13: Hillside was logged "at the library").
        val wheres = mutableListOf<String>()
        changes.forEachIndexed { idx, e ->
            if (!StudyPlaces.isStudy(e.refId)) return@forEachIndexed
            val leftAt = changes.getOrNull(idx + 1)?.at
            val last = stays.lastOrNull()
            if (last != null && last.second != null && e.at - last.second!! <= LIBRARY_GAP_MINUTES * 60_000L) stays[stays.lastIndex] = last.first to leftAt
            else { stays += e.at to leftAt; wheres += e.refId!!.uppercase() }
        }
        for ((n, stay) in stays.withIndex()) {
            val (start, leftAt) = stay
            val where = wheres.getOrElse(n) { "LIBRARY" }
            val until = leftAt ?: i.nowMs
            val minutes = (until - start) / 60_000L
            if (minutes < LIBRARY_STUDY_MINUTES) continue
            val apps = out.filter { it.kind == SessionKind.STUDY && it.place == null && it.start < until + LIBRARY_GAP_MINUTES * 60_000L && (it.end ?: i.nowMs) > start - LIBRARY_GAP_MINUTES * 60_000L }
            out.removeAll(apps)
            val from = (apps.map { it.start } + start).minOrNull()!!
            val to = if (leftAt == null && apps.none { it.end == null }) leftAt else (apps.mapNotNull { it.end } + until).maxOrNull()
            val total = ((to ?: i.nowMs) - from) / 60_000L
            val why = listOf("at ${StudyPlaces.said(where)} ${minutes / 60} h ${minutes % 60} min") + apps.flatMap { it.why }
            out += Session(SessionKind.STUDY, from, to, if (apps.isEmpty()) 0.45 else 0.65, if (apps.isEmpty()) Provenance.INFERRED else Provenance.OBSERVED, why + (if (total > minutes) listOf("${total / 60} h ${total % 60} min in all") else emptyList()), place = where)
        }
        return out.sortedBy { it.start }
    }

    private fun clock(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().withSecond(0).withNano(0).toString()
}

/** What he will probably do next, with when and for how long where the log can say. */
data class ActivityForecast(
    val token: String,
    val confidence: Double,
    val samples: Int,
    val why: List<String>,
    /** Minutes after the current session ends that it usually begins. */
    val startsAfterMinutes: Int?,
    /** How long it usually lasts. */
    val durationMinutes: Int?,
)

/**
 * Next activity (§5.2): the same statistics as next place, over the sequence
 * of his sessions — "class, then the trip home, then the gym" — conditioned
 * on the kind of day and part of it, with the usual gap before it and its
 * usual length. Never a fact; judged when the next session starts.
 */
object NextActivity {
    fun transitions(sessions: List<Session>): List<Predictor.Transition> {
        val sorted = sessions.sortedBy { it.start }
        return sorted.zipWithNext().filter { (a, b) -> b.start - (a.end ?: a.start) in 0..(12 * 60 * 60_000L) }.map { (a, b) -> Predictor.Transition(a.token, b.token, b.start) }
    }

    fun predict(sessions: List<Session>, now: java.time.ZonedDateTime): ActivityForecast? {
        val sorted = sessions.sortedBy { it.start }
        val last = sorted.lastOrNull { it.start <= now.toInstant().toEpochMilli() } ?: return null
        val guess = Predictor.nextPlace(transitions(sorted), last.token, now, minSamples = 3) ?: return null
        // The usual gap and length, from the times this pair happened.
        val pairs = sorted.zipWithNext().filter { (a, b) -> a.token == last.token && b.token == guess.place }
        val gaps = pairs.mapNotNull { (a, b) -> a.end?.let { ((b.start - it) / 60_000L).toInt() }?.takeIf { it >= 0 } }
        val lengths = sorted.filter { it.token == guess.place }.mapNotNull { it.minutes }
        return ActivityForecast(
            token = guess.place,
            confidence = guess.confidence,
            samples = guess.samples,
            why = guess.why.map { it.replace("went to", "was followed by").replace("from ", "after ") },
            startsAfterMinutes = gaps.takeIf { it.size >= 2 }?.let { TravelTimeEstimator.median(it) },
            durationMinutes = lengths.takeIf { it.size >= 2 }?.let { TravelTimeEstimator.median(it) },
        )
    }
}
