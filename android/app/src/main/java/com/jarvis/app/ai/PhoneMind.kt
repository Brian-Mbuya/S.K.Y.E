package com.jarvis.app.ai

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.reasoning.Decision
import com.jarvis.app.reasoning.Decisions
import com.jarvis.app.reasoning.ReasoningProvider
import com.jarvis.app.reasoning.ReasoningRequest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

/**
 * What answers his questions on the phone (2026-10-08): [Direct], worked out in code from what the
 * brain knows — no model, nothing to wait on. The small model in [OnPhoneModel] was tried here on
 * 2026-10-07 and was too weak to chat and too slow to wait on (Brian: "let it just be the background
 * reasoning"); its job now is reading messages in the background ([MessageMind]). Every exchange is
 * kept in the [Notebook] so a follow-up has something to follow.
 */
class PhoneMind(private val app: JarvisApp) : ReasoningProvider {
    override val name: String = "phone"

    override suspend fun decide(request: ReasoningRequest): JsonObject {
        val started = System.currentTimeMillis()
        val c = app.container
        val ctx = c.context.build()
        // The news is read in code from the papers' own headlines, before any model (2026-10-12): a headline is
        // what was printed, and a model asked about today's news invents it.
        if (NewsBook.ASKS.containsMatchIn(request.utterance) && !PERSONAL_DAY.containsMatchIn(request.utterance)) {
            val topic = NewsBook.topic(request.utterance)
            // Plain "what's the news": this morning's brief, picked by what his chats talk about (2026-10-13).
            val brief = if (topic == null) runCatching { NewsBrief.today(app, java.time.LocalDate.now()) }.getOrNull() else null
            val got = if (brief != null) null else runCatching { NewsBook.items(app, topic) }.getOrNull()
            val text = brief?.let { NewsBrief.said(it) } ?: NewsBook.answer(got?.first.orEmpty(), got?.second ?: 0L, topic, System.currentTimeMillis())
            runCatching { c.notebook.log(Exchange(started, request.utterance, text.take(600), "news", System.currentTimeMillis() - started)) }
            return Decisions.toJson(Decision.Respond(text.take(Decisions.MAX_TEXT)))
        }
        // A fact the phone holds exactly is said at once, never sent to the P4 to be checked and refused (device audit D5).
        runCatching { Direct.exact(app, ctx, request.utterance) }.getOrNull()?.let { text ->
            val ms = System.currentTimeMillis() - started
            runCatching { c.notebook.log(Exchange(started, request.utterance, text.take(600), "direct", ms)) }
            Log.i(TAG, "turn answered exactly in $ms ms")
            return Decisions.toJson(Decision.Respond(text.take(Decisions.MAX_TEXT)))
        }
        // Jarvis himself, on the P4 (2026-10-10, Brian: "make jarvis like the real fictional jarvis … that's what the p4
        // is for"): his words with the day's briefing; a decision in the closed contract back, which the executor still
        // checks and asks his tap for. Unvouched, unreachable or slow: the phone's own straight answer, as before.
        (if (System.currentTimeMillis() < dellSlowUntil) null else dell(ctx, request.utterance))?.let { decision ->
            val said = (decision["text"] ?: decision["summary"])?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
            val ms = System.currentTimeMillis() - started
            runCatching { c.notebook.log(Exchange(started, request.utterance, said.take(600), "dell", ms)) }
            Log.i(TAG, "turn answered by the Dell in $ms ms")
            return decision
        }
        val direct = runCatching { Direct.answer(app, ctx, request.utterance) }.getOrElse { "I couldn't work that out (${it.javaClass.simpleName})." }
        // With the Dell away, Gemma on the phone answers in its words (2026-10-29, Brian: "let the input bar understand
        // follow up questions"): the last turns, the day's facts and what the phone found (its own answer, the web's) go in,
        // and every number it says must be one of those, else the phone's own answer stands.
        val text = runCatching { gemma(ctx, request.utterance, direct) }.getOrNull() ?: direct
        val ms = System.currentTimeMillis() - started
        runCatching { c.notebook.log(Exchange(started, request.utterance, text.take(600), "direct", ms)) }
        Log.i(TAG, "turn answered directly in $ms ms")
        return Decisions.toJson(Decision.Respond(text.take(Decisions.MAX_TEXT)))
    }

