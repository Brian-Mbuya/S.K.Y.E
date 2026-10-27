package com.jarvis.app.ai

import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.JarvisContext

/**
 * Straight answers, no chat (2026-10-08, Brian: "I really don't like the way we're going back to
 * chat bot stuff … the model in my phone is too weak for that … let it just be the background
 * reasoning"). What he asks in the drawer is answered from what Jarvis knows, worked out in code:
 * money and "can I afford", free time, the weather, what mattered in the groups, what to do now
 * or which of two, the day, tomorrow, tasks, deadlines — and a general-knowledge fact from the
 * web when the phone is online. The on-phone model is not on this path at all; it reads messages
 * in the background ([MessageMind]).
 */
object Direct {
    private val WEATHER = Regex("""\b(weather|rain|raining|umbrella|forecast|temperature|hot|cold|sunny|jua|mvua)\b""")
    private val KNOWLEDGE = Regex("""^(?:who|what|when|where|how many|how far|define|meaning of|tell me about|look up|search(?: for)?|browse)\b""")
    private val HELLO = Regex("""^(?:hi|hello|hey|hallo|yo|habari|sasa|niaje|mambo|good\s+(?:morning|afternoon|evening|night)|morning|evening)\b""")

    /** The answer, or a short line saying what it can answer. Never a model's words. */
    /** A plain fact for the web: "tell me about Kenya", "who is the president of Kenya" — never "what's my next class". */
    fun isLookup(q: String): Boolean = KNOWLEDGE.containsMatchIn(q.trim().lowercase()) && !PhoneMind.PERSONAL.containsMatchIn(PhoneMind.webQuery(q.trim()).lowercase())

    /**
     * The questions whose answer is a fact the phone holds exactly: the time, next class, today, tomorrow, money, tasks,
     * deadlines, why a block is where it is. Answered here before the Dell is asked (2026-10-27, device audit D5: "how much
     * did I spend this week" waited 13 s on the P4, which the checker refused twice, and then got this same answer).
     * Null for anything else, which may go to the Dell.
     */
    suspend fun exact(app: JarvisApp, ctx: JarvisContext, text: String): String? {
        val q = text.trim()
        Clock.answer(q, ctx.now)?.let { return it }
        Why.answer(ctx, q)?.let { return it }
        Advisor.direct(ctx, q)?.let { return it }
        val notes = runCatching { app.container.notebook.notes().map { it.text } }.getOrDefault(emptyList())
        return Answers.direct(q, Briefing.sections(ctx, notes))
    }

    suspend fun answer(app: JarvisApp, ctx: JarvisContext, text: String): String {
        val q = text.trim()
        // The time, the date, the day: the phone's clock, before any branch that could reach the web.
        Clock.answer(q, ctx.now)?.let { return it }
        val low = q.lowercase()
        // His manners first: thanks, how are you, good night (the JARVIS bench, 2026-10-22).
        val next = Manner.nextLine(ctx, com.jarvis.app.watch.WatchLine.whatsNext(ctx))
        Manner.kind(q)?.let { return Manner.reply(it, ctx, next) }
        // "Status": where things stand, said to him, not notes about him (the bench).
        if (Regex("""^(?:status|sitrep|status report|where (?:do )?things stand|how'?s my day|what'?s up)[\s?!.]*$""").matches(low)) return Manner.status(ctx, next)
        // A greeting, answered with the day (2026-10-12: with the Dell out of reach "hello" got the help line).
        if (HELLO.containsMatchIn(low) && low.split(Regex("""\s+""")).size <= 4) {
            val part = when (ctx.now.hour) { in 4..11 -> "morning"; in 12..16 -> "afternoon"; else -> "evening" }
            return "Good $part, sir. " + next
        }
        val notes =runCatching { app.container.notebook.notes().map { it.text } }.getOrDefault(emptyList())
        // "Why is revision at 6?": the reason it was given when it was placed, first.
        Why.answer(ctx, q)?.let { return it }
        Advisor.direct(ctx, q)?.let { return it }
        if (WEATHER.containsMatchIn(low)) {
            val w = WeatherBook.fresh(app, ctx.fix?.lat, ctx.fix?.lon)
            return w?.let { if (Regex("""rain|umbrella|mvua""").containsMatchIn(low)) it.rainAnswer() else it.line().ifBlank { it.rainAnswer() } }
                ?: "No forecast yet — the phone needs internet once and a location fix."
        }
        if (PhoneMind.DIGEST.containsMatchIn(low)) {
            val since = ctx.now.toLocalDate().minusDays(1).atStartOfDay(ctx.now.zone).toInstant().toEpochMilli()
            val lines = BrainTools.importantMessages(app.container.messages.since(since), since, ctx.now.zone, limit = 8)
            return if (lines.isEmpty()) "Nothing that matters since yesterday — only chatter." else lines.joinToString("\n")
        }
        // "What did Davis say in the group?": his messages, searched by name, group and topic — never the web.
        if (PhoneMind.MESSAGE_ASK.containsMatchIn(low)) {
            val since = ctx.now.minusDays(14).toInstant().toEpochMilli()
            val found = BrainTools.searchMessages(app.container.messages.since(since), PhoneMind.messageQuery(q), ctx.now.zone)
            return if (found.isEmpty()) "Nothing like that in your messages from the last two weeks." else found.joinToString("\n")
        }
        Advisor.choose(ctx, q)?.let { ranked ->
            val best = ranked.first()
            val other = ranked.drop(1).firstOrNull()
            // The other's reason only when it says something new (the bench: "Over revise: you have 213 min free now", twice).
            return "${best.what.replaceFirstChar { it.uppercase() }} — ${best.why}." + (other?.let { if (it.why == best.why) " ${it.what.replaceFirstChar { c -> c.uppercase() }} can come after." else "\nOver ${it.what}: ${it.why}." }.orEmpty())
        }
        if (Regex("""what (?:should|shall|do) i do|what now|what next|plan my|optimi[sz]e my|what'?s best|how should i spend""").containsMatchIn(low)) {
            val opts = Advisor.options(ctx)
            if (opts.isEmpty()) return "Nothing is due and nothing is on — you're free."
            return opts.take(3).mapIndexed { i, o -> "${if (i == 0) "→" else "·"} ${o.what} — ${o.why}" }.joinToString("\n")
        }
        Answers.direct(q, Briefing.sections(ctx, notes))?.let { return it }
        // Personal words are judged on what is looked up: "tell ME about Kenya" is not about him (2026-10-12, seen
        // on the emulator: every look-up from the bar got the help line).
        if (isLookup(q)) {
            val r = BrainTools.web(PhoneMind.webQuery(q))
            return if (r.done) PhoneMind.firstSentences(r.message, 3) else r.message
        }
        return "Ask me about your day, money, free time, the weather, your groups, or \"should I A or B\" — I answer those straight."
    }
}
