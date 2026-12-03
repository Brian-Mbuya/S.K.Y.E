package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.sensors.MoneyInsight

/** Which tab a recommendation belongs to (Brian's spec §8). */
enum class RecScope { TASKS, MONEY, BODY }

/** How sure Skye is, and what that weighs in the score. */
enum class Certainty(val weight: Double) { CERTAIN(1.0), LIKELY(0.7), GUESS(0.3) }

/**
 * One recommendation (spec §8): built from what Skye already decides, its interventions and its money reading, never from a
 * model. [title] ≤ 48 and [why] ≤ 140 characters, cut in code; at least one evidence chip or it is not made.
 */
data class Recommendation(
    /** Stable per situation: the dedupe key. */
    val id: String,
    val scope: RecScope,
    val title: String,
    val why: String,
    val evidence: List<String>,
    val certainty: Certainty,
    /** 0..3, 3 = a real consequence if ignored today. */
    val severity: Int,
    /** 0..3, 3 = act within about two hours. */
    val urgency: Int,
    /** Up to two, labels ≤ 12 characters: the intervention's own answers. */
    val actions: List<InterventionAction>,
    val expiresAt: Long,
    val createdAt: Long,
    /** The intervention it came from, whose answers [actions] are. */
    val interventionId: String? = null,
) {
    val score: Double
        get() = severity * urgency * certainty.weight

    /** Worth HOME (spec §8): a score of at least 4, and not a guess. */
    val critical: Boolean
        get() = score >= 4.0 && certainty != Certainty.GUESS
}

object Recommendations {
    const val TITLE_MAX = 48
    const val WHY_MAX = 140
    const val LABEL_MAX = 12
    const val HOME_MAX = 2

    private fun cut(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1).trimEnd() + "…"

    /** The tab an intervention speaks for. Briefs and plan adjustments are not recommendations. */
    fun scopeOf(type: String): RecScope? =
        when (type) {
            Intervention.TYPE_BUDGET -> RecScope.MONEY
            Intervention.TYPE_BODY, Intervention.TYPE_WATCH -> RecScope.BODY
            Intervention.TYPE_CLASS, Intervention.TYPE_REMINDER, Intervention.TYPE_TASK, Intervention.TYPE_CHANGE, Intervention.TYPE_ERRAND,
            Intervention.TYPE_ROUTINE, Intervention.TYPE_SUGGEST, Intervention.TYPE_RAIN -> RecScope.TASKS
            else -> null
        }

    private fun urgencyOf(u: Urgency) =
        when (u) {
            Urgency.URGENT -> 3
            Urgency.HIGH -> 2
            Urgency.NORMAL -> 1
            else -> 0
        }

    /** What an intervention's own words and state say, as chips: "CLASS 13:00", "M-PESA", "WATCH". */
    private fun evidence(i: Intervention): List<String> {
        val clock = (i.startsAt ?: i.leaveAt)?.let { "%02d:%02d".format(it.hour, it.minute) }
        val src =
            when (i.type) {
                Intervention.TYPE_BUDGET -> "M-PESA"
                Intervention.TYPE_BODY, Intervention.TYPE_WATCH -> "WATCH"
                Intervention.TYPE_CLASS -> "TIMETABLE"
                Intervention.TYPE_CHANGE -> "MSG"
                Intervention.TYPE_RAIN -> "FORECAST"
                Intervention.TYPE_REMINDER -> "REMINDER"
                else -> i.type
            }
        return listOfNotNull(listOfNotNull(src, clock).joinToString(" "), i.currentPlace?.let { "AT ${it.uppercase().replace('_', ' ')}" }).map { cut(it, 18) }
    }

