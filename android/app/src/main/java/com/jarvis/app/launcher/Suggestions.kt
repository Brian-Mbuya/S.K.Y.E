package com.jarvis.app.launcher

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import com.jarvis.app.brain.EventType
import com.jarvis.app.data.local.JarvisDatabase
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * FOR NOW (2026-09-25): the apps he opens at this hour, on this kind of day, where
 * he is — Apple's Siri Suggestions and One UI's suggested apps, without a model.
 *
 * Every time an app came to the front in the last three weeks it votes for
 * itself. The vote counts for more the closer its time of day is to now (nothing
 * past [WINDOW_MINUTES]), when it was the same kind of day (weekday or weekend),
 * when he was in the same place, and the more recent it was (a week's half-life).
 * An app needs about two such opens to be suggested, so one stray afternoon is
 * not a habit. The same history always gives the same row, and each app carries
 * the reason it is there.
 */
object Suggestions {
    const val LOOKBACK_DAYS = 21L
    const val WINDOW_MINUTES = 90
    const val HALF_LIFE_DAYS = 7.0

    /** About two opens near this time lately; one is a coincidence. */
    const val MIN_SCORE = 1.2
    /** FOR NOW holds four (his brief, audit 2 N19: five crowded the row). */
    const val SIZE = 4

    /** In the front-of-screen stream: the screen went off, so what comes back after it is a new open. */
    const val SCREEN_OFF = ""

    /** A place on record this long ago still says where he is; older, it says nothing. */
    const val PLACE_FRESH_MS = 12 * 60 * 60_000L

    private const val DAY = 24 * 60 * 60_000L

    /** How much of the usage history is asked for at once. */
    private const val CHUNK_MS = 3 * DAY

    /** The row is worked out again at most this often; the hour does not move faster. */
    const val EVERY_MS = 10 * 60_000L

    /** One time an app came to the front. */
    data class Open(val packageName: String, val at: Long)

    data class Suggestion(val packageName: String, val score: Double, val opens: Int, val why: String)

    /**
     * The front-of-screen stream as opens: a new open whenever the app in front
     * changes — so moving between one app's own screens is one open, and coming
     * back to it from the home screen, another app or a dark screen is the next.
     */
    fun opens(front: List<Pair<String, Long>>): List<Open> {
        val out = mutableListOf<Open>()
        var last: String? = null
        for ((pkg, at) in front.sortedBy { it.second }) {
            if (pkg == SCREEN_OFF) {
                last = null
                continue
            }
            if (pkg != last) out += Open(pkg, at)
            last = pkg
        }
        return out
    }

    /**
     * The row for [now]: the best [size] apps by their weighted opens, apps in
     * [exclude] (the dock, hidden ones, Jarvis itself) left out. [places] are
     * (from, place) readings — where he was from then on — and [placeNow] where
     * he is; without either, place neither helps nor hurts.
     */
    fun rank(
        opens: List<Open>,
        now: ZonedDateTime,
        places: List<Pair<Long, String>> = emptyList(),
        placeNow: String? = null,
        exclude: Set<String> = emptySet(),
        size: Int = SIZE,
    ): List<Suggestion> {
        val nowMs = now.toInstant().toEpochMilli()
        val since = nowMs - LOOKBACK_DAYS * DAY
        val minuteNow = now.hour * 60 + now.minute
        val weekendNow = weekend(now.dayOfWeek)
        val log = places.sortedBy { it.first }
        val score = HashMap<String, Double>()
        val count = HashMap<String, Int>()
        val here = HashMap<String, Int>()
        for (o in opens) {
            if (o.at < since || o.at > nowMs || o.packageName in exclude || o.packageName == SCREEN_OFF) continue
            val then = Instant.ofEpochMilli(o.at).atZone(now.zone)
            val gap = abs(then.hour * 60 + then.minute - minuteNow).let { min(it, 24 * 60 - it) }
            if (gap > WINDOW_MINUTES) continue
            val nearness = 1.0 - gap.toDouble() / (WINDOW_MINUTES + 1)
            val sameDay = if (weekend(then.dayOfWeek) == weekendNow) 1.0 else 0.4
            val placeThen = placeAt(log, o.at)
            val samePlace =
                when {
                    placeNow == null || placeThen == null -> 1.0
                    placeThen == placeNow -> 1.5
                    else -> 0.5
                }
            val recency = 0.5.pow((nowMs - o.at) / DAY.toDouble() / HALF_LIFE_DAYS)
            score[o.packageName] = (score[o.packageName] ?: 0.0) + nearness * sameDay * samePlace * recency
            count[o.packageName] = (count[o.packageName] ?: 0) + 1
            if (placeNow != null && placeThen == placeNow) here[o.packageName] = (here[o.packageName] ?: 0) + 1
        }
        val clock = "%02d:%02d".format(now.hour, now.minute)
        return score.entries
            .filter { it.value >= MIN_SCORE }
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(size)
            .map { (pkg, s) ->
                val n = count[pkg] ?: 0
                val at = here[pkg] ?: 0
                val where = if (placeNow != null && at > 0) " · $at at ${placeNow.lowercase()}" else ""
                Suggestion(pkg, s, n, "opened $n× around $clock lately$where")
            }
    }

    /** Where he was at [at]: the last place on record before it, if it is recent enough to still say so. */
    fun placeAt(log: List<Pair<Long, String>>, at: Long): String? =
        log.lastOrNull { it.first <= at }?.takeIf { at - it.first <= PLACE_FRESH_MS }?.second

    private fun weekend(day: DayOfWeek) = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY

    /**
     * The row, read from the phone: usage access for what came to the front (the
     * permission Jarvis already holds for the screen signal) and the event log for
     * where he was. Without usage access there is no row — never a guess.
     */
    suspend fun load(context: Context, db: JarvisDatabase?, now: ZonedDateTime, exclude: Set<String>, size: Int = SIZE): List<Suggestion> =
        withContext(Dispatchers.IO) {
            val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return@withContext emptyList()
            val end = now.toInstant().toEpochMilli()
            val begin = end - LOOKBACK_DAYS * DAY
            // Read in a few days at a time: three weeks of a busy phone's events in one answer can be
            // more than Android will pass between processes, and then there would be nothing at all.
            val front = ArrayList<Pair<String, Long>>()
            val e = UsageEvents.Event()
            var from = begin
            while (from < end) {
                val to = minOf(end, from + CHUNK_MS)
                val events = runCatching { usage.queryEvents(from, to) }.getOrNull()
                while (events != null && events.hasNextEvent()) {
                    if (!events.getNextEvent(e)) break
                    @Suppress("DEPRECATION")
                    when (e.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND -> front += e.packageName to e.timeStamp
                        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> front += SCREEN_OFF to e.timeStamp
                    }
                }
                from = to
            }
            val places =
                runCatching { db?.eventDao()?.ofType(EventType.PLACE_CHANGED, begin - PLACE_FRESH_MS) }
                    .getOrNull()
                    .orEmpty()
                    .mapNotNull { row -> row.refId?.takeIf { it.isNotBlank() && it != "UNKNOWN" }?.let { row.at to it } }
            rank(opens(front), now, places, placeAt(places, end), exclude, size)
        }
}
