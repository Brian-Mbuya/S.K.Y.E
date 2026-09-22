package com.jarvis.app.sensors

import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale

/**
 * The "how I live" form, both ways: what he typed → a [Routine], and a
 * [Routine] → the text to show again. Every field is optional, and a
 * blank one stays unknown — the routine only knows what he stated
 * (2026-09-21: no defaults, ever).
 *
 * Free-text bits are forgiving:
 *
 *     split:   Push: bench press 4x8, incline dumbbell press 4x8, lateral raises 3x12
 *              Pull: lat pulldown 4x8, seated row 4x8, face pulls 3x15
 *              Mon push, Tue pull, Thu push, Fri pull
 *     chores:  Laundry, every 7 days, Sat, 90 min
 *              Clean the room, weekly, Sun, 45 min
 *
 * Pure Kotlin so the parsing is pinned on the JVM.
 */
object RoutineForm {
    private val DAYS =
        mapOf(
            "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
            "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY,
        )
    private val TARGET = Regex("""\s*(\d+)\s*[x×]\s*(\d+)\s*(s|sec|secs)?\s*$""", RegexOption.IGNORE_CASE)
    private val MINUTES = Regex("""(\d+)\s*(min|mins|minutes|m)\b""", RegexOption.IGNORE_CASE)
    private val EVERY = Regex("""every\s+(\d+)\s*days?|(weekly|daily|fortnightly)""", RegexOption.IGNORE_CASE)

    fun clock(text: String): LocalTime? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val m = Regex("""^(\d{1,2})[:.]?(\d{2})?\s*(am|pm)?$""", RegexOption.IGNORE_CASE).find(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val ap = m.groupValues[3].lowercase()
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        return runCatching { LocalTime.of(h, min) }.getOrNull()
    }

    /** "Push: bench press 4x8, incline press 4x8\nMon push, Thu push" → the split. */
    fun parseSplit(text: String): Map<DayOfWeek, Workout> {
        val workouts = mutableMapOf<String, Workout>()
        val split = mutableMapOf<DayOfWeek, String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim()
                val exercises = mutableListOf<String>()
                val targets = mutableMapOf<String, String>()
                for (part in line.substring(colon + 1).split(',', ';')) {
                    val p = part.trim()
                    if (p.isEmpty()) continue
                    val t = TARGET.find(p)
                    val exercise = (if (t != null) p.substring(0, t.range.first) else p).trim().replaceFirstChar { it.uppercase() }
                    if (exercise.isEmpty()) continue
                    exercises += exercise
                    if (t != null) targets[exercise] = "${t.groupValues[1]} × ${t.groupValues[2]}${if (t.groupValues[3].isNotEmpty()) " s" else ""}"
                }
                if (exercises.isNotEmpty()) workouts[name.lowercase(Locale.ROOT)] = Workout(name, exercises, targets)
            } else {
                // "Mon push, Tue pull" — days to workout names.
                for (part in line.split(',', ';')) {
                    val words = part.trim().split(Regex("""\s+"""))
                    if (words.size < 2) continue
                    val day = DAYS[words[0].lowercase(Locale.ROOT).take(3)] ?: continue
                    split[day] = words.drop(1).joinToString(" ").lowercase(Locale.ROOT)
                }
            }
        }
        return split.mapNotNull { (day, name) -> workouts[name]?.let { day to it } }.toMap()
    }

    fun formatSplit(routine: Routine): String {
        if (routine.gymSplit.isEmpty() && routine.gymCycle.isNotEmpty()) {
            val workouts = routine.gymCycle.distinctBy { it.name }
            val lines =
                workouts.map { w ->
                    w.name + ": " + w.exercises.joinToString(", ") { e -> w.targets[e]?.let { t -> "$e ${t.replace(" × ", "x").replace(" s", "s")}" } ?: e }
                }
            val days = routine.gymDays.sortedBy { it.value }.zip(routine.gymCycle).joinToString(", ") { (d, w) -> "${d.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${w.name.lowercase()}" }
            return (lines + days).joinToString("\n")
        }
        if (routine.gymSplit.isEmpty()) return ""
        val workouts = routine.gymSplit.values.distinctBy { it.name }
        val lines =
            workouts.map { w ->
                w.name + ": " + w.exercises.joinToString(", ") { e -> w.targets[e]?.let { t -> "$e ${t.replace(" × ", "x").replace(" s", "s")}" } ?: e }
            }
        val days = routine.gymSplit.entries.sortedBy { it.key.value }.joinToString(", ") { (d, w) -> "${d.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${w.name.lowercase()}" }
        return (lines + days).joinToString("\n")
    }

    /** "Laundry, every 7 days, Sat, 90 min" — one chore per line. */
    fun parseChores(text: String): List<Chore> =
        text.lines().mapNotNull { raw ->
            val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val name = parts.firstOrNull() ?: return@mapNotNull null
            val rest = parts.drop(1).joinToString(", ").lowercase(Locale.ROOT)
            val every =
                EVERY.find(rest)?.let { m ->
                    m.groupValues[1].toIntOrNull() ?: when (m.groupValues[2]) { "daily" -> 1; "fortnightly" -> 14; else -> 7 }
                } ?: 7
            val day = parts.drop(1).firstNotNullOfOrNull { DAYS[it.lowercase(Locale.ROOT).take(3)] }
            val minutes = MINUTES.find(rest)?.groupValues?.get(1)?.toIntOrNull() ?: 60
            Chore(name.replaceFirstChar { it.uppercase() }, every.coerceIn(1, 60), day, minutes.coerceIn(10, 480))
        }

    fun formatChores(routine: Routine): String =
        routine.chores.joinToString("\n") { c ->
            listOfNotNull(c.name, "every ${c.everyDays} days", c.day?.name?.take(3)?.lowercase()?.replaceFirstChar { it.uppercase() }, "${c.minutes} min").joinToString(", ")
        }
}
