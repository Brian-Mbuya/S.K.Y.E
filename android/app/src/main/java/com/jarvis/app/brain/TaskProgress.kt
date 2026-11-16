package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Progress and wins on TASKS (2026-11-15, Brian: "in tasks section, just put something that shows progress … reward
 * system don't know how just do it").
 *
 * The design follows what the habit research keeps finding (Mobbin's study of 859 streak designs; the streak-anxiety
 * literature): a streak you can lose makes the app about the streak, and one missed day makes people quit — so there is
 * no streak to break here. Only wins count. A done task, a kept block, a finished workout each earn points; a skip or a
 * quiet day earns nothing and costs nothing, and yesterday is never brought up. The week is seven dots that only ever
 * light up. Points accumulate for good into a rank, so every single win moves a number that never goes down — the
 * "levels, not streaks" shape that survives a bad week.
 *
 * Pure over [EventRow]s, no model, nothing leaves the phone. The lifetime bank is the one bit of state: a prefs file
 * rolled forward once per day ([bank]), because events are pruned at 120 days.
 */
object TaskProgress {
    private const val PREFS = "jarvis_task_progress"

    /** What one win is worth. A deadline (coursework) outranks a task, a workout a chore. Nothing is ever negative. */
    internal const val TASK = 10
    internal const val COURSEWORK = 25
    internal const val BLOCK = 8
    internal const val CHORE = 6
    internal const val GYM = 15
    internal const val REMINDER = 4
    /** Everything on the day handled: one bonus, once. */
    internal const val DAY_CLEARED = 25

    /** The ranks, lowest first. Past the last name the level keeps counting but the name stays. */
    internal val RANKS = listOf("BOOT", "ONLINE", "STEADY", "SHARP", "LOCKED IN", "FLOW", "APEX")

    data class Win(val label: String, val count: Int, val points: Int)

    /** One day's wins in points, with what they were. */
    data class Day(val date: LocalDate, val points: Int, val wins: Int)

    data class Ui(
        /** Today: what is handled of what the day asks — the ring. */
        val done: Int,
        val open: Int,
        /** Today's points, the day-cleared bonus included. */
        val todayPoints: Int,
        val cleared: Boolean,
        /** The last seven days ending today, oldest first — the dots. */
        val week: List<Day>,
        /** Lifetime points, today's included. */
        val total: Int,
        val level: Int,
        val rank: String,
        /** Points still to the next level. */
        val toNext: Int,
        /** Today's wins by kind, largest first, for the opened strip. */
        val wins: List<Win>,
    ) {
        val fraction: Float get() = if (done + open == 0) 0f else done.toFloat() / (done + open)
    }

    /** The points [day]'s events earn, no bonus. Pure. */
    fun dayPoints(events: List<EventRow>, day: LocalDate, zone: ZoneId): Int = winsOf(events, day, zone).sumOf { it.points }

    /** [day]'s wins by kind, largest first. Pure. */
    fun winsOf(events: List<EventRow>, day: LocalDate, zone: ZoneId): List<Win> {
        val on = events.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == day }
        fun of(type: String) = on.filter { it.type == type }
        val coursework = of(EventType.TASK_COMPLETED).count { it.context?.contains("coursework") == true }
        val tasks = of(EventType.TASK_COMPLETED).size - coursework
        return listOf(
            Win("deadlines", coursework, coursework * COURSEWORK),
            Win("tasks", tasks, tasks * TASK),
            Win("plan kept", of(EventType.BLOCK_JUDGED).count { it.outcome == "seen" }, of(EventType.BLOCK_JUDGED).count { it.outcome == "seen" } * BLOCK),
            Win("chores", of(EventType.CHORE_DONE).size, of(EventType.CHORE_DONE).size * CHORE),
            Win("workout", of(EventType.GYM_COMPLETED).size, of(EventType.GYM_COMPLETED).size * GYM),
            Win("reminders", of(EventType.REMINDER_COMPLETED).size, of(EventType.REMINDER_COMPLETED).size * REMINDER),
        ).filter { it.count > 0 }.sortedByDescending { it.points }
    }

    /** The level [total] points reach: 1 at 0, each level [STEP] points wider than the last. */
    internal const val STEP = 50
    fun levelOf(total: Int): Int {
        var level = 1
        var need = STEP
        var left = total
        while (left >= need) {
            left -= need
            level += 1
            need += STEP
        }
        return level
    }

    /** Points from [total] to the next level. */
    fun toNext(total: Int): Int {
        var level = 1
        var need = STEP
        var left = total
        while (left >= need) {
            left -= need
            level += 1
            need += STEP
        }
        return need - left
    }

    fun rankOf(level: Int): String = RANKS[(level - 1).coerceIn(0, RANKS.lastIndex)]

    /**
     * The whole strip. [weekEvents] are the last seven days' events ([com.jarvis.app.data.local.EventDao.since]),
     * [openToday] what TODAY still lists undone (tasks without a time, coursework), [banked] the lifetime points
     * through yesterday ([bank]).
     */
    fun compute(weekEvents: List<EventRow>, today: LocalDate, zone: ZoneId, openToday: Int, banked: Int): Ui {
        val wins = winsOf(weekEvents, today, zone)
        val done = wins.sumOf { it.count }
        val cleared = openToday == 0 && done > 0
        val todayPoints = wins.sumOf { it.points } + if (cleared) DAY_CLEARED else 0
        val week = (6 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            val w = if (d == today) wins else winsOf(weekEvents, d, zone)
            Day(d, w.sumOf { it.points }, w.sumOf { it.count })
        }
        val total = banked + todayPoints
        val level = levelOf(total)
        return Ui(
            done = done, open = openToday, todayPoints = todayPoints, cleared = cleared, week = week,
            total = total, level = level, rank = rankOf(level), toNext = toNext(total), wins = wins,
        )
    }

    /**
     * Lifetime points through yesterday. Rolls forward once per day: on the first read of a new day, every day since
     * the last roll (from [events], which keep 120 days) is added to the bank, the day-cleared bonus included for a
     * day that was marked cleared. Today's points are never banked — they are live until midnight.
     */
    fun bank(context: Context, events: List<EventRow>, today: LocalDate, zone: ZoneId): Int {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var total = p.getInt("total", 0)
        val through = p.getString("through", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (through == null) {
            // First run: seed from what the events still hold, so the rank starts from his real history, not zero.
            total = events.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
                .filterKeys { it.isBefore(today) }
                .entries.sumOf { (d, rows) -> dayPoints(rows, d, zone) }
            p.edit().putInt("total", total).putString("through", today.minusDays(1).toString()).apply()
            return total
        }
        var day = through.plusDays(1)
        var added = 0
        while (day.isBefore(today)) {
            added += dayPoints(events, day, zone) + if (p.getBoolean("cleared:$day", false)) DAY_CLEARED else 0
            p.edit().remove("cleared:$day").apply()
            day = day.plusDays(1)
        }
        if (added != 0 || through != today.minusDays(1)) {
            total += added
            p.edit().putInt("total", total).putString("through", today.minusDays(1).toString()).apply()
        }
        return total
    }

    /** Today ended cleared: written down so the bonus survives into the bank after midnight. */
    fun markCleared(context: Context, today: LocalDate, cleared: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("cleared:$today", cleared).apply()
    }
}
