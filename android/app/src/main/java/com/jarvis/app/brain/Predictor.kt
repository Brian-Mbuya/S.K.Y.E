package com.jarvis.app.brain

import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Prediction before the GPU (2026-09-22, Phase 5/6): deterministic, from what
 * was actually observed. It learns where Brian tends to go next from his own
 * place-transition history — no invented routine — and every guess is a
 * [PlacePrediction] with confidence, evidence and a sample count, never a fact.
 *
 * Its verdicts are recorded as events (PREDICTION_CREATED → CONFIRMED/WRONG),
 * so accuracy is measurable and a prediction never mutates a historical fact.
 * Pure Kotlin.
 */
object Predictor {
    /** One observed move between two distinct places. */
    data class Transition(val from: String, val to: String, val at: Long)

    data class PlacePrediction(
        val place: String,
        val confidence: Double,
        val samples: Int,
        val why: List<String>,
        /** "on weekday afternoons" when the guess rests on this part of the day; null when on all his moves. */
        val when_: String? = null,
        /** The chance he leaves within the hour, from how long his stays here last ([PlaceForecast]); null when unknown. */
        val leaveWithinHour: Double? = null,
    )

    enum class Daypart { MORNING, AFTERNOON, EVENING, NIGHT }

    fun daypart(t: LocalTime): Daypart =
        when (t.hour) {
            in 5..11 -> Daypart.MORNING
            in 12..16 -> Daypart.AFTERNOON
            in 17..21 -> Daypart.EVENING
            else -> Daypart.NIGHT
        }

    /** Consecutive distinct places from a place log (oldest→newest) become transitions. */
    fun transitions(log: List<Pair<Long, String>>): List<Transition> {
        val sorted = log.sortedBy { it.first }
        val out = mutableListOf<Transition>()
        var prev: Pair<Long, String>? = null
        for (entry in sorted) {
            val p = prev
            if (p != null && p.second != entry.second) out += Transition(p.second, entry.second, entry.first)
            prev = entry
        }
        return out
    }

    /**
     * The same transitions, from the event store: every [EventType.PLACE_CHANGED]
     * names the place he came from. Events are kept 120 days where place readings
     * are kept 14 — the reading-based history silently capped "30 days of
     * evidence" at two weeks (2026-09-24).
     */
    fun transitionsFromEvents(events: List<com.jarvis.app.data.local.EventRow>): List<Transition> {
        val changes = events.filter { it.type == EventType.PLACE_CHANGED && it.refId != null }.sortedBy { it.at }
        // A stay shorter than [PlaceDwell.DWELL_MS] was a place passed on the way (2026-10-09: library, "kings", the
        // gym, campus, home in 18 minutes). Already on record from before the dwell rule: read past, so the moves
        // are library → campus → home, not three "visits" — the history is clean today, not in 60 days.
        val kept = changes.filterIndexed { i, e -> changes.getOrNull(i + 1)?.let { it.at - e.at >= PlaceDwell.DWELL_MS } ?: true }
        var previous: String? = kept.firstOrNull()?.let { EventFields.string(it, "from") }
        return kept.mapNotNull { e ->
            val from = previous
            val to = e.refId!!
            previous = to
            if (from == null || from.equals(to, ignoreCase = true) || from == "UNKNOWN" || to == "UNKNOWN") null else Transition(from, to, e.at)
        }
    }

    /** Recent moves count more: a move three weeks old weighs half a move today. */
    const val HALF_LIFE_DAYS = 21.0

    /** The timetable's vote for where a class is, as pseudo-moves — a tie-breaker, never a prediction alone. */
    const val PRIOR_WEIGHT = 1.5

    private fun weekend(d: java.time.DayOfWeek) = d == java.time.DayOfWeek.SATURDAY || d == java.time.DayOfWeek.SUNDAY

