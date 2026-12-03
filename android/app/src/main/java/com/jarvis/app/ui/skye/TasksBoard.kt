package com.jarvis.app.ui.skye

import com.jarvis.app.ui.CommitStatus
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Row as DayRow
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The Tasks board (v3 K1, K2, K5), worked out from the day's rows in exact code, no model:
 * - SCHEDULE: fixed things today (classes, the gym, events), one line each, the next one marked.
 * - TO DO: only the tasks due today, each once, with its unit and its due label ("BY 13:00", "TODAY").
 * - WEEK: eight days from today, up to three squares each (class, other, deadline) and one phrase.
 * - ANYTIME: tasks with no date ("NO DATE") and errands tied to a place ("AT NAIVAS").
 * Coursework is a to-do with a unit tag, never a list of its own.
 */
object TasksBoard {
    enum class Dot { CLASS, OTHER, DUE }

    /** One to-do: its key (task id, else row id), unit tag, title, due label, whether the label is red, and its row. */
    data class Todo(val key: String, val unit: String, val title: String, val due: String, val red: Boolean, val row: DayRow)

    /** One day of WEEK, folded: its label, squares, phrase (red for a deadline), and what opens under it. */
    data class Day(val date: LocalDate, val label: String, val today: Boolean, val dots: List<Dot>, val sum: String, val red: Boolean, val items: List<String>)

    private val UNIT = Regex("""^([A-Z]{3,4}\s?\d{3})\b\s*(?:[—–-]\s*)?(.*)$""")
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    /** "COSC 428 — assignment" → ("COSC 428", "Assignment"); a title with no unit keeps its words. */
    fun split(title: String): Pair<String, String> {
        val m = UNIT.find(title.trim()) ?: return "" to title.trim()
        val rest = m.groupValues[2].trim().ifEmpty { return m.groupValues[1] to title.trim() }
        return m.groupValues[1] to rest.replaceFirstChar { it.uppercase() }
    }

    private val FILLER = setOf("they", "with", "this", "that", "join", "come", "your", "from", "have", "will", "impact", "event", "meeting")

