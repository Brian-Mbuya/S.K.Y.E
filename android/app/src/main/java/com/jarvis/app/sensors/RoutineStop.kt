package com.jarvis.app.sensors

import java.util.Locale

/**
 * "Stop X" for anything that repeats (2026-10-09, Brian: "cancelled tasks but they still repeat, cancelling but
 * it doesn't work"). "Stop" knew only habits: his weekly "Movie" is a chore, so "stop movie" answered "No habit
 * called movie" and Saturday's Movie came back; meals, weekly blocks and revision could not be stopped at all.
 * Now a word stops whatever repeats under that name — a habit, a chore, a weekly block, a meal, revision, the gym
 * days — and says what it stopped. "Not today" stays the way to drop one day of it.
 */
object RoutineStop {
    /** The routine without what [needle] names, and the names of what stopped (empty: nothing by that name). */
    fun stop(r: Routine, needle: String): Pair<Routine, List<String>> {
        val n = needle.lowercase(Locale.ROOT).trim().trimEnd('.', '!').removeSuffix("s")
        if (n.length < 3) return r to emptyList()
        fun hit(name: String): Boolean = name.lowercase(Locale.ROOT).removeSuffix("s").let { it.contains(n) || n.contains(it) }
        var out = r
        val stopped = mutableListOf<String>()
        r.habits.filter { hit(it.name) }.takeIf { it.isNotEmpty() }?.let { gone ->
            out = out.copy(habits = out.habits - gone.toSet())
            stopped += gone.map { it.name }
        }
        r.chores.filter { hit(it.name) }.takeIf { it.isNotEmpty() }?.let { gone ->
            out = out.copy(chores = out.chores - gone.toSet())
            stopped += gone.map { it.name }
        }
        r.weekly.filter { hit(it.name) }.takeIf { it.isNotEmpty() }?.let { gone ->
            out = out.copy(weekly = out.weekly - gone.toSet())
            stopped += gone.map { it.name }
        }
        if (hit("breakfast") && r.breakfastAfterWakeMinutes != null) {
            out = out.copy(breakfastAfterWakeMinutes = null)
            stopped += "Breakfast"
        }
        if ((hit("supper") || hit("dinner")) && r.supperPrep != null) {
            out = out.copy(supperPrep = null)
            stopped += "Supper"
        }
        if ((hit("revision") || hit("revise") || hit("study")) && r.revisionMinutes != null) {
            out = out.copy(revisionMinutes = null)
            stopped += "Revision"
        }
        if (hit("gym") && r.gymDays.isNotEmpty()) {
            out = out.copy(gymDays = emptySet())
            stopped += "Gym days"
        }
        return out to stopped
    }
}
