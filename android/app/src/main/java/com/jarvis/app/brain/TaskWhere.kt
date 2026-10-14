package com.jarvis.app.brain

import android.content.Context
import java.util.Locale

/**
 * Where a task happens (2026-10-14, Brian: "not every task happens at campus, some are online, some are in town and
 * others different places, context matters"). Read from the task's own words, and his pick on its sheet wins. It says
 * what follows: an online task needs no leave time; one in town, at campus, at home or at a study place is said when he
 * gets there (an errand at that place); anywhere is a plain to-do.
 */
object TaskWhere {
    enum class Where(val label: String, val tag: String, val place: String?) {
        ANYWHERE("Anywhere", "", null),
        ONLINE("Online", "ONLINE", null),
        CAMPUS("Campus", "AT CAMPUS", "CAMPUS"),
        TOWN("Town", "IN TOWN", "TOWN"),
        HOME("Home", "AT HOME", "HOME"),
        STUDY("Library", "AT THE LIBRARY", "LIBRARY"),
    }

    private const val PREFS = "skye_task_where"

    private val ONLINE_WORDS = Regex("""\b(online|zoom|google meet|meet\.google|gmeet|teams|webinar|virtual|link|email|e-mail|whatsapp|call|text|reply|answer|submit online|portal|upload|google classroom|elearning|e-learning)\b""")
    private val TOWN_WORDS = Regex("""\b(town|market|buy|shop|supermarket|naivas|quickmart|bank|atm|agent|withdraw|barber|salon|pharmacy|chemist|post office|cyber|print(?:ing)?|photocopy|tailor|stage)\b""")
    private val CAMPUS_WORDS = Regex("""\b(campus|lecture|lecturer|class|lab|practical|department|registrar|finance office|office hours|library card|hostel office|tutorial|cat|exam room)\b""")
    private val STUDY_WORDS = Regex("""\b(library|hillside|revise|revision|study)\b""")
    private val HOME_WORDS = Regex("""\b(home|laundry|wash|cook|clean|iron|room|sweep|dishes)\b""")

    /** From the task's words: online first (a "call" or a "link" is never a trip), then the places. */
    fun infer(title: String, detail: String? = null): Where {
        val low = (title + " " + detail.orEmpty()).lowercase(Locale.ROOT)
        return when {
            ONLINE_WORDS.containsMatchIn(low) -> Where.ONLINE
            STUDY_WORDS.containsMatchIn(low) -> Where.STUDY
            TOWN_WORDS.containsMatchIn(low) -> Where.TOWN
            CAMPUS_WORDS.containsMatchIn(low) -> Where.CAMPUS
            HOME_WORDS.containsMatchIn(low) -> Where.HOME
            else -> Where.ANYWHERE
        }
    }

    /** His pick for [taskId], else what the words say. */
    fun of(context: Context, taskId: String, title: String, detail: String? = null): Where =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(taskId, null)?.let { runCatching { Where.valueOf(it) }.getOrNull() } ?: infer(title, detail)

    fun set(context: Context, taskId: String, where: Where) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(taskId, where.name).apply()
    }
}
