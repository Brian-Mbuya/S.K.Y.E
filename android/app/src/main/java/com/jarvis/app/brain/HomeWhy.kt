package com.jarvis.app.brain

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Why he has been home so long (2026-10-13, Brian: "ask why am in the house for so long and the reasoning model
 * should try to know what i mean, like maybe gaming, sick day, sleeping, there're a lot of reasons to why i may not
 * want to do the tasks, so ask and adjust and learn appropriately").
 *
 * After hours at home in the day, Jarvis asks once, with its own guess first — read from what the phone sees (a game
 * on screen, a short night, a raised pulse, a document open) and from what he answered before on the same kind of
 * day. His answer bends the rest of the day: unwell clears the offers, gaming or resting holds them two hours, studying
 * counts as study, staying in stops the nudges to go out. Every answer is kept, so the next guess is his own habit.
 */
object HomeWhy {
    enum class Reason(val action: InterventionAction, val holdMinutes: Long, val said: String) {
        GAMING(InterventionAction.GAMING, 120, "Enjoy the game — nothing from me for two hours."),
        UNWELL(InterventionAction.UNWELL, 0, "Take it easy. No offers today; an early night helps."),
        RESTING(InterventionAction.RESTING, 120, "Rest — nothing from me for two hours."),
        STUDYING(InterventionAction.STUDYING, 180, "Counted as study — no library nudge for three hours."),
        BUSY(InterventionAction.BUSY, 120, "Noted — offers wait two hours."),
        STAYING_IN(InterventionAction.STAYING_IN, 0, "Fine — no more nudges to go out today."),
        ;

        companion object {
            fun of(response: String): Reason? = entries.firstOrNull { it.action.response == response }
        }
    }

    @Serializable
    data class Answer(val day: String, val at: Long, val reason: String, val dayType: String, val hour: Int) {
        val why: Reason? get() = Reason.entries.firstOrNull { it.name == reason }
    }

    /** Asked once he has been home this long, in the day. */
    const val HOME_HOURS = 4L

    private const val PREFS = "jarvis_home_why"
    private const val KEY = "answers"
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Answer.serializer())

    fun answers(context: Context): List<Answer> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    fun record(context: Context, reason: Reason, now: ZonedDateTime, dayType: String) {
        val kept = answers(context).takeLast(59) + Answer(now.toLocalDate().toString(), now.toInstant().toEpochMilli(), reason.name, dayType, now.hour)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(ser, kept)).apply()
    }

    /** His answer today, if he gave one. */
    fun today(answers: List<Answer>, day: LocalDate): Answer? = answers.lastOrNull { it.day == day.toString() }

    /** Whether to ask now: home [HOME_HOURS]+ in the day, awake, not in class, not answered or asked today. */
    fun shouldAsk(homeSince: Long?, now: ZonedDateTime, awake: Boolean, answeredToday: Boolean): Boolean {
        val since = homeSince ?: return false
        return awake && !answeredToday && now.hour in 10..19 && now.toInstant().toEpochMilli() - since >= HOME_HOURS * 60 * 60_000L
    }

    /** What the phone sees, for the guess. */
    data class Signals(
        val foregroundApp: String? = null,
        /** The app he has used most today, and for how long (label, minutes). */
        val topToday: Pair<String, Int>? = null,
        val lastNightMinutes: Int? = null,
        val usualNightMinutes: Int? = null,
        val restingPulse: Int? = null,
        val usualResting: Int? = null,
        val stepsToday: Int? = null,
    )

    private val GAME_WORDS = Regex("""(?i)\b(fifa|efootball|pes|call of duty|cod|pubg|free ?fire|clash|roblox|minecraft|chess|ludo|asphalt|dream league|witcher|steam|game)\b""")

    /** The likeliest reason, and why Jarvis thinks so; his own habit on this kind of day wins when it is clear. */
    fun guess(s: Signals, history: List<Answer>, dayType: String, hour: Int, learned: Learner.Fact<Learner.Doing>? = null): Pair<Reason, String> {
        val focus = AttentionModel.focusOf(s.foregroundApp)
        val top = s.topToday
        if (focus == AppFocus.GAME) return Reason.GAMING to "a game is on screen"
        if (top != null && top.second >= 60 && GAME_WORDS.containsMatchIn(top.first)) return Reason.GAMING to "${top.first} for ${top.second / 60}h%02d today".format(top.second % 60)
        val raised = s.restingPulse != null && s.usualResting != null && s.restingPulse >= s.usualResting + 10
        if (raised && (s.stepsToday ?: 0) < 2_000) return Reason.UNWELL to "your resting pulse is ${s.restingPulse}, usually ${s.usualResting}"
        val short = s.lastNightMinutes != null && s.lastNightMinutes < (s.usualNightMinutes ?: 7 * 60) - 90
        if (short) return Reason.RESTING to "a short night (${s.lastNightMinutes!! / 60}h%02d)".format(s.lastNightMinutes % 60)
        if (focus == AppFocus.STUDY) return Reason.STUDYING to "a document is open"
        // His own answers on this kind of day, at about this time: twice the same is a habit.
        val same = history.filter { it.dayType == dayType && kotlin.math.abs(it.hour - hour) <= 3 }.mapNotNull { it.why }
        same.groupingBy { it }.eachCount().filterValues { it >= 2 }.maxByOrNull { it.value }?.let { (r, n) -> return r to "what you said $n times on days like this" }
        // What Skye learned this stretch usually is (Learner): his word, or the apps of three weeks.
        when (learned?.value) {
            Learner.Doing.GAMING -> return Reason.GAMING to "usually gaming at this time (${learned.why})"
            Learner.Doing.STUDYING -> return Reason.STUDYING to "usually studying at this time (${learned.why})"
            Learner.Doing.RESTING -> return Reason.RESTING to "usually resting at this time (${learned.why})"
            else -> Unit
        }
        return Reason.STAYING_IN to "nothing on the phone says otherwise"
    }

    /** Whether his answer today holds an offer of [kind] back at [nowMs]. */
    fun holds(answer: Answer?, kind: String, nowMs: Long): Boolean {
        val why = answer?.why ?: return false
        return when (why) {
            Reason.UNWELL -> true
            Reason.STAYING_IN -> kind in setOf("walk", "place", "gym", "study", "errand")
            Reason.STUDYING -> kind == "study" || nowMs < answer.at + why.holdMinutes * 60_000L
            else -> nowMs < answer.at + why.holdMinutes * 60_000L
        }
    }

    /** The question, with his likeliest answer first. */
    fun ask(homeSince: Long, now: ZonedDateTime, guess: Pair<Reason, String>, place: String?): Intervention {
        val since = Instant.ofEpochMilli(homeSince).atZone(now.zone)
        val hours = (now.toInstant().toEpochMilli() - homeSince) / 3_600_000L
        val (reason, why) = guess
        val order = listOf(reason) + Reason.entries.filter { it != reason }
        return Intervention(
            id = "home-why:${now.toLocalDate()}",
            type = Intervention.TYPE_BODY,
            eventId = "home-why",
            status = "ASK",
            level = 1,
            urgency = Urgency.LOW,
            title = "Home since %02d:%02d — what's keeping you in?".format(since.hour, since.minute),
            body = "$hours h in. My guess: ${reason.action.label.lowercase()} ($why). Tell me and I'll fit the day around it.",
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = place,
            actions = order.map { it.action },
            outcome = null,
            why = listOf("home $hours h, guess ${reason.name.lowercase()}: $why"),
        )
    }
}
