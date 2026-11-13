package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedTask
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * One piece of coursework he is carrying: a CAT, an assignment, a group project.
 *
 * 2026-09-29, Brian: "I have two CATs currently in progress yet no reminder or anywhere
 * showing." A take-home CAT is set on a Monday and handed in whenever the lecturer says —
 * often not in the message. Jarvis had two ways to hold it and both lost it: an assessment
 * needs a date (so a CAT with none was dated the day the message came, and was history by the
 * next morning), and a task sank to the bottom of TODAY behind "+N more". Coursework is its own
 * thing now: open until it is ticked, due when a date is known, and "no due date yet" said out
 * loud until then.
 */
data class Coursework(
    val unit: String,
    /** "CAT 1 (individual)", "CAT (group project)", "assignment". */
    val label: String,
    /** What is asked, as set — the task's detail. */
    val brief: String,
    /** When it is due, from a dated assessment for the same work; null until one is known. */
    val due: LocalDateTime?,
    val marks: Int?,
    val group: Boolean,
    /** The task that ticks it off; null for an assessment with no task behind it. */
    val taskId: String?,
    val assessmentId: String?,
) {
    val title: String
        get() = "$unit — $label"

    val isCat: Boolean
        get() = CAT.containsMatchIn(label.lowercase(Locale.ROOT))

    private companion object {
        val CAT = Regex("""\b(cat|test|quiz|exam)\b""")
    }
}

object CourseworkBook {
    /** "COSC 435 — CAT 1 (individual)": a unit, a dash, and what the work is. */
    // The dash is optional (2026-10-08): "COSC 464 CAT/test Tuesday", filed by the change reader, is coursework too.
    private val TITLE = Regex("""^\s*([A-Za-z]{3,4})\s?-?\s?(\d{3})\s*(?:[—–-]\s*)?(.+)$""")
    private val WORK = Regex("""\b(cat\s?\d?|test|assignment|project|group|presentation|report|lab|practical|prototype|essay|proposal|write-?up|coursework)\b""")
    private val MARKS = Regex("""\b(\d{1,3})\s?(?:marks|%)""")
    private val CAT_NUMBER = Regex("""\bcat\s?(\d)\b""")

    /** A dated assessment this far gone still shows while its work is open: "was due Mon". */
    private const val OVERDUE_DAYS = 3L

    /** Something sat in a room or a call at a set hour, and how long after that hour it is taken as over. */
    private val SITTING = Regex("cat|test|quiz|exam")
    private const val SAT_AFTER_HOURS = 3L

    /** Whether a task is coursework: a unit, then the kind of work ("COSC 434 — group work"). */
    fun isCoursework(title: String): Boolean = parse(title) != null

    private fun parse(title: String): Pair<String, String>? {
        val m = TITLE.find(title) ?: return null
        val label = m.groupValues[3].trim()
        if (!WORK.containsMatchIn(label.lowercase(Locale.ROOT))) return null
        return "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}" to label
    }

