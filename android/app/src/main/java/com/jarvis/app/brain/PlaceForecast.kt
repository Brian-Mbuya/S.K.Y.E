package com.jarvis.app.brain

import java.time.Instant
import java.time.ZonedDateTime
import kotlin.math.ln
import kotlin.math.pow

/**
 * "Where next", calibrated and duration-aware (2026-10-20, the one-week trial of round 3's winners; research in
 * research/quantum_spike/RECORD.md, experiments 12 and 13). Two changes from [Predictor]:
 *
 *  - **Honest percentages (a Bayesian hierarchy).** [Predictor] picked the most specific pool with enough moves and
 *    called its share the confidence: 3 of 4 moves said 75%. Here every level backs off to the one above it — this kind
 *    of day and part of the day, then the part of the day, then every move from here, then all his places — with the
 *    strength of each step learned from his own past (empirical Bayes: the setting that would have predicted his last
 *    moves best). On his month this cut the calibration gap from 14 points to 2.
 *  - **Durations (semi-Markov).** How long he has been here says whether he is about to leave: the share of his stays
 *    here, at this part of the day, that ended within the next hour once they had lasted as long as this one has.
 *
 * Pure: the caller hands in the moves ([Predictor.transitionsFromEvents]) and when he arrived.
 */
object PlaceForecast {
    private val GRID = listOf(0.5, 2.0, 8.0)
    private const val LOOKBACK = 40

    private fun weekend(t: ZonedDateTime) = t.dayOfWeek.value >= 6

    private fun weight(at: Long, nowMs: Long) = 0.5.pow(((nowMs - at).coerceAtLeast(0L) / 86_400_000.0) / Predictor.HALF_LIFE_DAYS)

    /** P(next place) from [from] at [now], given the moves before [nowMs]; [b] and [c] are the back-off strengths. */
    fun distribution(moves: List<Predictor.Transition>, from: String, now: ZonedDateTime, b: Double, c: Double, nowMs: Long = now.toInstant().toEpochMilli()): Map<String, Double> {
        val places = moves.flatMap { listOf(it.from, it.to) }.toSet() - from
        if (places.isEmpty()) return emptyMap()
        fun local(t: Predictor.Transition) = Instant.ofEpochMilli(t.at).atZone(now.zone)
        val part = Predictor.daypart(now.toLocalTime())
        val we = weekend(now)
        val here = moves.filter { it.from == from && it.at < nowMs }
        val dp = here.filter { Predictor.daypart(local(it).toLocalTime()) == part }
        val day = dp.filter { weekend(local(it)) == we }
        val everyone = moves.filter { it.at < nowMs }
        fun counts(rows: List<Predictor.Transition>) = rows.groupBy { it.to }.mapValues { (_, r) -> r.sumOf { weight(it.at, nowMs) } }
        // The floor: where he goes from anywhere (a place he never left from here still has a chance).
        val all = counts(everyone.filter { it.to != from })
        val allN = all.values.sum()
        val base = places.associateWith { ((all[it] ?: 0.0) + 0.5) / (allN + 0.5 * places.size) }
        fun level(rows: List<Predictor.Transition>, prior: Map<String, Double>, strength: Double): Map<String, Double> {
            val k = counts(rows)
            val n = k.values.sum()
            return places.associateWith { ((k[it] ?: 0.0) + strength * prior.getValue(it)) / (n + strength) }
        }
        val pHere = level(here, base, 1.0)
        val pDp = level(dp, pHere, b)
        return level(day, pDp, c)
    }

    /** The back-off strengths that would have predicted his last [LOOKBACK] moves best (empirical Bayes). */
    @Volatile private var learned: Pair<String, Pair<Double, Double>>? = null

    fun learn(moves: List<Predictor.Transition>, zone: java.time.ZoneId): Pair<Double, Double> {
        // Learned again only when a move has been added.
        val key = "${moves.size}:${moves.maxOfOrNull { it.at }}"
        learned?.takeIf { it.first == key }?.let { return it.second }
        return fit(moves, zone).also { learned = key to it }
    }

