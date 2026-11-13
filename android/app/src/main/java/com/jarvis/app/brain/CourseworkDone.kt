package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.CachedAssessment
import java.util.Locale

/**
 * The CATs and assignments he has ticked off that have no task behind them (2026-11-13, Brian: "sunday cosc 434 cat
 * isn't accepting to be marked as complete"). A dated assessment showed as a card with a tick box, but the tick set
 * the status of a task that did not exist, so the card came straight back. Done is now kept by the work itself (the
 * unit and what it is called), so every filing of the same work is done together, on TASKS, on TODAY and in the day.
 */
object CourseworkDone {
    private const val PREFS = "jarvis_coursework_done"
    private const val KEY = "done"
    private const val KEEP = 80

    /** The same work however often and for whichever day it was filed. */
    fun key(d: CachedAssessment): String =
        d.courseCode.uppercase(Locale.ROOT) + "|" + (d.title?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: (d.kind.lowercase(Locale.ROOT) + "|" + d.assessmentDate))

    fun keys(context: Context): Set<String> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    fun mark(context: Context, d: CachedAssessment) {
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val k = key(d)
            val kept = (p.getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() && it != k } + k).takeLast(KEEP)
            p.edit().putString(KEY, kept.joinToString("\n")).apply()
        }
    }

    /** [all] less what he has ticked. */
    fun open(all: List<CachedAssessment>, done: Set<String>): List<CachedAssessment> = if (done.isEmpty()) all else all.filterNot { key(it) in done }
}
