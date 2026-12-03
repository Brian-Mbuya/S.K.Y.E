package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.local.MessageMemory
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.data.remote.UnderstandIn
import com.jarvis.app.data.remote.UnderstandLine
import com.jarvis.app.data.remote.UnderstandOut
import com.jarvis.app.data.remote.UnderstandSlot
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.sensors.SensorWorker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * Turning a message into the right thing (2026-09-22, hardened 2026-09-23 twice):
 * reads [MessageIntel]'s notices and creates each as what it actually is — a
 * timetable-change proposal, an assessment, a task, or a reminder — and, since
 * the evening of the 23rd, reads every message as a line of its conversation
 * ([MessageReader]) and keeps it ([MessageMemory]):
 *
 *  - "4pm class iko" confirms his 16:00 — recorded against that class, said
 *    back on the screen, never turned into "Reply to EB1/CS/23";
 *  - "📍 BSR 302 ⏱ 7:00 PM" in the Rotaract group is an event he can add in
 *    one tap, and "It's today guys" moves it to today;
 *  - a question gets a reply suggestion only in a direct chat, or when it
 *    names him;
 *  - what the rules cannot place but that clearly says something is read by
 *    the Dell's model in the background, and comes back as a proposal.
 *
 * Used by the notification listener (as messages arrive), the capture bar (a
 * pasted message) and the simulator's back door.
 */
object MessageIntake {
    private const val TAG = "jarvis.intake"

    /** What a message became, and what Jarvis read in it that needed nothing doing. */
    data class Result(val captured: List<String>, val notes: List<String>) {
        val isEmpty: Boolean
            get() = captured.isEmpty() && notes.isEmpty()
    }

    /** The last meeting link each conversation posted, and when — "the link, then 'we start at 11'". */
    private val recentLinks = ConcurrentHashMap<String, Pair<String, Long>>()
    private const val LINK_MEMORY_MS = 30 * 60_000L

    /** How far back a conversation is read for context. */
    private const val HISTORY_MS = 24 * 60 * 60_000L

    /** The names he answers to in a group — a question needs him only then. */
    val HIS_NAMES = setOf("brian", "mbuya")

    /** "EB1/CS/23: Silvia" and "EB1/CS/23" are one conversation. */
    fun conversation(title: String): String = title.substringBefore(':').trim().lowercase(Locale.ROOT)

    suspend fun handle(
        app: JarvisApp,
        title: String,
        text: String,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis(),
        conversationTitle: String? = null,
        isGroup: Boolean? = null,
        sender: String? = null,
        /** The message's own time, when the app gave one. */
        stamp: Long? = null,
        /** Pasted into the capture bar: read, but not a line of any chat. */
        pasted: Boolean = false,
        /** The app the line came from, kept so a tap opens its chat. */
        pkg: String? = null,
    ): Result =
        // Every task this line makes knows where it came from (2026-10-27, Brian: "show me where it came from when I click
        // the task"): the chat, who said it, when, the words.
        kotlinx.coroutines.withContext(com.jarvis.app.notifications.TaskOrigin(com.jarvis.app.notifications.Source(conversationTitle ?: title, sender, stamp ?: nowMs, text.take(400)))) {
            handleLine(app, title, text, today, nowMs, conversationTitle, isGroup, sender, stamp, pasted, pkg)
        }

    private suspend fun handleLine(
        app: JarvisApp,
        title: String,
        text: String,
        today: LocalDate,
        nowMs: Long,
        conversationTitle: String?,
        isGroup: Boolean?,
        sender: String?,
        stamp: Long?,
        pasted: Boolean,
        pkg: String?,
    ): Result {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val startedAt = System.currentTimeMillis()
        val line = MessageReader.line(title, text, stamp ?: nowMs, conversationTitle, isGroup, sender)
        val memory = container.messages
        val id = MessageMemory.idOf(line.convo, line.sender, line.text, stamp)
        // Read once; a line that failed before is read again (15 Oct brief: no message disappears silently).
        val before = if (pasted) null else memory.byId(id)
        if (before != null && before.kind != FAILED) return Result(emptyList(), emptyList())
        if (before != null) memory.remove(id)
        if (!pasted && MessageReader.isNoise(line)) {
            memory.add(heard(id, line, MessageReader.Kind.NOISE, "").copy(pkg = pkg), nowMs)
            return Result(emptyList(), emptyList())
        }
        // The timetable with the extra classes he accepted, so a word about one of those finds its day.
        // The timetable with the extra classes he accepted, and those a listing just proposed, so
        // "no 10am class" finds the class the list the night before put at 10:00 (2026-09-28).
        val slots =
            runCatching { db.academicDao().slots() }.getOrDefault(emptyList()).let { timetable ->
                val accepted = runCatching { db.scheduleChangeDao().accepted(today.toString()) }.getOrDefault(emptyList())
                val proposedExtras =
                    runCatching { db.scheduleChangeDao().proposed() }.getOrDefault(emptyList())
                        .filter { it.kind == ScheduleChange.Kind.EXTRA.name && it.date >= today.toString() }
                        .map { it.copy(status = ScheduleChangeRow.ACCEPTED) }
                ClassChanges.withExtras(timetable, accepted + proposedExtras, today)
            }
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val units = (courses.map { it.code } + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT) }.toSet()
        val history = if (pasted) emptyList() else memory.conversation(line.convo, nowMs - HISTORY_MS).map { MessageReader.Line(it.convoTitle, it.sender, it.text, it.at, it.group) }

        val convo = line.convo
        val remembered = recentLinks[convo]?.takeIf { nowMs - it.second <= LINK_MEMORY_MS }?.first
        MessageIntel.LINK.find(text)?.value?.let { recentLinks[convo] = it to nowMs }

        val done = mutableListOf<String>()
        val notes = mutableListOf<String>()
        // Read whether or not a timetable is on the phone (2026-11-19: since the timetable came off on 11-03 this skipped every
        // class post, so "Cosc 428 GROUP PRACTICAL ASSIGNMENT" in EB1/CS/23 made nothing). Units come from the courses when
        // there are any, else from the post's own course code ([MessageIntel.unitIn]).
        val notices =
            MessageIntel.read(
                title, text, slots, today, myUnits = courses.map { it.code }.toSet(), recentLink = remembered,
                recent = history.asReversed().filter { nowMs - it.at <= 12 * 60 * 60_000L }.map { it.text },
                sentAt = Instant.ofEpochMilli(line.at).atZone(zone).toLocalDateTime(),
            )
        var kind = MessageReader.Kind.FYI
        var summary = ""
        var ref: String? = null

