package com.jarvis.app.brain

import android.content.Context

/**
 * The one-week trial of round 3's winners (2026-10-20, Brian: "implement everything, we'll take them for a one week
 * test run"): calibrated, duration-aware "where next" ([PlaceForecast]), the unusual-day score ([DaySurprise]) and
 * nudges that learn from his answers ([NudgeLearning]). On by default; Settings can turn it off, which puts the old
 * ways back. The Dell scores the old and new side by side each day (app/learning/trial.py).
 */
object Trial {
    private const val PREFS = "trial"

    fun on(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)

    fun set(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
}