    /**
     * Every recommendation for now: one per open intervention a tab speaks for, plus the money tips with their numbers.
     * Certainty: a held "ask" or an unconfirmed reading is a guess; a money tip on under two weeks of data is a guess, else
     * likely; a deterministic intervention (a class, a reminder, the budget) is certain.
     */
    fun of(interventions: List<Intervention>, insight: MoneyInsight?, nowMs: Long): List<Recommendation> {
        val out = mutableListOf<Recommendation>()
        for (i in interventions) {
            if (i.resolved || i.urgency == Urgency.NONE) continue
            val scope = scopeOf(i.type) ?: continue
            val ev = evidence(i)
            if (ev.isEmpty()) continue
            val guess = i.status == "ASK" || i.status == "PROPOSED" || i.title.startsWith("Unconfirmed")
            out +=
                Recommendation(
                    id = "rec:${i.id}",
                    scope = scope,
                    // Whole, never cut with "…" (2026-12-01, Brian: "every message can be read fully").
                    title = i.title,
                    why = i.body.ifBlank { i.why.firstOrNull().orEmpty() },
                    evidence = ev,
                    certainty = if (guess) Certainty.GUESS else Certainty.CERTAIN,
                    severity = (i.level - 1).coerceIn(0, 3),
                    urgency = urgencyOf(i.urgency),
                    actions = i.actions.filter { it != InterventionAction.DISMISS && it.label.length <= LABEL_MAX }.take(2),
                    expiresAt = (i.startsAt?.toInstant()?.toEpochMilli() ?: (nowMs + 6 * 3_600_000L)),
                    createdAt = nowMs,
                    interventionId = i.id,
                )
        }
        insight?.let { m ->
            val sure = if (m.sampleDays >= 14) Certainty.LIKELY else Certainty.GUESS
            m.tips.forEachIndexed { n, tip ->
                out +=
                    Recommendation(
                        id = "rec:money-tip:${tip.take(24).hashCode()}",
                        scope = RecScope.MONEY,
                        title = tip.substringBefore(". ").let { if (it.length < tip.length) "$it." else it },
                        why = tip.substringAfter(". ", "").trim(),
                        evidence = listOf("M-PESA ${m.sampleDays} DAYS"),
                        certainty = sure,
                        severity = 1,
                        urgency = 0,
                        actions = emptyList(),
                        expiresAt = nowMs + 24 * 3_600_000L,
                        createdAt = nowMs - n,
                    )
            }
        }
        return out.distinctBy { it.id }
    }

    /** What HOME and each tab show (spec §8): the top critical items on HOME, the rest by score in their tab, never both. */
    data class Placed(val home: List<Recommendation>, val tabs: Map<RecScope, List<Recommendation>>, val promoted: Map<RecScope, Int>)

    /**
     * Body and money's own seat on HOME (2026-11-15, Brian: "the recommendations are hidden on their pages and they never
     * come up on the home screen"). Their scores never reached [Recommendation.critical]: a short night or a large spend
     * is level 1–2, so severity × urgency stayed under 4 and every one sat in its tab. Now one BODY or MONEY item that
     * he can act on (an answer that changes the day: "Cap today", "Earlier bed") or that is both serious and timely
     * takes a seat of its own, beside the two critical ones. Tips (urgency 0) and guesses stay in the tab.
     */
    fun lifeWorthy(r: Recommendation): Boolean =
        (r.scope == RecScope.BODY || r.scope == RecScope.MONEY) && r.certainty != Certainty.GUESS &&
            (r.actions.isNotEmpty() || (r.severity >= 1 && r.urgency >= 1))

    fun place(all: List<Recommendation>, hidden: Set<String>, nowMs: Long): Placed {
        val live = all.filter { it.id !in hidden && it.expiresAt > nowMs }
        val order = compareByDescending<Recommendation> { it.score }.thenByDescending { it.actions.size }.thenBy { it.expiresAt }
        val critical = live.filter { it.critical }.sortedWith(order).take(HOME_MAX)
        val life = if (critical.any { it.scope != RecScope.TASKS }) null else live.filter { it !in critical && lifeWorthy(it) }.sortedWith(order).firstOrNull()
        val home = critical + listOfNotNull(life)
        val rest = live - home.toSet()
        val tabs = RecScope.entries.associateWith { s -> rest.filter { it.scope == s }.sortedWith(compareByDescending<Recommendation> { it.score }.thenBy { it.expiresAt }) }
        return Placed(home, tabs, home.groupingBy { it.scope }.eachCount())
    }
}

/**
 * His answers to recommendations, on the phone (spec §8: snooze 3 h, "Not useful" hides it 7 days and is logged). A small
 * file, not Room: the ids and until when, nothing else.
 */
object RecFeedback {
    private const val PREFS = "rec_feedback"
    const val SNOOZE_MS = 3 * 3_600_000L
    const val NOT_USEFUL_MS = 7 * 24 * 3_600_000L

    fun hidden(context: Context, nowMs: Long): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.filter { (_, v) -> (v as? Long ?: 0L) > nowMs }.keys

    fun snooze(context: Context, id: String, nowMs: Long) = put(context, id, nowMs + SNOOZE_MS)

    fun notUseful(context: Context, id: String, nowMs: Long) = put(context, id, nowMs + NOT_USEFUL_MS)

    private fun put(context: Context, id: String, until: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(id, until).apply()
    }
}