        val refs = mutableListOf<String>()
        if (notices.isNotEmpty()) {
            val from = if (pasted) null else com.jarvis.app.notifications.Source(line.convoTitle, line.sender, line.at, line.text.replace('\n', ' ').take(200))
            apply(app, notices, title, text, today, nowMs, done, notes, refs, from)
            ref = refs.firstOrNull()
            val top = notices.first()
            kind =
                when (top.action) {
                    MessageIntel.Action.NOTE -> MessageReader.Kind.LISTING
                    MessageIntel.Action.SCHEDULE_CHANGE, MessageIntel.Action.ASSESSMENT -> MessageReader.Kind.CHANGE
                    MessageIntel.Action.TASK -> MessageReader.Kind.TASK
                    MessageIntel.Action.REMINDER -> MessageReader.Kind.REMINDER
                }
            summary = (done.firstOrNull() ?: notes.firstOrNull() ?: top.title)
        } else {
            val read = readByRules(app, line, title, text, today, nowMs, now, slots, units, history, pasted, done, notes)
            kind = read.first
            summary = read.second
            ref = read.third
        }

        // When coursework is due — said in this line, or settled by it ([ChatRead.due]): onto the work it
        // is for, or (a group's own deadline) a reminder before it. Read on every line, notices or not.
        if (!pasted) {
            val before = done.size
            // A week of the chat, so a lecturer named days ago ties an address to the unit (ChatRead.unitByEmail).
            val week = runCatching { memory.conversation(line.convo, nowMs - 7L * 24 * 60 * 60_000L).map { MessageReader.Line(it.convoTitle, it.sender, it.text, it.at, it.group) } }.getOrDefault(history)
            ChatRead.due(line, week, units, slots, now)?.let { d -> runCatching { applyDue(app, d, today, done, notes) } }
            if (done.size > before && (kind == MessageReader.Kind.FYI || kind == MessageReader.Kind.NOISE)) {
                kind = MessageReader.Kind.TASK
                summary = done.last()
            }
        }

        val heard = heard(id, line, kind, summary, ref).copy(pkg = pkg)
        if (!pasted) {
            memory.add(heard, nowMs)
            // The tasks the rules made from this line go to the P4 to be checked (2026-10-19, the teacher): kept by the
            // line's id so a doubt can name them; sent only while he lets the Dell read his messages.
            runCatching {
                val made = db.eventDao().ofType(EventType.TASK_CREATED, startedAt).filter { EventFields.string(it, "from") == "message" }.mapNotNull { EventFields.string(it, "title") }
                if (made.isNotEmpty()) {
                    com.jarvis.app.ai.TeacherDoubts.made(app, id, made)
                    if (com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) container.outbox.queuePhoneReading(com.jarvis.app.ai.MessageMind.toTeacher(heard, "task"))
                }
            }
            EventLog.record(db, EventType.MESSAGE_READ, id, mapOf("kind" to kind.name, "in" to line.convoTitle), at = nowMs)
            // What the rules could not place, but that clearly says something: the Dell's model reads it —
            // unless he keeps his messages on the phone (Settings → Privacy).
            // The Dell's model reads first — it is the stronger reader, and the P4's from 2026-10-08. The phone's
            // own model (ai/MessageMind) takes what the Dell has not read after [MessageMind.DELL_FIRST_MS]:
            // offline, asleep, or kept on the phone by his privacy setting.
            // The Dell reads first again (2026-11-25, Brian's "lets do it" on the regression report): since 2026-10-20 it was
            // asked only when the phone had no model, so with Gemma on board it read nothing ("dell 0") and the stronger
            // reader sat idle. The phone's model still takes what the Dell has not answered (ReadState).
            if (kind == MessageReader.Kind.FYI && MessageReader.hasSignal(line) && com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) {
                container.scope.launch { runCatching { askModel(app, heard, history, slots, units) } }
            }
        }