    /**
     * The most likely next place from [from], or null when the evidence is too
     * thin to be worth saying (§5.1). Deterministic statistics only:
     *
     *  - the most specific history with [minSamples] moves wins — same kind of
     *    day (weekday / weekend) and part of the day, then the part of the day,
     *    then every move from here;
     *  - recent moves weigh more ([HALF_LIFE_DAYS]);
     *  - with [previous] (where he was before [from]) an order-2 table
     *    (previous → from → next) is used when it is at least as sure;
     *  - [expected] — where the timetable says he is due (a class soon) — adds
     *    [PRIOR_WEIGHT] pseudo-moves to that place, but only once the real moves
     *    alone clear the sample floor, and it is named in the evidence.
     *
     * A favourite needs [minShare] of the (weighted) moves.
     */
    fun nextPlace(
        transitions: List<Transition>,
        from: String,
        now: ZonedDateTime,
        minSamples: Int = 4,
        minShare: Double = 0.4,
        previous: String? = null,
        expected: Pair<String, String>? = null,
    ): PlacePrediction? {
        if (from.isBlank()) return null
        val nowMs = now.toInstant().toEpochMilli()
        val bucket = daypart(now.toLocalTime())
        val weekendNow = weekend(now.dayOfWeek)
        fun local(t: Transition) = java.time.Instant.ofEpochMilli(t.at).atZone(now.zone)
        val here = transitions.filter { it.from == from }
        val sameDaypart = here.filter { daypart(local(it).toLocalTime()) == bucket }
        val sameDay = sameDaypart.filter { weekend(local(it).dayOfWeek) == weekendNow }
        val dayWord = if (weekendNow) "weekend" else "weekday"
        val (pool, scope) =
            listOf(
                sameDay to "on $dayWord ${bucket.name.lowercase()}s",
                sameDaypart to "on ${bucket.name.lowercase()}s",
                here to "overall",
            ).firstOrNull { it.first.size >= minSamples } ?: return null

        fun weight(t: Transition): Double = Math.pow(0.5, ((nowMs - t.at).coerceAtLeast(0L) / 86_400_000.0) / HALF_LIFE_DAYS)

        fun best(rows: List<Transition>, withPrior: Boolean): Triple<String, Double, Int>? {
            val weights = rows.groupBy { it.to }.mapValues { (_, r) -> r.sumOf { weight(it) } }.toMutableMap()
            if (withPrior && expected != null) weights[expected.first] = (weights[expected.first] ?: 0.0) + PRIOR_WEIGHT
            val total = weights.values.sum().takeIf { it > 0 } ?: return null
            val (place, w) = weights.maxByOrNull { it.value } ?: return null
            return Triple(place, w / total, rows.count { it.to == place })
        }

        // Order 2: where he came from before [from] sharpens where he goes next.
        val second =
            previous?.let { prev ->
                val chains = mutableListOf<Transition>()
                val sorted = transitions.sortedBy { it.at }
                for (i in 1 until sorted.size) {
                    val a = sorted[i - 1]
                    val b = sorted[i]
                    if (a.to == b.from && b.from == from && a.from == prev && b.at - a.at <= 12 * 60 * 60_000L) chains += b
                }
                chains.takeIf { it.size >= minSamples }
            }
        val first = best(pool, withPrior = true) ?: return null
        val order2 = second?.let { best(it, withPrior = true) }
        val (place, share, count) = if (order2 != null && order2.second >= first.second) order2 else first
        if (share < minShare) return null
        val usedPool = if (order2 != null && order2.second >= first.second) second else pool
        val why = mutableListOf<String>()
        why +=
            if (usedPool === second) "$count of ${usedPool.size} times from ${from.lowercase()} after ${previous?.lowercase()} went to ${place.lowercase()}"
            else "$count of ${usedPool.size} times from ${from.lowercase()} $scope went to ${place.lowercase()}"
        if (expected != null && expected.first == place) why += expected.second
        // Only a pool cut to this part of the day says anything about *now* (2026-10-09: "you usually go about
        // now" rested on every move he ever made from home, and he has never gone to the library at noon).
        val timed = usedPool === pool && scope != "overall"
        return PlacePrediction(place = place, confidence = share, samples = usedPool.size, why = why, when_ = scope.takeIf { timed })
    }

    /** The verdict once reality is known — used to record CONFIRMED vs WRONG. */
    fun wasCorrect(predicted: String, actual: String): Boolean = predicted.equals(actual, ignoreCase = true)

    /** Accuracy over recorded verdicts: (correct, total). */
    fun accuracy(verdicts: List<Boolean>): Pair<Int, Int> = verdicts.count { it } to verdicts.size
}
