package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Recovery / adaptive planning (2026-09-22, Phase 8): when reality diverges from
 * the plan, do NOT shove everything forward blindly. Fixed classes are
 * immovable; a flexible block that has already slipped past is recomputed into
 * the next free window around them — and the move **explains itself**
 * ("Revision moved to 19:15 — its window passed and the afternoon is class").
 *
 * Pure Kotlin: the same day + the same clock always yields the same plan.
 */
object AdaptivePlan {
    // Revision, chores and the gym reschedule within the day (repair notes M2, 2026-10-07: "make gym
    // replannable"); a gym day missed altogether still carries forward through Routine.gymCycle.
    private val FLEXIBLE = setOf("revision", "gym")

    // A taken offer ("pick:") is not flexible: it was a moment, and chasing it round the day sent him to the
    // library at 21:57 (2026-10-09). It ends when its time is over ([DayOptimizer.live]).
    private fun isFlexible(key: String) = key in FLEXIBLE || key.startsWith("chore:") || key.startsWith("habit:")

    data class Move(val key: String, val toStart: LocalTime, val reason: String)

    /**
     * Something observed to be taking his time right now, past its plan: a class
     * still in its room after its end, a gym session under way. [end] is how long
     * it is assumed to go on (a little past now); [why] is said in the move.
     */
    data class Occupied(
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        val why: String,
        /**
         * The kinds of block it pushes; null for every flexible block (2026-10-07). At the market
         * the revision waits but the shopping does not: a place pushes only what it forbids.
         */
        val only: Set<Doing>? = null,
    ) {
        fun pushes(key: String): Boolean = only == null || PlaceCapabilities.doingOf(key)?.let { it in only } == true
    }

    /**
     * Recompute the remaining day. [classes] are the fixed windows; [now] is the
     * clock; [doneKeys] are the blocks already handled; nothing is pushed past
     * [dayEnd]. Returns the items with moved blocks re-timed and noted, plus the
     * list of moves. A block only moves if its whole window is behind [now] and
     * it was not done — otherwise it stays exactly where it was.
     */
    fun replan(
        items: List<RoutineItem>,
        classes: List<Pair<ZonedDateTime, ZonedDateTime>>,
        now: ZonedDateTime,
        doneKeys: Set<String>,
        dayEnd: LocalTime,
        /** What reality is visibly running over right now (receding horizon, §23). */
        occupied: List<Occupied> = emptyList(),
        /** The latest the gym may start (his usual time + 90 min, never after 20:00): later, it is off today instead. */
        gymLatest: LocalTime = LocalTime.of(20, 0),
    ): Pair<List<RoutineItem>, List<Move>> {
        // Done before its time (three hours in the library this afternoon: the 18:00 revision is
        // done): it leaves the rest of the day, and its slot is free again (repair notes R, 2026-10-08).
        val items =
            items.filterNot { it.key in doneKeys && isFlexible(it.key) && it.start.isAfter(now) }
                // A gym already put later than he ever goes is off today, not kept there.
                .filterNot { (it.key == "gym" || it.key.startsWith("pick:gym")) && it.start.toLocalTime().isAfter(gymLatest) && it.start.isAfter(now) }
        val moves = mutableListOf<Move>()
        // Busy = classes + what is overrunning now + every block that keeps its slot (fixed,
        // point events, future/current blocks, and flexible blocks that are done or not yet past).
        val live = occupied.filter { !it.start.isAfter(now) && it.end.isAfter(now) }
        // Only what takes all his time is busy for everything; a place that forbids one kind
        // (no revision at church) pushes that kind and leaves the rest of the clock alone.
        val busy = (classes + live.filter { it.only == null }.map { it.start to it.end }).toMutableList()
        val slipped = mutableListOf<RoutineItem>()
        val kept = mutableListOf<RoutineItem>()
        val overrunBy = mutableMapOf<String, Occupied>()
        val clashed = mutableSetOf<String>()
        for (item in items) {
            val end = item.end
            val pastAndUndone = end != null && end.isBefore(now) && item.key !in doneKeys && isFlexible(item.key)
            // Receding horizon: a flexible block that something observed is running over *now*
            // moves at once, not only after its whole window has gone by.
            val displaced =
                if (pastAndUndone || end == null || item.key in doneKeys || !isFlexible(item.key)) null
                else live.firstOrNull { o -> o.pushes(item.key) && item.start.isBefore(o.end) && end.isAfter(o.start) }
            if (displaced != null) overrunBy[item.key] = displaced
            // A class is never shared with a block (2026-11-03, Brian: "gym goes on when am in class"): a flexible block
            // on top of a known class or a busy calendar event moves off it now, not only once its window has passed.
            val onClass =
                // A taken offer keeps its time except over a class: then it moves too, and the worker carries the new time
                // to the pick and its reminder ([TakenMoves.move]), so it is one time everywhere.
                // A gym he placed himself today stays where he put it (2026-12-02: "gym at 5" vanished under a class).
                if (pastAndUndone || displaced != null || end == null || item.key in doneKeys || !(isFlexible(item.key) || item.key.startsWith("pick:")) ||
                    ((item.key == "gym" || item.key.startsWith("pick:gym")) && gymLatest == java.time.LocalTime.MAX)) null
                else classes.firstOrNull { (cs, ce) -> item.start.isBefore(ce) && end.isAfter(cs) }
            if (onClass != null) {
                overrunBy[item.key] = Occupied(onClass.first, onClass.second, "class at ${clock(onClass.first)}")
                clashed += item.key
            }
            if (pastAndUndone || displaced != null || onClass != null) {
                slipped += item
            } else {
                kept += item
                // A point in the day (supper at 19:00) still takes time: a moved
                // revision block landed on top of supper (2026-09-23).
                busy += item.start to (end ?: item.start.plusMinutes(pointMinutes(item.key)))
            }
        }
        if (slipped.isEmpty()) return items to emptyList()

        val out = kept.toMutableList()
        // Earliest-slipped first, so the most overdue thing gets the first free slot.
        for (item in slipped.sortedBy { it.start }) {
            val full = java.time.Duration.between(item.start, item.end)
            var duration = full
            // Not before what pushed it is over: still at church, revision waits for him to leave.
            val earliest = (listOfNotNull(now, item.start, overrunBy[item.key]?.end) + live.filter { it.only != null && it.pushes(item.key) }.map { it.end }).max()
            var candidate = nextFree(busy, earliest, duration, dayEnd, now.zone, now)
            if (candidate == null) {
                // The whole block no longer fits: a shorter one beats none, down to
                // [MIN_FLEX_MINUTES] (2026-09-23 — after supper and before wind-down).
                largestGap(busy, earliest, dayEnd, now)?.takeIf { it.second.toMinutes() >= MIN_FLEX_MINUTES }?.let { (start, gap) ->
                    candidate = start
                    duration = gap
                }
            }
            // The gym is not pushed to an hour he never goes (2026-11-25: COSC 464 took 16:00–19:00, the fellowship
            // 19:00–21:00, and his 17:00 gym landed at 21:00 — "in 2 months when have i gone to the gym at 9pm").
            val gymLike = item.key == "gym" || item.key.startsWith("pick:gym")
            val slot = candidate?.takeUnless { gymLike && it.toLocalTime().isAfter(gymLatest) }
            if (slot == null && gymLike && candidate != null) {
                moves += Move(item.key, item.start.toLocalTime(), "off today — a class took its time, and later is past your usual gym time")
                continue
            }
            if (slot == null) {
                // Nowhere left today — keep it where it was, honestly noted. Never over a class: then it leaves the day
                // (its alarm with it), and the move says so.
                if (item.key in clashed) moves += Move(item.key, item.start.toLocalTime(), "off today — a class then, and no free slot left")
                else out += item.copy(note = "no free slot left today")
                continue
            }
            val classAfter = classes.any { (cs, _) -> cs.isAfter(item.end) && cs.isBefore(slot) }
            val overrun = overrunBy[item.key]
            val reason = buildString {
                // Short (2026-10-08, "wordy"): where it came from, and why only when something pushed it.
                if (overrun != null) append("moved from ${clock(item.start)} — ${overrun.why}")
                else append("moved from ${clock(item.start)}")
                if (classAfter && overrun == null) append(", the afternoon is class")
                if (duration < full) append("; ${duration.toMinutes()} min is what is left")
            }
            out += item.copy(start = slot, end = slot.plus(duration), note = reason)
            busy += slot to slot.plus(duration)
            moves += Move(item.key, slot.toLocalTime(), reason)
        }
        return out.sortedBy { it.start } to moves
    }

