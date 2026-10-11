package com.jarvis.app.study

import com.jarvis.app.data.remote.DrillAsked
import com.jarvis.app.data.remote.DrillGradeIn
import com.jarvis.app.data.remote.DrillGraded
import com.jarvis.app.data.remote.DrillNextIn
import com.jarvis.app.di.AppContainer
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.flow.first

/**
 * Revision drills (2026-10-11, Brian: "currently I need him mainly for school work"). "quiz me on 434"
 * asks a question from his own past papers (496 of them were on the Dell, never once asked); his next
 * line is his answer; the Dell's model marks it like an examiner and the spaced-repetition schedule
 * moves with it; the next question follows until he says "stop". With no unit named, the unit of his
 * nearest CAT or exam is drilled.
 *
 * The sitting is held in memory only: one question at a time, what was asked (so it is not asked
 * again), and the running score.
 */
object Drill {
    data class Sitting(val unit: String?, val current: DrillAsked, val asked: List<String>, val score: Int, val marks: Int, val count: Int)

    @Volatile
    var sitting: Sitting? = null
        private set

    val active: Boolean get() = sitting != null

    private val START =
        Regex("""^(?:jarvis[,]?\s+)?(?:quiz|test|drill|examine|revise with)\s+me(?:\s+(?:on|in|for|about))?\s*(.*?)[.!?]*$|^(?:start\s+)?(?:a\s+)?(?:quiz|revision quiz|past papers?)(?:\s+(?:on|in|for))?\s*(.*?)[.!?]*$""")
    private val STOP = Regex("""^(?:stop|end|enough|done|quit|exit|finish)(?:\s+(?:the\s+)?(?:quiz|drill|revision|test|questions))?[.!]*$""")
    private val SKIP = Regex("""^(?:skip|next|pass|another)(?:\s+(?:one|question))?[.!]*$""")
    private val UNIT = Regex("""\b(?:[a-z]{3,4}\s?)?(\d{3})\b""")

    /** "quiz me on 434" → "434"; "quiz me" → ""; anything else → null. */
    fun startOf(line: String): String? {
        val m = START.matchEntire(line.trim().lowercase(Locale.ROOT)) ?: return null
        val rest = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
        if (rest.isEmpty()) return ""
        return UNIT.find(rest)?.groupValues?.get(1) ?: rest.takeIf { it.split(Regex("""\s+""")).size <= 4 }
    }

    fun isStop(line: String): Boolean = STOP.matches(line.trim().lowercase(Locale.ROOT))

    fun isSkip(line: String): Boolean = SKIP.matches(line.trim().lowercase(Locale.ROOT))

    /** The unit of his nearest CAT or exam ahead, when he named none. */
    fun nearestUnit(deadlines: List<Pair<String, LocalDate>>, today: LocalDate): String? =
        deadlines.filter { !it.second.isBefore(today) }.minByOrNull { it.second }?.first

    /** The question, as the card shows it. */
    fun show(a: DrillAsked, n: Int): String =
        "Q$n · ${listOfNotNull(a.unit, "${a.marks} marks", a.why.ifBlank { null }).joinToString(" · ")}\n\n${a.text}\n\nType your answer, “skip”, or “stop”."

    /** His marks, what earned them, what was missed, and the full-marks answer. */
    fun marked(g: DrillGraded): String =
        buildString {
            append("${g.score}/${g.marks}")
            if (g.say.isNotBlank()) append(" — ").append(g.say)
            if (g.got.isNotEmpty()) append("\n✓ ").append(g.got.joinToString("; "))
            if (g.missed.isNotEmpty()) append("\n✗ ").append(g.missed.joinToString("; "))
            if (g.modelAnswer.isNotBlank()) {
                append("\n\nFull marks: ").append(g.modelAnswer)
                // Said plainly when nothing backs it: a wrong model answer must not pass for a fact.
                if (!g.grounded) append("\n(Jarvis's own answer, not from your notes — check it against them.)")
            }
            if (g.fromNotes && g.sources.isNotEmpty()) append("\n(from your notes: ${g.sources.joinToString()})")
        }

    fun summary(s: Sitting): String =
        if (s.count == 0) "Quiz ended — nothing answered." else "Quiz ended — ${s.score}/${s.marks} over ${s.count} question${if (s.count == 1) "" else "s"}. The ones you missed come back first next time."

    private suspend fun api(c: AppContainer): Pair<com.jarvis.app.data.remote.JarvisApi, String>? {
        val token = c.settings.token.first()
        if (token.isNullOrBlank()) return null
        return c.api(c.settings.baseUrl.first()) to "Bearer $token"
    }

    private fun unreachable(e: Throwable): String =
        when {
            e is retrofit2.HttpException && e.code() == 404 -> "No past-paper questions for that unit on the Dell yet, sir."
            e is retrofit2.HttpException && e.code() == 503 -> "The Dell's model is not answering just now, sir; try again in a moment."
            else -> "The Dell is out of reach, sir — quizzes need it to mark your answers."
        }

    /** Start a sitting; the first question, or why there is none. */
    suspend fun begin(c: AppContainer, unit: String?): String {
        val (api, auth) = api(c) ?: return "Sign in to the Dell first, sir: the questions live there."
        return runCatching {
            val a = api.drillNext(auth, DrillNextIn(unit = unit?.ifBlank { null }))
            sitting = Sitting(unit?.ifBlank { null } ?: a.unit, a, listOf(a.questionId), 0, 0, 0)
            show(a, 1)
        }.getOrElse { unreachable(it) }
    }

    /** His line while a sitting is on: an answer to mark, a skip, or the end. */
    suspend fun answer(c: AppContainer, line: String): String {
        val s = sitting ?: return "No quiz is on, sir. Say “quiz me on 434”."
        if (isStop(line)) {
            sitting = null
            return summary(s)
        }
        val (api, auth) = api(c) ?: return "Sign in to the Dell first, sir."
        val graded: DrillGraded? =
            if (isSkip(line)) {
                null
            } else {
                runCatching { api.drillGrade(auth, DrillGradeIn(s.current.questionId, line.take(4000))) }.getOrElse { return unreachable(it) }
            }
        val after = if (graded == null) s else s.copy(score = s.score + graded.score, marks = s.marks + graded.marks, count = s.count + 1)
        val next = runCatching { api.drillNext(auth, DrillNextIn(unit = s.unit, avoid = s.asked)) }.getOrNull()
        val head = graded?.let { marked(it) } ?: "Skipped."
        if (next == null) {
            sitting = null
            return "$head\n\n" + summary(after) + " That was every question I have for it."
        }
        sitting = after.copy(current = next, asked = after.asked + next.questionId)
        return "$head\n\n" + show(next, after.asked.size + 1)
    }

    /** Ends a sitting without a word (the card was closed). */
    fun drop() {
        sitting = null
    }
}
