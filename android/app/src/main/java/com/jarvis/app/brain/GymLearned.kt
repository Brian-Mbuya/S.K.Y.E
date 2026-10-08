package com.jarvis.app.brain

import android.content.Context
import java.time.LocalTime

/**
 * When he really trains, as the learning last found it (repair notes G, 2026-10-08): the start of
 * his usual window (17:30) when the starts cluster, else the hour that most often got started. The
 * forecast is worked out after the plan in each build; the next build's planner reads it from here,
 * so a free day's gym sits at ~17:30 when that is when he goes, not at the routine's 06:00.
 */
object GymLearned {
    private const val PREFS = "jarvis_learned"
    private const val KEY = "gym_minute"
    private const val OLD_KEY = "gym_hour"
    private val SENSIBLE = LocalTime.of(5, 0)..LocalTime.of(21, 59)

    fun read(context: Context): LocalTime? =
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val minute = p.getInt(KEY, -1).takeIf { it in 0 until 24 * 60 }?.let { LocalTime.of(it / 60, it % 60) }
            (minute ?: p.getInt(OLD_KEY, -1).takeIf { it in 0..23 }?.let { LocalTime.of(it, 0) })?.takeIf { it in SENSIBLE }
        }.getOrNull()

    fun write(context: Context, at: LocalTime) {
        if (at !in SENSIBLE) return
        val minute = at.hour * 60 + at.minute
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getInt(KEY, -1) != minute) p.edit().putInt(KEY, minute).apply()
    }
}
