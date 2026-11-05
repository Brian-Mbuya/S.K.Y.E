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

    private val SPAN = Regex("""(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)\s*(?:-|–|—|to|till|until)\s*(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)""", RegexOption.IGNORE_CASE)

    /** "10am-1pm", "7-9pm", "19:00 to 21:00" → the two times; a start without am/pm takes the end's side of noon when it fits. */
    fun span(text: String): Pair<LocalTime, LocalTime>? {
        val m = SPAN.find(text) ?: return null
        val endRaw = m.groupValues[2].trim()
        val end = clock(endRaw) ?: return null
        val startRaw = m.groupValues[1].trim()
        val endPm = endRaw.lowercase(Locale.ROOT).endsWith("pm")
        val start =
            if (!Regex("""am|pm""", RegexOption.IGNORE_CASE).containsMatchIn(startRaw) && endPm) {
                clock("$startRaw pm")?.takeIf { it.isBefore(end) } ?: clock("$startRaw am")
            } else clock(startRaw)
        start ?: return null
        return (start to end).takeIf { end.isAfter(start) }
    }

    /** "Church, Sun, 10am-1pm, church" — one weekly commitment per line: name, day, hours, and where, if he says. */
    fun parseWeekly(text: String): List<WeeklyBlock> =
        text.lines().mapNotNull { raw ->
            val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val name = parts.firstOrNull()?.replaceFirstChar { it.uppercase() } ?: return@mapNotNull null
            val day = parts.drop(1).firstNotNullOfOrNull { DAYS[it.lowercase(Locale.ROOT).take(3)] } ?: return@mapNotNull null
            val hours = parts.drop(1).firstNotNullOfOrNull { span(it) } ?: return@mapNotNull null
            val place = parts.drop(1).lastOrNull { DAYS[it.lowercase(Locale.ROOT).take(3)] == null && span(it) == null }?.uppercase(Locale.ROOT)?.replace(' ', '_')
            WeeklyBlock(name, day, hours.first, hours.second, place)
        }

    fun formatWeekly(routine: Routine): String =
        routine.weekly.joinToString("\n") { b ->
            listOfNotNull(b.name, b.day.name.take(3).lowercase().replaceFirstChar { it.uppercase() }, "${b.start}-${b.end}", b.place?.lowercase()?.replace('_', ' ')).joinToString(", ")
        }

    /** "Sat 9am-1pm, Sun 10-12" — the gym's hours on the days they differ. */
    /**
     * His gym's hours (2026-11-03: "gym closes at 7pm" was dropped, only "Sat 9am-1pm" was understood, and he was sent to the
     * gym at 20:00). Reads "Sat 9am-1pm", "Mon-Fri 6am-7pm", "weekdays 6-19", "daily 6am-7pm", a bare "6am-7pm" (every day),
     * and "closes 7pm" / "opens 6am, closes 7pm". A named day beats a general line, wherever it is written.
     */
    fun parseGymOpen(text: String): Map<DayOfWeek, Pair<LocalTime, LocalTime>> {
        val general = mutableMapOf<DayOfWeek, Pair<LocalTime, LocalTime>>()
        val named = mutableMapOf<DayOfWeek, Pair<LocalTime, LocalTime>>()
        for (raw in text.split('\n', ';').flatMap { line -> if (SPAN.findAll(line).count() > 1) line.split(',') else listOf(line) }) {
            val part = raw.trim().lowercase(Locale.ROOT)
            if (part.isEmpty()) continue
            val window = span(part) ?: closesAt(part) ?: continue
            val days = daysIn(part)
            if (days == null) DayOfWeek.entries.forEach { general[it] = window } else days.forEach { named[it] = window }
        }
        return general + named
    }

    private val CLOSES = Regex("""\b(?:clos\w*|shuts?|till|until)\s*(?:at\s*)?(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)""")
    private val OPENS = Regex("""\bopens?\s*(?:at|from)?\s*(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)""")

    /** A gym day's opening hour he has not said: its window starts here, and neither the form nor the bar states it as an hour. */
    val UNSAID: LocalTime = LocalTime.MIDNIGHT

    /** "closes 7pm" (opening [UNSAID]), "opens 6am closes 7pm". A bare hour before 12 that closes is read as the evening. */
    private fun closesAt(part: String): Pair<LocalTime, LocalTime>? {
        val shut = CLOSES.find(part)?.groupValues?.get(1)?.trim()?.let { c -> clock(c)?.let { t -> if (!c.contains(Regex("am|pm")) && t.hour in 1..11) t.plusHours(12) else t } } ?: return null
        val open = OPENS.find(part)?.groupValues?.get(1)?.trim()?.let { clock(it) } ?: UNSAID
        return (open to shut).takeIf { open.isBefore(shut) }
    }

    /** The days a line names: one, a range ("mon-fri"), "weekdays", "weekends", "daily"; null when it names none. */
    private fun daysIn(part: String): Set<DayOfWeek>? {
        // "Daily" is the general line: a named day still beats it.
        if (Regex("""\b(daily|every\s*day|everyday|all\s+days)\b""").containsMatchIn(part)) return null
        if (Regex("""\bweekdays?\b""").containsMatchIn(part)) return (1..5).map { DayOfWeek.of(it) }.toSet()
        if (Regex("""\bweekends?\b""").containsMatchIn(part)) return setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        Regex("""\b(mon|tue|wed|thu|fri|sat|sun)[a-z]*\s*(?:-|–|to)\s*(mon|tue|wed|thu|fri|sat|sun)[a-z]*\b""").find(part)?.let { m ->
            val a = DAYS.getValue(m.groupValues[1]).value
            val b = DAYS.getValue(m.groupValues[2]).value
            return (if (a <= b) (a..b) else (a..7) + (1..b)).map { DayOfWeek.of(it) }.toSet()
        }
        val one = Regex("""\b(mon|tue|wed|thu|fri|sat|sun)[a-z]*\b""").findAll(part).mapNotNull { DAYS[it.groupValues[1]] }.toSet()
        return one.ifEmpty { null }
    }

    fun formatGymOpen(routine: Routine): String =
        routine.gymOpen.entries.sortedBy { it.key.value }.joinToString("; ") { (d, w) ->
            val day = d.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
            if (w.first == UNSAID) "$day closes ${w.second}" else "$day ${w.first}-${w.second}"
        }

    /** When "gym opens at 6" says it opens, on the days it names (null: it names none); null when the line says more or no time. */
    fun opensAt(text: String): Pair<LocalTime, Set<DayOfWeek>?>? {
        val low = text.lowercase(Locale.ROOT)
        if (CLOSES.containsMatchIn(low) || SPAN.containsMatchIn(low)) return null
        val open = OPENS.find(low)?.groupValues?.get(1)?.trim()?.let { clock(it) } ?: return null
        return open to daysIn(low)
    }
}
