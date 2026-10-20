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

    private val MOVED_WORDS = Regex("""\b(moved|move|shifted|instead|rescheduled|postponed|pushed|now at|changed|badala)\b""")

    val LABELS = listOf("move", "cancel", "venue", "event", "task", "ask", "fyi", "noise")

    /** How long the Dell's reader has a line to itself before the phone's model reads it. */
    const val DELL_FIRST_MS = 20 * 60_000L

    /**
     * The lines waiting for a reading: placed by nothing, saying something, from the last day, and the
     * phone's to read by [ReadState.phoneMayRead] — at once when the Dell could not read it, after
     * [DELL_FIRST_MS] when it never answered, never when it did.
     */
    fun waiting(all: List<HeardMessage>, nowMs: Long): List<HeardMessage> =
        // Every line the rules left unplaced (2026-10-20, Brian: "is the Gemma model even doing anything"): not only the
        // ones with a time or a unit in them, and without waiting for the Dell, which checks the readings afterwards.
        all.filter { it.kind == MessageReader.Kind.FYI.name && it.via == "rules" && ReadState.phoneMayRead(it, nowMs) }
            .sortedByDescending { it.at }
            .take(PER_PASS)

    /**
     * One line read by the phone's model, as a [com.jarvis.app.cognition.Job] (dual brain M2): true read,
     * false no reading (it counts as a try), null when the line is gone or no longer the phone's to read.
     */
    suspend fun readLine(app: JarvisApp, id: String, nowMs: Long = System.currentTimeMillis()): Boolean? {
        val c = app.container
        if (!c.brainModel.present) return null
        val m = c.messages.byId(id)?.takeIf { it.kind == MessageReader.Kind.FYI.name && it.via == "rules" && ReadState.phoneMayRead(it, nowMs) } ?: return null
        val slots = runCatching { c.database.academicDao().slots() }.getOrDefault(emptyList())
        val lessons = runCatching { c.lessons.all() }.getOrDefault(emptyList())
        // The try is counted before the model runs: a crash or a kill mid-read still uses one up.
        c.messages.update(m.id) { ReadState.phoneTrying(it) }
        val before = c.messages.conversation(m.convo, m.at - 12 * 60 * 60_000L).lastOrNull { it.at < m.at }
        val out = runCatching { read(c.brainModel, m, before, slots, lessons = lessons) }.onFailure { Log.w(TAG, "model read failed for ${m.id}", it) }.getOrNull()
        if (out == null) {
            c.messages.update(m.id) { ReadState.phoneAnswered(it, read = false) }
            Log.i(TAG, "no reading for ${m.id} (try ${m.phoneTries + 1} of ${ReadState.PHONE_TRIES})")
            return false
        }
        runCatching { MessageIntake.applyModel(app, m, out, by = "Skye on the phone", readBy = MessageIntake.READ_BY_PHONE) }
        c.messages.update(m.id) { ReadState.phoneAnswered(it, read = true) }
        // For the P4 to check (2026-10-15, the teacher): the line and the phone's kind, only while he lets the Dell
        // read his messages (Settings → Privacy) — the same line the Dell's own reader would have been given.
        if (com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) runCatching { c.outbox.queuePhoneReading(toTeacher(m, out.kind)) }
        Log.i(TAG, "read ${m.id}: ${out.kind} (${out.confidence})")
        return true
    }

    /**
     * [m] read: the model's label, the rest from the rules. Null when the model gave no label. [lessons] are what the P4
     * taught ([LessonBook]): a line it already corrected is read its way with no model, and the nearest ones are
     * examples in the model's instructions.
     */
    suspend fun read(model: OnPhoneModel, m: HeardMessage, before: HeardMessage?, slots: List<CachedSlot>, zone: ZoneId = ZoneId.systemDefault(), lessons: List<LessonBook.Lesson> = emptyList()): UnderstandOut? {
        // The rules narrow the choice first (2026-10-08): out of all eight a 0.6B model picked "event" for half of
        // what it saw; out of the two to four a line's shape allows, it only has to tell those apart.
        val choice = candidates(m, slots)
        if (choice.size == 1) return reading(choice.single(), m, slots, zone)
        // The same line again (a repost, a forward): the teacher's answer, prepared, no model.
        LessonBook.same(lessons, m.text)?.let { return reading(it.kind, m, slots, zone) }
        val taught = LessonBook.nearest(lessons, m.text, choice)
        val raw =
            model.converse(ConversationConfig(systemInstruction = Contents.of(system(choice, taught)), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                convo.sendMessage(prompt(m, before), mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }
        val label = label(raw)?.takeIf { it in choice } ?: return null
        return reading(label, m, slots, zone)
    }

    /**
     * The labels a line's shape allows, from the rules: a unit of his named → move/cancel/venue/fyi; a time with
     * an event's words → event/fyi; a question to him → ask/fyi; his name with a request → task/ask/fyi; else all.
     */
    fun candidates(m: HeardMessage, slots: List<CachedSlot>): List<String> {
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val text = m.text
        val low = MessageText.normalize(text).lowercase(Locale.ROOT)
        val unit = ClassChanges.unitOf(text, units)
        val time = ChatRead.clock(text, Instant.ofEpochMilli(m.at).atZone(ZoneId.systemDefault()).toLocalDateTime())
        val forHim = MessageReader.addressesHim(text, MessageIntake.HIS_NAMES) || !m.group
        val question = MessageReader.isQuestion(text)
        return when {
            // Where the rules are sure, they decide; the model only weighs what they cannot (measured 2026-10-08:
            // given move/cancel/venue it answered "venue" for nearly every class line).
            unit != null && CANCEL_SAID.containsMatchIn(low) -> listOf("cancel")
            unit != null && (ClassChanges.roomIn(text, slots) != null || ROOM_SAID.containsMatchIn(low)) && !MOVE_SAID.containsMatchIn(low) -> listOf("venue")
            unit != null && MOVE_SAID.containsMatchIn(low) && time != null -> listOf("move")
            forHim && !question && ChatRead.requestForHim(MessageReader.Line(m.convoTitle, m.sender, text, m.at, m.group), MessageIntake.HIS_NAMES) != null -> listOf("task")
            unit != null && CLASS_NEWS.containsMatchIn(low) -> listOf("move", "cancel", "venue", "fyi")
            time != null && MessageReader.eventish(text) -> listOf("event", "fyi")
            question && forHim -> listOf("ask", "fyi", "noise")
            forHim -> listOf("task", "ask", "fyi")
            text.length < 25 && !question -> listOf("fyi", "noise")
            else -> LABELS
        }
    }

    private val CANCEL_SAID = Regex("""\b(no (?:\w+ )?(?:class|classes|lecture|lec)|hakuna|haiko|imeahirishwa|cancel\w*|postpon\w*|won'?t (?:be|hold)|will not (?:be|hold)|is off|off today)\b""")
    private val ROOM_SAID = Regex("""\b(venue|room|lab|hall|held in|will be in|now in|shifted to|moved to (?:the )?(?:lab|room|hall))\b""")
    // No closing \b: "moved to 9am" ends in the middle of a word.
    private val MOVE_SAID = Regex("""\b(moved to \d|now at|instead|badala|rescheduled|pushed to|starts? at|changed to \d|from \d.* to \d)""")

    private val CLASS_NEWS = Regex("""\b(class|lec|lecture|moved|shift|shifted|instead|cancel\w*|postpon\w*|no class|hakuna|haiko|venue|room|now in|will be in|tomorrow|today|leo|kesho|\d{1,2}\s*(am|pm)|\d{1,2}:\d{2})\b""")

    private val MEANING =
        mapOf(
            "move" to "his class is at a new time",
            "cancel" to "his class is not happening (no class, hakuna lec, cancelled, postponed)",
            "venue" to "his class is in another room",
            "event" to "a meeting, talk, session or party at a time",
            "task" to "work Brian must do",
            "ask" to "someone asks Brian something",
            "fyi" to "information",
            "noise" to "chatter, jokes, greetings",
        )
    private val EXAMPLES =
        listOf(
            "COSC 472 has been moved to 2pm" to "move",
            "434 lec ni saa nane badala ya saa saba" to "move",
            "No class for 451 today, he is away" to "cancel",
            "Hakuna lec ya 435 leo" to "cancel",
            "464 will be in SGT 1 not BSR" to "venue",
            "472 class shifted to LT 2" to "venue",
            "Core team sync tonight 8:30pm on google meet" to "event",
            "Fellowship this Saturday 10am at BSL 003" to "event",
            "Brian kindly push the code before Friday" to "task",
            "Mbuya tafadhali tuma ripoti kesho" to "task",
            "Did you get the money I sent?" to "ask",
            "Uko wapi?" to "ask",
            "The notes are on the portal" to "fyi",
            "😂😂 that was wild" to "noise",
        )

    /**
     * The instructions for [choice]: only its labels, their meanings, and examples of them — the fixed ones, then
     * [taught], lines like this one the P4 corrected (2026-10-15), last so they sit nearest the line.
     */
    fun system(choice: List<String>, taught: List<LessonBook.Lesson> = emptyList()): String =
        "You label one chat message for Brian, a university student. Answer with ONE word from: ${choice.joinToString(", ")}.\n" +
            choice.joinToString(" ") { "${it} = ${MEANING[it]}." } + "\nExamples:\n" +
            (EXAMPLES.filter { it.second in choice } + taught.map { it.text.replace('\n', ' ').replace('"', '\'').take(140) to it.kind })
                .joinToString("\n") { (t, l) -> "\"$t\" -> $l" }

    /** The phone's reading of [m], for the P4 to check (the Dell's limits: 120, 80 and 1200 characters). */
    fun toTeacher(m: HeardMessage, kind: String, zone: ZoneId = ZoneId.systemDefault()): com.jarvis.app.data.remote.PhoneReadingIn =
        com.jarvis.app.data.remote.PhoneReadingIn(
            lineId = m.id.take(40),
            conversation = m.convoTitle.take(120),
            group = m.group,
            sender = m.sender?.take(80),
            text = m.text.take(1200),
            at = Instant.ofEpochMilli(m.at).atZone(zone).toOffsetDateTime().toString(),
            kind = kind.take(16),
        )

    fun prompt(m: HeardMessage, before: HeardMessage?): String =
        buildString {
            if (before != null) appendLine("(Just before, ${before.sender ?: before.convoTitle} said: \"${before.text.replace('\n', ' ').take(160)}\")")
            append("\"${m.text.replace('\n', ' ').take(300)}\" ->")
        }

    /** The first label word the model wrote; null when it wrote none. */
    fun label(raw: String): String? {
        val low = raw.lowercase(Locale.ROOT)
        Regex("""\b(${LABELS.joinToString("|")})\b""").find(low)?.value?.let { return it }
        // Its own words for a label ("meeting", "information") are that label.
        return SYNONYMS.entries.firstOrNull { (word, _) -> Regex("""\b$word\b""").containsMatchIn(low) }?.value
    }

    private val SYNONYMS = mapOf("meeting" to "event", "session" to "event", "party" to "event", "information" to "fyi", "info" to "fyi", "question" to "ask", "chatter" to "noise", "joke" to "noise", "cancelled" to "cancel", "moved" to "move", "room" to "venue")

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
        // A move's time is the new one: "the 1pm class is now at 3pm" is 15:00.
        val time = (if (label == "move") ChatRead.clock(m.text.substringAfterLast(" now at ").substringAfterLast(" to ").substringAfterLast(" instead"), sent) else null) ?: ChatRead.clock(m.text, sent)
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