    /**
     * Everything open: each coursework task, with the due date of the dated assessment that is
     * the same work (same unit; the same CAT number when either says one), and every dated
     * assessment ahead that no task stands for. Due first, soonest first; then the undated.
     */
    fun open(tasks: List<CachedTask>, allDeadlines: List<CachedAssessment>, today: LocalDate, now: LocalDateTime? = null): List<Coursework> {
        val deadlines = oneEach(allDeadlines, today)
        val dated =
            deadlines.mapNotNull { d ->
                val date = runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull() ?: return@mapNotNull null
                if (date.isBefore(today.minusDays(OVERDUE_DAYS))) return@mapNotNull null
                val time = d.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() }
                d to date.atTime(time ?: LocalTime.of(23, 59))
            }
        // A task's own due date is known however long ago it was (2026-10-10: the COSC 434 group CAT, due 5 Oct, fell
        // out of the three-day window, read "no due date yet", and drove a daily "Revision — COSC 434 CAT" for days).
        val everDated =
            deadlines.mapNotNull { d ->
                val date = runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull() ?: return@mapNotNull null
                val time = d.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() }
                d to date.atTime(time ?: LocalTime.of(23, 59))
            }
        val used = mutableSetOf<String>()
        val fromTasks =
            tasks.filter { it.status != "done" }.mapNotNull { t ->
                val (unit, label) = parse(t.title) ?: return@mapNotNull null
                val text = "${t.title} ${t.detail.orEmpty()}".lowercase(Locale.ROOT)
                val match =
                    (dated.filter { (d, _) -> d.id !in used && d.courseCode.equals(unit, ignoreCase = true) && sameWork(label, d) }.minByOrNull { it.second }
                        ?: everDated.filter { (d, _) -> d.id !in used && d.courseCode.equals(unit, ignoreCase = true) && sameWork(label, d) }.maxByOrNull { it.second })
                match?.let { used += it.first.id }
                Coursework(
                    unit = unit,
                    label = label,
                    brief = t.detail.orEmpty().trim(),
                    due = match?.second,
                    marks = MARKS.find(text)?.groupValues?.get(1)?.toIntOrNull(),
                    group = text.contains("group"),
                    taskId = t.id,
                    assessmentId = match?.first?.id,
                )
            }
        val fromAssessments =
            dated
                .filter { (d, due) -> d.id !in used && !due.toLocalDate().isBefore(today) }
                // A CAT sat at a set hour is over once that hour is well past (2026-11-13: the 07:30 and 10:15 CATs stood
                // "due today" all afternoon, waiting for a tick). An assignment with an hour stays until he ticks it.
                .filterNot { (d, due) -> now != null && d.dueTime != null && SITTING.containsMatchIn(d.kind.lowercase(Locale.ROOT)) && due.plusHours(SAT_AFTER_HOURS).isBefore(now) }
                .map { (d, due) ->
                    Coursework(
                        unit = d.courseCode,
                        label = d.title?.let { t -> parse(t)?.second ?: t.removePrefix(d.courseCode).trim(' ', '—', '-') }?.takeIf { it.isNotBlank() } ?: label(d.kind),
                        brief = "",
                        due = due,
                        marks = d.weight?.toInt(),
                        group = false,
                        taskId = null,
                        assessmentId = d.id,
                    )
                }
        return (fromTasks + fromAssessments).sortedWith(compareBy<Coursework> { it.due == null }.thenBy { it.due }.thenByDescending { it.marks ?: 0 }.thenBy { it.title })
    }

    /**
     * One row for one piece of work (2026-11-12: "COSC 434 — CAT/test Sunday" stood on TO DO three times, twice due
     * Friday and once due Sunday). The same unit and the same title is the same work however often it was filed: a
     * date given again is kept once, and of two different dates the nearest still ahead is the one shown, so he
     * prepares for the sooner. Nothing is deleted here; the rows stay as they are on the phone and the Dell.
     */
    fun oneEach(deadlines: List<CachedAssessment>, today: LocalDate): List<CachedAssessment> =
        deadlines
            .groupBy { d -> d.courseCode.uppercase(Locale.ROOT) + "|" + (d.title?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: d.kind.lowercase(Locale.ROOT)) + "|" + (if (d.title.isNullOrBlank()) d.assessmentDate else "") }
            .values
            .map { same ->
                val ahead = same.filter { d -> runCatching { !LocalDate.parse(d.assessmentDate).isBefore(today) }.getOrDefault(false) }
                ahead.minByOrNull { it.assessmentDate } ?: same.maxByOrNull { it.assessmentDate }!!
            }

    private fun label(kind: String): String = if (kind.equals("cat", ignoreCase = true)) "CAT" else kind.replaceFirstChar { it.uppercase() }

    /** The same work: both a CAT (with the same number when both say one), or the assessment's title names it. */
    private fun sameWork(label: String, d: CachedAssessment): Boolean {
        val a = label.lowercase(Locale.ROOT)
        val b = "${d.kind} ${d.title.orEmpty()}".lowercase(Locale.ROOT)
        val catA = CAT_NUMBER.find(a)?.groupValues?.get(1)
        val catB = CAT_NUMBER.find(b)?.groupValues?.get(1)
        if (catA != null && catB != null) return catA == catB
        val aCat = a.contains("cat") || a.contains("test")
        val bCat = b.contains("cat") || b.contains("test")
        return (aCat && bCat) || (d.title != null && d.title.lowercase(Locale.ROOT).contains(a.substringBefore(" (")))
    }

    /** A day its own words name ("COSC 435 CAT/test Monday"): said back as a question, never taken as the date (2026-10-20). */
    private val WEEKDAY_SAID = Regex("""\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")

    /**
     * A day named in undated coursework ("COSC 435 CAT/test Monday"), worked out in code (the UI brief §4e): the next such
     * day from [today] (today when it is that day), and the word it came from. Only ever shown to confirm, never assumed.
     */
    fun inferredDay(c: Coursework, today: LocalDate): Pair<LocalDate, String>? {
        if (c.due != null) return null
        val said = WEEKDAY_SAID.find("${c.title} ${c.brief}".lowercase(Locale.ROOT))?.value ?: return null
        val dow = java.time.DayOfWeek.valueOf(said.uppercase(Locale.ROOT))
        return today.with(java.time.temporal.TemporalAdjusters.nextOrSame(dow)) to said.replaceFirstChar { it.uppercase() }
    }

    /** "30 marks · no due date yet" / "due Fri 2 Oct · in 3 days" / "due today 17:00" / "was due Mon". */
    fun meta(c: Coursework, now: LocalDateTime): String {
        val parts = mutableListOf<String>()
        if (c.group) parts += "group"
        c.marks?.let { parts += "$it marks" }
        parts += dueText(c, now)
        return parts.joinToString(" · ")
    }

    fun dueText(c: Coursework, now: LocalDateTime): String {
        val due = c.due ?: return if (WEEKDAY_SAID.containsMatchIn("${c.title} ${c.brief}".lowercase(Locale.ROOT))) "" else "no due date yet"
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), due.toLocalDate())
        val clock = if (due.toLocalTime() == LocalTime.of(23, 59)) "" else " " + "%02d:%02d".format(due.hour, due.minute)
        val day = due.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        return when {
            days < 0 -> "was due $day"
            days == 0L -> "due today$clock"
            days == 1L -> "due tomorrow$clock"
            days < 7 -> "due $day$clock · in $days days"
            else -> "due $day ${due.dayOfMonth} ${due.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} · in $days days"
        }
    }

    /**
     * What revision aims at when no dated assessment is near: the coursework due soonest, else
     * the undated work worth the most — "COSC 435 CAT 1 (individual) (no due date yet)".
     */
    fun focus(open: List<Coursework>, now: LocalDateTime): String? =
        open.firstOrNull { it.due == null || !it.due.isBefore(now) }?.let { "${it.unit} ${shortLabel(it.label)}" + (it.due?.let { _ -> " (${dueText(it, now)})" } ?: "") }

    /** "CAT/test Tuesday" → "CAT", "CAT 1 (individual)" → "CAT 1": the kind of work, for a block's title. */
    fun shortLabel(label: String): String =
        Regex("""(?i)\b(cat\s?\d?|assignment|project|presentation|exam|test|quiz|report|lab|practical|proposal)\b""").find(label)?.value?.let { w -> if (w.lowercase().startsWith("cat")) w.uppercase() else w.replaceFirstChar { it.uppercase() } } ?: label.take(24)

    /**
     * A line for a class of [unit] today: the work open for that unit — the moment to ask for a
     * due date is the class itself. Null when nothing is open for it.
     */
    fun classNote(open: List<Coursework>, unit: String, now: LocalDateTime): String? {
        val mine = open.filter { it.unit.equals(unit, ignoreCase = true) }
        if (mine.isEmpty()) return null
        val undated = mine.filter { it.due == null }
        return when {
            undated.isNotEmpty() -> "${undated.joinToString(" and ") { it.label }} is open with no due date — ask in class."
            else -> mine.joinToString("; ") { "${it.label} ${dueText(it, now)}" }.replaceFirstChar { it.uppercase() } + "."
        }
    }

    /** HOME's one line: "2 CATS OPEN · COSC 435 · COSC 434", with the nearest due date when there is one. */
    fun homeLine(open: List<Coursework>, now: LocalDateTime): String? {
        if (open.isEmpty()) return null
        val cats = open.count { it.isCat }
        val what =
            when {
                cats == open.size -> if (cats == 1) "1 CAT OPEN" else "$cats CATS OPEN"
                open.size == 1 -> "1 PIECE OF COURSEWORK OPEN"
                else -> "${open.size} PIECES OF COURSEWORK OPEN"
            }
        val next = open.firstOrNull { it.due != null && !it.due.isBefore(now) }?.let { "${it.unit} ${dueText(it, now)}" }
        return (listOf(what) + (next?.let { listOf(it) } ?: open.map { it.unit }.distinct().take(3))).joinToString(" · ")
    }

    /** The morning brief's words: "2 CATs open: COSC 435 (no due date yet), COSC 434 (no due date yet)". */
    fun briefLine(open: List<Coursework>, now: LocalDateTime): String? {
        if (open.isEmpty()) return null
        val cats = open.count { it.isCat }
        val what = if (cats == open.size) (if (cats == 1) "1 CAT open" else "$cats CATs open") else "${open.size} coursework open"
        return "$what: " + open.take(3).joinToString(", ") { "${it.unit} (${dueText(it, now)})" }
    }

    /**
     * When a due date is set, the moments it rings: the evening before at 19:00 and, on the day,
     * two hours before a timed deadline or at 08:00. Only the moments still ahead.
     */
    fun reminderMoments(due: LocalDateTime, now: LocalDateTime): List<LocalDateTime> {
        val eveningBefore = due.toLocalDate().minusDays(1).atTime(19, 0)
        val onTheDay = if (due.toLocalTime() == LocalTime.of(23, 59)) due.toLocalDate().atTime(8, 0) else due.minusHours(2)
        return listOf(eveningBefore, onTheDay).filter { it.isAfter(now) }.distinct().sorted()
    }
}
