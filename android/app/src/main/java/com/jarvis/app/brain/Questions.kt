package com.jarvis.app.brain

import android.content.Context
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Skye asks for what it needs to know (2026-10-13, Brian: "those should be asked by Jarvis and reasoned by him cause you
 * won't always be around … let's say i want to give Jarvis to a friend … will we always use you to put the data in?
 * no, it should be a self-sustaining ecosystem").
 *
 * One question at a time, on HOME, only when it would change something Skye does (a December plan needs to know which
 * unit is a project), never in class or at night, at most two a day. "Later" brings it back tomorrow; an answer is kept
 * and read by what it is about. Anyone's phone starts empty and fills itself this way.
 */
object Questions {
    enum class Kind { ONE, MANY }

    data class Question(
        val id: String,
        val ask: String,
        /** Why Skye asks: shown small, so the question is never a form for its own sake. */
        val why: String,
        val kind: Kind,
        val options: List<String>,
        /** For MANY: how many may be picked. */
        val max: Int = 2,
    )

    @Serializable
    data class Answer(val values: List<String>, val at: Long)

    const val PROJECT = "study.project"
    const val WORRIES = "study.worries"
    const val SESSION = "study.session"
    const val GAMING = "life.gaming"
    const val EXAMS = "study.exams_start"

    /** "It depends on the day": sessions are worked out from the day itself. */
    const val DEPENDS = "It depends on the day"
    const val NONE = "None"

    private const val PREFS = "skye_questions"
    private const val KEY = "answers"
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = MapSerializer(String.serializer(), Answer.serializer())

    fun answers(context: Context): Map<String, Answer> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    fun answer(context: Context, id: String, values: List<String>, nowMs: Long = System.currentTimeMillis()) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(KEY, json.encodeToString(ser, answers(context) + (id to Answer(values, nowMs)))).putLong("asked:${LocalDate.now()}", p.getLong("asked:${LocalDate.now()}", 0) + 1).commit()
        // What he said is what Skye knows from now on (Learner).
        Learner.forget()
    }

    /** "Later": not before tomorrow. */
    fun later(context: Context, id: String, day: LocalDate) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString("later:$id", day.plusDays(1).toString()).putLong("asked:$day", p.getLong("asked:$day", 0) + 1).apply()
    }

    private fun laterUntil(context: Context, id: String): LocalDate? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("later:$id", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun askedToday(context: Context, day: LocalDate): Long = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("asked:$day", 0)

    /** Every question that matters now, in the order worth asking; what is answered is left out. */
    fun bank(units: List<String>, day: LocalDate, answered: Set<String>): List<Question> {
        val out = mutableListOf<Question>()
        val season = ExamSeason.inSeason(day) || day.isBefore(ExamSeason.CATS_FROM)
        if (units.size >= 2 && season) {
            out += Question(PROJECT, "Which of your units is a project, not an exam?", "So your December plan doesn't revise it like an exam.", Kind.MANY, units + NONE, max = 2)
            out += Question(WORRIES, "Which units worry you most?", "They get more sittings in your plan.", Kind.MANY, units, max = 2)
            out += Question(EXAMS, "When do your exams usually start?", "Your plan ramps up three weeks before.", Kind.ONE, listOf("1 Dec", "7 Dec", "9 Dec", "14 Dec", "Not sure"))
            out += Question(SESSION, "How long can you focus in one sitting?", "Each sitting is planned that long.", Kind.ONE, listOf("60 min", "90 min", "2 hours", DEPENDS))
        }
        out += Question(GAMING, "When do you usually game?", "So study and offers keep out of it.", Kind.MANY, listOf("Afternoons", "Evenings", "Late nights", "Weekends", "I don't"), max = 3)
        return out.filter { it.id !in answered }
    }

    /** The one question for now, or null: awake, out of class and the night, at most two a day. */
    fun next(context: Context, units: List<String>, now: ZonedDateTime, awake: Boolean, inClass: Boolean): Question? {
        if (!awake || inClass || now.hour !in 8..21) return null
        val day = now.toLocalDate()
        if (askedToday(context, day) >= 2) return null
        val answered = answers(context).keys
        // What his own data leaves unexplained comes first (Learner, 2026-10-13); then the bank.
        return (Learner.questions(context) + bank(units, day, answered)).filter { it.id !in answered }
            .firstOrNull { q -> laterUntil(context, q.id)?.let { !day.isBefore(it) } ?: true }
    }

    // --- what the answers mean -----------------------------------------------------------------

    /** The plan's settings from his answers; defaults where he has not said. */
    fun studySettings(a: Map<String, Answer>): StudyPlan.Settings {
        val project = a[PROJECT]?.values?.filter { it != NONE }?.toSet() ?: emptySet()
        val worries = a[WORRIES]?.values?.toSet().orEmpty()
        val minutes =
            when (a[SESSION]?.values?.firstOrNull()) {
                "60 min" -> 60
                "90 min" -> 90
                "2 hours" -> 120
                else -> null // not said, or "it depends": the day decides
            }
        return StudyPlan.Settings(project = project, worries = worries, sessionMinutes = minutes)
    }

    /** When his exams start, from his answer; null when not said or not sure. */
    fun examsStart(a: Map<String, Answer>, year: Int): LocalDate? =
        a[EXAMS]?.values?.firstOrNull()?.let { Regex("""^(\d{1,2}) Dec$""").find(it)?.groupValues?.get(1)?.toIntOrNull() }?.let { LocalDate.of(year, 12, it) }

    /** The hours he games, from his answer: never placed over by a study sitting. */
    fun gamingHours(a: Map<String, Answer>): Set<Int> =
        a[GAMING]?.values.orEmpty().flatMap {
            when (it) {
                "Afternoons" -> 13..16
                "Evenings" -> 18..21
                "Late nights" -> 22..23
                else -> IntRange.EMPTY
            }
        }.toSet()
}
