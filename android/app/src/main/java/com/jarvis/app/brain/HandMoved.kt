package com.jarvis.app.brain

import android.content.Context
import java.time.LocalDate

/**
 * Blocks he moved himself, by day (2026-12-01, Brian: "tried to move gym and it was set as a reminder"). Moving the gym
 * past his usual gym hour made the planner drop the block as "later than he ever goes", leaving only its ring as a plain
 * reminder. His own move is his word: the gym-hour rule never undoes it.
 */
object HandMoved {
    private const val PREFS = "jarvis_hand_moved"

    fun mark(context: Context, day: LocalDate, key: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keep = p.getStringSet("moved", emptySet()).orEmpty().filter { runCatching { !LocalDate.parse(it.substringBefore('|')).isBefore(day.minusDays(2)) }.getOrDefault(false) }
        p.edit().putStringSet("moved", (keep + "$day|$key").toSet()).apply()
    }

    fun gymToday(context: Context, day: LocalDate): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("moved", emptySet()).orEmpty()
            .any { it.startsWith("$day|") && it.substringAfter('|').let { k -> k == "gym" || k.startsWith("pick:gym") } }
}