        if (done.isNotEmpty()) {
            runCatching {
                val token = container.settings.token.first()
                if (token.isNotBlank()) container.outbox.drain(container.api(container.settings.baseUrl.first()), "Bearer $token")
            }
            SensorWorker.enqueue(app)
            Log.i(TAG, "captured from message: ${done.joinToString(" · ")}")
        } else if (kind == MessageReader.Kind.CONFIRM || kind == MessageReader.Kind.CHANGE) {
            SensorWorker.enqueue(app)
        }
        if (notes.isNotEmpty()) Log.i(TAG, "read: ${notes.joinToString(" · ")}")
        return Result(done, notes)
    }

    /**
     * A line no notice rule placed, read by the conversation rules: a confirmation, an event, a meeting agreed over the chat,
     * a plan, a room not settled, a job for him, a file posted, a question. Its own function (2026-12-02): handleLine was
     * 13,180 code units, past what ART compiles, so every message was read by the interpreter.
     */
    private suspend fun readByRules(
        app: JarvisApp,
        line: MessageReader.Line,
        title: String,
        text: String,
        today: LocalDate,
        nowMs: Long,
        now: ZonedDateTime,
        slots: List<com.jarvis.app.data.local.CachedSlot>,
        units: Set<String>,
        history: List<MessageReader.Line>,
        pasted: Boolean,
        done: MutableList<String>,
        notes: MutableList<String>,
    ): Triple<MessageReader.Kind, String, String?> {
        val db = app.container.database
        var kind = MessageReader.Kind.FYI
        var summary = ""
        var ref: String? = null
        val confirmed = MessageReader.confirmation(line, slots, units, now, history)
        val event = if (confirmed == null) MessageReader.event(line, units, now) else null
        // Read across the conversation ([ChatRead], 2026-10-01): a meeting agreed over several lines,
        // a job someone gave him by name, a file posted for a unit.
        val agreed = if (confirmed == null && event?.event == null) ChatRead.meeting(line, history, units, now) else null
        val moved = if (confirmed == null && event?.event == null && agreed == null && !pasted) followUpMovedAnEvent(app, line, today, nowMs) else null
        // A time said to him one-to-one: plans he made, offered as a card (2026-10-10: "Its from 4:00pm").
        // …or agreed across the chat, his own lines included: "kesho 5:30am?" then hers "Yeah. If it dont rain we will run"
        // (2026-11-19, Stacy). The model's reading of the whole chat ([com.jarvis.app.ai.ChatPlans]) still runs; this is
        // the floor that holds when the Dell is off and Gemma is slow.
        val plan =
            if (confirmed == null && event?.event == null && agreed == null && moved == null && !pasted) ChatRead.plan(line, units, now) ?: ChatRead.agreedInChat(line, history, units, now)
            else null
        val forHim = if (!pasted && agreed == null) ChatRead.requestForHim(line, HIS_NAMES) else null
        val posted = if (agreed == null && forHim == null) ChatRead.posted(line, units) else null
        // "COSC 434 venue TBA": no room to propose, but he should not just walk to the usual one.
        val unsettledWhat = if (confirmed == null && event?.event == null && moved == null) Consequence.unsettled(line.text) else null
        val unsettled =
            unsettledWhat?.let {
                val unit = ClassChanges.unitOf(line.text, units) ?: ClassChanges.unitOf(title, units)
                unit?.let { u -> Consequence.occurrence(u, slots, now, com.jarvis.app.capture.CaptureParser.parse(text, today, units)?.date) }
            }
        when {
            confirmed != null -> {
                kind = MessageReader.Kind.CONFIRM
                summary = confirmed.summary
                ref = confirmed.ref
                EventLog.record(db, EventType.CLASS_CONFIRMED, confirmed.ref, mapOf("by" to (line.sender ?: line.convoTitle), "in" to line.convoTitle, "text" to line.text.take(80)), at = nowMs)
                notes += confirmed.summary
            }
            event?.event != null -> {
                kind = MessageReader.Kind.EVENT
                summary = event.summary
                ref = event.ref
                val p = ClassChangeIntake.propose(app, event.event, nowMs)
                if (p.carded) done += event.summary else summary = p.line(today).also { notes += it }
                // A post can be an event and a job for him at once (2026-10-08: the GDG tracks schedule named
                // him to support two tracks); the job is a task as well as the event a card.
                if (forHim != null && offerTask(app, forHim, line.convo, line.text, line.convoTitle, line.group, line.sender, line.at)) done += "For you: $forHim"
            }
            agreed != null -> {
                kind = MessageReader.Kind.EVENT
                summary = addAgreedMeeting(app, agreed, line, today, nowMs)
                ref = "event:${line.convo}:${agreed.at.toLocalDate()}"
                done += summary
            }
            plan != null -> {
                kind = MessageReader.Kind.EVENT
                summary = proposePlan(app, plan, line, today, nowMs)
                ref = "event:${line.convo}:${plan.at.toLocalDate()}"
                done += summary
            }
            unsettled != null && unsettledWhat != null -> {
                kind = MessageReader.Kind.CHANGE
                val day = if (unsettled.start.toLocalDate() == today) "" else " " + unsettled.start.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)
                summary = "${unsettled.code}$day ${"%02d:%02d".format(unsettled.start.hour, unsettled.start.minute)}: $unsettledWhat not settled yet"
                ref = "class:${unsettled.code}:${unsettled.start.toLocalDate()}"
                EventLog.record(db, EventType.CLASS_UNSETTLED, ref, mapOf("by" to (line.sender ?: line.convoTitle), "in" to line.convoTitle, "what" to unsettledWhat, "text" to line.text.take(80)), at = nowMs)
                notes += summary
            }
            moved != null -> {
                val (day, name) = moved
                kind = MessageReader.Kind.EVENT
                summary = "${line.sender ?: line.convoTitle}: $name is ${if (day == today) "today" else if (day == today.plusDays(1)) "tomorrow" else day.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}"
            }
            forHim != null -> {
                kind = MessageReader.Kind.TASK
                summary = "For you: $forHim"
                if (offerTask(app, forHim, line.convo, line.text, line.convoTitle, line.group, line.sender, line.at)) done += summary else notes += summary
            }
            posted != null -> {
                summary = posted.line(line.convoTitle)
                if (posted.mayBeWork) {
                    // A file that may be work is the one time to open the chat: said as a task, so he knows when.
                    kind = MessageReader.Kind.TASK
                    // Short on the list; where it was posted goes in the notes (2026-12-03: the title ran to four lines, cut mid-word).
                    val task = "${posted.unit ?: MessageReader.shortName(line.convoTitle).ifBlank { line.convoTitle }} — read the ${posted.what}"
                    if (addTaskOnce(app, task, "Posted as a file in ${line.convoTitle.take(40)}; I read it as work for you.", "posted_file")) done += summary else notes += summary
                } else {
                    notes += summary
                }
            }
            MessageReader.isQuestion(line.text) -> {
                // His own line, echoed back by the notification ("You"), asks nothing of him.
                val forHim = (!line.group || MessageReader.addressesHim(line.text, HIS_NAMES)) && !line.convoTitle.equals("You", true) && !line.sender.equals("You", true)
                kind = if (forHim) MessageReader.Kind.ASK else MessageReader.Kind.FYI
                summary = if (forHim) "${line.sender ?: line.convoTitle} asked: ${line.text.trim().take(80)}" else ""
            }
        }
        return Triple(kind, summary, ref)
    }

    /** A line whose reading threw: kept with the reason, shown in the dump, read again on the next tick (at most [TRIES]). */
    const val FAILED = "FAILED"
    private const val TRIES = 3

    /**
     * Intake with an outcome every time (15 Oct brief: "every eligible incoming message must reach a durable, traceable
     * outcome"): read, or kept as FAILED with the stage and error class, logged without its words. Never throws.
     */
    /** Read the chat of the line [id] for a plan, in the background; one reading per chat at a time. */
    private fun planLater(app: JarvisApp, id: String) {
        app.container.scope.launch {
            planning.withLock {
                val heard = runCatching { app.container.messages.byId(id) }.getOrNull() ?: return@withLock
                runCatching { com.jarvis.app.ai.ChatPlans.onLine(app, heard) }.onFailure { Log.w(TAG, "plan reading failed: ${it.javaClass.simpleName}") }
                runCatching { askToTask(app, heard) }.onFailure { Log.w(TAG, "ask reading failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    private val planning = kotlinx.coroutines.sync.Mutex()

    /**
     * Something asked of him with a day ([ChatAsks], 2026-10-29: Angie's "be ready kukuwa na hio doh by kesho" made nothing):
     * a task once, due that day at 09:00, keeping the line it came from. Direct chats only, never his own lines.
     */
    internal suspend fun askToTask(app: JarvisApp, heard: com.jarvis.app.data.local.HeardMessage) {
        if (heard.group || heard.sender == MINE) return
        val zone = java.time.ZoneId.systemDefault()
        val said = java.time.Instant.ofEpochMilli(heard.at).atZone(zone).toLocalDate()
        val who = MessageReader.shortName(heard.convoTitle).ifBlank { heard.sender ?: heard.convoTitle }
        val ask = ChatAsks.read(heard.text, who, said) ?: return
        val c = app.container
        val pending = runCatching { c.database.taskDao().pending().map { it.title } }.getOrDefault(emptyList()) + runCatching { c.outbox.queuedTaskTitles() }.getOrDefault(emptyList())
        if (pending.any { it.equals(ask.title, ignoreCase = true) }) return
        val due = ask.due.atTime(9, 0).atZone(zone)
        val label = "for $who · " + due.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH))
        val queued =
            kotlinx.coroutines.withContext(com.jarvis.app.notifications.TaskOrigin(com.jarvis.app.notifications.Source(heard.convoTitle, heard.sender, heard.at, heard.text.take(400)))) {
                c.outbox.queueTask(ask.title, label, due.toOffsetDateTime().toString())
            }
        runCatching { c.database.taskDao().put(listOf(com.jarvis.app.data.local.CachedTask(com.jarvis.app.data.sync.Outbox.localId(queued), ask.title, label, "pending", System.currentTimeMillis()))) }
        CheckIns.setDue(app, ask.title, due.toInstant().toEpochMilli())
        EventLog.record(c.database, EventType.TASK_CREATED, null, mapOf("title" to ask.title, "from" to "chat ask", "with" to who, "due" to ask.due.toString()))
    }

    /**
     * A line he sent himself, as the chat app showed it (his reply from the notification, or from the chat — 2026-10-27,
     * Brian: yes to keeping what he sends in WhatsApp). Kept as his ("You") so a plan he made is read with the chat; it is
     * never a task or a question for him on its own.
     */
    suspend fun heardMine(app: JarvisApp, chat: String, text: String, at: Long, pkg: String?) {
        if (text.isBlank()) return
        val line = MessageReader.line(chat, text, at, chat, false, MINE)
        val id = MessageMemory.idOf(line.convo, MINE, line.text, at)
        if (app.container.messages.byId(id) != null) return
        // The same line seen twice (the send tap, and the notification's copy of his reply) is one line.
        if (app.container.messages.conversation(line.convo, at - 5 * 60_000L).any { it.sender == MINE && it.text.trim() == line.text.trim() }) return
        app.container.messages.add(heard(id, line, MessageReader.Kind.FYI, "You: ${text.take(100)}").copy(pkg = pkg, via = "you"))
        planLater(app, id)
    }

    /** How his own lines are named in a chat. */
    const val MINE = "You"

    suspend fun handleSafely(
        app: JarvisApp,
        title: String,
        text: String,
        conversationTitle: String? = null,
        isGroup: Boolean? = null,
        sender: String? = null,
        stamp: Long? = null,
        pkg: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val line = MessageReader.line(title, text, stamp ?: nowMs, conversationTitle, isGroup, sender)
        val id = MessageMemory.idOf(line.convo, line.sender, line.text, stamp)
        return try {
            handle(app, title, text, nowMs = nowMs, conversationTitle = conversationTitle, isGroup = isGroup, sender = sender, stamp = stamp, pkg = pkg)
            // A one-to-one chat is read whole for a plan, after the line is in (2026-10-27): off the intake's path, since the
            // Dell's P4 may take minutes and Gemma tens of seconds.
            if (line.group != true) planLater(app, id)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            val tries = (app.container.messages.byId(id)?.phoneTries ?: 0) + 1
            Log.w(TAG, "message $id from $pkg failed at intake (try $tries): ${e.javaClass.simpleName}")
            runCatching {
                app.container.messages.remove(id)
                app.container.messages.add(
                    heard(id, line, MessageReader.Kind.FYI, "Not read: ${e.javaClass.simpleName}").copy(kind = if (tries >= TRIES) "FAILED_FINAL" else FAILED, pkg = pkg, phoneTries = tries),
                    nowMs,
                )
                EventLog.record(app.container.database, EventType.MESSAGE_FAILED, id, mapOf("pkg" to pkg, "stage" to "intake", "error" to e.javaClass.simpleName, "try" to tries), at = nowMs)
            }
            false
        }
    }

    /** The lines that failed, read again; returns how many were read this time. */
    suspend fun retryFailed(app: JarvisApp, nowMs: Long = System.currentTimeMillis()): Int {
        val failed = runCatching { app.container.messages.since(nowMs - 3 * 24 * 60 * 60_000L) }.getOrDefault(emptyList()).filter { it.kind == FAILED }
        var read = 0
        for (m in failed) {
            if (handleSafely(app, m.convoTitle, m.text, conversationTitle = m.convoTitle, isGroup = m.group, sender = m.sender, stamp = m.at, pkg = m.pkg, nowMs = nowMs)) read++
        }
        return read
    }

    private fun heard(id: String, line: MessageReader.Line, kind: MessageReader.Kind, summary: String, ref: String? = null) =
        HeardMessage(id = id, convo = line.convo, convoTitle = line.convoTitle, sender = line.sender, text = line.text.take(600), at = line.at, group = line.group, kind = kind.name, summary = summary, ref = ref)

    // --- what the conversation settled ([ChatRead], 2026-10-01) -----------------------------------------

    /**
     * A meeting the chat agreed goes on his timeline: proposed through the same checks as any word
     * (a duplicate is "already heard"), then taken the way his "Add" tap takes it — agreed in the chat
     * is enough (Brian: "automated … without me telling it"). Returns the HEARD line.
     */
    /** A plan from a direct chat, as a card: "With michelle.kobe · today 16:00?" — his tap adds it, an ignore drops it. */
    private suspend fun proposePlan(app: JarvisApp, p: ChatRead.Plan, line: MessageReader.Line, today: LocalDate, nowMs: Long): String {
        val change =
            ScheduleChange(
                kind = ScheduleChange.Kind.EVENT,
                unit = "${Consequence.PLAN_PREFIX}${p.who}".take(40),
                date = p.at.toLocalDate(),
                time = p.at.toLocalTime(),
                venue = null,
                source = listOfNotNull(line.convoTitle.take(40), line.sender).joinToString(" · "),
                excerpt = listOfNotNull(p.title, p.condition, line.text.take(120)).joinToString(" · ").take(160),
                confidence = if (p.agreed) 0.7 else 0.5,
            )
        ClassChangeIntake.propose(app, change, nowMs)
        val date = p.at.toLocalDate()
        val day = when (date) { today -> "today"; today.plusDays(1) -> "tomorrow"; else -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) }
        return (p.title ?: "With ${p.who}") + " · $day %02d:%02d".format(p.at.hour, p.at.minute) + (p.condition?.let { " · $it" } ?: "") + if (p.agreed) "" else "?"
    }

    private suspend fun addAgreedMeeting(app: JarvisApp, m: ChatRead.Agreed, line: MessageReader.Line, today: LocalDate, nowMs: Long): String {
        val change =
            ScheduleChange(
                kind = ScheduleChange.Kind.EVENT,
                unit = m.title.take(40),
                date = m.at.toLocalDate(),
                time = m.at.toLocalTime(),
                venue = if (m.online) "Online" else null,
                source = listOfNotNull(line.convoTitle.take(40), line.sender).joinToString(" · "),
                excerpt = listOfNotNull(m.link, m.basis).joinToString(" · ").take(160),
                confidence = 0.8,
            )
        val p = ClassChangeIntake.propose(app, change, nowMs)
        val id = p.id
        if (id != null && p.carded) {
            runCatching { com.jarvis.app.notifications.InterventionReceiver.respond(app, "change:$id", InterventionAction.ACCEPT.response) }
        }
        val date = m.at.toLocalDate()
        val day = when (date) { today -> "today"; today.plusDays(1) -> "tomorrow"; else -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) }
        val clock = "%02d:%02d".format(m.at.hour, m.at.minute)
        return if (p.carded) "${m.title} · $day $clock — added" else "${m.title} · $day $clock — already on"
    }

    /**
     * A due date the chat gave. The work's own due lands on the open coursework it is for — the group
     * work when it is group work, the undated one first — or on new coursework when none is open; a
     * group's inner deadline ("9pm it is") rings half an hour before instead.
     */
    private suspend fun applyDue(app: JarvisApp, d: ChatRead.Due, today: LocalDate, done: MutableList<String>, notes: MutableList<String>) {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val clock = "%02d:%02d".format(d.at.hour, d.at.minute)
        if (!d.final) {
            val now = ZonedDateTime.now(zone)
            val fireAt = d.at.atZone(zone).minusMinutes(MessageIntel.DEADLINE_LEAD_MINUTES).let { if (it.isAfter(now.plusSeconds(30))) it else now.plusMinutes(1) }
            val words = "${d.unit} ${d.work}: done by $clock"
            val upcoming = runCatching { db.reminderDao().upcoming(System.currentTimeMillis()) }.getOrDefault(emptyList())
            if (upcoming.none { it.kind == "reminder" && LocalReminders.displayTitle(it.title) == words }) {
                LocalReminders.add(container, app, words, fireAt)
                done += "$words (${d.why}) · rings ${"%02d:%02d".format(fireAt.hour, fireAt.minute)}"
            }
            return
        }
        val tasks = runCatching { db.taskDao().pending() }.getOrDefault(emptyList())
        val assessments = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())
        val open = CourseworkBook.open(tasks, assessments, today).filter { it.unit.equals(d.unit, ignoreCase = true) }
        val group = "group" in d.work
        val target =
            open.filter { it.group == group }.let { same -> same.firstOrNull { it.due == null } ?: same.firstOrNull() }
                ?: open.firstOrNull { it.due == null }
                ?: open.firstOrNull()
                ?: Coursework(d.unit, d.work, "", null, null, group, null, null).also { c ->
                    container.outbox.queueTask(c.title, d.why)
                    EventLog.record(db, EventType.TASK_CREATED, null, mapOf("title" to c.title, "from" to "message", "what" to "coursework"))
                }
        val day = "${d.at.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)} ${d.at.dayOfMonth} ${d.at.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)}"
        val timed = d.at.toLocalTime() != LocalTime.of(23, 59)
        if (CourseworkDue.attach(app, target, d.at, d.why)) done += "${target.title}: due $day${if (timed) " $clock" else ""} (${d.why})"
        else notes += "${target.title}: due $day — already on record"
    }

    /** A task, unless one with the same words is already open. True when it was added. */
    /**
     * A line asked of him: the P4 decides whether it is a task and names it ([com.jarvis.app.ai.TaskMind], 2026-11-04). True:
     * it is in hand. While Settings → Privacy keeps his messages off the Dell, the phone's own reading stands.
     */
    private suspend fun offerTask(app: JarvisApp, said: String, convo: String, text: String, chat: String, group: Boolean, sender: String?, at: Long): Boolean {
        val detail = "Asked in $chat"
        if (!com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) return addTaskOnce(app, said, detail, "asked_of_him", text, at)
        val nowMs = System.currentTimeMillis()
        val id = MessageMemory.idOf(convo, sender, text, at)
        com.jarvis.app.ai.TaskMind.hold(app, com.jarvis.app.ai.TaskMind.Held(id, convo, text, chat, group, sender, at, said, detail, "asked_of_him", nowMs))
        app.container.scope.launch { runCatching { com.jarvis.app.ai.TaskMind.drain(app) } }
        return true
    }

    /** The P4 said yes: the task, and a reading waiting for his word, so "Not a task" or a delete teaches it. */
    suspend fun addFromP4(app: JarvisApp, title: String, held: com.jarvis.app.ai.TaskMind.Held) {
        if (!addTaskOnce(app, title, held.detail, held.what, held.text, held.at)) return
        runCatching {
            val nowMs = System.currentTimeMillis()
            val p = com.jarvis.app.ai.LabelBook.Pending(
                messageId = held.messageId, text = held.text.take(300), chat = held.chat, group = held.group, kind = "task", readBy = READ_BY_DELL,
                at = nowMs, task = TaskTitles.clean(title),
            )
            app.container.labels.reading(p, nowMs)
        }
        runCatching {
            val c = app.container
            val token = c.settings.token.first()
            if (token.isNotBlank()) c.outbox.drain(c.api(c.settings.baseUrl.first()), "Bearer $token")
        }
    }

    private suspend fun addTaskOnce(app: JarvisApp, said: String, detail: String, what: String, text: String? = null, at: Long? = null): Boolean {
        // A name, never a number or a link from the message (2026-11-03).
        val title = TaskTitles.clean(said)
        val db = app.container.database
        val pending = runCatching { db.taskDao().pending().map { it.title } }.getOrDefault(emptyList())
        val queued = runCatching { app.container.outbox.queuedTaskTitles() }.getOrDefault(emptyList())
        if ((pending + queued).any { com.jarvis.app.ai.MessageMind.sameWords(it, title) }) return false
        // What the world adds (2026-10-20): the day it names is a holiday, or a weekend for an office.
        val note = com.jarvis.app.ai.WorldNow.taskNote(title, LocalDate.now())
        // When it is due, read from the line it came from in exact code ([MessageDue], 2026-11-16): a task from a chat had
        // no due, so the day planner could only place it by age and no "did you do it?" ever came.
        val origin = kotlin.coroutines.coroutineContext[com.jarvis.app.notifications.TaskOrigin]?.source
        val line = text ?: origin?.excerpt
        val sent = at ?: origin?.at ?: System.currentTimeMillis()
        val due = line?.let { l -> runCatching { MessageDue.of(l, sent, units = unitsOf(app)) }.getOrNull() }
        val dueWords = due?.let { "due " + it.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)) }
        app.container.outbox.queueTask(title, listOfNotNull(detail, dueWords, note).joinToString(" · "), due?.toOffsetDateTime()?.toString())
        if (due != null) runCatching { CheckIns.setDue(app, title, due.toInstant().toEpochMilli()) }
        EventLog.record(db, EventType.TASK_CREATED, null, listOfNotNull("title" to title, "from" to "message", "what" to what, due?.let { "due" to it.toString() }).toMap())
        return true
    }

    /**
     * The chats read again with today's rules, once after an update (2026-10-01): what the old rules let
     * slip and is still ahead lands now — a meeting agreed for tomorrow, the project's presentation date,
     * a job someone gave him by name in the last day. Nothing already past; nothing said twice.
     */
    /**
     * The last day's one-to-one chats read again for plans, once after the 2026-10-10 update: "Its from 4:00pm"
     * came before [ChatRead.plan] existed and was filed as nothing, with the plan still ahead that afternoon.
     */
    suspend fun catchUpPlans(app: JarvisApp, nowMs: Long = System.currentTimeMillis()): List<String> {
        val container = app.container
        val db = container.database
        val now = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val units = (courses.map { it.code } + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT) }.toSet()
        val done = mutableListOf<String>()
        for (heard in container.messages.since(nowMs - 24 * 60 * 60_000L).filter { !it.group }) {
            val line = MessageReader.line(heard.convoTitle, heard.text, heard.at, conversationTitle = heard.convoTitle, isGroup = false, sender = heard.sender)
            if (MessageReader.isNoise(line)) continue
            ChatRead.plan(line, units, now)?.let { p -> runCatching { done += proposePlan(app, p, line, now.toLocalDate(), nowMs) } }
        }
        return done
    }

    suspend fun catchUp(app: JarvisApp, nowMs: Long = System.currentTimeMillis()): List<String> {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = now.toLocalDate()
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val units = (courses.map { it.code } + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT) }.toSet()
        if (units.isEmpty()) return emptyList()
        val done = mutableListOf<String>()
        val notes = mutableListOf<String>()
        for ((_, heard) in container.messages.since(nowMs - MessageMemory.KEEP_MS).groupBy { it.convo }) {
            // Each kept line read again as a line: one kept before WhatsApp's labels were read right has
            // "⤷ You got a reply" for a sender and "~ Msoo: …" in its words — split here as it is today.
            val lines = heard.sortedBy { it.at }.map { MessageReader.line(it.convoTitle, it.text, it.at, conversationTitle = it.convoTitle, isGroup = it.group, sender = it.sender) }
            for ((i, line) in lines.withIndex()) {
                if (MessageReader.isNoise(line)) continue
                val history = lines.subList(0, i)
                ChatRead.meeting(line, history, units, now)?.let { m -> runCatching { done += addAgreedMeeting(app, m, line, today, nowMs) } }
                ChatRead.due(line, history, units, slots, now)?.let { d -> runCatching { applyDue(app, d, today, done, notes) } }
                if (nowMs - line.at <= 24 * 60 * 60_000L) {
                    ChatRead.requestForHim(line, HIS_NAMES)?.let { ask -> if (runCatching { offerTask(app, ask, line.convo, line.text, line.convoTitle, line.group, line.sender, line.at) }.getOrDefault(false)) done += "For you: $ask" }
                }
            }
        }
        if (done.isNotEmpty()) {
            Log.i(TAG, "caught up: ${done.joinToString(" · ")}")
            SensorWorker.enqueue(app)
        }
        return done
    }

    /**
     * "It's today guys" after the poster: the conversation's event moves to the
     * day it now says. Returns the new day, or null when there was nothing to move.
     */
    private suspend fun followUpMovedAnEvent(app: JarvisApp, line: MessageReader.Line, today: LocalDate, nowMs: Long): Pair<LocalDate, String>? {
        val day = MessageReader.dayFollowUp(line, today) ?: return null
        val recent = app.container.messages.conversation(line.convo, nowMs - 6 * 60 * 60_000L).lastOrNull { it.kind == MessageReader.Kind.EVENT.name && it.ref?.startsWith("event:") == true } ?: return null
        val dao = app.container.database.scheduleChangeDao()
        val open = runCatching { dao.proposed() }.getOrDefault(emptyList()).lastOrNull { it.kind == ScheduleChange.Kind.EVENT.name && it.source.startsWith(line.convoTitle.take(40)) } ?: return null
        if (open.date == day.toString()) return day to open.unit
        runCatching { dao.decide(open.id, ScheduleChangeRow.IGNORED, nowMs) }
        ClassChangeIntake.propose(
            app,
            ScheduleChange(ScheduleChange.Kind.EVENT, open.unit, day, open.time?.let { LocalTime.parse(it) }, open.venue, open.source, open.excerpt, open.confidence),
        )
        app.container.messages.update(recent.id) { it.copy(ref = "event:${line.convo}:$day") }
        return day to open.unit
    }

    /** The notices [MessageIntel] found, each created as what it is. */
    private suspend fun apply(
        app: JarvisApp,
        notices: List<MessageIntel.Notice>,
        title: String,
        text: String,
        today: LocalDate,
        nowMs: Long,
        done: MutableList<String>,
        notes: MutableList<String>,
        /** The cards it raised ("change:12"), so HEARD can say what became of the word. */
        refs: MutableList<String>,
        /** Where the line came from: kept beside any reminder it makes (repair notes P). */
        from: com.jarvis.app.notifications.Source? = null,
    ) {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        var scheduleHandled = false
        val pendingTasks = runCatching { db.taskDao().pending().map { it.title } }.getOrDefault(emptyList()).toMutableSet()
        val upcoming = runCatching { db.reminderDao().upcoming(nowMs) }.getOrDefault(emptyList()).toMutableList()
        val assessments = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())

        for (n in notices) {
            when (n.action) {
                MessageIntel.Action.NOTE -> notes += n.title
                MessageIntel.Action.SCHEDULE_CHANGE -> {
                    val change = n.change
                    val proposed =
                        when {
                            change != null -> ClassChangeIntake.propose(app, change, nowMs)
                            !scheduleHandled -> ClassChangeIntake.handle(app, title, text, today, nowMs).also { scheduleHandled = true }
                            else -> null
                        }
                    // A card is something done; a word that changed nothing is said back, and why.
                    proposed?.let { p ->
                        if (p.carded) {
                            done += p.line(today)
                            refs += "change:${p.id}"
                        } else {
                            notes += p.line(today)
                        }
                    }
                }
                // A CAT with no date is coursework in progress, not a test today (2026-09-29: "Cat1
                // (INDIVIDUAL) — choose a system interface…" was dated the day it came, and gone by
                // the next). It is an open task until a date is said; the date, when it comes,
                // becomes the assessment and the two are read as one ([CourseworkBook]).
                MessageIntel.Action.ASSESSMENT -> {
                    // The same line can call the class off too (2026-12-02: "No COSC428, … prepare for a sit-in cat, dates not
                    // confirmed" became an undated CAT and the 10:00 class stayed on).
                    if (!scheduleHandled) {
                        ClassChanges.detect(title, text, slots, today)?.takeIf { it.kind == ScheduleChange.Kind.CANCELLED }?.let { c ->
                            ClassChangeIntake.propose(app, c, nowMs)?.let { p -> if (p.carded) { done += p.line(today); refs += "change:${p.id}" } else notes += p.line(today) }
                            scheduleHandled = true
                        }
                    }
                    if (n.at == null) {
                        if (pendingTasks.none { CourseworkBook.isCoursework(it) && it.startsWith(n.title.substringBefore(" (")) }) {
                            container.outbox.queueTask(n.title, n.detail)
                            pendingTasks += n.title
                            EventLog.record(db, EventType.TASK_CREATED, null, mapOf("title" to n.title, "from" to "message", "what" to "coursework"))
                            done += "${n.title} · open, no due date yet"
                        }
                        continue
                    }
                    val courseId = courses.firstOrNull { it.code.equals(n.unit, ignoreCase = true) }?.id
                        ?: slots.firstOrNull { it.courseCode.equals(n.unit, ignoreCase = true) }?.courseId
                    val date = (n.at?.toLocalDate() ?: today).toString()
                    val known = assessments.any { it.courseCode.equals(n.unit, ignoreCase = true) && it.assessmentDate == date }
                    if (courseId != null && !known) {
                        container.outbox.queueAssessment(
                            AssessmentCreate(
                                courseId = courseId,
                                kind = "CAT",
                                title = n.title,
                                assessmentDate = date,
                                dueTime = n.at?.toLocalTime()?.toString(),
                                notes = n.detail.take(200),
                            ),
                        )
                        done += n.title
                    } else if (courseId == null && n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        done += n.title
                    }
                }
                MessageIntel.Action.TASK -> {
                    // A group brief for work already open is that work (2026-10-01: the COSC 434 brief made
                    // "COSC 434 — assignment" beside "COSC 434 — CAT (group project)"); its date lands on it
                    // through [ChatRead.due] instead of a second task.
                    val groupish = n.kind == MessageIntel.Kind.GROUP_WORK || Regex("""\b(group|present)""").containsMatchIn("$title $text".lowercase(Locale.ROOT))
                    val openGroupWork = n.unit != null && pendingTasks.any { CourseworkBook.isCoursework(it) && it.startsWith("${n.unit} ") && "group" in it.lowercase(Locale.ROOT) }
                    if (groupish && openGroupWork) {
                        notes += "${n.unit} group work is already open"
                        continue
                    }
                    if (n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        EventLog.record(db, EventType.TASK_CREATED, null, mapOf("title" to n.title, "from" to "message"))
                        done += n.title
                    }
                }
                MessageIntel.Action.REMINDER -> {
                    val at = n.at?.atZone(zone)
                    val now = ZonedDateTime.now(zone)
                    if (at != null && at.isAfter(now)) {
                        // Ring before the thing starts; if that moment has passed, now.
                        val fireAt = at.minusMinutes(n.leadMinutes).let { if (it.isAfter(now.plusSeconds(30))) it else now.plusMinutes(1) }
                        val reminder = reminderTitle(n.title, n.link)
                        val fireMs = fireAt.toInstant().toEpochMilli()
                        // One event, however many groups post it and whatever they call it (repair notes O):
                        // the second post is another source on the same reminder, not a second alarm.
                        val twin = upcoming.firstOrNull { it.kind == "reminder" && EventIdentity.same(it.title, it.fireAt, reminder, fireMs) }
                        if (twin == null) {
                            val row = LocalReminders.add(container, app, reminder, fireAt)
                            upcoming += row
                            from?.let { runCatching { container.provenance.add(reminder, fireMs, it) } }
                            done += "${n.title} · rings ${"%02d:%02d".format(fireAt.hour, fireAt.minute)}"
                        } else {
                            from?.let { runCatching { container.provenance.add(twin.title, twin.fireAt, it) } }
                            notes += "${n.title} — already on as “${LocalReminders.displayTitle(twin.title)}”"
                        }
                    } else if (at == null && n.title !in pendingTasks) {
                        container.outbox.queueTask(n.title, n.detail)
                        pendingTasks += n.title
                        done += n.title
                    }
                }
            }
        }
    }

    // --- the Dell's model, for what the rules could not place ---------------------------------

    /**
     * What the Dell missed while it was off, read now it is back (2026-10-13, Brian: "the p4 is still idle, why, make the
     * p4 process the data like maybe in intervals cause it won't always be running"). Tonight's three @lewis.dev lines
     * failed at 21:23 with the Dell down and were never sent again. From the worker, every half hour: the day's lines the
     * Dell failed on or never answered ([ReadState.dellRetry]), ten at a time, oldest first.
     */
    suspend fun dellCatchUp(app: JarvisApp, nowMs: Long = System.currentTimeMillis()): Int {
        if (!com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) return 0
        val container = app.container
        val db = container.database
        val due = container.messages.since(nowMs - com.jarvis.app.ai.ReadState.MAX_AGE_MS).filter { com.jarvis.app.ai.ReadState.dellRetry(it, nowMs) }.take(10)
        if (due.isEmpty()) return 0
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val units = (courses.map { it.code } + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT) }.toSet()
        for (h in due) {
            val history = container.messages.conversation(h.convo, h.at - HISTORY_MS).filter { it.at < h.at }.map { MessageReader.Line(it.convoTitle, it.sender, it.text, it.at, it.group) }
            runCatching { askModel(app, h, history, slots, units) }
        }
        return due.size
    }

    /**
     * Ask the Dell's model to read one line with its conversation, once. The
     * answer lands as what the rules would have made — a confirmation noted,
     * an event or a change proposed (one tap to accept), a task — and the
     * memory line is updated so the screen says what was read. Offline, over
     * budget, or no model: nothing happens, and nothing waits.
     */
    private suspend fun askModel(app: JarvisApp, heard: HeardMessage, history: List<MessageReader.Line>, slots: List<com.jarvis.app.data.local.CachedSlot>, units: Set<String>) {
        val container = app.container
        val token = container.settings.token.first()
        // No sign-in: never sent; the phone's model takes it after its window (ai/ReadState).
        if (token.isBlank()) return
        container.messages.update(heard.id) { com.jarvis.app.ai.ReadState.dellAsked(it, System.currentTimeMillis()) }
        val zone = ZoneId.systemDefault()
        fun iso(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toOffsetDateTime().toString()
        val body =
            UnderstandIn(
                conversation = heard.convoTitle,
                group = heard.group,
                sender = heard.sender,
                text = heard.text,
                at = iso(heard.at),
                now = ZonedDateTime.now(zone).toOffsetDateTime().toString(),
                history = history.takeLast(6).map { UnderstandLine(it.sender, it.text.take(300), iso(it.at)) },
                timetable = slots.map { UnderstandSlot(it.courseCode, it.weekday, it.startTime, it.endTime, it.venue) },
                units = units.toList(),
            )
        // The outcome is written either way (2026-10-09): a Dell that is off, over its cap or failing hands the
        // line to the phone's model at once instead of leaving it read by neither brain.
        val out = runCatching { container.api(container.settings.baseUrl.first()).understandMessage("Bearer $token", body) }
        val answer = out.getOrNull()
        answer?.skipped?.let { Log.i(TAG, "model skipped ${heard.id}: $it") }
        out.exceptionOrNull()?.let { Log.i(TAG, "the Dell could not read ${heard.id}: ${it.javaClass.simpleName}") }
        // Every Dell reading waits for his answer too (roadmap M1), with the line before it.
        if (answer != null && answer.skipped == null) {
            runCatching {
                container.labels.reading(
                    com.jarvis.app.ai.LabelBook.Pending(
                        messageId = heard.id, text = heard.text.take(300), chat = heard.convoTitle, group = heard.group, kind = answer.kind.lowercase(Locale.ROOT),
                        readBy = READ_BY_DELL, at = System.currentTimeMillis(), before = history.lastOrNull()?.text?.take(300),
                        taxonomy = com.jarvis.app.ai.MessageMind.TAXONOMY_KINDS, prompt = "dell", model = "dell",
                    ),
                )
            }
        }
        val applied = answer != null && answer.skipped == null && runCatching { applyModel(app, heard, answer) }.isSuccess
        container.messages.update(heard.id) { com.jarvis.app.ai.ReadState.dellAnswered(it, answer?.skipped, out.exceptionOrNull(), applied) }
    }

    const val READ_BY_DELL = "dell"
    const val READ_BY_PHONE = "phone"

    /** His Accept or Ignore on the card this reading made will be its label (dual brain M4, ai/LabelBook). */
    private suspend fun labelLater(app: JarvisApp, changeId: Long, heard: HeardMessage, kind: String, readBy: String) {
        runCatching {
            app.container.labels.proposed(
                com.jarvis.app.ai.LabelBook.Pending(
                    changeId = changeId, messageId = heard.id, text = heard.text.take(300), chat = heard.convoTitle, group = heard.group,
                    kind = kind.lowercase(Locale.ROOT), readBy = readBy, at = System.currentTimeMillis(),
                ),
            )
        }
    }

    /** The kinds [applyModel] handles: every kind of shared/contracts/understand.v1.json ("fyi" changes nothing). */
    val MODEL_KINDS = setOf("confirm", "cancel", "move", "venue", "event", "task", "ask", "fyi", "noise")

    /** How far ahead a model's event may be dated before it is read as a wrong year or a misread. */
    const val EVENT_AHEAD_DAYS = 60L

    /**
     * Whether a model's event reading is backed by its line, as the Dell's `checked()` asks of its own readings: the line
     * states a clock time, and the day is from today to [EVENT_AHEAD_DAYS] ahead.
     */
    internal fun eventBacked(heard: HeardMessage, day: LocalDate, today: LocalDate): Boolean {
        val sent = java.time.Instant.ofEpochMilli(heard.at).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
        if (ChatRead.clock(heard.text, sent) == null) return false
        return !day.isBefore(today) && !day.isAfter(today.plusDays(EVENT_AHEAD_DAYS))
    }

    /** The model's reading, through the same doors the rules use. */
    suspend fun applyModel(app: JarvisApp, heard: HeardMessage, out: UnderstandOut, by: String = "the Dell", readBy: String = READ_BY_DELL) =
        kotlinx.coroutines.withContext(com.jarvis.app.notifications.TaskOrigin(com.jarvis.app.notifications.Source(heard.convoTitle, heard.sender, heard.at, heard.text.take(400)))) {
            applyReading(app, heard, out, by, readBy)
        }

    private suspend fun applyReading(app: JarvisApp, heard: HeardMessage, out: UnderstandOut, by: String, readBy: String) {
        val db = app.container.database
        val today = LocalDate.now()
        val date = out.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val time = out.time?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() }
        val source = listOfNotNull(heard.convoTitle.take(40), heard.sender).joinToString(" · ") + " · read by $by"
        var kind = MessageReader.Kind.FYI
        var ref: String? = null
        val unit = out.unit?.uppercase(Locale.ROOT)?.replace(Regex("""^([A-Z]{3,4})\s?-?\s?(\d{3})$"""), "$1 $2")
        // Every model reading becomes a proposal he accepts or ignores, never an action,
        // so the bar is low; the model leaves 0.5 when it has no view.
        if (out.kind.lowercase(Locale.ROOT) !in MODEL_KINDS) Log.w(TAG, "a kind outside the contract: ${out.kind}")
        if (out.confidence >= 0.4) {
            when (out.kind.lowercase(Locale.ROOT)) {
                "confirm" -> if (unit != null) {
                    val day = date ?: today
                    ref = "class:$unit:$day"
                    kind = MessageReader.Kind.CONFIRM
                    EventLog.record(db, EventType.CLASS_CONFIRMED, ref, mapOf("by" to (heard.sender ?: heard.convoTitle), "in" to heard.convoTitle, "via" to "model"))
                }
                // A change to a class on a day that class does not meet is not a change (the model
                // once moved Friday's COSC 451 "tomorrow", a Thursday): Python checks the timetable.
                "cancel", "move", "venue" -> if (unit != null && unit in unitsOf(app) && meetsOn(app, unit, date ?: today)) {
                    val k = when (out.kind.lowercase(Locale.ROOT)) { "cancel" -> ScheduleChange.Kind.CANCELLED; "move" -> ScheduleChange.Kind.MOVED; else -> ScheduleChange.Kind.VENUE }
                    if (k != ScheduleChange.Kind.MOVED || time != null) {
                        val p = ClassChangeIntake.propose(app, ScheduleChange(k, unit, date ?: today, time, out.venue, source, heard.text.take(160), out.confidence.coerceAtMost(0.7)))
                        // A reading that changed nothing (said already, a class over) stays out of HEARD's list.
                        if (p.carded) {
                            p.id?.let { labelLater(app, it, heard, out.kind, readBy) }
                            kind = MessageReader.Kind.CHANGE
                            ref = "change:${p.id}"
                        }
                    }
                }
                // An event needs its time in the line itself, and a day that is not past or months off (2026-12-01: an
                // Instagram link about Ethiopia was read as "Their Coffee Time fellowship" Tue 13:00, a time it never said).
                "event" -> if (time != null && eventBacked(heard, date ?: today, today)) {
                    val title = out.title?.take(28)?.ifBlank { null } ?: MessageReader.shortName(heard.convoTitle).ifBlank { "Event" }
                    val p = ClassChangeIntake.propose(app, ScheduleChange(ScheduleChange.Kind.EVENT, title, date ?: today, time, out.venue, source, heard.text.take(160), out.confidence.coerceAtMost(0.7)))
                    if (p.carded) p.id?.let { labelLater(app, it, heard, out.kind, readBy) }
                    kind = MessageReader.Kind.EVENT
                    ref = "event:${heard.convo}:${date ?: today}"
                }
                "task" -> {
                    // A task is created, not proposed: only when the model is sure, with a deed for a title (never the
                    // whole message, 2026-10-20), and once — the same words already on his list or on their way are it.
                    val title = out.title?.take(80).orEmpty()
                    if (title.isNotBlank() && out.confidence >= 0.6) {
                        offerTask(app, title, heard.convo, heard.text, heard.convoTitle, heard.group, heard.sender, heard.at)
                        // "Not a task" on this task will be this reading's label (roadmap M1).
                        runCatching { app.container.labels.madeTask(heard.id, title) }
                        kind = MessageReader.Kind.TASK
                    }
                }
                "ask" -> kind = if (out.needsReply) MessageReader.Kind.ASK else MessageReader.Kind.FYI
                "noise" -> kind = MessageReader.Kind.NOISE
            }
        }
        app.container.messages.update(heard.id) { it.copy(kind = kind.name, summary = out.summary.take(140), ref = ref ?: it.ref, via = "model", readBy = readBy) }
        if (kind != MessageReader.Kind.FYI && kind != MessageReader.Kind.NOISE) SensorWorker.enqueue(app)
    }

    private suspend fun meetsOn(app: JarvisApp, unit: String, date: LocalDate): Boolean =
        runCatching { app.container.database.academicDao().slots() }.getOrDefault(emptyList())
            .any { it.courseCode.equals(unit, ignoreCase = true) && it.weekday == date.dayOfWeek.value - 1 }

    private suspend fun unitsOf(app: JarvisApp): Set<String> {
        val db = app.container.database
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        return (courses.map { it.code } + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT) }.toSet()
    }

    /** The reminder's words, with the link riding along so the alarm can offer Join (the Dell keeps the text). */
    fun reminderTitle(title: String, link: String?): String = if (link == null) title else "$title · $link"
}