    private fun fit(moves: List<Predictor.Transition>, zone: java.time.ZoneId): Pair<Double, Double> {
        val recent = moves.sortedBy { it.at }.takeLast(LOOKBACK)
        if (recent.size < 8) return 2.0 to 2.0
        var best = 2.0 to 2.0
        var bestScore = Double.NEGATIVE_INFINITY
        for (b in GRID) for (c in GRID) {
            val score = recent.sumOf { m ->
                val p = distribution(moves, m.from, Instant.ofEpochMilli(m.at).atZone(zone), b, c, nowMs = m.at)[m.to] ?: 1e-6
                ln(p.coerceAtLeast(1e-6))
            }
            if (score > bestScore) {
                bestScore = score
                best = b to c
            }
        }
        return best
    }

    /**
     * Of his stays at [place] in this part of the day that lasted at least [dwellMin] minutes, the share that ended in
     * the next hour; null under three such stays. Stays are read from the moves: arriving, then leaving.
     */
    fun leaveWithinHour(moves: List<Predictor.Transition>, place: String, now: ZonedDateTime, dwellMin: Long): Double? {
        val sorted = moves.sortedBy { it.at }
        val part = Predictor.daypart(now.toLocalTime())
        val all = sorted.zipWithNext().filter { (a, b) -> a.to == place && b.from == place && b.at > a.at }
        fun minutes(rows: List<Pair<Predictor.Transition, Predictor.Transition>>) = rows.map { (a, b) -> (b.at - a.at) / 60_000L }
        // Stays begun in this part of the day; every stay here when those are too few.
        val inPart = minutes(all.filter { (a, _) -> Predictor.daypart(Instant.ofEpochMilli(a.at).atZone(now.zone).toLocalTime()) == part })
        val longEnough = inPart.filter { it >= dwellMin }.takeIf { it.size >= 3 } ?: minutes(all).filter { it >= dwellMin }
        if (longEnough.size < 3) return null
        return longEnough.count { it <= dwellMin + 60 }.toDouble() / longEnough.size
    }

    /**
     * The next place from [from], with an honest percentage, or null when nothing reaches [minShare] or he has made
     * fewer than [minSamples] moves from here. [expected] is the timetable's vote (a class soon), added as pseudo-moves
     * as in [Predictor]; [arrivedAt] gives the "about to leave" chance.
     */
    fun nextPlace(
        moves: List<Predictor.Transition>,
        from: String,
        now: ZonedDateTime,
        arrivedAt: Long? = null,
        expected: Pair<String, String>? = null,
        minSamples: Int = 4,
        minShare: Double = 0.4,
        strengths: Pair<Double, Double> = learn(moves, now.zone),
    ): Predictor.PlacePrediction? {
        val nowMs = now.toInstant().toEpochMilli()
        val here = moves.filter { it.from == from && it.at < nowMs }
        if (here.size < minSamples) return null
        var dist = distribution(moves, from, now, strengths.first, strengths.second, nowMs)
        if (expected != null && expected.first in dist) {
            val total = here.size + Predictor.PRIOR_WEIGHT
            dist = dist.mapValues { (p, v) -> (v * here.size + if (p == expected.first) Predictor.PRIOR_WEIGHT else 0.0) / total }
        }
        val (place, share) = dist.maxByOrNull { it.value } ?: return null
        if (share < minShare) return null
        val part = Predictor.daypart(now.toLocalTime())
        val inPart = here.count { Predictor.daypart(Instant.ofEpochMilli(it.at).atZone(now.zone).toLocalTime()) == part }
        val dayWord = if (weekend(now)) "weekend" else "weekday"
        val leave = arrivedAt?.let { leaveWithinHour(moves, from, now, (nowMs - it) / 60_000L) }
        val why = mutableListOf("${(share * 100).toInt()}% from his ${here.size} moves from ${from.lowercase()}, $inPart of them in the ${part.name.lowercase()}")
        if (expected != null && expected.first == place) why += expected.second
        leave?.let { why += "${(it * 100).toInt()}% of stays this long here ended within the hour" }
        return Predictor.PlacePrediction(
            place = place,
            confidence = share,
            samples = here.size,
            why = why,
            when_ = if (inPart >= 2) "on $dayWord ${part.name.lowercase()}s" else null,
            leaveWithinHour = leave,
        )
    }
}
