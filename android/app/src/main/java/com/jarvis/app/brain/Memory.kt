package com.jarvis.app.brain

import kotlin.math.pow

/** What kind of thing Jarvis holds in mind (§21). */
enum class MemoryKind {
    /** True because it was stated or recorded: the timetable, a named place. */
    FACT,

    /** What he said he wants: a budget, a wake time, "stop this". */
    PREFERENCE,

    /** What the log keeps showing: when he leaves, where he goes next, what lands. */
    PATTERN,

    /** A stretch of a day that happened. */
    EPISODE,

    /** A forecast standing now. */
    PREDICTION,

    /** How the forecasts and interventions actually went. */
    OUTCOME,
}

/**
 * One thing Jarvis believes, and how strongly (§21). A belief is *derived* —
 * recomputed from windowed evidence every time it is asked for, never stored
 * as a verdict — so weak evidence cannot harden into a permanent "fact", and
 * a habit he dropped fades as its last observation ages ([decayed]).
 */
data class Belief(
    val kind: MemoryKind,
    /** "You set off about 17 min before COSC 464." */
    val statement: String,
    /** Confidence as observed, before ageing. */
    val confidence: Double,
    val samples: Int?,
    /** When the evidence was last seen. */
    val lastObserved: Long?,
    /** Where it comes from: "class log", "his words", "the watch". */
    val source: String,
) {
    /** Confidence after ageing: a pattern halves every [Memory.PATTERN_HALF_LIFE_DAYS] unseen. */
    fun decayed(nowMs: Long): Double {
        val last = lastObserved ?: return confidence
        val days = ((nowMs - last).coerceAtLeast(0L)) / 86_400_000.0
        val halfLife =
            when (kind) {
                MemoryKind.PATTERN -> Memory.PATTERN_HALF_LIFE_DAYS
                MemoryKind.OUTCOME -> Memory.OUTCOME_HALF_LIFE_DAYS
                MemoryKind.EPISODE -> Memory.EPISODE_HALF_LIFE_DAYS
                // Stated things and standing forecasts do not age by the clock.
                MemoryKind.FACT, MemoryKind.PREFERENCE, MemoryKind.PREDICTION -> return confidence
            }
        return confidence * 0.5.pow(days / halfLife)
    }
}

/**
 * What Jarvis holds in mind, in the categories §21 asks for — gathered from
 * the learners that already exist (the forecasts, the travel log, the
 * response model, the ledger, the sessions), not a second store. A pattern
 * is listed only with enough samples behind it and only while its aged
 * confidence clears [MIN_CONFIDENCE]; the model boundary reads this list and
 * never re-derives it.
 *
 * Pure: the same evidence, at the same moment, gives the same memory.
 */
object Memory {
    const val PATTERN_HALF_LIFE_DAYS = 21.0
    const val OUTCOME_HALF_LIFE_DAYS = 30.0
    const val EPISODE_HALF_LIFE_DAYS = 2.0

    /** Below this, after ageing, a belief is not worth saying. */
    const val MIN_CONFIDENCE = 0.25

    /** The most beliefs the boundary carries. */
    const val MAX_BELIEFS = 30

