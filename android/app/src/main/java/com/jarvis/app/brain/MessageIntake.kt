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
    private val HIS_NAMES = setOf("brian", "mbuya")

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
    ): Result {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val line = MessageReader.line(title, text, stamp ?: nowMs, conversationTitle, isGroup, sender)
        val memory = container.messages
        val id = MessageMemory.idOf(line.convo, line.sender, line.text, stamp)
        if (!pasted && memory.byId(id) != null) return Result(emptyList(), emptyList())
        if (!pasted && MessageReader.isNoise(line)) {
            memory.add(heard(id, line, MessageReader.Kind.NOISE, ""), nowMs)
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
        val notices =
            if (slots.isEmpty() && courses.isEmpty()) emptyList()
            else MessageIntel.read(title, text, slots, today, myUnits = courses.map { it.code }.toSet(), recentLink = remembered, recent = history.asReversed().filter { nowMs - it.at <= 12 * 60 * 60_000L }.map { it.text })
        var kind = MessageReader.Kind.FYI
        var summary = ""
        var ref: String? = null

        val refs = mutableListOf<String>()
        if (notices.isNotEmpty()) {
            apply(app, notices, title, text, today, nowMs, done, notes, refs)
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
            val confirmed = MessageReader.confirmation(line, slots, units, now, history)
            val event = if (confirmed == null) MessageReader.event(line, units, now) else null
            val moved = if (confirmed == null && event?.event == null && !pasted) followUpMovedAnEvent(app, line, today, nowMs) else null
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
                MessageReader.isQuestion(line.text) -> {
                    val forHim = !line.group || MessageReader.addressesHim(line.text, HIS_NAMES)
                    kind = if (forHim) MessageReader.Kind.ASK else MessageReader.Kind.FYI
                    summary = if (forHim) "${line.sender ?: line.convoTitle} asked: ${line.text.trim().take(80)}" else ""
                }
            }
        }

        val heard = heard(id, line, kind, summary, ref)
        if (!pasted) {
            memory.add(heard, nowMs)
            EventLog.record(db, EventType.MESSAGE_READ, id, mapOf("kind" to kind.name, "in" to line.convoTitle), at = nowMs)
            // What the rules could not place, but that clearly says something: the Dell's model reads it —
            // unless he keeps his messages on the phone (Settings → Privacy).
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

    private fun heard(id: String, line: MessageReader.Line, kind: MessageReader.Kind, summary: String, ref: String? = null) =
        HeardMessage(id = id, convo = line.convo, convoTitle = line.convoTitle, sender = line.sender, text = line.text.take(600), at = line.at, group = line.group, kind = kind.name, summary = summary, ref = ref)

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
    ) {
        val container = app.container
        val db = container.database
        val zone = ZoneId.systemDefault()
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val courses = runCatching { db.academicDao().courses() }.getOrDefault(emptyList())
        var scheduleHandled = false
        val pendingTasks = runCatching { db.taskDao().pending().map { it.title } }.getOrDefault(emptyList()).toMutableSet()
        val upcoming = runCatching { db.reminderDao().upcoming(nowMs) }.getOrDefault(emptyList())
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
                        val already = upcoming.any { it.kind == "reminder" && LocalReminders.displayTitle(it.title) == LocalReminders.displayTitle(reminder) && kotlin.math.abs(it.fireAt - fireAt.toInstant().toEpochMilli()) < 30 * 60_000L }
                        if (!already) {
                            LocalReminders.add(container, app, reminder, fireAt)
                            done += "${n.title} · rings ${"%02d:%02d".format(fireAt.hour, fireAt.minute)}"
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
     * Ask the Dell's model to read one line with its conversation, once. The
     * answer lands as what the rules would have made — a confirmation noted,
     * an event or a change proposed (one tap to accept), a task — and the
     * memory line is updated so the screen says what was read. Offline, over
     * budget, or no model: nothing happens, and nothing waits.
     */
    private suspend fun askModel(app: JarvisApp, heard: HeardMessage, history: List<MessageReader.Line>, slots: List<com.jarvis.app.data.local.CachedSlot>, units: Set<String>) {
        val container = app.container
        val token = container.settings.token.first()
        if (token.isBlank()) return
        container.messages.update(heard.id) { it.copy(modelAsked = true) }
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
        val out = container.api(container.settings.baseUrl.first()).understandMessage("Bearer $token", body)
        if (out.skipped != null) {
            Log.i(TAG, "model skipped ${heard.id}: ${out.skipped}")
            return
        }
        applyModel(app, heard, out)
    }

    /** The model's reading, through the same doors the rules use. */
    suspend fun applyModel(app: JarvisApp, heard: HeardMessage, out: UnderstandOut) {
        val db = app.container.database
        val today = LocalDate.now()
        val date = out.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val time = out.time?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() }
        val source = listOfNotNull(heard.convoTitle.take(40), heard.sender).joinToString(" · ") + " · read by the Dell"
        var kind = MessageReader.Kind.FYI
        var ref: String? = null
        val unit = out.unit?.uppercase(Locale.ROOT)?.replace(Regex("""^([A-Z]{3,4})\s?-?\s?(\d{3})$"""), "$1 $2")
        // Every model reading becomes a proposal he accepts or ignores, never an action,
        // so the bar is low; the model leaves 0.5 when it has no view.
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
                            kind = MessageReader.Kind.CHANGE
                            ref = "change:${p.id}"
                        }
                    }
                }
                "event" -> if (time != null) {
                    val title = out.title?.take(28)?.ifBlank { null } ?: MessageReader.shortName(heard.convoTitle).ifBlank { "Event" }
                    ClassChangeIntake.propose(app, ScheduleChange(ScheduleChange.Kind.EVENT, title, date ?: today, time, out.venue, source, heard.text.take(160), out.confidence.coerceAtMost(0.7)))
                    kind = MessageReader.Kind.EVENT
                    ref = "event:${heard.convo}:${date ?: today}"
                }
                "task" -> {
                    val title = (out.title ?: out.summary).take(80)
                    // A task is created, not proposed: only when the model is sure.
                    if (title.isNotBlank() && out.confidence >= 0.6) {
                        app.container.outbox.queueTask(title, heard.text.take(200))
                        kind = MessageReader.Kind.TASK
                    }
                }
                "ask" -> kind = if (out.needsReply) MessageReader.Kind.ASK else MessageReader.Kind.FYI
                "noise" -> kind = MessageReader.Kind.NOISE
            }
        }
        app.container.messages.update(heard.id) { it.copy(kind = kind.name, summary = out.summary.take(140), ref = ref ?: it.ref, via = "model") }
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
