package com.jarvis.app.ai

import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import com.jarvis.app.JarvisApp
import com.jarvis.app.reasoning.ActionExecutor
import com.jarvis.app.reasoning.ArgType
import com.jarvis.app.reasoning.Decision
import com.jarvis.app.reasoning.Decisions
import com.jarvis.app.reasoning.JarvisTools
import com.jarvis.app.reasoning.Origin
import com.jarvis.app.reasoning.Actor
import com.jarvis.app.reasoning.ReasoningProvider
import com.jarvis.app.reasoning.ReasoningRequest
import com.jarvis.app.reasoning.Tier
import com.jarvis.app.reasoning.ToolCall
import com.jarvis.app.reasoning.ToolSpec
import java.time.ZonedDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Jarvis's on-phone mind (2026-10-07): a [ReasoningProvider] backed by the small model in
 * [OnPhoneModel]. Everything it reads is on the phone and stays there. It reads:
 *  - [Briefing]: what the deterministic brain knows about now, today, deadlines, money, body,
 *    what it has learned, and the notes he asked it to keep;
 *  - the last few exchanges, so a follow-up has something to follow;
 *  - the tool list, which is [JarvisTools]: the same closed list his typed commands use.
 *
 * It decides nothing on its own authority. READ tools it may run to find an answer; any
 * other tool comes back as an [Decision.Act] and the executor decides (a reminder, a task,
 * ticking one off wait for his yes). Once a turn has read his messages or the web, it may
 * only answer in words (Rule of Two).
 */
class PhoneMind(private val app: JarvisApp, private val model: OnPhoneModel, private val executor: () -> ActionExecutor) : ReasoningProvider {
    override val name: String = "phone"

    /** The tools the model is shown: the ones an assistant needs, not the alert buttons. */
    private val shown =
        setOf("remind", "timer", "add_task", "complete_task", "remember", "forget", "search_messages", "web_lookup", "open_app", "navigate", "find_watch", "gym_start", "gym_stop")

    /**
     * His question, answered straight (2026-10-08): [Direct], worked out in code, no model. The
     * on-phone model is too weak to chat and slow to wait on; its work is in the background
     * ([MessageMind]). The model loop below ([modelTurn]) is kept for that use and for tests.
     */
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