    fun beliefs(
        ctx: JarvisContext,
        departures: List<Departure> = emptyList(),
        episodes: List<Episode> = emptyList(),
        associations: List<Association> = emptyList(),
    ): List<Belief> {
        val nowMs = ctx.now.toInstant().toEpochMilli()
        val out = mutableListOf<Belief>()

        // --- facts: what is recorded ------------------------------------------------------
        ctx.slots.distinctBy { it.courseCode }.forEach { s ->
            out += Belief(MemoryKind.FACT, "${s.courseCode} is on the timetable", 1.0, null, null, "timetable")
        }
        // --- preferences: what he said ----------------------------------------------------
        if (ctx.routine.enabled) {
            ctx.routine.wakeTarget?.let { out += Belief(MemoryKind.PREFERENCE, "He wants to be up at $it", 1.0, null, null, "his words") }
            ctx.routine.bedtimeLatest?.let { out += Belief(MemoryKind.PREFERENCE, "He wants to be in bed by $it", 1.0, null, null, "his words") }
            if (ctx.routine.gymDays.isNotEmpty()) out += Belief(MemoryKind.PREFERENCE, "Gym on ${ctx.routine.gymDays.sorted().joinToString(", ") { it.name.take(3).lowercase() }}", 1.0, null, null, "his words")
        }
        out += Belief(MemoryKind.PREFERENCE, "Budget KSh ${ctx.budgets.dailyKes.toInt()} a day, KSh ${ctx.budgets.weeklyKes.toInt()} a week", 1.0, null, null, "settings")

        // --- patterns: what the log keeps showing -----------------------------------------
        departures.groupBy { it.code }.forEach { (code, rows) ->
            Forecasts.habit(rows, code, rows.last().start)?.takeIf { it.scope == code }?.let { h ->
                out +=
                    Belief(
                        MemoryKind.PATTERN, "He sets off about ${h.leadMinutes} min before $code (±${h.spreadMinutes})",
                        Forecasts.confidence(h.samples, h.spreadMinutes), h.samples, rows.maxOf { it.leftAt }, "class log",
                    )
            }
        }
        ctx.travelHistory.groupBy { it.fromPlace to it.toPlace }.filter { it.value.size >= TravelTimeEstimator.MIN_SAMPLES_FOR_PAIR + 1 }.forEach { (pair, rows) ->
            val minutes = rows.map { it.minutes }
            out +=
                Belief(
                    MemoryKind.PATTERN, "${pair.first.lowercase()} → ${pair.second.lowercase()} takes about ${TravelTimeEstimator.median(minutes)} min",
                    Forecasts.confidence(rows.size, Forecasts.mad(minutes)), rows.size, rows.maxOf { it.departedAt }, "place log",
                )
        }
        ctx.gymHabit?.takeIf { it.decided >= Forecasts.MIN_DEPARTURES }?.let { g ->
            out +=
                Belief(
                    MemoryKind.PATTERN, "He starts ${g.started} of ${g.decided} planned gym sessions" + (g.bestHour?.let { ", most often the ${"%02d:00".format(it)} ones" } ?: ""),
                    g.decided / (g.decided + 4.0), g.decided, null, "gym log",
                )
        }
        ctx.revisionHabit?.takeIf { it.decided >= Recurring.MIN_JUDGED }?.let { r ->
            out +=
                Belief(
                    MemoryKind.PATTERN, "Revision is seen on ${r.started} of ${r.decided} planned days" + (r.usualWindow?.let { (a, b) -> ", most often $a–$b" } ?: ""),
                    r.decided / (r.decided + 4.0), r.decided, null, "study seen by the phone",
                )
        }
        // What lands: the response model's kinds with enough history, and their best hour.
        episodes.filter { it.landed != null }.groupBy { it.kind }.filter { it.value.size >= ResponseModel.MIN_SAMPLES }.forEach { (kind, rows) ->
            val landed = rows.count { it.landed == true }
            val best = ResponseModel.bestHour(rows)
            out +=
                Belief(
                    MemoryKind.PATTERN,
                    "${kind.lowercase().replace('_', ' ')} alerts land ${landed} of ${rows.size} times" + (best?.let { ", best around ${"%02d:00".format(it.first)}" } ?: ""),
                    rows.size / (rows.size + 10.0), rows.size, rows.maxOf { it.at }, "response log",
                )
        }

        // Relationships between his days: associations, said as such — never causes.
        associations.forEach { a ->
            out += Belief(MemoryKind.PATTERN, a.statement, kotlin.math.abs(a.rho) * a.days / (a.days + 10.0), a.days, null, "association, not a cause")
        }

        // --- predictions standing now -----------------------------------------------------
        ctx.nextPlace?.let { out += Belief(MemoryKind.PREDICTION, "Next place: ${it.place.lowercase()}", it.confidence, it.samples, null, it.why.firstOrNull() ?: "place log") }
        ctx.nextActivity?.let { out += Belief(MemoryKind.PREDICTION, "Next: ${it.token.lowercase()}", it.confidence, it.samples, null, it.why.firstOrNull() ?: "sessions") }
        ctx.departureForecast?.let { out += Belief(MemoryKind.PREDICTION, "He will set off for ${ctx.nextClass?.code} around ${it.value.toLocalTime().withSecond(0).withNano(0)}", it.confidence, it.samples, null, "class log") }

        // --- outcomes: how the forecasts have fared ---------------------------------------
        ctx.predictionAccuracy.filter { it.total >= 3 }.forEach { a ->
            out += Belief(MemoryKind.OUTCOME, "Predicted ${a.kind}: right ${a.right} of ${a.total}" + (a.meanErrorMinutes?.let { ", off by about $it min" } ?: ""), a.total / (a.total + 5.0), a.total, null, "prediction ledger")
        }

        // --- episodes: today's stretches ----------------------------------------------------
        ctx.sessions.forEach { s ->
            out += Belief(MemoryKind.EPISODE, "${s.kind.name.lowercase()}${s.minutes?.let { " for $it min" } ?: " under way"}", s.confidence, null, s.end ?: nowMs, s.basis.name.lowercase())
        }

        return out.filter { it.decayed(nowMs) >= MIN_CONFIDENCE }
            .sortedWith(compareBy<Belief> { it.kind.ordinal }.thenByDescending { it.decayed(nowMs) })
            .take(MAX_BELIEFS)
    }
}
