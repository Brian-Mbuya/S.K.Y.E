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
    fun transitionsFromEvents(events: List<com.jarvis.app.data.local.EventRow>): List<Transition> =
        events
            .filter { it.type == EventType.PLACE_CHANGED && it.refId != null }
            .sortedBy { it.at }
            .mapNotNull { e ->
                val from = EventFields.string(e, "from")
                val to = e.refId!!
                if (from == null || from.equals(to, ignoreCase = true) || from == "UNKNOWN" || to == "UNKNOWN") null else Transition(from, to, e.at)
            }

    /** How many distinct moves we have from [from] — the "do we know this state" gate. */
    fun samplesFrom(transitions: List<Transition>, from: String): Int = transitions.count { it.from == from }

    /**
     * The most likely next place from [from] at this time of day, or null when
     * the evidence is too thin to be worth saying. Prefers same-daypart history,
     * falls back to all-day; needs [minSamples] moves and a clear favourite.
     */
    fun nextPlace(
        transitions: List<Transition>,
        from: String,
        now: ZonedDateTime,
        minSamples: Int = 4,
        minShare: Double = 0.4,
    ): PlacePrediction? {
        if (from.isBlank()) return null
        val bucket = daypart(now.toLocalTime())
        val sameBucket = transitions.filter { it.from == from && daypart(java.time.Instant.ofEpochMilli(it.at).atZone(now.zone).toLocalTime()) == bucket }
        val pool = if (sameBucket.size >= minSamples) sameBucket else transitions.filter { it.from == from }
        if (pool.size < minSamples) return null

        val counts = pool.groupingBy { it.to }.eachCount()
        val (place, count) = counts.maxByOrNull { it.value } ?: return null
        val share = count.toDouble() / pool.size
        if (share < minShare) return null

        val scope = if (pool === sameBucket || sameBucket.size >= minSamples) "on ${bucket.name.lowercase()}s" else "overall"
        return PlacePrediction(
            place = place,
            confidence = share,
            samples = pool.size,
            why = listOf("$count of ${pool.size} times from ${from.lowercase()} $scope went to ${place.lowercase()}"),
        )
    }

    /** The verdict once reality is known — used to record CONFIRMED vs WRONG. */
    fun wasCorrect(predicted: String, actual: String): Boolean = predicted.equals(actual, ignoreCase = true)

    /** Accuracy over recorded verdicts: (correct, total). */
    fun accuracy(verdicts: List<Boolean>): Pair<Int, Int> = verdicts.count { it } to verdicts.size
}
