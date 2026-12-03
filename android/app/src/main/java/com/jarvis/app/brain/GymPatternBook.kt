package com.jarvis.app.brain

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalTime

/** The last [GymPattern] worked out, kept between ticks for Body and the planner. */
object GymPatternBook {
    private const val PREFS = "jarvis_gym_pattern"

    fun write(context: Context, p: GymPattern.Pattern) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("days", p.days.joinToString(",") { it.value.toString() })
            .putInt("usual", p.usual?.let { it.hour * 60 + it.minute } ?: -1)
            .putInt("visits", p.visits).putInt("weeks", p.weeks).apply()
    }

    fun read(context: Context): GymPattern.Pattern? =
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.contains("visits")) return null
            val days = p.getString("days", "").orEmpty().split(',').mapNotNull { it.toIntOrNull()?.let { d -> DayOfWeek.of(d) } }
            val usual = p.getInt("usual", -1).takeIf { it >= 0 }?.let { LocalTime.of(it / 60, it % 60) }
            GymPattern.Pattern(days, usual, p.getInt("visits", 0), p.getInt("weeks", 8))
        }.getOrNull()
}
