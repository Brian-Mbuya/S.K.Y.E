package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineForm
import com.jarvis.app.sensors.RoutineStop
import java.time.DayOfWeek
import java.util.Locale

/**
 * What a fact he tells Skye changes (2026-11-04, Brian: "gym closes at 7pm" in the bar became a deadline, "where its meant
 * for me to communicate with Skye about stuff i want her to know"). The phone's model decides the line is a fact
 * ([com.jarvis.app.ai.BarPlan]); this, in code, finds the setting it belongs to: the gym's hours, a meal he does not eat.
 * A fact with no setting of its own is kept in his notebook, as said, and that is what he is told.
 */
object LifeFacts {
    /** The routine as it should now be, and how to say it; null when the fact has no setting of its own. */
    data class Change(val routine: Routine, val said: String)

    private val GYM = Regex("""\bgym\b""")
    private val NOT_EATEN = Regex("""\b(don'?t|do not|never|no longer|stopped|skip|won'?t)\b""")
    private val MEAL = Regex("""\b(breakfast|supper|dinner)\b""")

    fun change(routine: Routine, text: String): Change? {
        val low = text.lowercase(Locale.ROOT)
        if (GYM.containsMatchIn(low)) gymHours(routine, low)?.let { return it }
        if (NOT_EATEN.containsMatchIn(low)) {
            val meal = MEAL.find(low)?.value?.let { if (it == "dinner") "supper" else it } ?: return null
            val (kept, gone) = RoutineStop.stop(routine, meal)
            if (gone.isNotEmpty()) return Change(kept, "Saved in How I Live: no ${meal.replaceFirstChar { it.uppercase() }} on your day from now on.")
        }
        return null
    }

    private fun gymHours(routine: Routine, low: String): Change? {
        RoutineForm.opensAt(low)?.let { (open, days) -> return gymOpens(routine, open, days) }
        val said = RoutineForm.parseGymOpen(low)
        if (said.isEmpty()) return null
        // "Closes at 7pm" says every day; his Saturday's own hours ("Sat 9am-1pm") are not what he is correcting.
        val general = said.size == DayOfWeek.entries.size
        val kept = if (general) routine.gymOpen.filterKeys { it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY } else emptyMap()
        // Only what he said (2026-11-05): a closing time leaves the day's opening as it was, or not known.
        val windows =
            said.mapValues { (d, w) ->
                val before = routine.gymOpen[d]?.first
                if (w.first == RoutineForm.UNSAID && before != null && before.isBefore(w.second)) before to w.second else w
            }
        val days = if (general) "every day" + if (kept.isEmpty()) "" else " (${names(kept.keys)} kept as it was)" else names(said.keys)
        val w = said.values.first()
        val hours = if (w.first == RoutineForm.UNSAID) "closes at ${w.second}" else "is open ${w.first}–${w.second}"
        val ask = if ((windows - kept.keys).values.any { it.first == RoutineForm.UNSAID }) " What time does it open? Tell me here if you know." else ""
        return Change(routine.copy(gymOpen = routine.gymOpen + windows + kept), "Saved in How I Live: the gym $hours $days. Skye won't plan or offer it after that.$ask")
    }

    /** "Gym opens at 6": on the days he names, else on the days whose closing is known and whose opening is not. */
    private fun gymOpens(routine: Routine, open: java.time.LocalTime, days: Set<DayOfWeek>?): Change? {
        val set =
            routine.gymOpen.filter { (d, w) -> (if (days == null) w.first == RoutineForm.UNSAID else d in days) && open.isBefore(w.second) }
                .mapValues { (_, w) -> open to w.second }
        if (set.isEmpty()) return null
        return Change(routine.copy(gymOpen = routine.gymOpen + set), "Saved in How I Live: the gym opens at $open (${names(set.keys)}).")
    }

    private fun names(days: Set<DayOfWeek>) = days.sorted().joinToString { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }

    /** Once (2026-11-05): the 05:00 the bar saved as an opening he never said goes back to not known. */
    fun withoutGuessedOpening(routine: Routine): Routine =
        routine.copy(gymOpen = routine.gymOpen.mapValues { (_, w) -> if (w.first == java.time.LocalTime.of(5, 0)) RoutineForm.UNSAID to w.second else w })

    /** What a typed line must be for the class-group reader to see it: a pasted message, or one that names a class or a unit. */
    private val CLASSY = Regex("""\b(class|classes|lecture|lectures|lec|cat|exam|venue|[a-z]{4}\s?-?\s?\d{3})\b""")

    fun forMessageReader(text: String, pasted: Boolean): Boolean = pasted || CLASSY.containsMatchIn(text.lowercase(Locale.ROOT))
}
