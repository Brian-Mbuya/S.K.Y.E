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
        val said = RoutineForm.parseGymOpen(low)
        if (said.isEmpty()) return null
        // "Closes at 7pm" says every day; his Saturday's own hours ("Sat 9am-1pm") are not what he is correcting.
        val general = said.size == DayOfWeek.entries.size
        val kept = if (general) routine.gymOpen.filterKeys { it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY } else emptyMap()
        val merged = routine.gymOpen + said + kept
        val days = if (general) "every day" + if (kept.isEmpty()) "" else " (${kept.keys.sorted().joinToString { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }} kept as it was)"
            else said.keys.sorted().joinToString { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }
        val w = said.values.first()
        return Change(routine.copy(gymOpen = merged), "Saved in How I Live: the gym is open ${w.first}–${w.second} $days. Skye won't plan or offer it after that.")
    }

    /** What a typed line must be for the class-group reader to see it: a pasted message, or one that names a class or a unit. */
    private val CLASSY = Regex("""\b(class|classes|lecture|lectures|lec|cat|exam|venue|[a-z]{4}\s?-?\s?\d{3})\b""")

    fun forMessageReader(text: String, pasted: Boolean): Boolean = pasted || CLASSY.containsMatchIn(text.lowercase(Locale.ROOT))
}
