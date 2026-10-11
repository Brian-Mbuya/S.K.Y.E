package com.jarvis.app.study

import android.content.Context
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.Activity
import com.jarvis.app.brain.AttentionState
import com.jarvis.app.brain.ExamSeason
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.data.remote.DrillCard
import com.jarvis.app.data.remote.DrillNextIn
import com.jarvis.app.data.remote.DrillSelfIn
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Revision on the wrist (2026-10-11, Brian: "include the watch too … make him smart"). In exam season,
 * at a free moment, the watch buzzes with one short question from his past papers. Its buttons, while
 * the card is up: ⏭ shows the answer, ▶ "got it", ⏮ "missed it" — and the spaced-repetition schedule
 * moves with his word. The answer side is only ever one a reference backs (the Dell builds it; no
 * reference, no card), because a wrong card teaches him wrong.
 *
 * A few a day, far apart, never in class, at church, in the library's quiet, at the gym, asleep, or
 * over something already on the wrist. Off in Settings.
 */
object WristCards {
    private const val TAG = "jarvis.wristcards"
    private const val PREFS = "jarvis_wrist_cards"
    const val PER_DAY = 3
    const val APART_MS = 90 * 60_000L

    /** A card unanswered this long is let go (counted as shown, never as missed). */
    const val LIVE_MS = 30 * 60_000L

    private val json = Json { ignoreUnknownKeys = true }

    data class Facts(
        val nowMs: Long,
        val hour: Int,
        val today: LocalDate,
        val enabled: Boolean,
        val watchLinked: Boolean,
        val shownToday: Int,
        val lastShownAt: Long?,
        val cardLive: Boolean,
        val wristBusy: Boolean,
        val quiet: Boolean,
        val activity: Activity,
        val asleep: Boolean,
        val attention: AttentionState,
        val examSoon: Boolean,
    )

    /** Whether to put a card on the wrist now, and why not when not. Pure. */
    fun due(f: Facts): String? =
        when {
            !f.enabled -> "off"
            !f.watchLinked -> "watch not linked"
            !f.examSoon -> "not exam season"
            f.hour !in 8..20 -> "outside 08:00-21:00"
            f.asleep -> "asleep"
            f.quiet -> "somewhere quiet"
            f.activity == Activity.IN_CLASS || f.activity == Activity.EXERCISING -> "busy: ${f.activity.name.lowercase()}"
            f.attention == AttentionState.BUSY || f.attention == AttentionState.UNAVAILABLE -> "not a good moment"
            f.cardLive -> "a card is up"
            f.wristBusy -> "something else is on the wrist"
            f.shownToday >= PER_DAY -> "$PER_DAY today already"
            f.lastShownAt != null && f.nowMs - f.lastShownAt < APART_MS -> "too soon after the last"
            else -> null
        }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("on", on).apply()
        if (!on) clear(context)
    }

    /** The card on the wrist now, if one is up and not too old. */
    fun live(context: Context, nowMs: Long = System.currentTimeMillis()): DrillCard? {
        val p = prefs(context)
        val at = p.getLong("shownAt", 0L)
        if (nowMs - at !in 0..LIVE_MS) return null
        return p.getString("card", null)?.let { runCatching { json.decodeFromString<DrillCard>(it) }.getOrNull() }
    }

    private fun clear(context: Context) = prefs(context).edit().remove("card").remove("shownAt").apply()

    private fun shownToday(context: Context, today: LocalDate): Int =
        prefs(context).getString("day", null)?.takeIf { it == today.toString() }?.let { prefs(context).getInt("count", 0) } ?: 0

    /** Each worker tick: put a card on the wrist when [due] says so. */
    suspend fun tick(app: JarvisApp, ctx: JarvisContext, quiet: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val c = app.container
        val today = ctx.now.toLocalDate()
        val facts =
            Facts(
                nowMs = nowMs,
                hour = ctx.now.hour,
                today = today,
                enabled = enabled(app),
                watchLinked = c.watch.linked,
                shownToday = shownToday(app, today),
                lastShownAt = prefs(app).getLong("shownAt", 0L).takeIf { it > 0 },
                cardLive = live(app, nowMs) != null,
                wristBusy = com.jarvis.app.watch.WatchControls.live(ctx.interventions) != null || com.jarvis.app.notifications.AlarmService.ringing.value != null,
                quiet = quiet,
                activity = ctx.assessment.activity.value,
                asleep = ctx.assessment.asleep,
                attention = ctx.attention.value,
                examSoon = ExamSeason.inSeason(today) || ctx.deadlines.any { d -> runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull()?.let { !it.isBefore(today) && it.isBefore(today.plusDays(21)) } == true },
            )
        val why = due(facts)
        if (why != null) return
        val token = c.settings.token.first()
        if (token.isNullOrBlank()) return
        val card = runCatching { c.api(c.settings.baseUrl.first()).drillCard("Bearer $token", DrillNextIn()) }.getOrElse {
            Log.i(TAG, "no card: ${it.message}")
            // Not asked again for a while: an unreachable Dell is not a reason to try every tick.
            prefs(app).edit().putLong("shownAt", nowMs - LIVE_MS).apply()
            return
        }
        prefs(app).edit()
            .putString("card", json.encodeToString(card))
            .putLong("shownAt", nowMs)
            .putString("day", today.toString())
            .putInt("count", shownToday(app, today) + 1)
            .apply()
        c.watch.tell("Quiz · ${card.unit ?: "revision"}", card.text)
        c.watch.status("Q · ${card.unit ?: "quiz"} · ${card.marks} marks", "⏭ answer · ▶ got it · ⏮ missed")
        c.watch.buzz()
        com.jarvis.app.brain.EventLog.record(c.database, com.jarvis.app.brain.EventType.WATCH_ACTION, card.questionId, mapOf("did" to "card_shown", "unit" to (card.unit ?: "")))
    }

    /** ⏭ on the wrist: the answer side. */
    fun reveal(app: JarvisApp): Boolean {
        val card = live(app) ?: return false
        app.container.watch.tell("Answer", card.answer)
        return true
    }

    /** ▶ or ⏮: his own verdict, sent to the schedule; the card is done. */
    suspend fun mark(app: JarvisApp, correct: Boolean): Boolean {
        val card = live(app) ?: return false
        clear(app)
        val c = app.container
        val token = c.settings.token.first()
        val sent =
            !token.isNullOrBlank() &&
                runCatching { c.api(c.settings.baseUrl.first()).drillSelf("Bearer $token", DrillSelfIn(card.questionId, correct)) }.isSuccess
        c.watch.tell("Jarvis", if (correct) "Noted — it comes back later." else "Noted — it comes back sooner.")
        com.jarvis.app.brain.EventLog.record(c.database, com.jarvis.app.brain.EventType.WATCH_ACTION, card.questionId, mapOf("did" to if (correct) "card_got" else "card_missed", "sent" to sent))
        return true
    }
}