    /** The model's turn, for background reading and tests: not on any path he waits on. */
    suspend fun modelTurn(request: ReasoningRequest): JsonObject {
        val started = System.currentTimeMillis()
        val c = app.container
        val ctx = c.context.build()
        val notes = c.notebook.notes().map { it.text }
        val history = c.notebook.recent()
        // What the deterministic brain already knows exactly is said at once, with no model.
        (Answers.direct(request.utterance, Briefing.sections(ctx, notes)) ?: Advisor.direct(ctx, request.utterance))?.let { text ->
            val ms = System.currentTimeMillis() - started
            runCatching { c.notebook.log(Exchange(started, request.utterance, text.take(600), "rules", ms)) }
            Log.i(TAG, "turn by rules in $ms ms")
            return Decisions.toJson(Decision.Respond(text.take(Decisions.MAX_TEXT)))
        }
        // Every tool shown is read before the first word: on his phone that is seconds each, so
        // the model sees only the tools the words could want.
        val wanted = toolsFor(request.utterance)
        var untrusted = request.untrusted
        // The reads are done for the model, not by it: a 0.6B model would rather invent a
        // president than call a tool, so Jarvis looks first and the model only phrases.
        val looked = mutableListOf<String>()
        // The weather, when he asks about it: the town's forecast, never his exact spot.
        if (WEATHER.containsMatchIn(request.utterance.lowercase())) {
            ctx.fix?.let { f -> BrainTools.weather(f.lat, f.lon) }?.let { w -> looked += "The weather (Open-Meteo, for his town):\n$w" }
        }
        for (read in listOf("web_lookup", "search_messages").filter { it in wanted }) {
            // "what is my plan" is about him, not the world: no web for that.
            if (read == "web_lookup" && PERSONAL.containsMatchIn(request.utterance.lowercase())) continue
            val query = if (read == "web_lookup") webQuery(request.utterance) else messageQuery(request.utterance)
            if (query.isBlank()) continue
            val r = executor().execute(ToolCall(read, mapOf("query" to query)), Origin(Actor.MODEL, untrusted))
            untrusted = true
            looked += (if (read == "web_lookup") "From the web" else "From his messages") + " (\"$query\"):\n" + r.message
            // A plain "who/what is" answered by the web is said as the web said it.
            if (read == "web_lookup" && r.done && toolsFor(request.utterance) - setOf("web_lookup", "search_messages") == emptySet<String>()) {
                val text = firstSentences(r.message, 3)
                runCatching { c.notebook.log(Exchange(started, request.utterance, text, "web", System.currentTimeMillis() - started)) }
                return Decisions.toJson(Decision.Respond(text))
            }
        }
        // "What's new in my groups?": what mattered in the chats today, read for the model.
        if (DIGEST.containsMatchIn(request.utterance.lowercase())) {
            val since = ctx.now.toLocalDate().minusDays(1).atStartOfDay(ctx.now.zone).toInstant().toEpochMilli()
            val lines = BrainTools.importantMessages(c.messages.since(since), since)
            looked += "What mattered in his messages since yesterday:\n" + (lines.ifEmpty { listOf("nothing but chatter") }).joinToString("\n")
            untrusted = true
        }
        // The reasoning is Jarvis's own: options ranked with their reasons; the model chooses and says it.
        val worked = Advisor.workOut(ctx, request.utterance)
        val tools = request.tools.filter { it.name in shown && it.name in wanted && JarvisTools.spec(it.name)?.tier != Tier.READ }
        val briefing = Briefing.of(ctx, notes, maxChars = if (worked.isEmpty()) 1400 else 500, topics = Answers.topics(request.utterance))
        val reasoning = if (worked.isEmpty()) "" else "\n\nJarvis has worked this out (choose from it, never invent):\n" + worked.joinToString("\n")
        val system = systemPrompt(briefing + reasoning + looked.joinToString("") { "\n\n$it" }, ctx.now, online = looked.isNotEmpty())
        val decision: Decision =
            model.converse(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    initialMessages = history.flatMap { listOf(Message.user(it.asked), Message.model(it.said)) },
                    tools = tools.map { tool(SpecTool(it)) },
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.8, temperature = 0.4, seed = 7),
                    automaticToolCalling = false,
                ),
            ) { convo ->
                val noThink = mapOf<String, Any>("enable_thinking" to false)
                var reply = convo.sendMessage(request.utterance, noThink)
                var answer: Decision? = null
                for (round in 0 until MAX_ROUNDS) {
                    // Small models often write the call as text instead of the call itself.
                    val calls = reply.toolCalls.ifEmpty { textCalls(reply.text(), ctx.now).map { com.google.ai.edge.litertlm.ToolCall(it.tool, it.args) } }
                    if (calls.isEmpty()) break
                    val responses = mutableListOf<Content>()
                    for (raw in calls) {
                        val call = withZone(ToolCall(raw.name, raw.arguments.mapValues { (_, v) -> v?.toString().orEmpty() }.filterValues { it.isNotBlank() }), ctx.now)
                        val spec = JarvisTools.spec(call.tool)
                        if (spec == null || spec.tier != Tier.READ) {
                            // An act: the executor's to judge, and nothing after a tainted read.
                            answer =
                                if (untrusted || spec == null) Decision.Respond(clean(reply.text()).ifBlank { "I read someone else's words in this turn, so I won't act on it — tell me directly and I will." })
                                else Decision.Act(call)
                            break
                        }
                        val result = executor().execute(call, Origin(Actor.MODEL, untrusted))
                        if (call.tool in JarvisTools.UNTRUSTED_READS) untrusted = true
                        responses += Content.ToolResponse(call.tool, result.message)
                    }
                    if (answer != null) break
                    reply = convo.sendMessage(Message.tool(Contents.of(responses)), noThink)
                }
                answer ?: Decision.Respond(clean(reply.text()).replace(TEXT_CALL, "").trim().ifBlank { "I'm not sure — could you say it another way?" })
            }
        val ms = System.currentTimeMillis() - started
        val said =
            when (decision) {
                is Decision.Respond -> decision.text
                is Decision.Act -> "[${decision.call.tool}] " + decision.call.args.values.joinToString(" · ")
                else -> decision.toString()
            }
        runCatching { c.notebook.log(Exchange(started, request.utterance, said.take(600), "${model.backend}", ms)) }
        Log.i(TAG, "turn on ${model.backend} in $ms ms → ${decision.javaClass.simpleName}")
        return Decisions.toJson(decision)
    }

    private fun systemPrompt(briefing: String, now: ZonedDateTime, online: Boolean): String =
        """
        You are Jarvis, Brian's personal assistant, running on his phone. Brian is a computer science student at Chuka University in Kenya.
        Speak to him directly, casually and briefly: one to three short sentences, plain words. Use only the facts below.
        If the facts below don't answer it, say you don't know${if (online) "" else " and that you can't check the web right now"} — never guess names, numbers, times or money.
        To change anything (reminder, timer, task, note) call a tool. Times are ISO-8601 with offset, e.g. ${now.withSecond(0).withNano(0).toOffsetDateTime()}.

        What Jarvis knows right now:
        $briefing
        """.trimIndent()

    /** One [ToolSpec] as the OpenAPI description the model reads. The model never runs it: [execute] is not called. */
    private class SpecTool(private val spec: ToolSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String {
            val props =
                JsonObject(
                    spec.args.associate { a ->
                        a.name to JsonObject(
                            buildMap {
                                put("type", JsonPrimitive(if (a.type == ArgType.INT) "integer" else "string"))
                                put("description", JsonPrimitive(a.description))
                                if (a.choices.isNotEmpty()) put("enum", JsonArray(a.choices.map { JsonPrimitive(it) }))
                            },
                        )
                    },
                )
            return JsonObject(
                mapOf(
                    "name" to JsonPrimitive(spec.name),
                    "description" to JsonPrimitive(spec.description),
                    "parameters" to JsonObject(mapOf("type" to JsonPrimitive("object"), "properties" to props, "required" to JsonArray(spec.args.filter { it.required }.map { JsonPrimitive(it.name) }))),
                ),
            ).toString()
        }

        override fun execute(paramsJsonString: String): String = """{"error":"not run here"}"""
    }

    companion object {
        private const val TAG = "JarvisBrain"
        private const val MAX_ROUNDS = 3

        private val TOOL_WORDS: List<Pair<Regex, Set<String>>> =
            listOf(
                Regex("""\b(remind|reminder|alarm|wake me|timer|in \d+ ?(min|minutes|hours?))\b""") to setOf("remind", "timer"),
                Regex("""\b(task|to ?do|need to|have to|must|add)\b""") to setOf("add_task"),
                Regex("""\b(done|finished|completed|tick|mark)\b""") to setOf("complete_task"),
                Regex("""\b(remember|note that|keep in mind|i (always|never|usually|prefer|like|hate|don'?t))\b""") to setOf("remember"),
                Regex("""\b(forget)\b""") to setOf("forget"),
                Regex("""\b(message|messages|said|say|group|whatsapp|text|texted|chat|email|e-mail|sms|wrote|posted|sent)\b""") to setOf("search_messages"),
                Regex("""\b(who is|who was|what is|what are|what's a|define|meaning|look up|google|search the web|internet|wikipedia|capital|president|how many|how far|history of)\b""") to setOf("web_lookup"),
                Regex("""\b(open|launch)\b""") to setOf("open_app"),
                Regex("""\b(directions|navigate|take me|route to|how do i get)\b""") to setOf("navigate"),
                Regex("""\b(watch)\b""") to setOf("find_watch"),
                Regex("""\b(gym|workout)\b""") to setOf("gym_start", "gym_stop"),
            )

        /** A question about himself or his day, which the web cannot answer. */
        val PERSONAL = Regex("""\b(my|me|i|i'm|im|tonight|today|tomorrow|kesho|leo)\b""")

        val WEATHER = Regex("""\b(weather|rain|raining|umbrella|forecast|temperature|hot|cold|sunny)\b""")

        /** "what's new in my groups", "summarise my messages", "anything important on WhatsApp". */
        val DIGEST = Regex("""\b(what'?s new|summar|catch me up|anything important|important messages|what did i miss|missed)\b.*\b(message|messages|group|groups|whatsapp|chats?|texts?)\b|\b(messages|groups|chats)\b.*\b(today|summar|important|new)\b""")

        /** A tool call written out as text: {"name": "remind", "arguments": {...}}, in or out of <tool> tags. */
        val TEXT_CALL = Regex("""(?s)(?:<tool(?:_call)?>\s*)?\{\s*"name"\s*:\s*"([a-z_]+)"\s*,\s*"arguments"\s*:\s*(\{[^{}]*\})\s*\}(?:\s*</tool(?:_call)?>)?""")

        /** The calls in [text] that the model wrote out instead of making, each in the zone of [now]. */
        fun textCalls(text: String, now: ZonedDateTime): List<ToolCall> =
            TEXT_CALL.findAll(text).mapNotNull { m ->
                val args = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(m.groupValues[2]) as JsonObject }.getOrNull() ?: return@mapNotNull null
                withZone(ToolCall(m.groupValues[1], args.mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() }.filterValues { it.isNotBlank() }), now)
            }.toList()

        /** A time argument written without its offset ("2026-10-07T18:00:00") is read in his zone. */
        fun withZone(call: ToolCall, now: ZonedDateTime): ToolCall {
            val spec = JarvisTools.spec(call.tool) ?: return call
            val fixed =
                call.args.mapValues { (k, v) ->
                    if (spec.args.firstOrNull { it.name == k }?.type != ArgType.TIME || runCatching { java.time.OffsetDateTime.parse(v) }.isSuccess) v
                    else runCatching { java.time.LocalDateTime.parse(v).atZone(now.zone).toOffsetDateTime().toString() }.getOrDefault(v)
                }
            return call.copy(args = fixed)
        }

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

        /** The tools [utterance]'s words could want; empty for plain talk. */
        fun toolsFor(utterance: String): Set<String> {
            val q = utterance.lowercase()
            return TOOL_WORDS.filter { (re, _) -> re.containsMatchIn(q) }.flatMap { it.second }.toSet()
        }

        /** The model's words without its thinking, trimmed to what the screen takes. */
        fun clean(s: String): String =
            s.replace(Regex("""(?s)<think>.*?</think>"""), "").replace(Regex("""(?s)<think>.*"""), "").trim().take(Decisions.MAX_TEXT)

        private fun Message.text(): String = contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
    }
}