    /**
     * A turn on the phone's Gemma: his question with the last three turns (so "and tomorrow?" follows), the briefing, and
     * [found] (the phone's own answer, which already holds any web look-up). Null when the model is absent, slow, or says a
     * number none of those hold.
     */
    private suspend fun gemma(ctx: com.jarvis.app.brain.JarvisContext, utterance: String, found: String): String? {
        val c = app.container
        val model = c.brainModel
        if (!model.present) return null
        val history = runCatching { c.notebook.recent(limit = 3) }.getOrDefault(emptyList())
        val facts = Briefing.of(ctx, emptyList(), maxChars = 2500)
        val prompt =
            buildString {
                append("Facts about Brian's day:\n").append(facts).append("\n\nWhat Skye found for this question:\n").append(found.take(1200)).append("\n\n")
                if (history.isNotEmpty()) {
                    append("The conversation so far:\n")
                    history.reversed().forEach { e -> append("Brian: ").append(e.asked.take(300)).append("\nSkye: ").append(e.said.take(400)).append('\n') }
                    append('\n')
                }
                append("Brian: ").append(utterance.take(400)).append("\nSkye:")
            }
        val raw =
            kotlinx.coroutines.withTimeoutOrNull(GEMMA_WAIT_MS) {
                model.converse(
                    com.google.ai.edge.litertlm.ConversationConfig(systemInstruction = com.google.ai.edge.litertlm.Contents.of(GEMMA_SYSTEM), samplerConfig = com.google.ai.edge.litertlm.SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1)),
                ) { convo -> convo.sendMessage(prompt, mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<com.google.ai.edge.litertlm.Content.Text>().joinToString("") { it.text } }
            } ?: return null
        val said = raw.trim().removePrefix("Skye:").trim()
        if (said.isBlank()) return null
        // Every number it says is one the facts, the found answer, the turns or his question hold.
        val known = (facts + " " + found + " " + utterance + " " + history.joinToString(" ") { it.asked + " " + it.said })
        val numbers = Regex("""\d+(?:[:.,]\d+)?""").findAll(said).map { it.value }.toList()
        if (numbers.any { it !in known }) return null
        return said.take(Decisions.MAX_TEXT)
    }

    private suspend fun dell(ctx: com.jarvis.app.brain.JarvisContext, utterance: String): JsonObject? =
        runCatching {
            val c = app.container
            val token = c.settings.token.first() ?: return null
            val notes = runCatching { c.notebook.notes().map { it.text } }.getOrDefault(emptyList())
            val history =
                c.notebook.recent(limit = 3).flatMap { e -> listOf(com.jarvis.app.data.remote.TalkTurn("him", e.asked.take(600)), com.jarvis.app.data.remote.TalkTurn("jarvis", e.said.take(600))) }
            // The next thing on his day as HOME shows it: what a greeting says back.
            val next =
                runCatching {
                    com.jarvis.app.ui.Headlines.upcoming(ctx).firstOrNull { it.start.isAfter(ctx.now) && !it.allDay }?.let { n ->
                        val day = if (n.start.toLocalDate() == ctx.now.toLocalDate()) "today" else n.start.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                        "${n.title}, $day %02d:%02d".format(n.start.hour, n.start.minute)
                    }
                }.getOrNull().orEmpty()
            val body = com.jarvis.app.data.remote.TalkIn(utterance.take(600), Briefing.of(ctx, notes, maxChars = 5000), history, ctx.now.toOffsetDateTime().toString(), next.take(160))
            val out =
                kotlinx.coroutines.withTimeoutOrNull(DELL_WAIT_MS) { c.api(c.settings.baseUrl.first()).talk("Bearer $token", body) }
                    ?: run {
                        // Too slow once (the P4 idle, the model on the CPU at 5 tok/s, 2026-10-12): the phone answers
                        // itself for a while rather than make him wait 20 s each time.
                        dellSlowUntil = System.currentTimeMillis() + DELL_REST_MS
                        return null
                    }
            out.decision?.takeIf { out.checked }
        }.getOrNull()

