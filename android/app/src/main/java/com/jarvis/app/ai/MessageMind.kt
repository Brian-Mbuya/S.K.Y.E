package com.jarvis.app.ai

import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.MessageIntake
import com.jarvis.app.brain.MessageReader
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.remote.UnderstandOut
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.Json

/**
 * The on-phone model's real job (2026-10-08, Brian: "its job was to give Jarvis real world info to
 * understand the WhatsApp messages better, not to chat … reasoning a message based on past
 * messages … let it just be the background reasoning"). A line the rules could not place, but
 * that says something (a time, a date, a unit, a question), is read here — with the last lines of
 * its chat, his units and timetable, and today's date — into the same closed reading the Dell's
 * model gave ([UnderstandOut]). [MessageIntake.applyModel] turns that into a proposal card or a
 * task, never an act. Nobody waits on it: it runs in the background, a few lines a tick, when
 * the battery allows.
 */
object MessageMind {
    private const val TAG = "JarvisMind"

    /** Lines read per background pass: the model costs seconds a line on his phone. */
    const val PER_PASS = 6

    /** Below this battery, unplugged, the reading waits. */
    const val MIN_BATTERY = 30

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH)

    /** The lines waiting for a reading: placed by nothing, saying something, not read yet, from the last day. */
    fun waiting(all: List<HeardMessage>, nowMs: Long): List<HeardMessage> =
        all.filter { it.kind == MessageReader.Kind.FYI.name && !it.modelAsked && it.via == "rules" && nowMs - it.at <= 24 * 60 * 60_000L }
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
        val units = slots.map { it.courseCode }.distinct()
        var read = 0
        for (m in waiting) {
            c.messages.update(m.id) { it.copy(modelAsked = true) }
            val history = c.messages.conversation(m.convo, m.at - 12 * 60 * 60_000L).filter { it.at < m.at }.takeLast(6)
            val prompt = prompt(m, history, units, slots.map { "${it.courseCode} ${DAYS[it.weekday]} ${it.startTime}-${it.endTime} ${it.venue.orEmpty()}" })
            val raw =
                runCatching {
                    c.brainModel.converse(ConversationConfig(systemInstruction = Contents.of(SYSTEM), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                        convo.sendMessage(prompt, mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    }
                }.onFailure { Log.w(TAG, "model read failed for ${m.id}", it) }.getOrNull() ?: continue
            val out = parse(raw) ?: continue
            runCatching { MessageIntake.applyModel(app, m, out, by = "Jarvis on the phone") }
            read++
            Log.i(TAG, "read ${m.id}: ${out.kind} (${out.confidence})")
        }
        return read
    }

    private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    private const val SYSTEM =
        "You read one WhatsApp or SMS message for Brian, a university student, and say what it means for him. " +
            "Answer with one JSON object only, no other words: " +
            "{\"kind\": \"confirm|cancel|move|venue|event|task|ask|fyi|noise\", \"summary\": \"one short sentence\", " +
            "\"unit\": \"COSC 434 or null\", \"title\": \"short title or null\", \"date\": \"YYYY-MM-DD or null\", \"time\": \"HH:MM or null\", " +
            "\"venue\": \"room or null\", \"needs_reply\": true|false, \"confidence\": 0.0-1.0}. " +
            "confirm = a class of his is on; cancel/move/venue = a class of his is cancelled, moved, or in another room; " +
            "event = a meeting or event at a time; task = work he must do; ask = someone asks him something; fyi = information; noise = chatter. " +
            "Use the earlier lines of the chat to understand it. Dates are real dates worked out from today. If unsure, say fyi with low confidence."

    fun prompt(m: HeardMessage, history: List<HeardMessage>, units: List<String>, timetable: List<String>, zone: ZoneId = ZoneId.systemDefault()): String {
        fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH))
        return buildString {
            appendLine("Today: ${ZonedDateTime.now(zone).format(DAY)}.")
            if (units.isNotEmpty()) appendLine("His units: ${units.joinToString(", ")}.")
            if (timetable.isNotEmpty()) appendLine("His timetable: ${timetable.joinToString("; ")}.")
            appendLine("Chat: ${m.convoTitle}${if (m.group) " (a group)" else " (direct)"}.")
            if (history.isNotEmpty()) {
                appendLine("Earlier lines:")
                history.forEach { appendLine("[${at(it.at)}] ${it.sender ?: m.convoTitle}: ${it.text.replace('\n', ' ').take(200)}") }
            }
            appendLine("The message to read:")
            append("[${at(m.at)}] ${m.sender ?: m.convoTitle}: ${m.text.replace('\n', ' ').take(400)}")
        }
    }

    /** The first JSON object in what the model wrote, as a reading; null when there is none. */
    fun parse(raw: String): UnderstandOut? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString(UnderstandOut.serializer(), raw.substring(start, end + 1)) }.getOrNull()
            ?.let { o -> o.copy(unit = o.unit?.takeUnless { it.equals("null", true) }, title = o.title?.takeUnless { it.equals("null", true) }, date = o.date?.takeUnless { it.equals("null", true) }, time = o.time?.takeUnless { it.equals("null", true) }, venue = o.venue?.takeUnless { it.equals("null", true) }) }
    }
}
