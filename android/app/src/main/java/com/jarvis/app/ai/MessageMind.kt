package com.jarvis.app.ai

import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ChatRead
import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.brain.MessageIntake
import com.jarvis.app.brain.MessageReader
import com.jarvis.app.brain.MessageText
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.remote.UnderstandOut
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The on-phone model's real job (2026-10-08, Brian: "its job was to give Jarvis real world info to
 * understand the WhatsApp messages better, not to chat … let it just be the background reasoning").
 * A line the rules could not place, but that says something (a time, a date, a unit, a question),
 * is given to the model with the line before it, for ONE word: what kind of message it is.
 *
 * Measured on his phone the same day: asked for the full reading as JSON, the 0.6B model got 2 of
 * 8 lines right in ~19 s each, with made-up units and dates. A label is what it can do — one
 * token, a few seconds — so the model says *what* the line is, and the rules that already read
 * units, clocks, days and rooms say the rest. [MessageIntake.applyModel] turns that into a proposal
 * card or a task, never an act. Nobody waits on it: a few lines a tick, when the battery allows.
 */
object MessageMind {
    private const val TAG = "JarvisMind"

    /** Lines read per background pass. */
    const val PER_PASS = 6

    /** Below this battery, unplugged, the reading waits. */
    const val MIN_BATTERY = 30

    private val MOVED_WORDS = Regex("""\b(moved|move|shifted|instead|rescheduled|postponed|pushed|now at|changed|badala)\b""")

    val LABELS = listOf("move", "cancel", "venue", "event", "task", "ask", "fyi", "noise")

    /** How long the Dell's reader has a line to itself before the phone's model reads it. */
    const val DELL_FIRST_MS = 20 * 60_000L

    /** The lines waiting for a reading: placed by nothing, saying something, not read by the Dell in its time, from the last day. */
    fun waiting(all: List<HeardMessage>, nowMs: Long): List<HeardMessage> =
        all.filter { it.kind == MessageReader.Kind.FYI.name && !it.modelAsked && it.via == "rules" && nowMs - it.at in DELL_FIRST_MS..24 * 60 * 60_000L }
            .filter { MessageReader.hasSignal(MessageReader.Line(it.convoTitle, it.sender, it.text, it.at, it.group)) }
            .sortedByDescending { it.at }
            .take(PER_PASS)

    /** One background pass: read what is waiting, apply each reading. Returns how many were read. */
    suspend fun pass(app: JarvisApp, battery: Int?, charging: Boolean): Int {
        val c = app.container
        if (!c.brainModel.present) return 0
        if (!charging && (battery ?: 100) < MIN_BATTERY) return 0
        val nowMs = System.currentTimeMillis()
        val waiting = waiting(c.messages.since(nowMs - 24 * 60 * 60_000L), nowMs)
        if (waiting.isEmpty()) return 0
        val slots = runCatching { c.database.academicDao().slots() }.getOrDefault(emptyList())
        var read = 0
        for (m in waiting) {
            c.messages.update(m.id) { it.copy(modelAsked = true) }
            val before = c.messages.conversation(m.convo, m.at - 12 * 60 * 60_000L).lastOrNull { it.at < m.at }
            val out = runCatching { read(c.brainModel, m, before, slots) }.onFailure { Log.w(TAG, "model read failed for ${m.id}", it) }.getOrNull() ?: continue
            runCatching { MessageIntake.applyModel(app, m, out, by = "Jarvis on the phone") }
            read++
            Log.i(TAG, "read ${m.id}: ${out.kind} (${out.confidence})")
        }
        return read
    }

