package com.jarvis.app.ai

import android.content.Context
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.Briefing
import com.jarvis.app.brain.JarvisContext
import java.time.LocalDate
import kotlinx.coroutines.flow.first

/**
 * Gemma writes the words, code checks the facts (roadmap M6, 2026-10-22; Brian: "the voice is too robotic … closer to the
 * fictional Jarvis"). Before he wakes, the phone's model rewrites the morning brief's facts ([Briefing.morningBody]) as
 * J.A.R.V.I.S. would say them; [BriefCheck] then refuses any rewrite that brings in a number, time, code or name the facts
 * do not have, or drops one they do, and the template is said instead. The greeting and the time stay the code's
 * ([Briefing.opening]). The rewrite is kept for that day's facts only: a class cancelled overnight changes the facts,
 * and the template is said.
 */
object BriefWriter {
    private const val PREFS = "jarvis_brief_writer"

    /** The model's brief for [day], if one was written and checked for these exact [facts]. */
    fun written(context: Context, day: LocalDate, facts: String): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("facts:$day", null) != facts) return null
        return p.getString("text:$day", null)
    }

    /** Whether today's brief has been tried (written or refused), so the job runs once a morning. */
    fun tried(context: Context, day: LocalDate, facts: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tried:$day", null) == facts

    /** What became of the last try, for the dump and Settings: "written", or why it was refused. */
    fun lastNote(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("note", null)

    /** What the model wrote last, kept or not (the robot and the dump read it). */
    fun lastText(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last_text", null)

    /**
     * Writes and checks [ctx]'s brief. True when a checked rewrite is kept; false when the model failed or the check
     * refused it (the template is said). Runs the model: a background job's, never on the way to a spoken word.
     */
    suspend fun write(app: JarvisApp, ctx: JarvisContext): Boolean {
        val day = ctx.now.toLocalDate()
        val facts = Briefing.morningBody(ctx)
        // The P4 got there first: its words stand (they carry the day's suggestions too).
        if (by(app, day, facts) == BY_P4) return true
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString("tried:$day", facts).apply()
        if (facts.isBlank()) return false
        val model = app.container.brainModel
        if (!model.present) return false
        val raw =
            runCatching {
                model.converse(ConversationConfig(systemInstruction = Contents.of(SYSTEM), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                    convo.sendMessage("Facts: $facts", mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                }
            }.getOrNull() ?: return note(app, "the model gave nothing")
        // The greeting already says "sir": once is J.A.R.V.I.S., twice in a breath is a parody.
        val text = BriefCheck.clean(raw).replace(Regex("""(?i),?\s+sir\b"""), "")
        p.edit().putString("last_text", text).apply()
        val why = BriefCheck.refuse(facts, text)
        if (why != null) return note(app, why)
        p.edit().putString("facts:$day", facts).putString("text:$day", text).putString("by:$day", BY_GEMMA).putString("note", "written").apply()
        return true
    }

    const val BY_P4 = "p4"
    const val BY_GEMMA = "gemma"

    /** Who wrote [day]'s brief for these [facts]: [BY_P4], [BY_GEMMA], or null (the template is said). */
    fun by(context: Context, day: LocalDate, facts: String): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("facts:$day", null) != facts || p.getString("text:$day", null) == null) return null
        return p.getString("by:$day", BY_GEMMA)
    }

    /** Whether the P4 has been asked for [day]'s brief on these [facts] (written or refused). */
    fun askedDell(context: Context, day: LocalDate, facts: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("dell:$day", null) == facts

    /**
     * What Skye's own algorithms recommend for the day, as plain lines for the P4 (2026-10-22, Brian: "let it use our
     * algorithm to offer recommendations for the day"): the planner's offers — placed by what he took and declined
     * ([com.jarvis.app.brain.OfferLearning]) and replanned through the day — and the free time that is left.
     */
    fun advice(ctx: JarvisContext): List<String> {
        val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val offers = ctx.suggestions.take(3).map { s -> listOf("${s.start.format(clock)} ${s.title}", s.why).filter { it.isNotBlank() }.joinToString(": ") }
        val free = runCatching { com.jarvis.app.brain.DayOptimizer.freeLine(Advisor.freeWindows(ctx), ctx.now) }.getOrNull()
        return (offers + listOfNotNull(free)).map { it.take(200) }
    }

    /**
     * The P4 writes the morning brief (2026-10-22, Brian: "make the p4 create the briefs each morning since it sounds
     * more better"): the day's facts and [advice] go to the Dell, which writes them as J.A.R.V.I.S. and vouches for every
     * number (`POST /learning/brief`). True when it did; false leaves the morning to Gemma, then the template.
     */
    suspend fun writeOnDell(app: JarvisApp, ctx: JarvisContext): Boolean {
        val day = ctx.now.toLocalDate()
        val facts = Briefing.morningBody(ctx)
        if (facts.isBlank()) return false
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return note(app, "not signed in to the Dell")
        val sentences = facts.split(Regex("""(?<=[.!?])\s+""")).filter { it.isNotBlank() }
        val out =
            runCatching { c.api(c.settings.baseUrl.first()).writeBrief("Bearer $token", com.jarvis.app.data.remote.BriefIn("morning", day.toString(), sentences, advice(ctx))) }
                .getOrElse { return note(app, "the Dell didn't answer: ${it.javaClass.simpleName}") }
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString("dell:$day", facts).apply()
        val text = out.text?.let { BriefCheck.clean(it) }?.takeIf { it.isNotBlank() } ?: return note(app, "the P4: ${out.why ?: "no words"}")
        p.edit().putString("facts:$day", facts).putString("text:$day", text).putString("by:$day", BY_P4).putString("last_text", text).putString("note", "written by the P4").apply()
        return true
    }

    private fun note(context: Context, why: String): Boolean {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("note", why).apply()
        return false
    }

    val SYSTEM =
        """
        You are J.A.R.V.I.S., Brian's assistant: calm, warm, quick, with a dry British wit. You speak the middle of his morning briefing aloud; the greeting is already said.
        Rewrite the facts as two or three short spoken sentences, the way a trusted butler would say them. Plain and natural, never stiff.
        Rules:
        - Copy every number, time, unit code and room exactly as written in the facts, digits as digits: "9:25 am" stays "9:25 am", "C O S C 4 28" stays "C O S C 4 28".
        - Add no fact and no advice of your own. Keep every recommendation the facts give (sleep, gym, food, work to finish), said as a caring nudge, not a lecture. No greeting. Say "sir" at most once.
        - No symbols, no lists, no emoji.
        Example facts: 1 class today: C O S C 4 51 at 7 am in B S L 3 oh 3. Leave by 6:40 am for the first. C A T in C O S C 4 35 on Monday.
        Example answer: Just the one today, sir: C O S C 4 51 at 7 am in B S L 3 oh 3, so do be off by 6:40 am. And the C A T in C O S C 4 35 is on Monday.
        Example facts: No classes today. 840 shillings left; about 2 days at your usual pace.
        Example answer: Nothing on the timetable today. Money is snug: 840 shillings left, about 2 days at your usual pace.
        Example facts: No classes today. Sleep earlier: last night you were asleep at 02:37. Wind down at 22:30 and be in bed by 23:00 tonight.
        Example answer: A free day, sir. You were asleep at 02:37 last night, so tonight let's wind down at 22:30 and be in bed by 23:00.
        """.trimIndent()
}

/** The facts check on a written brief: pure, so every rule is pinned on the JVM. */
object BriefCheck {
    private val NUMBER_WORDS =
        setOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen",
            "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
            "hundred", "thousand", "half", "quarter", "oh",
        )

    /** Words a brief may say that no fact holds: how it speaks, not what it claims. */
    private val ALLOWED = setOf("I", "Sir", "Jarvis", "Skye", "Brian", "Today", "Tonight", "Then", "Also", "And", "But", "So", "You", "Your", "It", "That", "This", "There", "Now", "First", "After", "Before", "A", "An", "The", "In", "On", "At", "As", "Do", "Don't", "Shall", "Might", "Perhaps", "Should")

    /** The model's text as speech: one paragraph, no markup, no quotes around it. */
    fun clean(raw: String): String =
        raw.replace(Regex("""<[^>]+>"""), " ")
            .replace(Regex("""(?i)^\s*(?:good morning|morning)[^.!]*[.!]\s*"""), "")
            .replace(Regex("""[*_#`>]"""), " ")
            .lines().joinToString(" ") { it.trim().removePrefix("-").trim() }
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trim('"', '“', '”', ' ')

    private val SMALL = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")

    /** "two classes" and "2 classes" are said alike: small number words become digits on both sides before comparing. */
    private fun digits(s: String): String =
        s.replace(Regex("""(?i)\b(${SMALL.joinToString("|")})\b""")) { m -> SMALL.indexOf(m.value.lowercase()).toString() }

    /** Why [text] may not be said for [facts], or null when it may. */
    fun refuse(facts: String, text: String): String? {
        if (text.isBlank()) return "empty"
        val fw = words(digits(facts))
        val tw = words(digits(text))
        if (tw.size > fw.size * 2 + 12) return "too long: ${tw.size} words for ${fw.size}"
        if (tw.size < minOf(6, fw.size)) return "too short"
        val factSet = fw.map { it.lowercase() }.toSet()
        // Every number and every number word it says is one the facts have.
        tw.filter { w -> w.any { it.isDigit() } || w.lowercase() in NUMBER_WORDS }.firstOrNull { it.lowercase() !in factSet }?.let { return "a number not in the facts: $it" }
        // Every code-like or named word (capitalised, not opening a sentence) is in the facts or is only how it speaks.
        val sentenceStarts = Regex("""(?:^|[.!?]\s+)(\S+)""").findAll(text).map { it.groupValues[1].trim('"', ',', '.') }.toSet()
        tw.filter { w -> w.first().isUpperCase() && w !in sentenceStarts && w !in ALLOWED && w.lowercase() !in factSet }
            .firstOrNull()?.let { return "a name not in the facts: $it" }
        // Nothing that matters dropped: every number in the facts is said.
        fw.filter { w -> w.any { it.isDigit() } }.firstOrNull { it.lowercase() !in tw.map(String::lowercase).toSet() }?.let { return "a fact left out: $it" }
        return null
    }

    private fun words(s: String): List<String> = Regex("""[\p{L}\p{N}][\p{L}\p{N}'’:,.-]*""").findAll(s).map { it.value.trimEnd(',', '.', '-', ':') }.filter { it.isNotBlank() }.toList()
}
