package com.jarvis.app.ai

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.notifications.Source
import com.jarvis.app.notifications.TaskOrigin
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A plan agreed in a one-to-one chat becomes a task with its time (2026-10-27, Brian: "I thought this would register as
 * a task ... coz it's something am doing tomorrow ... improve the message reading and task making engine"). His chat
 * with Peggy, in Swahili and English, made the plan across five lines; read one at a time they were a question and news.
 *
 * The whole conversation is read: by the Dell's P4 when it answers ([dell], `POST /messages/plan`), else by Gemma on the
 * phone with the same question and shape ([phone]) — the Dell is the better reader, never the only one (the five truths:
 * a model or the Dell becoming unavailable does not break the phone). Whatever reads it, [vouch] decides, here as on the
 * Dell: the time must be one the lines say, the day a day word they say or else the next time that clock comes round,
 * and the title keeps only what they back. The task keeps the line it came from, so a tap on it says where.
 */
object ChatPlans {
    private const val TAG = "JarvisPlans"

    /** The lines of a chat read together. */
    const val WINDOW = 12

    /** Lines older than this are another conversation. */
    const val THREAD_MS = 18 * 60 * 60_000L

    const val MIN_CONFIDENCE = 0.6

    @Serializable
    data class Read(
        val has_plan: Boolean = false,
        val clock: String = "",
        val day: String = "",
        val title: String = "",
        val evidence: String = "",
        val confidence: Double = 0.0,
    )

    data class Plan(val title: String, val at: ZonedDateTime, val with: String, val evidence: String)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** After a line in a one-to-one chat: read the thread for a plan, and make the task once. */
    suspend fun onLine(app: JarvisApp, line: HeardMessage, now: ZonedDateTime = ZonedDateTime.now()) {
        // One-to-one chats, and small working groups with a supervisor (2026-12-02: "Saif's group 4th year project", Mr Saif
        // "let's say around 11.30 … my office SRP L502", never read because it was a group).
        if (line.group && !workingGroup(line.convoTitle, line.sender)) return
        // A unit's chat is a group even when the notification doesn't say so (2026-11-12: "See COSC 434 GRO" with
        // "COSC 434 GRO" as the person). Plans there are the class's, read by the class readers.
        if (UNIT_CHAT.containsMatchIn(line.convoTitle)) return
        val c = app.container
        val thread = c.messages.conversation(line.convo, now.toInstant().toEpochMilli() - THREAD_MS).takeLast(WINDOW)
        if (thread.none { hoursSaid(it.text).isNotEmpty() }) return
        // In a group the plan is with the person who set it, the lecturer when one writes ("Mr Saif"), not the group's name
        // (2026-12-02: "See Saif's by 11:30").
        val who =
            if (line.group) (thread.mapNotNull { it.sender }.firstOrNull { LECTURER.containsMatchIn(it.trim()) } ?: thread.lastOrNull { hoursSaid(it.text).isNotEmpty() }?.sender ?: line.sender ?: line.convoTitle).trim()
            else com.jarvis.app.brain.MessageReader.shortName(line.convoTitle).ifBlank { line.sender ?: line.convoTitle }.trim()
        val read = dell(app, who, thread, now) ?: phone(app, who, thread, now) ?: return
        val plan = vouch(read, who, thread, now) ?: return
        // Once: the same plan read again on the next line is not a second task.
        val pending = runCatching { c.database.taskDao().pending().map { it.title } }.getOrDefault(emptyList()) + runCatching { c.outbox.queuedTaskTitles() }.getOrDefault(emptyList())
        if (pending.any { MessageMind.sameWords(it, plan.title) }) return remember(app, line.convo, plan.title)
        // Once ever, not once while pending (2026-11-24, "why are there like 3 of them"): a plan he cancelled, moved or
        // ticked is not made again when the chat is read again (each new build re-reads the last 18 h of chats).
        if (made(app, line.convo, plan.title)) return
        remember(app, line.convo, plan.title)
        val source = thread.lastOrNull { plan.evidence.isNotBlank() && it.text.contains(plan.evidence.take(40), ignoreCase = true) } ?: line
        val dueLabel = "with ${plan.with} · " + plan.at.format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH))
        // A group's meeting is an appointment, not a to-do (2026-12-02: "See Saif's · BY 11:30"); a one-to-one plan stays a task too.
        if (!line.group) {
            withContext(TaskOrigin(Source(source.convoTitle, source.sender, source.at, source.text.take(400)))) {
                c.outbox.queueTask(plan.title, dueLabel, plan.at.toOffsetDateTime().toString())
            }
        }
        // A meeting stands in the day at its time and rings, with where.
        val place = room(thread)
        runCatching { com.jarvis.app.notifications.LocalReminders.add(c, app, plan.title + (place?.let { " · $it" } ?: ""), plan.at) }
        com.jarvis.app.brain.CheckIns.setDue(app, plan.title, plan.at.toInstant().toEpochMilli())
        com.jarvis.app.brain.EventLog.record(c.database, com.jarvis.app.brain.EventType.TASK_CREATED, null, mapOf("title" to plan.title, "from" to "chat plan", "with" to plan.with, "at" to plan.at.toString()))
        Log.i(TAG, "plan with ${plan.with}: ${plan.title} at ${plan.at}")
    }

    /**
     * Once per build: the one-to-one chats of the last [THREAD_MS] read again for plans, so a plan made before this reader
     * existed (Peggy's breakfast, 2026-10-27) still becomes its task. Each chat once, its newest line.
     */
    suspend fun catchUp(app: JarvisApp, now: ZonedDateTime = ZonedDateTime.now()) {
        // The P4's review of the chats (2026-12-02, Brian: "it should be able to look at the tasks … review the messages"):
        // once per build, and again whenever the Dell has not reviewed for [REVIEW_EVERY_MS], so the morning after the phone
        // was off the tailnet (Tailscale off from 02:40, Mr Saif's 11:30 never read) the Dell reads what it missed.
        val prefs = app.getSharedPreferences("jarvis_chat_plans", android.content.Context.MODE_PRIVATE)
        val build = com.jarvis.app.BuildConfig.VERSION_CODE
        val nowMs = now.toInstant().toEpochMilli()
        if (prefs.getInt("caught_up", -1) == build && nowMs - prefs.getLong("reviewed_at", 0L) < REVIEW_EVERY_MS) return
        prefs.edit().putInt("caught_up", build).putLong("reviewed_at", nowMs).apply()
        val recent = runCatching { app.container.messages.since(nowMs - THREAD_MS) }.getOrDefault(emptyList()).filter { !it.group || workingGroup(it.convoTitle, it.sender) }
        for ((_, lines) in recent.groupBy { it.convo }) runCatching { onLine(app, lines.maxBy { it.at }, now) }
    }

    /** How often the Dell reads the day's chats again for plans. */
    const val REVIEW_EVERY_MS = 3 * 60 * 60_000L

    /** The Dell's P4, when it answers and may read his messages. */
    private suspend fun dell(app: JarvisApp, who: String, thread: List<HeardMessage>, now: ZonedDateTime): Read? =
        runCatching {
            if (!com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) return null
            val c = app.container
            val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return null
            val body =
                com.jarvis.app.data.remote.PlanIn(
                    chat = who,
                    now = now.toOffsetDateTime().toString(),
                    lines = thread.map { com.jarvis.app.data.remote.PlanLine(who = it.sender ?: who, text = it.text, at = Instant.ofEpochMilli(it.at).atZone(now.zone).toOffsetDateTime().toString()) },
                )
            val out = kotlinx.coroutines.withTimeoutOrNull(DELL_WAIT_MS) { c.api(c.settings.baseUrl.first()).planInChat("Bearer $token", body) } ?: return null
            out.read?.let { json.decodeFromJsonElement(Read.serializer(), it) }
        }.getOrNull()

    /** Gemma on the phone: the same question, one JSON answer. */
    private suspend fun phone(app: JarvisApp, who: String, thread: List<HeardMessage>, now: ZonedDateTime): Read? {
        val model = app.container.brainModel
        if (!model.present) return null
        return runCatching {
            val raw =
                kotlinx.coroutines.withTimeoutOrNull(PHONE_WAIT_MS) {
                    model.converse(com.google.ai.edge.litertlm.ConversationConfig(systemInstruction = com.google.ai.edge.litertlm.Contents.of(SYSTEM), samplerConfig = com.google.ai.edge.litertlm.SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                        convo.sendMessage(render(who, thread, now.zone), mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<com.google.ai.edge.litertlm.Content.Text>().joinToString("") { it.text }
                    }
                } ?: return null
            parse(raw)
        }.getOrNull()
    }

    private const val MADE = "jarvis_chat_plans_made"
    private const val MADE_KEEP_MS = 14L * 24 * 60 * 60_000L

    private fun madeKey(convo: String, title: String) = convo + "|" + title.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), " ").trim()

    /** A plan from this chat with these words was made before (kept two weeks). */
    fun made(context: android.content.Context, convo: String, title: String): Boolean {
        val p = context.getSharedPreferences(MADE, android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        return p.all.any { (k, v) -> now - ((v as? Long) ?: 0L) < MADE_KEEP_MS && k.substringBefore('|') == convo && MessageMind.sameWords(k.substringAfter('|'), title) }
    }

    fun remember(context: android.content.Context, convo: String, title: String) {
        val p = context.getSharedPreferences(MADE, android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val e = p.edit().putLong(madeKey(convo, title), now)
        p.all.forEach { (k, v) -> if (now - ((v as? Long) ?: 0L) > MADE_KEEP_MS) e.remove(k) }
        e.apply()
    }

    /**
     * A small working group whose plans are his: a project or supervision group by its name, or one where a lecturer
     * writes ("Mr Saif"). Class groups, clubs and teams stay with the class and event readers.
     */
    fun workingGroup(title: String, sender: String?): Boolean =
        !UNIT_CHAT.containsMatchIn(title) &&
            (WORKING.containsMatchIn(title) || sender?.let { LECTURER.containsMatchIn(it.trim()) } == true)

    /** The last room the thread names ("My office SRP. L502" → "SRP L502"), or null. */
    fun room(thread: List<HeardMessage>): String? =
        thread.reversed().firstNotNullOfOrNull { m -> ROOM.findAll(m.text).lastOrNull()?.let { "${it.groupValues[1].uppercase()} ${it.groupValues[2].uppercase()}" } }

    // A building and a room with its wing letter ("SRP. L502", "SRP B01C"); a unit code ("COSC 434") has no letter there.
    private val ROOM = Regex("""\b([A-Za-z]{2,4})\.?\s+([A-Za-z]\d{2,4}[A-Za-z]?)\b""")

    private val WORKING = Regex("""(?i)\b(project|supervis\w*|fyp|research group)\b""")
    private val LECTURER = Regex("""^(?:mr|mrs|ms|dr|prof|madam|sir)\.?\s""", RegexOption.IGNORE_CASE)

    /** A unit code in a chat's name ("COSC 434"): a class chat, never a one-to-one. */
    val UNIT_CHAT = Regex("""\b[A-Z]{3,4}\s?\d{3}\b""")

    private const val DELL_WAIT_MS = 120_000L
    private const val PHONE_WAIT_MS = 60_000L

    val SYSTEM =
        "You read a WhatsApp chat between Brian (shown as You) and one other person, or a small project group with its supervisor. Lines may be English, Swahili or Sheng; " +
            "Brian's own lines may be missing. Decide whether the chat shows a plan Brian will do: meeting them, visiting, going " +
            "somewhere at a time. Answer with one JSON object only: {\"has_plan\": true or false, \"clock\": \"HH:MM\" (24-hour, from " +
            "the lines; 'nine' or '9am' in the morning is 09:00; 'saa tatu asubuhi' is 09:00; 'saa kumi na mbili' is 18:00) or \"\", " +
            "\"day\": \"today\", \"tomorrow\", a weekday or \"\", \"title\": 2 to 6 English words, \"evidence\": the line that gives the " +
            "time, \"confidence\": 0 to 1}."

    fun render(who: String, thread: List<HeardMessage>, zone: ZoneId): String =
        "Chat with $who\n" +
            thread.joinToString("\n") { m ->
                val at = Instant.ofEpochMilli(m.at).atZone(zone)
                "[" + at.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() } + " %02d:%02d] ".format(at.hour, at.minute) + (m.sender ?: who) + ": " + m.text.trim().take(300)
            }

    /** The first JSON object in a reply, read leniently; null when there is none. */
    fun parse(raw: String): Read? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString(Read.serializer(), raw.substring(start, end + 1)) }.getOrNull()
    }

    // --- the check, as on the Dell (server/app/messages/plans.py) ---------------------------------------------

    private val CLOCK = Regex("""\b([01]?\d|2[0-3])(?::([0-5]\d))?\s*(am|pm|a\.m\.|p\.m\.)?\b""", RegexOption.IGNORE_CASE)
    private val WORDS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12)
    private val WORD_CLOCK = Regex("""\b(${WORDS.keys.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val STOP = setOf("with", "at", "the", "a", "an", "to", "for", "and", "in", "on", "of", "see", "meet")

    /** Every hour of the day the words can mean: "9am", "9", "nine", "21:00", "saa tatu". */
    fun hoursSaid(text: String): Set<Int> {
        val out = mutableSetOf<Int>()
        for (m in CLOCK.findAll(text)) {
            var h = m.groupValues[1].toInt()
            val mark = m.groupValues[3].lowercase(Locale.ROOT).replace(".", "")
            if (mark == "pm" && h < 12) h += 12 else if (mark == "am" && h == 12) h = 0
            out += h
            if (mark.isEmpty() && h <= 12) out += (h + 12) % 24
        }
        for (m in WORD_CLOCK.findAll(text)) {
            val h = WORDS.getValue(m.groupValues[1].lowercase(Locale.ROOT))
            out += h % 24
            out += (h + 12) % 24
        }
        com.jarvis.app.brain.SwahiliTime.time(text)?.let { out += it.hour }
        return out
    }

    fun vouch(read: Read, who: String, thread: List<HeardMessage>, now: ZonedDateTime): Plan? {
        if (!read.has_plan || read.confidence < MIN_CONFIDENCE || read.clock.isBlank()) return null
        val clock = runCatching { LocalTime.parse(read.clock.trim().take(5)) }.getOrNull() ?: return null
        val words = thread.joinToString("\n") { it.text }
        if (clock.hour !in hoursSaid(words)) return null
        val last = thread.maxOfOrNull { it.at }?.let { Instant.ofEpochMilli(it).atZone(now.zone) } ?: now
        val day = dayFromWords(words.lowercase(Locale.ROOT), last.toLocalDate()) ?: nextDay(last, clock)
        val at = day.atTime(clock).atZone(now.zone)
        if (!at.isAfter(now) || at.isAfter(now.plusDays(7))) return null
        val evidence = read.evidence.trim().take(300).takeIf { it.isNotBlank() && words.contains(it, ignoreCase = true) }.orEmpty()
        return Plan(backedTitle(read.title, words, who), at, who, evidence)
    }

    private fun dayFromWords(low: String, base: LocalDate): LocalDate? {
        if (Regex("""\b(tomorrow|kesho)\b""").containsMatchIn(low)) return base.plusDays(1)
        if (Regex("""\b(today|tonight|leo)\b""").containsMatchIn(low)) return base
        for (d in DayOfWeek.entries) {
            if (Regex("""\b${d.name.lowercase(Locale.ROOT)}\b""").containsMatchIn(low)) {
                val ahead = (d.value - base.dayOfWeek.value + 7) % 7
                return base.plusDays(if (ahead == 0) 7L else ahead.toLong())
            }
        }
        return null
    }

    /** "At nine", said at 21:22, is tomorrow's nine. */
    private fun nextDay(after: ZonedDateTime, clock: LocalTime): LocalDate = if (after.toLocalDate().atTime(clock).atZone(after.zone).isAfter(after)) after.toLocalDate() else after.toLocalDate().plusDays(1)

    private fun backedTitle(title: String, words: String, who: String): String {
        val low = words.lowercase(Locale.ROOT)
        val names = Regex("""[A-Za-z]+""").findAll(who).map { it.value.lowercase(Locale.ROOT) }.toSet()
        val content = Regex("""[a-z']+""").findAll(title.lowercase(Locale.ROOT)).map { it.value.removeSuffix("'s") }.filter { it !in STOP && it !in names }.toList()
        return if (title.isNotBlank() && content.isNotEmpty() && content.all { it in low }) title.trim().take(60) else "See $who".take(60)
    }
}