    /** The earliest gap of at least [duration] at or after [from], before [dayEnd], avoiding [busy]. */
    private fun nextFree(
        busy: List<Pair<ZonedDateTime, ZonedDateTime>>,
        from: ZonedDateTime,
        duration: java.time.Duration,
        dayEnd: LocalTime,
        zone: java.time.ZoneId,
        now: ZonedDateTime,
    ): ZonedDateTime? {
        val limit = now.toLocalDate().atTime(dayEnd).atZone(zone)
        if (!from.plus(duration).isBefore(limit) && from.plus(duration) != limit) {
            // from + duration must fit before dayEnd
            if (from.plus(duration).isAfter(limit)) return null
        }
        val blocks = busy.sortedBy { it.first }
        var cursor = from
        for ((cs, ce) in blocks) {
            if (!ce.isAfter(cursor)) continue // block already behind the cursor
            if (cs >= cursor.plus(duration)) break // a gap [cursor, cs) fits
            if (ce.isAfter(cursor)) cursor = ce // push past this block
        }
        return if (!cursor.plus(duration).isAfter(limit)) cursor else null
    }

    private fun clock(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)

    /** The shortest a moved block may become and still be worth sitting down for. */
    const val MIN_FLEX_MINUTES = 45L

    /** The longest free stretch at or after [from] and before [dayEnd], as (start, length). */
    private fun largestGap(busy: List<Pair<ZonedDateTime, ZonedDateTime>>, from: ZonedDateTime, dayEnd: LocalTime, now: ZonedDateTime): Pair<ZonedDateTime, java.time.Duration>? {
        val limit = now.toLocalDate().atTime(dayEnd).atZone(now.zone)
        if (!from.isBefore(limit)) return null
        var cursor = from
        var best: Pair<ZonedDateTime, java.time.Duration>? = null
        for ((cs, ce) in busy.sortedBy { it.first } + listOf(limit to limit)) {
            if (!ce.isAfter(cursor) && cs != limit) continue
            val gapEnd = minOf(cs, limit)
            if (gapEnd.isAfter(cursor)) {
                val gap = java.time.Duration.between(cursor, gapEnd)
                if (best == null || gap > best.second) best = cursor to gap
            }
            if (ce.isAfter(cursor)) cursor = ce
            if (!cursor.isBefore(limit)) break
        }
        return best
    }

    /** How long a point in the plan holds the clock: a meal the better part of an hour, anything else a quarter. */
    private fun pointMinutes(key: String): Long =
        when (key) {
            "breakfast", "lunch", "supper" -> 45L
            "wind_down" -> 30L
            else -> 15L
        }
}
