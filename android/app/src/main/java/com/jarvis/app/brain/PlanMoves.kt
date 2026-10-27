package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.sensors.RoutineItem
import java.time.LocalDate
import java.time.LocalTime

/**
 * A block of today's plan he moved by hand (2026-10-09, Brian: "when you say move, the upcoming tasks
 * are shown where you can edit them and even click them and set the time you want"). The plan is worked
 * out afresh every tick, so the move is kept here, by day and block, and laid over the plan each time:
 * the block keeps its length and starts where he put it. Only today and tomorrow are kept.
 */
object PlanMoves {
    private const val PREFS = "jarvis_plan_moves"

    fun move(context: Context, day: LocalDate, key: String, start: LocalTime) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        p.all.keys.filter { k -> runCatching { LocalDate.parse(k.substringBefore('|')) }.getOrNull()?.isBefore(day.minusDays(1)) == true }.forEach { e.remove(it) }
        e.putString("$day|$key", start.toString()).apply()
    }

    /** Drop the overlay for [key] on [day]: the block's own record now holds its time. */
    fun forget(context: Context, day: LocalDate, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("$day|$key").apply()
    }

    fun moves(context: Context, day: LocalDate): Map<String, LocalTime> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.entries
            .filter { it.key.startsWith("$day|") }
            .mapNotNull { (k, v) -> runCatching { k.substringAfter('|') to LocalTime.parse(v as String) }.getOrNull() }
            .toMap()

    fun apply(context: Context, items: List<RoutineItem>, day: LocalDate): List<RoutineItem> = apply(items, moves(context, day))

    /** Pure: each moved block at its new start, the same length, saying it was moved. */
    fun apply(items: List<RoutineItem>, moves: Map<String, LocalTime>): List<RoutineItem> {
        if (moves.isEmpty()) return items
        return items.map { item ->
            val to = moves[item.key] ?: return@map item
            val start = item.start.with(to)
            val end = item.end?.let { start.plus(java.time.Duration.between(item.start, it)) }
            item.copy(start = start, end = end, note = listOfNotNull("moved by you", item.note?.takeIf { !it.startsWith("moved") }).joinToString(" · "))
        }.sortedBy { it.start }
    }
}