    /** [m] read: the model's label, the rest from the rules. Null when the model gave no label. */
    suspend fun read(model: OnPhoneModel, m: HeardMessage, before: HeardMessage?, slots: List<CachedSlot>, zone: ZoneId = ZoneId.systemDefault()): UnderstandOut? {
        val raw =
            model.converse(ConversationConfig(systemInstruction = Contents.of(SYSTEM), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                convo.sendMessage(prompt(m, before), mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }
        val label = label(raw) ?: return null
        return reading(label, m, slots, zone)
    }

    private const val SYSTEM =
        "You label one chat message for Brian, a university student. Answer with ONE word from: move, cancel, venue, event, task, ask, fyi, noise.\n" +
            "move = his class is at a new time. cancel = his class is not happening. venue = his class is in another room. " +
            "event = a meeting, talk, session or party at a time. task = work Brian must do. ask = someone asks Brian something. " +
            "fyi = information. noise = chatter, jokes, greetings.\n" +
            "Examples:\n" +
            "\"COSC 472 has been moved to 2pm\" -> move\n" +
            "\"No class for 451 today, he is away\" -> cancel\n" +
            "\"464 will be in SGT 1 not BSR\" -> venue\n" +
            "\"Core team sync tonight 8:30pm on google meet\" -> event\n" +
            "\"Fellowship this Saturday 10am at BSL 003\" -> event\n" +
            "\"Brian kindly push the code before Friday\" -> task\n" +
            "\"Did you get the money I sent?\" -> ask\n" +
            "\"The notes are on the portal\" -> fyi\n" +
            "\"😂😂 that was wild\" -> noise"

    fun prompt(m: HeardMessage, before: HeardMessage?): String =
        buildString {
            if (before != null) appendLine("(Just before, ${before.sender ?: before.convoTitle} said: \"${before.text.replace('\n', ' ').take(160)}\")")
            append("\"${m.text.replace('\n', ' ').take(300)}\" ->")
        }

    /** The first label word the model wrote; null when it wrote none. */
    fun label(raw: String): String? {
        val low = raw.lowercase(Locale.ROOT)
        return Regex("""\b(${LABELS.joinToString("|")})\b""").find(low)?.value
    }

    /**
     * The reading for [label], every field but the kind found by the rules: the unit named in the line
     * or its chat, the clock it says ([ChatRead.clock]), the day ([CaptureParser]), the room. Sure (0.6)
     * when the rules find what that kind needs — a move needs a unit and a time — and not (0.3) when
     * they do not, so [MessageIntake.applyModel] lets nothing half-read through.
     */
    fun reading(label: String, m: HeardMessage, slots: List<CachedSlot>, zone: ZoneId = ZoneId.systemDefault()): UnderstandOut {
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val low = MessageText.normalize(m.text).lowercase(Locale.ROOT)
        val sent = Instant.ofEpochMilli(m.at).atZone(zone).toLocalDateTime()
        val unit = ClassChanges.unitOf(m.text, units) ?: ClassChanges.unitOf(m.convoTitle, units)
        val time = ChatRead.clock(m.text, sent)
        val date = CaptureParser.parse(m.text, sent.toLocalDate(), units)?.date
        val room = ClassChanges.roomIn(m.text, slots)
        val forHim = MessageReader.addressesHim(m.text, MessageIntake.HIS_NAMES) || !m.group
        val sure =
            when (label) {
                "move" -> unit != null && time != null && MOVED_WORDS.containsMatchIn(low)
                "cancel" -> unit != null
                "venue" -> unit != null && room != null
                // A time alone is not an event: the 0.6B model calls most lines "event" (measured 2026-10-08).
                "event" -> time != null && (MessageReader.eventish(m.text) || room != null)
                "task" -> forHim || unit != null
                "ask" -> forHim
                else -> true
            }
        val title = if (label == "event") MessageText.headline(m.text) ?: MessageReader.shortName(m.convoTitle).ifBlank { null } else if (label == "task") m.text.replace('\n', ' ').take(80) else null
        return UnderstandOut(
            kind = label,
            summary = "${m.sender ?: m.convoTitle}: ${m.text.replace('\n', ' ').take(100)}",
            unit = unit,
            title = title,
            date = date?.toString(),
            time = time?.let { "%02d:%02d".format(it.hour, it.minute) },
            venue = room,
            needsReply = label == "ask" && forHim,
            confidence = if (sure) 0.6 else 0.3,
        )
    }
}