    companion object {
        private const val TAG = "JarvisBrain"

        /** How long he waits for the Dell's Jarvis before the phone answers itself. */
        const val DELL_WAIT_MS = 20_000L

        /** After a Dell turn that ran out of time, this long before the Dell is asked again. */
        const val DELL_REST_MS = 15 * 60_000L

        /** How long a phone Gemma turn may take, the load included. */
        const val GEMMA_WAIT_MS = 30_000L

        /** Gemma's voice in the bar: short, his facts only, formatted for a phone screen. */
        val GEMMA_SYSTEM =
            "You are Skye, Brian's assistant on his phone. Answer his last line in a few short sentences, using only the facts and what Skye found. " +
                "Speak to him as \"you\", never \"he\", and never say two things that disagree (at home and travelling). " +
                "If they do not hold the answer, say you are not sure; never make up times, numbers, places or names. " +
                "Follow on from the conversation (\"and tomorrow?\" means the same question for tomorrow). " +
                "For a list use one line per item starting with \"- \"; use **bold** only for the one thing that matters most."

        @Volatile private var dellSlowUntil = 0L

        /** A question about himself or his day, which the web cannot answer. */
        val PERSONAL = Regex("""\b(my|me|i|i'm|im|tonight|today|tomorrow|kesho|leo)\b""")

        /** "What's happening in my groups", "any news from my class": his messages, not the papers. */
        val PERSONAL_DAY = Regex("""(?i)\b(my|our)\s+(groups?|class(?:es)?|chats?|day|messages?|whatsapp)\b|\b(groups?|whatsapp|chat)\b""")

        /** "what's new in my groups", "summarise my messages", "anything important on WhatsApp". */
        val DIGEST = Regex("""\b(what'?s new|summar|catch me up|anything important|important messages|what did i miss|missed)\b.*\b(message|messages|group|groups|whatsapp|chats?|texts?)\b|\b(messages|groups|chats)\b.*\b(today|summar|important|new)\b|^what did (?:the |my )?(?:group|groups|class|guys|everyone|they) say\b|^any (?:news|updates?) (?:from|in) (?:the |my )?(?:group|groups|class)\b|^what did i miss\b""")

        /** "what did Davis say in the group", "any message from Angie": a search of what he was sent. */
        val MESSAGE_ASK = Regex("""\b(say|said|says|text|texted|message|messages|wrote|posted|sent)\b.*\b(group|chat|whatsapp|me|from|about)\b|\b(message|text|messages)\s+from\b""")

        private val ASK_NOISE = Regex("""(?i)^((?:jarvis|skye)[, ]*)?(please\s+)?(can you\s+|could you\s+)?(tell me\s+|look up\s+|search (the )?(web|internet) for\s+|google\s+)?""")

        /** "who is the president of Kenya?" → "president of Kenya". */
        fun webQuery(utterance: String): String =
            utterance.replace(ASK_NOISE, "").replace(Regex("""(?i)^(who|what)\s+(is|are|was|were)\s+(the\s+|a\s+|an\s+)?|^define\s+|^meaning of\s+|^tell me about\s+|^look\s*up\s+|^search(?:\s+for)?\s+|^browse(?:\s+for)?\s+"""), "")
                // "tell me" goes with the noise, leaving "about Kenya" — which the web answered with KeePass (2026-10-12, the robot).
                .replace(Regex("""(?i)^\s*(?:about|on|for|regarding)\s+"""), "")
                .trim().trimEnd('?', '.', '!').trim()

        private val STOP = setOf("what", "did", "does", "the", "say", "said", "about", "any", "message", "messages", "from", "group", "whatsapp", "text", "chat", "email", "who", "was", "were", "is", "are", "in", "on", "my", "me", "to", "of", "a", "an", "and", "today", "yesterday", "jarvis", "have", "has", "i", "get", "got", "there", "new", "sent", "posted", "wrote")

        /** The words worth matching in his messages: names, groups, topics. */
        fun messageQuery(utterance: String): String =
            utterance.lowercase().split(Regex("""[^a-z0-9']+""")).filter { it.length > 2 && it !in STOP }.joinToString(" ")

        /** The first [n] sentences of [text]. */
        fun firstSentences(text: String, n: Int): String =
            Regex("""(?<=[.!?])\s+""").split(text.trim()).take(n).joinToString(" ").take(Decisions.MAX_TEXT)
    }
}
