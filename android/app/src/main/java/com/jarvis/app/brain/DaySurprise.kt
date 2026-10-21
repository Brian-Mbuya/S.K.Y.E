package com.jarvis.app.brain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.ln

/**
 * How unusual today is, so far (2026-10-20, the trial; research experiment 14). Information theory's surprise: for
 * each hour, how unlikely his place was given the hour before and the time of day, learned from his other days. The
 * hours so far add up to today's surprise, set against his other days over the same hours. It flags being somewhere
 * at an hour he never is (round 3 found today's 16:00 on campus that way) and, as on 30 September, readings that are
 * probably wrong (seven evening hours "at the gym"). It cannot see a normal day done late. Pure.
 */
object DaySurprise {
    data class Hour(val hour: Int, val place: String, val surprise: Double, val seenThenBefore: Int)

    data class Score(val shareOfDaysCalmer: Double, val days: Int, val hours: List<Hour>) {
        /** The hour that stood out most. */
        val top: Hour? get() = hours.maxByOrNull { it.surprise }
    }

    /** His place at the start of each hour of [day] (up to [untilHour]), from his moves; null before any move. */
    fun grid(moves: List<Predictor.Transition>, day: LocalDate, zone: ZoneId, untilHour: Int = 23): List<String?> {
        val sorted = moves.sortedBy { it.at }
        return (0..untilHour).map { h ->
            val at = day.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
            sorted.lastOrNull { it.at <= at }?.to ?: sorted.firstOrNull()?.takeIf { it.at > at }?.from
        }
    }

    private fun probs(days: List<List<String?>>, places: Set<String>): (Int, String?, String) -> Double {
        val byHour = HashMap<Triple<Int, String?, String>, Int>()
        val byPrev = HashMap<Pair<String?, String>, Int>()
        val all = HashMap<String, Int>()
        val hourTotals = HashMap<Pair<Int, String?>, Int>()
        val prevTotals = HashMap<String?, Int>()
        var n = 0
        for (d in days) for (h in 1 until d.size) {
            val x = d[h] ?: continue
            val prev = d[h - 1]
            byHour.merge(Triple(h, prev, x), 1, Int::plus)
            hourTotals.merge(h to prev, 1, Int::plus)
            byPrev.merge(prev to x, 1, Int::plus)
            prevTotals.merge(prev, 1, Int::plus)
            all.merge(x, 1, Int::plus)
            n++
        }
        val k = places.size.coerceAtLeast(1)
        return { h, prev, x ->
            val pAll = ((all[x] ?: 0) + 0.5) / (n + 0.5 * k)
            val pPrev = ((byPrev[prev to x] ?: 0) + 2.0 * pAll) / ((prevTotals[prev] ?: 0) + 2.0)
            ((byHour[Triple(h, prev, x)] ?: 0) + 2.0 * pPrev) / ((hourTotals[h to prev] ?: 0) + 2.0)
        }
    }

    private fun total(day: List<String?>, upto: Int, p: (Int, String?, String) -> Double): Double =
        (1..upto.coerceAtMost(day.size - 1)).sumOf { h -> day[h]?.let { -ln(p(h, day[h - 1], it)) } ?: 0.0 }

    @Volatile private var memo: Pair<String, Score?>? = null

    /** Today so far against his last [lookback] days (each scored without itself). Null with under 7 days of moves. */
    fun today(moves: List<Predictor.Transition>, now: ZonedDateTime, lookback: Int = 28): Score? {
        // Once an hour is enough: the context is built many times an hour.
        val key = "${now.toLocalDate()}:${now.hour}:${moves.size}:${moves.maxOfOrNull { it.at }}"
        memo?.takeIf { it.first == key }?.let { return it.second }
        return compute(moves, now, lookback).also { memo = key to it }
    }

    private fun compute(moves: List<Predictor.Transition>, now: ZonedDateTime, lookback: Int): Score? {
        val today = now.toLocalDate()
        val first = moves.minOfOrNull { it.at }?.let { Instant.ofEpochMilli(it).atZone(now.zone).toLocalDate() } ?: return null
        val past = (1..lookback).map { today.minusDays(it.toLong()) }.filter { it.isAfter(first) }
        if (past.size < 7 || now.hour < 2) return null
        val grids = past.map { grid(moves, it, now.zone) }
        val todayGrid = grid(moves, today, now.zone, now.hour)
        val places = (grids.flatten() + todayGrid).filterNotNull().toSet()
        val p = probs(grids, places)
        val mine = total(todayGrid, now.hour, p)
        // Each past day judged by the others, over the same hours.
        val others = grids.indices.map { i -> total(grids[i], now.hour, probs(grids.filterIndexed { j, _ -> j != i }, places)) }
        val hours = (1..now.hour).mapNotNull { h ->
            val x = todayGrid.getOrNull(h) ?: return@mapNotNull null
            Hour(h, x, -ln(p(h, todayGrid[h - 1], x)), grids.count { it[h] == x })
        }
        return Score(others.count { it < mine }.toDouble() / others.size, others.size, hours)
    }

    /** One line when today stands out (calmer than [threshold] of his days): the hour and why. Null otherwise. */
    fun line(s: Score?, threshold: Double = 0.85): String? {
        val score = s ?: return null
        if (score.shareOfDaysCalmer < threshold) return null
        val top = score.top ?: return null
        val place = top.place.lowercase().replace('_', ' ')
        val seen = when (top.seenThenBefore) {
            0 -> "a first at that hour in ${score.days} days"
            1 -> "once before at that hour in ${score.days} days"
            else -> "${top.seenThenBefore} of ${score.days} days at that hour"
        }
        return "Unusual day so far: $place at %02d:00, $seen".format(top.hour)
    }
}
