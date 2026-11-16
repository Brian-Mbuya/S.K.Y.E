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

    /** Which label set a reading was asked in, and which prompt (kept with each reading for his answer, roadmap M1). */
    const val TAXONOMY_ACTS = "acts-v1"
    const val TAXONOMY_KINDS = "kinds-v1"
    const val PROMPT_VERSION = "acts-2026-11-03"

    /**
     * What the speaker is doing with the line (2026-10-20, speech act theory). Brian: "look at the type of tasks created
     * today" — replies ("Yes"), statements ("They'll upgrade when I pay and call them") and a poster heard nine times had
     * all become tasks, because a one-to-one line was "for him" and the model chose only between task, ask and fyi.
     * Searle's acts tell them apart: only a request (a directive aimed at him) can be work for him; a question wants an
     * answer; an announcement tells many people about something; a statement, a reply and a feeling ask nothing.
     * An aside (2026-11-03, Brian: "'Jose turn off pls' is not a task") is a request too, but one the chat settles there
     * and then or aims at someone else by name — "paste it", "check n send", "Jose turn off pls" — nothing to remember.
     */
    val ACTS = listOf("request", "aside", "favour", "question", "announcement", "advert", "statement", "reply", "feeling")

    /** The kind each act becomes, for him ([forHim]) or not: only his requests are tasks, only his questions asks. */
    fun kindOf(act: String, forHim: Boolean, hasTime: Boolean): String =
        when (act) {
            "request" -> if (forHim) "task" else "fyi"
            // Money, a loan, a favour: his to say yes or no to, a question for him, not work on his list.
            "favour" -> if (forHim) "ask" else "fyi"
            "question" -> if (forHim) "ask" else "fyi"
            "advert" -> "noise"
            "announcement" -> if (hasTime) "event" else "fyi"
            "statement" -> "fyi"
            "reply", "feeling", "aside" -> "noise"
            else -> act
        }

    /** The act a kind comes from: the P4's lessons are kinds, the model is now asked for acts. */
    private val ACT_OF = mapOf("task" to "request", "ask" to "question", "event" to "announcement", "fyi" to "statement", "noise" to "feeling")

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
        // The same words already read this week (a poster in three groups, a notification posted again): the same
        // reading, and nothing made from it twice (2026-10-20: one poster became nine tasks).
        val twin = c.messages.since(nowMs - 7 * 86_400_000L).firstOrNull { it.id != m.id && it.via == "model" && sameWords(it.text, m.text) }
        if (twin != null) {
            c.messages.update(m.id) { ReadState.phoneAnswered(it.copy(kind = twin.kind, summary = twin.summary, ref = twin.ref, via = "model", readBy = twin.readBy), read = true) }
            Log.i(TAG, "read ${m.id}: the same words as ${twin.id} (${twin.kind})")
            return true
        }
        val slots = runCatching { c.database.academicDao().slots() }.getOrDefault(emptyList())
        // The P4's lessons and his own corrections (roadmap M3), his first where they disagree.
        val lessons = runCatching { c.lessons.all() + LessonBook.fromLabels(c.labels.labels()) }.getOrDefault(emptyList())
        // The try is counted before the model runs: a crash or a kill mid-read still uses one up.
        c.messages.update(m.id) { ReadState.phoneTrying(it) }
        val thread = c.messages.conversation(m.convo, m.at - 12 * 60 * 60_000L).filter { it.at < m.at }
        val before = thread.lastOrNull()
        val pack = runCatching { pack(app, m, thread, slots, lessons, nowMs) }.getOrNull()
        val out = runCatching { read(c.brainModel, m, before, slots, lessons = lessons, pack = pack) }.onFailure { Log.w(TAG, "model read failed for ${m.id}", it) }.getOrNull()
        if (out == null) {
            c.messages.update(m.id) { ReadState.phoneAnswered(it, read = false) }
            Log.i(TAG, "no reading for ${m.id} (try ${m.phoneTries + 1} of ${ReadState.PHONE_TRIES})")
            return false
        }
        // The student head's word over the model's (2026-11-15, the trained head goes live): a head proven on lines it
        // never trained on, sure at 0.9+, relabels the line; the rules then back the kind or keep it at 0.3 as ever.
        // The 2026-10-27 research measured this override at ~141/148 on the message slice against the model's 137.
        val headKind = runCatching { StudentHead.overrides(StudentHead.current(app), m.text, m.group, out.kind) }.getOrNull()
        val applied = if (headKind != null) reading(headKind, m, slots) else out
        if (headKind != null) Log.i(TAG, "head overrides ${m.id}: ${out.kind} -> $headKind")
        // What was read, kept with the reading for his answer (roadmap M1): the line before, the choices, the prompt.
        val seen =
            LabelBook.Pending(
                messageId = m.id, text = m.text.take(300), chat = m.convoTitle, group = m.group, kind = applied.kind.lowercase(), readBy = MessageIntake.READ_BY_PHONE,
                at = nowMs, before = before?.text?.take(300), choices = candidates(m, slots),
                taxonomy = if (candidates(m, slots) == ACTS) TAXONOMY_ACTS else TAXONOMY_KINDS, prompt = PROMPT_VERSION,
                model = (c.brainModel.modelId ?: c.brainModel.loadedFile).let { if (headKind != null) "$it+head" else it }, teacher = LessonBook.same(lessons, m.text)?.kind,
            )
        runCatching { c.labels.reading(seen, nowMs) }
        runCatching { MessageIntake.applyModel(app, m, applied, by = "Skye on the phone", readBy = MessageIntake.READ_BY_PHONE) }
        // The student head reads it too, in shadow: only whether it agrees with the model is kept (roadmap M4).
        runCatching { StudentHead.shadow(app, m.id, m.text, m.group, out.kind, nowMs) }
        c.messages.update(m.id) { ReadState.phoneAnswered(it, read = true) }
        // For the P4 to check (2026-10-15, the teacher): the line and the phone's kind, only while he lets the Dell
        // read his messages (Settings → Privacy) — the same line the Dell's own reader would have been given.
        if (com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) runCatching { c.outbox.queuePhoneReading(toTeacher(m, applied.kind)) }
        Log.i(TAG, "read ${m.id}: ${applied.kind} (${applied.confidence})")
        return true
    }

    /**
     * [m] read: the model's label, the rest from the rules. Null when the model gave no label. [lessons] are what the P4
     * taught ([LessonBook]): a line it already corrected is read its way with no model, and the nearest ones are
     * examples in the model's instructions.
     */
    /**
     * What the model sees around [m] ([ChatContext], 2026-11-03): the chat and its kind, its last lines, his units, today's
     * classes and open tasks, and his verdicts on lines like it.
     */
    suspend fun pack(app: JarvisApp, m: HeardMessage, thread: List<HeardMessage>, slots: List<CachedSlot>, lessons: List<LessonBook.Lesson>, nowMs: Long): ChatContext.Pack {
        val c = app.container
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone)
        val classes =
            runCatching {
                val week = com.jarvis.app.brain.Announced.load(c.database, today.toLocalDate(), nowMs)
                val accepted = c.database.scheduleChangeDao().accepted(today.toLocalDate().toString())
                com.jarvis.app.brain.ScheduleEngine.today(com.jarvis.app.brain.ClassChanges.apply(week, today.toLocalDate(), accepted), today)
                    .map { "${it.code} ${it.start.toLocalTime()}" }
            }.getOrDefault(emptyList())
        val tasks = runCatching { c.database.taskDao().pending().map { it.title } }.getOrDefault(emptyList())
        val decided = LessonBook.nearest(lessons, m.text, LABELS).map { "\"${it.text.take(50)}\" → ${if (it.kind == "task") "a task" else "not a task (${it.kind})"}" }
        return ChatContext.Pack(
            chat = m.convoTitle,
            kind = ChatContext.kindOf(m.convoTitle, m.group),
            lines = thread.map { ChatContext.Line(it.at, ChatContext.who(it.sender, it.convoTitle), it.text, mine = it.sender?.let { s -> MessageReader.addressesHim(s, MessageIntake.HIS_NAMES) || s.equals("You", ignoreCase = true) } == true) },
            units = slots.map { it.courseCode }.distinct(),
            classesToday = classes,
            openTasks = tasks,
            decided = decided,
            about = TermBook.about(app, m.convoTitle),
        )
    }

    suspend fun read(model: OnPhoneModel, m: HeardMessage, before: HeardMessage?, slots: List<CachedSlot>, zone: ZoneId = ZoneId.systemDefault(), lessons: List<LessonBook.Lesson> = emptyList(), pack: ChatContext.Pack? = null): UnderstandOut? {
        // The rules narrow the choice first (2026-10-08): out of all eight a 0.6B model picked "event" for half of
        // what it saw; out of the two to four a line's shape allows, it only has to tell those apart.
        val choice = candidates(m, slots)
        if (choice.size == 1) return reading(choice.single(), m, slots, zone)
        // The same line again (a repost, a forward): the teacher's answer, prepared, no model.
        // Only within what the rules allow this line (R0, 2026-10-21): a lesson's kind outside the narrowed choice
        // ("task" for a line whose shape allows only event or fyi) would step past the rules.
        sameLesson(lessons, m.text, choice)?.let { return reading(it.kind, m, slots, zone) }
        // The teacher's lessons are kinds; asked for acts, they are shown as the act each kind comes from.
        val taught = LessonBook.nearest(lessons, m.text, choice + choice.mapNotNull { a -> ACT_OF.entries.firstOrNull { it.value == a }?.key })
            .map { if (it.kind in choice) it else it.copy(kind = ACT_OF[it.kind] ?: it.kind) }
        val raw =
            model.converse(ConversationConfig(systemInstruction = Contents.of(system(choice, taught, WorldNow.context(Instant.ofEpochMilli(m.at).atZone(zone).toLocalDate())) + (if (pack != null) CONTEXT_RULE else "")), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                convo.sendMessage(prompt(m, before, pack, zone), mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }
        val label = label(raw, choice) ?: return null
        // A request to him the rules cannot word ("Bro nitumie notes za 451 nikiwa free"): the model words the deed, and
        // the deed must be made of the line's own words (vouched), else it stays a question for him, not a task.
        val line = MessageReader.Line(m.convoTitle, m.sender, m.text, m.at, m.group)
        val title =
            if (label == "request" && forHim(m) && ChatRead.requestForHim(line, MessageIntake.HIS_NAMES) == null) runCatching { deed(model, m, pack, zone) }.getOrNull()
            else null
        return reading(label, m, slots, zone, title)
    }

    /** The teacher's answer for the same line, when its kind is one [choice] allows (as itself, or as its act). */
    fun sameLesson(lessons: List<LessonBook.Lesson>, text: String, choice: List<String>): LessonBook.Lesson? =
        LessonBook.same(lessons, text)?.takeIf { it.kind in choice || ACT_OF[it.kind] in choice }

    private fun forHim(m: HeardMessage): Boolean = MessageReader.addressesHim(m.text, MessageIntake.HIS_NAMES) || !m.group

    /** Two lines that say the same words, whatever their case, spacing, punctuation or emoji. */
    fun sameWords(a: String, b: String): Boolean {
        fun words(s: String) = Regex("""[\p{L}\p{N}]+""").findAll(s.lowercase(Locale.ROOT)).map { it.value }.toList()
        val wa = words(a)
        return wa.isNotEmpty() && wa == words(b)
    }

    private fun deedSystem(who: String): String =
        "$who asked Brian to do something in a chat message. Write it as Brian's to-do: at most 8 words, starting with the verb, " +
            "in the message's own language, using the message's words. \"me\" and \"my\" mean $who, so write $who instead " +
            "(\"Call me tonight\" from $who -> \"Call $who tonight\"). Write only the to-do."

    /** With the chat around it (2026-11-03): the to-do names the thing the chat is about, not the last line's words. */
    private const val DEED_CONTEXT =
        " The chat before the message is given: use it to say what the to-do is about (the video, the report, the notes), " +
            "not only the last message's words."

    /** The deed asked of him, worded by the model and vouched by [vouched]; null when it cannot be. */
    suspend fun deed(model: OnPhoneModel, m: HeardMessage, pack: ChatContext.Pack? = null, zone: ZoneId = ZoneId.systemDefault()): String? {
        val who = (m.sender?.trim()?.takeIf { it.isNotBlank() } ?: m.convoTitle).split(Regex("""\s+""")).first().trim('~', '@', ' ').ifBlank { m.convoTitle }
        // A number is no name: "Call +254…" is said "Call them" and the card shows who sent it.
        val asker = if (ChatContext.isNumber(who)) "the sender" else who
        val raw =
            model.converse(ConversationConfig(systemInstruction = Contents.of(deedSystem(asker) + (if (pack != null) DEED_CONTEXT else "")), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                val ask = (pack?.let { ChatContext.render(it, zone) } ?: "") + "\"${m.text.replace('\n', ' ').take(300)}\""
                convo.sendMessage(ask, mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }
        val said = raw.lines().map { it.trim().trim('"', '.', '*', ' ', '-') }.firstOrNull { it.isNotBlank() }?.take(80) ?: return null
        // The asker's name is allowed in the deed; every other word must come from the line or, with a pack, the chat.
        val words = "${m.text} $who " + (pack?.lines?.takeLast(ChatContext.LINES)?.joinToString(" ") { it.text } ?: "")
        if (!vouched(said, words)) {
            Log.i(TAG, "a deed not made of the chat's words, dropped: $said")
            return null
        }
        val sender = m.sender?.trim()?.takeIf { it.isNotBlank() } ?: m.convoTitle
        // A phone number as the name made "Edit video for publicity — +254 743 125012" (2026-11-03): the card says who.
        return said.replaceFirstChar { it.uppercase() } + if (ChatContext.isNumber(sender)) "" else " — ${sender.take(28)}"
    }

    private val PLAIN = setOf("send", "call", "bring", "share", "review", "print", "submit", "check", "help", "make", "give", "tell", "meet", "come", "with", "from", "them", "your", "this", "that", "before", "after", "today", "tomorrow", "please")

    /**
     * The model's deed is made of the line's own words: every word of four letters or more (beyond plain verbs) has its
     * first three letters inside a word of the line — Swahili verbs change their front ("tuma" in "nitumie"). Ten words
     * at most. An invented report, place or date fails.
     */
    fun vouched(deed: String, text: String): Boolean {
        val said = Regex("""[\p{L}\p{N}]+""").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
        val words = Regex("""[\p{L}\p{N}]+""").findAll(deed.lowercase(Locale.ROOT)).map { it.value }.toList()
        if (words.isEmpty() || words.size > 10) return false
        return words.filter { it.length >= 4 && it !in PLAIN }.all { w -> said.any { it.contains(w.take(3)) } }
    }

    /**
     * The labels a line's shape allows, from the rules: a unit of his named → move/cancel/venue/fyi; a time with
     * an event's words → event/fyi; a question to him → ask/fyi; his name with a request → task/ask/fyi; else all.
     */
    fun candidates(m: HeardMessage, slots: List<CachedSlot>): List<String> {
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val text = m.text
        val line = MessageReader.Line(m.convoTitle, m.sender, text, m.at, m.group)
        // The app's own lines and bare media ("Sending file to +254…", a missed call): nobody said anything.
        if (MessageReader.isNoise(line)) return listOf("noise")
        val low = MessageText.normalize(text).lowercase(Locale.ROOT)
        val unit = ClassChanges.unitOf(text, units)
        val time = ChatRead.clock(text, Instant.ofEpochMilli(m.at).atZone(ZoneId.systemDefault()).toLocalDateTime())
        val named = MessageReader.addressesHim(text, MessageIntake.HIS_NAMES)
        val question = MessageReader.isQuestion(text)
        return when {
            // Where the rules are sure, they decide; the model only weighs what they cannot (measured 2026-10-08:
            // given move/cancel/venue it answered "venue" for nearly every class line).
            unit != null && CANCEL_SAID.containsMatchIn(low) -> listOf("cancel")
            unit != null && (ClassChanges.roomIn(text, slots) != null || ROOM_SAID.containsMatchIn(low)) && !MOVE_SAID.containsMatchIn(low) -> listOf("venue")
            unit != null && MOVE_SAID.containsMatchIn(low) && time != null -> listOf("move")
            // Asked of him by name, in so many words ("Brian check the repo and fix the login bug"): sure.
            named && !question && ChatRead.requestForHim(line, MessageIntake.HIS_NAMES) != null -> listOf("task")
            unit != null && CLASS_NEWS.containsMatchIn(low) -> listOf("move", "cancel", "venue", "fyi")
            time != null && MessageReader.eventish(text) -> listOf("event", "fyi")
            // The interrogative mood (a question mark, a question word) to him asks something of him: an answer, a deed
            // or a favour, never chatter (2026-10-21: "Uko wapi bro?" had been read as a feeling).
            question && (named || !m.group) -> listOf("question", "request", "favour")
            // Everything else, one-to-one lines included: the model says what the speaker is doing. Only a request can
            // become a task (2026-10-20); a one-to-one chat is to him, but most of it is talk, not work.
            else -> ACTS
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
            "request" to "the speaker asks or tells Brian to DO something he must remember for later (send, call, bring, fix, submit, review), even as a question like \"can you send me…\"",
            "aside" to "a quick ask inside the chat, done there and then or aimed at someone else by name (turn it off, paste it, check and send, Jose do this): nothing for Brian to remember",
            "favour" to "the speaker asks the listener for money, a loan or a favour he can say yes or no to",
            "advert" to "an advertisement or promotion selling something",
            "question" to "the speaker wants an answer or information, not a deed",
            "announcement" to "a notice for many people: an event, a poster, a meeting, news",
            "statement" to "the speaker tells something: news, a plan, what someone did or will do",
            "reply" to "a short answer to what was said before: yes, no, okay, sawa, sure, fine",
            "feeling" to "a joke, laughter, a greeting, thanks, an emotion",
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
            // Acts (2026-10-20): his chats, shortened and changed, plus the kinds of line that had become tasks.
            "Can you send me the 451 notes tonight?" to "request",
            "Please buy bread on your way back" to "request",
            "Nitumie ile pdf ya 434 tafadhali" to "request",
            // Asides (2026-11-03): his chats' quick asks, changed, which had become tasks and a 16:30 "event".
            "Kevin switch off the projector pls" to "aside",
            "Paste hiyo number hapa" to "aside",
            "Ebu angalia then utume" to "aside",
            "Tupunguze data kidogo 😂" to "aside",
            "Niaje, nikopeshe 500 nitakurudishia wiki ijayo" to "favour",
            "Can I borrow your laptop tomorrow?" to "favour",
            "Buy 1 get 1 free at Naivas this week!" to "advert",
            "Where are you?" to "question",
            "Uko wapi?" to "question",
            "Ulifika salama?" to "question",
            "Niongeze 50 ingine ikuwe 100 sasa?" to "question",
            "Charity walk this Saturday, everyone is welcome to join" to "announcement",
            "Otieno hasn't paid yet, so I took the cheaper package" to "statement",
            "They'll upgrade it once I pay and call them" to "statement",
            "I'll send the money tomorrow" to "statement",
            "Yes" to "reply",
            "Okay sawa" to "reply",
            "Ye pia, tumefanya sana inaboo 😂" to "feeling",
            "Good morning ☀️" to "feeling",
        )

    /**
     * The instructions for [choice]: only its labels, their meanings, and examples of them — the fixed ones, then
     * [taught], lines like this one the P4 corrected (2026-10-15), last so they sit nearest the line.
     */
    fun system(choice: List<String>, taught: List<LessonBook.Lesson> = emptyList(), world: String? = null): String =
        (if (choice == ACTS) "You read one chat message sent to Brian, a university student in Kenya, and say what the speaker is doing with it. "
        else "You label one chat message for Brian, a university student. ") +
            (world?.let { "$it\n" } ?: "") +
            "Answer with ONE word from: ${choice.joinToString(", ")}.\n" +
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

    fun prompt(m: HeardMessage, before: HeardMessage?, pack: ChatContext.Pack? = null, zone: ZoneId = ZoneId.systemDefault()): String =
        buildString {
            if (pack != null) {
                // The chat around the line (2026-11-03): who is talking to whom, and what it is about.
                append(ChatContext.render(pack, zone))
                append("Now ${ChatContext.who(m.sender, m.convoTitle).take(20)} says: ")
            } else if (before != null) {
                appendLine("(Just before, ${before.sender ?: before.convoTitle} said: \"${before.text.replace('\n', ' ').take(160)}\")")
            }
            append("\"${m.text.replace('\n', ' ').take(300)}\" ->")
        }

    /** What the system prompt adds when a [ChatContext.Pack] comes with the line. */
    const val CONTEXT_RULE =
        "\nThe chat before the line is given. Use it: a request is only one aimed at Brian that he must do later; an ask " +
            "answered in the chat itself, or aimed at someone else by name, is an aside. Answer for the last line only."

    /** The first label word the model wrote that is one of [choice]; null when it wrote none. */
    fun label(raw: String, choice: List<String> = LABELS): String? {
        val low = raw.lowercase(Locale.ROOT)
        Regex("""\b(${(LABELS + ACTS).joinToString("|")})\b""").findAll(low).map { it.value }.firstOrNull { it in choice }?.let { return it }
        // Its own words for a label ("meeting", "information"), or a kind when asked for an act ("task" for request).
        return SYNONYMS.filter { (word, _) -> Regex("""\b$word\b""").containsMatchIn(low) }.flatMap { it.value }.firstOrNull { it in choice }
    }

    private val SYNONYMS =
        mapOf(
            "meeting" to listOf("event", "announcement"),
            "session" to listOf("event", "announcement"),
            "party" to listOf("event", "announcement"),
            "information" to listOf("fyi", "statement"),
            "info" to listOf("fyi", "statement"),
            "question" to listOf("ask"),
            "chatter" to listOf("noise", "feeling"),
            "joke" to listOf("noise", "feeling"),
            "greeting" to listOf("noise", "feeling"),
            "answer" to listOf("reply"),
            "promotion" to listOf("advert", "noise"),
            "advertisement" to listOf("advert", "noise"),
            "favor" to listOf("favour"),
            "loan" to listOf("favour"),
            "cancelled" to listOf("cancel"),
            "moved" to listOf("move"),
            "room" to listOf("venue"),
            "task" to listOf("request"),
            "ask" to listOf("question"),
            "fyi" to listOf("statement"),
            "noise" to listOf("feeling"),
            "event" to listOf("announcement"),
        )

    /**
     * The reading for [label], every field but the kind found by the rules: the unit named in the line
     * or its chat, the clock it says ([ChatRead.clock]), the day ([CaptureParser]), the room. Sure (0.6)
     * when the rules find what that kind needs — a move needs a unit and a time — and not (0.3) when
     * they do not, so [MessageIntake.applyModel] lets nothing half-read through.
     */
    fun reading(given: String, m: HeardMessage, slots: List<CachedSlot>, zone: ZoneId = ZoneId.systemDefault(), deed: String? = null): UnderstandOut {
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val low = MessageText.normalize(m.text).lowercase(Locale.ROOT)
        val sent = Instant.ofEpochMilli(m.at).atZone(zone).toLocalDateTime()
        val unit = ClassChanges.unitOf(m.text, units) ?: ClassChanges.unitOf(m.convoTitle, units)
        val forHim = MessageReader.addressesHim(m.text, MessageIntake.HIS_NAMES) || !m.group
        val anyTime = ChatRead.clock(m.text, sent)
        // An act becomes a kind: only his requests are tasks, only his questions asks, only timed notices events.
        var label = if (given in ACTS) kindOf(given, forHim, anyTime != null) else given
        // A task is a deed: the rules' wording of the ask, else the model's vouched one ([deed]). With neither, he
        // was asked something, and it waits as a question for him, not a task with the whole message for its title.
        val line = MessageReader.Line(m.convoTitle, m.sender, m.text, m.at, m.group)
        val ask = if (label == "task") deed ?: ChatRead.requestForHim(line, MessageIntake.HIS_NAMES) else null
        if (label == "task" && ask == null) label = if (forHim) "ask" else "fyi"
        // A move's time is the new one: "the 1pm class is now at 3pm" is 15:00.
        val time = (if (label == "move") ChatRead.clock(m.text.substringAfterLast(" now at ").substringAfterLast(" to ").substringAfterLast(" instead"), sent) else null) ?: anyTime
        val date = CaptureParser.parse(m.text, sent.toLocalDate(), units)?.date
        val room = ClassChanges.roomIn(m.text, slots)
        val sure =
            when (label) {
                "move" -> unit != null && time != null && MOVED_WORDS.containsMatchIn(low)
                "cancel" -> unit != null
                "venue" -> unit != null && room != null
                // A time alone is not an event: the 0.6B model calls most lines "event" (measured 2026-10-08).
                "event" -> time != null && (MessageReader.eventish(m.text) || room != null)
                "task" -> forHim && ask != null
                "ask" -> forHim
                else -> true
            }
        val title = if (label == "event") MessageText.headline(m.text) ?: MessageReader.shortName(m.convoTitle).ifBlank { null } else if (label == "task") ask else null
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
