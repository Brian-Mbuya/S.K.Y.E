package com.jarvis.app.brain

import android.content.Context
import java.time.LocalTime

/**
 * The hour he really trains, as the learning last found it (repair notes G, 2026-10-08). The forecast
 * is worked out after the plan in each build; the next build's planner reads it from here, so a free
 * day's gym sits at ~17:00 when that is when he goes, not at the routine's 06:00.
 */
object GymLearned {
    private const val PREFS = "jarvis_learned"
    private const val KEY = "gym_hour"

    fun read(context: Context): LocalTime? =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, -1).takeIf { it in 5..21 }?.let { LocalTime.of(it, 0) } }.getOrNull()

    fun write(context: Context, hour: Int) {
        if (hour !in 5..21) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt(KEY, -1) != hour) p.edit().putInt(KEY, hour).apply()
    }
}
