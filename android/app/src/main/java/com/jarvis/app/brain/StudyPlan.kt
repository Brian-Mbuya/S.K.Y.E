package com.jarvis.app.brain

import android.content.Context
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * His December revision (2026-10-13, Brian: "I have 6 other units to revise cause in December … use all those research
 * studies for best time to study in a day … structure my study plan around gym, gaming, classes, if the strike ends,
 * sleep and all my other tasks … one or two sessions per day not more than that").
 *
 * What the research behind it says, in short, and what each part here does with it:
 *  - Spacing beats massing (the spacing effect; Cepeda et al. 2006): each unit comes back every few days, never all at
 *    once — the unit picked today is the one longest untouched, weighted by how near its exam is and whether he named it
 *    a worry.
 *  - Interleaving units across days helps exams that mix topics (Rohrer & Taylor 2007): two sessions in a day are two
 *    different units.
 *  - Attention holds for about 90 minutes before it needs a break (ultradian rhythm; Kleitman): sessions are 90 minutes
 *    unless he says otherwise; never more than two a day, as he asked.
 *  - Late morning and late afternoon are when young adults focus best and the after-lunch dip is worst (circadian
 *    alertness; Schmidt et al. 2007): the first session is placed from 10:00, a second from 16:00 — never at night, and
 *    only where he studies (the library or Hillside).
 *  - Exercise before learning helps memory (Roig et al. 2013): on a gym day the session follows the gym when it can.
 *  - Sleep consolidates what was studied (Walker 2008): nothing is placed into his sleep, and the last session ends well
 *    before bed.
 *
 * Sessions per day: one in the run-up, two in the last three weeks before the finals, none on a day he is unwell.
 */
object StudyPlan {
    /** What he has said about his units; the project is not revised for an exam. */
    data class Settings(
        val project: Set<String> = emptySet(),
        val worries: Set<String> = emptySet(),
        /** His sitting length; null: the day decides ("my condition isn't fixed", 2026-10-13). */
        val sessionMinutes: Int? = null,
    )

    /** How the day finds him, for how many sittings and how long. */
    data class Condition(
        val lastNightMinutes: Int? = null,
        val usualNightMinutes: Int? = null,
        /** Why he is home today, when he said (HomeWhy). */
        val homeWhy: HomeWhy.Reason? = null,
        /** Free time left today, minutes. */
        val freeMinutes: Int? = null,
    )

    /** Sittings and their length for today: the season's count, bent by how he slept, how he is and his free time. */
    fun today(day: LocalDate, c: Condition, settings: Settings): Pair<Int, Int> {
        val base = sessionsOn(day)
        if (base == 0 || c.homeWhy == HomeWhy.Reason.UNWELL) return 0 to 0
        val tired = c.lastNightMinutes != null && c.lastNightMinutes < (c.usualNightMinutes ?: 7 * 60) - 90
        val free = c.freeMinutes
        var count = base
        // Time on his hands and slept well: a second sitting even in the run-up ("when I have time").
        if (free != null && free >= 6 * 60 && !tired) count = 2
        if (tired) count = minOf(count, 1)
        if (free != null && free < 120) count = minOf(count, 1)
        if (free != null && free < 75) count = 0
        val minutes = settings.sessionMinutes ?: when {
            tired -> 60
            free != null && free >= 6 * 60 -> 120
            else -> 90
        }
        return count.coerceIn(0, 2) to minutes
    }

    /**
     * The units weighted up in his December plan (the master roadmap's M8, which he approved: "464 and 428 weighted up"),
     * a third heavier — until he answers "which units worry you most?", whose answer replaces this.
     */
    val HEAVY = setOf("COSC 464", "COSC 428")
    const val HEAVY_WEIGHT = 1.3

    /** When the finals begin, and the run-up in which two sessions a day are planned. */
    val FINALS: LocalDate = ExamSeason.FINALS_FROM
    const val TWO_A_DAY_DAYS = 21L

    @Serializable
    data class Session(val unit: String, val day: String)

    private const val PREFS = "jarvis_study_plan"
    private const val KEY = "sessions"
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Session.serializer())

    fun history(context: Context): List<Session> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    /** A sitting he took (or sat) for [unit] on [day]. */
    fun record(context: Context, unit: String, day: LocalDate) {
        val kept = (history(context) + Session(unit, day.toString())).distinct().takeLast(300)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(ser, kept)).apply()
    }

    /** How many sittings [day] gets: none out of season, one in the run-up, two in the last three weeks. */
    fun sessionsOn(day: LocalDate): Int =
        when {
            !ExamSeason.inSeason(day) || day.isAfter(ExamSeason.FINALS_UNTIL) -> 0
            ChronoUnit.DAYS.between(day, FINALS) <= TWO_A_DAY_DAYS -> 2
            else -> 1
        }

    /**
     * The units for [day], best first, at most [count]: the one longest untouched, nearer exams first, his worries
     * counting half again. [exams] are the units' exam days when the timetable gives them (else the finals' first day).
     */
    fun pick(
        units: List<String>,
        history: List<Session>,
        day: LocalDate,
        settings: Settings = Settings(),
        exams: Map<String, LocalDate> = emptyMap(),
        count: Int = sessionsOn(day),
    ): List<String> {
        if (count <= 0) return emptyList()
        val revise = units.map { it.uppercase() }.distinct().filter { it !in settings.project }
        fun score(unit: String): Double {
            val last = history.filter { it.unit == unit }.mapNotNull { runCatching { LocalDate.parse(it.day) }.getOrNull() }.filter { !it.isAfter(day) }.maxOrNull()
            val since = last?.let { ChronoUnit.DAYS.between(it, day).toDouble() } ?: 14.0
            if (last == day) return -1.0 // done today already
            // A CAT announced for the unit pulls it forward as it nears ("the one with the cat takes more priority as
            // it approaches", 2026-10-13); else its exam, else the finals' first day.
            val exam = exams[unit] ?: FINALS
            val toExam = ChronoUnit.DAYS.between(day, exam).coerceAtLeast(0)
            val near = if (toExam <= 21) (21 - toExam) / (if (exam.isBefore(FINALS)) 1.5 else 3.0) else 0.0
            val worry = if (unit in settings.worries) 1.5 else if (settings.worries.isEmpty() && unit in HEAVY) HEAVY_WEIGHT else 1.0
            return (since.coerceAtMost(14.0) + near) * worry
        }
        return revise.map { it to score(it) }.filter { it.second >= 0 }.sortedByDescending { it.second }.take(count).map { it.first }
    }

    /** His units from the timetable (not a chat's events or his weekly blocks). */
    fun unitsOf(slots: List<com.jarvis.app.data.local.CachedSlot>): List<String> =
        slots.filterNot { it.id.startsWith("event:") || it.id.startsWith("weekly:") }.map { it.courseCode.uppercase() }.filter { Regex("""^[A-Z]{3,4} \d{3}$""").matches(it) }.distinct().sorted()

    /** "COSC 435 — 9 days since you last revised it · finals in 49 days", for the day's revision block. */
    fun focus(unit: String, history: List<Session>, day: LocalDate): String {
        val last = history.filter { it.unit == unit }.mapNotNull { runCatching { LocalDate.parse(it.day) }.getOrNull() }.filter { it.isBefore(day) }.maxOrNull()
        val since = last?.let { "${ChronoUnit.DAYS.between(it, day)} days since you last revised it" } ?: "not revised yet"
        return listOfNotNull(unit, since, ExamSeason.line(day)).joinToString(" · ")
    }
}