    /**
     * A calendar title in a word or two, for the clash row's side-by-side choices (board: "Graduation", "Fellowship"):
     * a title of one or two words stays; a longer one is its longest word that is not filler, in Title Case.
     */
    fun shortName(title: String): String {
        val words = title.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size <= 3) return title.trim()
        val pick = words.filter { it.lowercase(Locale.ROOT).trim(',', '.', '!') !in FILLER }.maxByOrNull { it.length } ?: words.first()
        return pick.trim(',', '.', '!').lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
    }

    /** [r] is one of the two events [c] is about: at its time, with its title (either way round). */
    fun inClash(r: DayRow, c: com.jarvis.app.brain.Collisions.Collision): Boolean {
        if (r.at == null || r.at.toLocalTime() != c.at.toLocalTime() || r.at.toLocalDate() != c.at.toLocalDate()) return false
        val t = r.title.trim().lowercase(Locale.ROOT)
        return listOf(c.aTitle, c.bTitle).any { o -> o.isNotBlank() && (o.trim().lowercase(Locale.ROOT).startsWith(t) || t.startsWith(o.trim().lowercase(Locale.ROOT))) }
    }

    /** A thing to tick: a task, a piece of coursework, an errand. */
    fun isTodo(r: DayRow): Boolean = r.taskId != null || r.coursework || r.id.startsWith("errand:")

    /** Skye's ring for a task ("task" pill): it is the task's due time, not a row of its own. */
    private fun isTaskRing(r: DayRow): Boolean = r.reminderId != null && r.pill.equals("task", true)

    private fun open(r: DayRow) = r.status != CommitStatus.COMPLETED && r.status != CommitStatus.CANCELLED

    /** SCHEDULE: today's classes, gym and events, in time order. Routine blocks, tasks and task rings are not in it. */
    fun schedule(rows: List<DayRow>, now: ZonedDateTime): List<DayRow> =
        tidy(rows).filter { r ->
            val at = r.at ?: return@filter false
            at.toLocalDate() == now.toLocalDate() && !isTodo(r) && !isTaskRing(r) && !r.id.startsWith("suggest:") &&
                (r.classId != null || r.exercises.isNotEmpty() || !r.routine || planned(r))
        }.sortedBy { it.at }

    /** The row SCHEDULE marks: on now, else the first still ahead. */
    fun next(schedule: List<DayRow>, now: ZonedDateTime): DayRow? =
        schedule.firstOrNull { r -> r.live || (r.at != null && r.end != null && !now.isBefore(r.at) && now.isBefore(r.end)) }
            ?: schedule.firstOrNull { it.at != null && it.at.isAfter(now) && open(it) }

    /**
     * A block of his day Skye planned and he took (2026-11-24, "where's gym, sleep, revise"): an offer he took, the gym,
     * revision. Sleep, meals and habits stay off the schedule.
     */
    fun planned(r: DayRow): Boolean {
        val key = r.id.takeIf { it.startsWith("ROUTINE:") }?.removePrefix("ROUTINE:")?.substringBeforeLast(':') ?: return false
        // Wind-down and sleep too (2026-11-25, Brian: "why does it say I'm free at night … when am I supposed to sleep").
        return key.startsWith("pick:") || key == "gym" || key == "revision" || key.startsWith("revision") || key == "wind_down" || key == "sleep"
    }

    /** The class [r] overlaps, when [r] is not itself a class: two things at once. */
    fun overlapsClass(r: DayRow, schedule: List<DayRow>): String? {
        val a = r.at ?: return null
        if (r.classId != null) return null
        val end = r.end ?: a.plusMinutes(60)
        return schedule.firstOrNull { c -> c.classId != null && c.at != null && a.isBefore(c.end ?: c.at.plusMinutes(60)) && c.at.isBefore(end) }?.title
    }

    /** "in 33 min", "in 2 h", "now". */
    fun inWords(at: ZonedDateTime, now: ZonedDateTime): String {
        val m = Duration.between(now, at).toMinutes()
        return when {
            m <= 0 -> "now"
            m < 60 -> "in $m min"
            m % 60 == 0L -> "in ${m / 60} h"
            else -> "in ${m / 60} h ${m % 60} min"
        }
    }

    /** Every to-do once (by task id), with the time its ring gives it when the task itself has none. */
    private fun allTodos(state: HomeUiState): List<DayRow> {
        val rings = state.today.filter { isTaskRing(it) && it.at != null }.associate { it.title.trim().lowercase(Locale.ROOT) to it.at!! }
        return (state.today + state.coursework).filter { isTodo(it) && open(it) }
            .map { r -> if (r.at == null) rings[r.title.trim().lowercase(Locale.ROOT)]?.let { r.copy(at = it) } ?: r else r }
            .distinctBy { it.taskId ?: it.id }
    }

    private fun todo(r: DayRow, due: String, red: Boolean): Todo {
        val (unit, title) = split(r.title)
        return Todo(r.taskId ?: r.id, unit, title, due, red, r)
    }

    /** TO DO: only what is due today; "BY 13:00" (red within 3 hours, or past), else "TODAY". */
    /**
     * TO DO: what is due today, then what has no date and no place (Brian, 2026-11-25: "to-dos with no date put them in
     * today, those that have dates and aren't today put them in week till it's their day").
     */
    fun todo(state: HomeUiState, now: ZonedDateTime): List<Todo> =
        allTodos(state).filter { it.at?.toLocalDate() == now.toLocalDate() }.sortedBy { it.at }.map { r ->
            val at = r.at!!
            val timed = at.toLocalTime() != java.time.LocalTime.MIDNIGHT
            todo(r, if (timed) "BY " + at.format(clock) else "TODAY", timed && Duration.between(now, at).toMinutes() <= 180)
        } + allTodos(state).filter { it.at == null && it.where.isBlank() }.map { r -> todo(r, "", false) }

    /** ANYTIME (Week): errands tied to a place ("AT NAIVAS"); undated ones are in Today. */
    fun anytime(state: HomeUiState): List<Todo> =
        allTodos(state).filter { it.at == null && it.where.isNotBlank() }.map { r -> todo(r, r.where.takeIf { it.isNotBlank() }?.let { "AT " + it.trim().replace(Regex("""^at\s+""", RegexOption.IGNORE_CASE), "").uppercase(Locale.ROOT) } ?: "NO DATE", false) }

    /** The header's count: today's to-dos still open. */
    fun left(state: HomeUiState, now: ZonedDateTime): Int = todo(state, now).size

    /** WEEK: today and the seven days after it. */
    fun week(state: HomeUiState, now: ZonedDateTime): List<Day> {
        val today = now.toLocalDate()
        val dated = allTodos(state).filter { it.at != null }.groupBy { it.at!!.toLocalDate() }
        val sched = schedule(state.today, now)
        return (0L..7L).map { i ->
            val d = today.plusDays(i)
            val label = if (i == 0L) "TODAY" else d.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)).uppercase(Locale.ROOT)
            val dayLabel = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH).uppercase(Locale.ROOT) + " " + d.dayOfMonth
            val wk = state.weekClasses.firstOrNull { w -> w.label.removePrefix("TODAY · ") == dayLabel }
            val classes = wk?.classes.orEmpty().filter { !it.event && it.status != "CANCELLED" }
            val events = wk?.classes.orEmpty().filter { it.event && it.status != "CANCELLED" }
            val dues = dated[d].orEmpty().filter { it.coursework || it.taskId != null }
            if (i == 0L) {
                val todos = todo(state, now)
                val clash = state.collision?.takeIf { it.at.toLocalDate() == today }
                val kinds = listOfNotNull(
                    "Class".takeIf { sched.any { it.classId != null } },
                    "gym".takeIf { sched.any { it.exercises.isNotEmpty() } },
                    "clash".takeIf { clash != null },
                )
                val dots = (sched.map { if (it.classId != null) Dot.CLASS else Dot.OTHER } + todos.filter { it.row.coursework }.map { Dot.DUE }).take(3)
                val items =
                    sched.map { r -> "${r.time} ${r.title}" + (r.where.ifBlank { "" }.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") } +
                        listOfNotNull(clash?.let { "${it.at.format(clock)} ${it.aTitle.ifBlank { "One event" }} or ${it.bTitle.ifBlank { "another" }}" }) +
                        listOfNotNull(todos.size.takeIf { it > 0 }?.let { if (it == 1) "1 to-do" else "$it to-dos" })
                val sum = kinds.joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { if (todos.isNotEmpty()) items.last() else "Free" }
                Day(d, label, true, dots, sum, false, items.ifEmpty { listOf("Nothing fixed") })
            } else {
                val dots = (classes.map { Dot.CLASS } + events.map { Dot.OTHER } + dues.map { Dot.DUE }).let { all ->
                    // A deadline always shows, even on a full day.
                    if (dues.isNotEmpty() && all.size > 3) all.filter { it != Dot.DUE }.take(2) + Dot.DUE else all.take(3)
                }
                val firstDue = dues.firstOrNull()
                val sum =
                    when {
                        firstDue != null -> split(firstDue.title).let { (u, t) -> u.ifBlank { t } } + " due"
                        classes.size > 1 -> "${classes.size} classes"
                        classes.size == 1 -> "1 class"
                        events.isNotEmpty() -> events.first().let { "${it.unit} ${it.time}" }
                        else -> "Free"
                    }
                val items =
                    classes.map { c -> "${c.time} ${c.unit}" + (c.venue.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") } +
                        events.map { e -> "${e.time} ${e.unit}" + (e.venue.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") } +
                        dues.map { "Due: ${it.title}" }
                Day(d, label, false, dots, sum, firstDue != null, items.ifEmpty { listOf("Nothing on") })
            }
        }
    }
}
