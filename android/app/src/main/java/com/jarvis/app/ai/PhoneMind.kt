package com.jarvis.app.ai

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.reasoning.Decision
import com.jarvis.app.reasoning.Decisions
import com.jarvis.app.reasoning.ReasoningProvider
import com.jarvis.app.reasoning.ReasoningRequest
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
        val text = runCatching { Direct.answer(app, ctx, request.utterance) }.getOrElse { "I couldn't work that out (${it.javaClass.simpleName})." }
        val ms = System.currentTimeMillis() - started
        runCatching { c.notebook.log(Exchange(started, request.utterance, text.take(600), "direct", ms)) }
        Log.i(TAG, "turn answered directly in $ms ms")
        return Decisions.toJson(Decision.Respond(text.take(Decisions.MAX_TEXT)))
    }

    companion object {
        private const val TAG = "JarvisBrain"

        /** A question about himself or his day, which the web cannot answer. */
        val PERSONAL = Regex("""\b(my|me|i|i'm|im|tonight|today|tomorrow|kesho|leo)\b""")

        /** "what's new in my groups", "summarise my messages", "anything important on WhatsApp". */
        val DIGEST = Regex("""\b(what'?s new|summar|catch me up|anything important|important messages|what did i miss|missed)\b.*\b(message|messages|group|groups|whatsapp|chats?|texts?)\b|\b(messages|groups|chats)\b.*\b(today|summar|important|new)\b""")

        /** "what did Davis say in the group", "any message from Angie": a search of what he was sent. */
        val MESSAGE_ASK = Regex("""\b(say|said|says|text|texted|message|messages|wrote|posted|sent)\b.*\b(group|chat|whatsapp|me|from|about)\b|\b(message|text|messages)\s+from\b""")

        private val ASK_NOISE = Regex("""(?i)^(jarvis[, ]*)?(please\s+)?(can you\s+|could you\s+)?(tell me\s+|look up\s+|search (the )?(web|internet) for\s+|google\s+)?""")

        /** "who is the president of Kenya?" → "president of Kenya". */
        fun webQuery(utterance: String): String =
            utterance.replace(ASK_NOISE, "").replace(Regex("""(?i)^(who|what)\s+(is|are|was|were)\s+(the\s+|a\s+|an\s+)?|^define\s+|^meaning of\s+"""), "").trim().trimEnd('?', '.', '!').trim()

        private val STOP = setOf("what", "did", "does", "the", "say", "said", "about", "any", "message", "messages", "from", "group", "whatsapp", "text", "chat", "email", "who", "was", "were", "is", "are", "in", "on", "my", "me", "to", "of", "a", "an", "and", "today", "yesterday", "jarvis", "have", "has", "i", "get", "got", "there", "new", "sent", "posted", "wrote")

        /** The words worth matching in his messages: names, groups, topics. */
        fun messageQuery(utterance: String): String =
            utterance.lowercase().split(Regex("""[^a-z0-9']+""")).filter { it.length > 2 && it !in STOP }.joinToString(" ")

        /** The first [n] sentences of [text]. */
        fun firstSentences(text: String, n: Int): String =
            Regex("""(?<=[.!?])\s+""").split(text.trim()).take(n).joinToString(" ").take(Decisions.MAX_TEXT)
    }
}
