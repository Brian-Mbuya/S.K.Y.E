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
        val project: Set<String> = setOf("COSC 482"),
        val worries: Set<String> = emptySet(),
        val sessionMinutes: Int = 90,
    )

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
            val exam = exams[unit] ?: FINALS
            val toExam = ChronoUnit.DAYS.between(day, exam).coerceAtLeast(0)
            val near = if (toExam <= 21) (21 - toExam) / 3.0 else 0.0
            val worry = if (unit in settings.worries) 1.5 else 1.0
            return (since.coerceAtMost(14.0) + near) * worry
        }
        return revise.map { it to score(it) }.filter { it.second >= 0 }.sortedByDescending { it.second }.take(count).map { it.first }
    }

    /** "COSC 435 — 9 days since you last revised it · finals in 49 days", for the day's revision block. */
    fun focus(unit: String, history: List<Session>, day: LocalDate): String {
        val last = history.filter { it.unit == unit }.mapNotNull { runCatching { LocalDate.parse(it.day) }.getOrNull() }.filter { it.isBefore(day) }.maxOrNull()
        val since = last?.let { "${ChronoUnit.DAYS.between(it, day)} days since you last revised it" } ?: "not revised yet"
        return listOfNotNull(unit, since, ExamSeason.line(day)).joinToString(" · ")
    }
}
