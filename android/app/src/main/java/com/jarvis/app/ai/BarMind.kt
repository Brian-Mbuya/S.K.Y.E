package com.jarvis.app.ai

import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What a line he types means, decided by the phone's model (2026-10-20, Brian: "I thought the model had real world
 * knowledge to distinguish what from what … I hope you are not just making up a rule about certain words"). Until now
 * the bar's pattern rules alone read his lines, and "I won't be going to any class until Sunday" became an errand
 * because it held "by Sun". Gemma now says what the line is — a task, a reminder, an event, a statement about himself,
 * him saying he will miss classes, a question, or a note — and the rules only fill the exact fields (the day, the time,
 * the unit). When the model is missing, slow or unsure, the rules decide as before.
 */
object BarMind {
    private const val TAG = "JarvisBar"

    /** How long the bar waits for the model (its load included) before the rules decide. */
    const val WAIT_MS = 12_000L

    val LABELS = listOf("task", "reminder", "event", "statement", "skip_classes", "question", "note")

    private val MEANING =
        mapOf(
            "task" to "something he has to do, no exact clock time",
            "reminder" to "something to be reminded of at a time",
            "event" to "a meeting, class, party or outing at a time",
            "statement" to "he is telling Skye a fact about himself or his plans, not something to do",
            "skip_classes" to "he says he will not attend his classes (for some days)",
            "question" to "he is asking Skye something",
            "note" to "a fact for Skye to remember",
        )

    private val EXAMPLES =
        listOf(
            "buy airtime by Friday" to "task",
            "finish the 435 assignment this week" to "task",
            "call mum at 7pm" to "reminder",
            "remind me to take my meds tomorrow at 8" to "reminder",
            "group meeting Thursday 2pm at the library" to "event",
            "I'm tired today" to "statement",
            "I'm at the library now" to "statement",
            "I'm not going to the gym anymore" to "statement",
            "I won't attend lectures until Monday" to "skip_classes",
            "no classes for me this week, I'm going home" to "skip_classes",
            "what's my next class?" to "question",
            "how much did I spend today" to "question",
            "my locker number is 214" to "note",
        )

    fun system(): String =
        "You read one line Brian typed to his assistant Skye. Answer with ONE word from: ${LABELS.joinToString(", ")}.\n" +
            LABELS.joinToString(" ") { "$it = ${MEANING[it]}." } + "\nExamples:\n" +
            EXAMPLES.joinToString("\n") { (t, l) -> "\"$t\" -> $l" }

    /**
     * Whether [text] may be about himself, where the words alone mislead the rules ("I won't be going to any class until
     * Sunday" held "by Sun" and became an errand): first person, a "not going", a feeling. Only these wait for the model;
     * "buy bread tomorrow" is saved at once (2026-10-27).
     */
    fun aboutHimself(text: String): Boolean = ABOUT_HIM.containsMatchIn(text.trim().lowercase(Locale.ROOT))

    private val ABOUT_HIM =
        Regex("""^(?:i|i'm|im|i've|i'll|ill|i'd|we|we're|my|me|nita|nime|sita|niko|naenda|tuko)\b|\b(?:won't|wont|not going|can't|cant|no class|no classes|skip|skipping|tired|sick|nimechoka|sitaenda)\b""")

    /** The first label word in [raw]; null when it wrote none. */
    fun label(raw: String): String? = Regex("""\b(${LABELS.joinToString("|")})\b""").find(raw.lowercase(Locale.ROOT))?.value

    /** Wake the model while he types, so the line is read when he presses Enter. */
    suspend fun warm(model: OnPhoneModel) {
        if (model.present) runCatching { model.use { } }
    }

    /** The model's label for [text], or null (no model, too slow, no label): the rules then decide. */
    suspend fun read(model: OnPhoneModel, text: String, waitMs: Long = WAIT_MS): String? {
        if (!model.present) return null
        return withTimeoutOrNull(waitMs) {
            runCatching {
                val raw =
                    model.converse(ConversationConfig(systemInstruction = Contents.of(system()), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                        convo.sendMessage("\"${text.replace('\n', ' ').take(300)}\" ->", mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    }
                label(raw)
            }.onFailure { Log.w(TAG, "the model could not read a typed line", it) }.getOrNull()
        }.also { Log.i(TAG, "typed line read as ${it ?: "(rules decide)"}") }
    }
}
