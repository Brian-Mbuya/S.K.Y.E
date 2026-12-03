package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * Reading the group chat, deterministically (2026-09-22): the class WhatsApp
 * says a lot — reschedules, CATs, assignments, online classes, group work,
 * deadlines — and copy-pasting it into a reminder is both a chore and lossy.
 * This reads a message (a pasted one, or a notification) and turns what matters
 * into the *right* thing: a timetable-change proposal, an assessment, a task,
 * or a reminder — each a **notice** he accepts or ignores, never silently
 * applied.
 *
 * No model. Unit codes the phone knows, the words people actually use, and the
 * date/time the capture bar already parses. Pure Kotlin so the phrasings are
 * pinned on the JVM.
 */
object MessageIntel {
    enum class Kind { RESCHEDULE, CANCELLED, VENUE, EXTRA, ONLINE_CLASS, CAT, ASSIGNMENT, GROUP_WORK, DEADLINE, LISTING }

    /** What accepting the notice creates. [NOTE] creates nothing — it is what Jarvis read, said back. */
    enum class Action { SCHEDULE_CHANGE, ASSESSMENT, TASK, REMINDER, NOTE }

    data class Notice(
        val kind: Kind,
        val action: Action,
        val unit: String?,
        val title: String,
        val detail: String,
        val at: LocalDateTime?,
        val venue: String?,
        val source: String,
        val confidence: Double,
        /** A meeting link the message carried (Meet, Zoom, Teams) — the reminder's Join button. */
        val link: String? = null,
        /** For a reminder about an event: how long before [at] it should ring. */
        val leadMinutes: Long = 0,
        /** A listing's change, already worked out line by line ([ClassListing]). */
        val change: ScheduleChange? = null,
    )

    private val ONLINE = Regex("""\b(online|virtual|zoom|google meet|gmeet|teams|e-?learning)\b|meet\.google\.com|zoom\.us/|teams\.microsoft\.com""")
    val LINK = Regex("""https?://(?:meet\.google\.com/[a-z0-9-]+|[\w.-]*zoom\.us/[^\s]+|teams\.microsoft\.com/[^\s]+|meet\.jit\.si/[^\s]+)""", RegexOption.IGNORE_CASE)
    /** Words that make a time in a message the start of something he joins. */
    val JOIN = Regex("""\b(join|kujoin|joining|start|starts|starting|begin|begins|class|lecture|session)\b""")

    /** How long before an online class Jarvis rings — enough to open the link, not so long it is forgotten. */
    const val ONLINE_LEAD_MINUTES = 10L

    /** How long before a hard deadline ("respond by 4pm", "form closes 5:45") Jarvis rings. */
    const val DEADLINE_LEAD_MINUTES = 30L
    private val CLASS_WORD = Regex("""\b(class|lecture|lesson|session)\b""")
    private val LECTURER = Regex("""\b(lecturer|lec|mwalimu|dr|prof|professor)\b""")
    /**
     * A task the old reader filed as "Class — assignment" from words that were never coursework (a club's "submit
     * your plan … presentations"): the reader since 2026-10-08 would not file it. Such tasks are taken back.
     */
    fun misfiledAssignment(title: String, detail: String?): Boolean =
        title == "Class — assignment" && detail != null && !COURSEWORK.containsMatchIn(MessageText.normalize(detail).lowercase(Locale.ROOT))

    private val COURSEWORK = Regex("""\b(assignment|coursework|lecturer|lec|class|unit|cat|marks)\b""")
    private val GROUP_CHAT = Regex("""\b(group|project|team|discussion|study)\b""")
    private val MEETING = Regex("""\b(meeting|meet up|meetup|discussion|group call|call)\b""")
    private val CAT = Regex("""\b(cat\s?\d?|\bc\.a\.t\b|test|quiz|exam|assessment)\b""")
    /** A clockless invitation is held open this long: read late, it still rings at once while the call is likely on. */
    const val INVITE_OPEN_MIN = 30L

    /** How a call invitation reads ("To join the meeting on Google Meet, click this link", "Join Zoom Meeting", "enter this code"). */
    private val INVITE = Regex("""\b(join (?:the |this |our |my )?(?:meeting|call|session|class|lecture)|join zoom meeting|click (?:on )?(?:this|the) link|enter (?:this|the) code|meeting id)\b""")
    private val ASSIGNMENT = Regex("""\b(assignment|hand ?in|submit|submission|due|task|write[- ]?up|report)\b""")
    private val GROUP = Regex("""\b(group(?:s| work| discussion)?|presentation|present(?:ing|ations)?|demo|proposal)\b""")
    private val DEADLINE = Regex("""\b(respond by|reply by|fill (?:in |out )?the form|form (?:will be )?(?:closed|closes)|deadline|submit .* by|by (?:end of|eod)|before (?:the )?end of (?:the )?day|closes? at|closing at)\b""")
    private val MARKS = Regex("""\b(\d{1,3})\s?(?:marks|%)\b""")
    private val PAGES = Regex("""\bnot more than\s?(\d{1,2})\s?pages\b""")

    /**
     * Every notice a message carries, most confident first. A pasted timetable
     * listing that only repeats the known schedule yields nothing (correct).
     */
    fun read(
        title: String,
        raw: String,
        slots: List<CachedSlot>,
        today: LocalDate,
        source: String = title,
        /** Every unit he takes — the courses, not only the ones with a slot (COSC 473 has none). */
        myUnits: Set<String> = emptySet(),
        /** A meeting link seen in the same conversation a moment ago ("link, then 'we start at 11am'"). */
        recentLink: String? = null,
        /** The conversation's lines just before this one, newest first: a message is read in its context. */
        recent: List<String> = emptyList(),
        /** When the message was sent: an invitation to a call with no clock in it is for now (2026-11-19). */
        sentAt: LocalDateTime? = null,
    ): List<Notice> {
        val text = MessageText.normalize(raw)
        val low = text.lowercase(Locale.ROOT)
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet() + myUnits.map { it.uppercase(Locale.ROOT) }
        val out = mutableListOf<Notice>()

        // 0) A class rep's listing: each line checked against his timetable. Only
        //    a real change becomes a card; the rest is said back, never saved.
        ClassListing.read(text, today, slots, units)?.let { reading ->
            for (c in reading.changes(source, trim(text))) {
                val kind = when (c.kind) { ScheduleChange.Kind.VENUE -> Kind.VENUE; ScheduleChange.Kind.EXTRA -> Kind.EXTRA; else -> Kind.RESCHEDULE }
                out += Notice(kind, Action.SCHEDULE_CHANGE, c.unit, c.headline.removeSuffix("?"), c.excerpt, c.time?.let { LocalDateTime.of(c.date, it) }, c.venue, source.take(60), c.confidence, change = c)
            }
            out += Notice(Kind.LISTING, Action.NOTE, null, reading.summary, trim(text), null, null, source.take(60), 0.9)
            return out
        }

        val unit = unitIn(low, units) ?: unitIn(title.lowercase(Locale.ROOT), units)
        val parsed = CaptureParser.parse(text, today, units)
        val at = parsed?.let { p -> p.date?.let { d -> LocalDateTime.of(d, p.time ?: LocalTime.of(8, 0)) } ?: p.time?.let { LocalDateTime.of(today, it) } }
        val link = LINK.find(text)?.value ?: recentLink?.takeIf { parsed?.time != null && JOIN.containsMatchIn(low) }

        // 1) A timetable change is the strongest signal — reuse the pinned detector.
        // An assignment's due date is the assignment task's (step 4), not a "CAT/test" card beside it (2026-10-12:
        // "COSC 472 assignment deadline extended to 20th" made both).
        ClassChanges.detect(title, text, slots, today, source, recent)?.takeUnless { it.kind == ScheduleChange.Kind.ASSESSMENT && ASSIGNMENT.containsMatchIn(low) && !catLike(low) }?.let { c ->
            val kind = when (c.kind) {
                ScheduleChange.Kind.MOVED -> Kind.RESCHEDULE
                ScheduleChange.Kind.CANCELLED -> Kind.CANCELLED
                ScheduleChange.Kind.VENUE -> Kind.VENUE
                ScheduleChange.Kind.EXTRA -> Kind.EXTRA
                ScheduleChange.Kind.ASSESSMENT -> Kind.CAT
                ScheduleChange.Kind.EVENT -> Kind.EXTRA
            }
            val action = if (c.kind == ScheduleChange.Kind.ASSESSMENT) Action.ASSESSMENT else Action.SCHEDULE_CHANGE
            // A CAT with a date and no hour is that day (2026-11-24: "Cosc 464 cat 2nd dec" became "CAT/test Wednesday ·
            // no due date yet", its date dropped because only a time made an `at`, and the plan read it as tomorrow).
            val cAt = c.time?.let { LocalDateTime.of(c.date, it) } ?: if (c.kind == ScheduleChange.Kind.ASSESSMENT) LocalDateTime.of(c.date, LocalTime.of(8, 0)) else null
            out += Notice(kind, action, c.unit, c.headline.removeSuffix("?"), c.excerpt, cAt, c.venue, source.take(60), c.confidence)
        }

        // 1b) Every class in a span ("no classes this week"): one card per class, as a listing's are (2026-10-27).
        if (out.isEmpty()) {
            for (c in ClassChanges.blanket(text, slots, today, source)) {
                out += Notice(Kind.CANCELLED, Action.SCHEDULE_CHANGE, c.unit, c.headline.removeSuffix("?"), c.excerpt, null, null, source.take(60), c.confidence, change = c)
            }
            if (out.isNotEmpty()) return out
        }

        // 2) Online class — a class that meets somewhere other than a room: named
        //    ("COSC 472 online class at 9"), or a meeting link with a start time
        //    (the link, then "we start at exactly 11am"). It rings before, not at,
        //    the start, and carries the link.
        // A bare link is not an event (it is remembered for the next message);
        // a link counts once it comes with a time, or a unit names the class.
        // "COSC 428 lecturer says we meet online tomorrow at 8": the lecturer makes it the class (2026-10-12, missed).
        val onlineNamed = ONLINE.containsMatchIn(low) && (CLASS_WORD.containsMatchIn(low) || LECTURER.containsMatchIn(low) || link != null) && (unit != null || (link != null && at != null))
        val linkedStart = link != null && parsed?.time != null && JOIN.containsMatchIn(low)
        // It rings only at a time the message gave: "tonight's session … 14 minutes to go" with no clock
        // became "Online class at 08:00" — the day's default hour, said back as fact (2026-10-01).
        if ((onlineNamed || linkedStart) && parsed?.time != null && out.none { it.kind == Kind.RESCHEDULE || it.kind == Kind.EXTRA }) {
            // A class only when the message says class: a link in a group-work chat is the group
            // meeting (2026-09-28: a reply in "COSC 434 GROUP WORK" became "COSC 434 online class"),
            // and a club's talk is a session (2026-10-01: GDG's "Data 101" session read as a class).
            val classSaid = Regex("""\b(class|lecture|lesson|lec|lecturer)\b""").containsMatchIn(low)
            val groupChat = GROUP_CHAT.containsMatchIn(title.lowercase(Locale.ROOT)) || MEETING.containsMatchIn(low)
            // A club's session goes by its own name ("Cyber Masterclass (online)"), not "Group meeting" (2026-10-08).
            val named = if (unit == null) MessageText.headline(raw) else null
            val name =
                when {
                    classSaid -> unit?.let { "$it online class" } ?: "Online class"
                    groupChat && unit != null -> "$unit group meeting (online)"
                    named != null -> "$named (online)"
                    groupChat -> "Group meeting (online)"
                    Regex("""\bsession\b""").containsMatchIn(low) -> unit?.let { "$it online session" } ?: "Online session"
                    else -> "Online meeting"
                }
            val clock = at?.toLocalTime()?.let { " at " + "%02d:%02d".format(it.hour, it.minute) } ?: ""
            out += Notice(Kind.ONLINE_CLASS, Action.REMINDER, unit, name + clock, trim(text), at, null, source.take(60), if (unit != null) 0.75 else 0.65, link = link, leadMinutes = ONLINE_LEAD_MINUTES)
        }

        // 2b) An invitation with a link and no clock (2026-11-19: a forwarded Google Meet card in "Saif's group 4th…",
        //     "To join the meeting on Google Meet, click this link … Or open Meet and enter this code", made nothing). The
        //     link and the moment it was sent are the exact data: the call is starting, so he is told now, with the link.
        if (out.none { it.kind == Kind.ONLINE_CLASS } && sentAt != null && parsed?.time == null && INVITE.containsMatchIn(low)) {
            LINK.find(text)?.value?.let { invite ->
                val chat = source.substringBefore(':').trim().take(30)
                val name = unit?.let { "$it meeting" } ?: if (chat.isNotBlank()) "$chat meeting" else "Online meeting"
                out += Notice(Kind.ONLINE_CLASS, Action.REMINDER, unit, "$name (online) — starting now", trim(text), sentAt.plusMinutes(INVITE_OPEN_MIN), null, source.take(60), 0.7, link = invite, leadMinutes = INVITE_OPEN_MIN)
            }
        }

        // 3) CAT / exam that the timetable detector did not already catch.
        if (out.none { it.kind == Kind.CAT } && catLike(low) && unit != null) {
            out += Notice(Kind.CAT, Action.ASSESSMENT, unit, "$unit — ${catLabel(low)}", trim(text), at, null, source.take(60), 0.7)
        }

        // 4) Assignment / write-up — a task with a due time if one was named.
        // Without a unit, only coursework said as coursework: a club's "submit your plan … presentations"
        // was "Class — assignment" (2026-10-08, GDG Core Team).
        if (ASSIGNMENT.containsMatchIn(low) && !catLike(low) && (unit != null || (GROUP.containsMatchIn(low) && COURSEWORK.containsMatchIn(low)))) {
            val extra = buildString {
                MARKS.find(low)?.let { append(" · ${it.groupValues[1]} marks") }
                PAGES.find(low)?.let { append(" · ≤${it.groupValues[1]} pages") }
            }
            out += Notice(Kind.ASSIGNMENT, Action.TASK, unit, "${unit ?: "Class"} — assignment$extra", trim(text), at, null, source.take(60), 0.65)
        }

        // 5) Group work / presentation — a task.
        if (GROUP.containsMatchIn(low) && ASSIGNMENT.containsMatchIn(low).not() && unit != null && out.none { it.kind == Kind.ASSIGNMENT }) {
            out += Notice(Kind.GROUP_WORK, Action.TASK, unit, "$unit — ${groupLabel(low)}", trim(text), at, null, source.take(60), 0.6)
        }

        // 6) A hard deadline / form — a reminder at the time.
        if (DEADLINE.containsMatchIn(low) && parsed?.time != null && out.none { it.action == Action.REMINDER }) {
            val clock = at?.toLocalTime()?.let { " by " + "%02d:%02d".format(it.hour, it.minute) } ?: ""
            // Named by its unit or its chat, never a bare "Deadline by 20:00" (2026-11-25: one sat in Tasks with nothing to say what).
            val label = deadlineLabel(low)
            val whose = if (label != "Deadline") null else (unit ?: source.trim().take(28).ifBlank { null })
            out += Notice(Kind.DEADLINE, Action.REMINDER, unit, (whose?.let { "$it — deadline" } ?: label) + clock, trim(text), at, null, source.take(60), 0.6, link = LINK.find(text)?.value, leadMinutes = DEADLINE_LEAD_MINUTES)
        }

        return out.distinctBy { it.kind to it.unit }.sortedByDescending { it.confidence }
    }

    private fun catLike(low: String) = Regex("""\b(cat\s?\d?|\bc\.a\.t\b|test|quiz|exam)\b""").containsMatchIn(low)

    private fun catLabel(low: String): String {
        val what =
            when {
                Regex("""\bcat\s?2\b""").containsMatchIn(low) -> "CAT 2"
                Regex("""\bcat\s?1\b""").containsMatchIn(low) -> "CAT 1"
                low.contains("cat") -> "CAT"
                low.contains("exam") -> "exam"
                low.contains("quiz") -> "quiz"
                else -> "test"
            }
        // "Cat1(INDIVIDUAL)" / "group CAT": who does it is part of what it is.
        val who =
            when {
                Regex("""\bindividual(ly)?\b""").containsMatchIn(low) -> " (individual)"
                Regex("""\b(group|groups|in pairs|team)\b""").containsMatchIn(low) -> " (group)"
                else -> ""
            }
        return what + who
    }

    private fun groupLabel(low: String): String =
        when {
            low.contains("presentation") || low.contains("present") -> "group presentation"
            low.contains("discussion") -> "group discussion"
            low.contains("proposal") -> "group proposal"
            else -> "group work"
        }

    private fun deadlineLabel(low: String): String =
        when {
            low.contains("form") -> "Fill the form"
            low.contains("respond") || low.contains("reply") -> "Respond in the group"
            else -> "Deadline"
        }

    private fun unitIn(low: String, units: Set<String>): String? {
        val unit = Regex("""\b([a-z]{3,4})\s?-?\s?(\d{3})\b""")
        for (m in unit.findAll(low)) {
            val code = "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}"
            if (code in units) return code
        }
        for (m in Regex("""\b(\d{3})\b""").findAll(low)) {
            val hits = units.filter { it.endsWith(" " + m.groupValues[1]) }
            if (hits.size == 1) return hits.single()
        }
        // No units on the phone at all (the timetable was taken off on 2026-11-03): a code in a course's own shape is the
        // unit as said ("Cosc 428" -> "COSC 428"), so a class post still names its work.
        if (units.isEmpty()) COURSE_CODE.find(low)?.let { return "${it.groupValues[1].uppercase(Locale.ROOT)} ${it.groupValues[2]}" }
        return null
    }

    private val COURSE_CODE = Regex("""\b(cosc|comp|math|stat|bbit|bit|ics|sco|ccs|inf|csc)\s?-?\s?(\d{3})\b""")

    private fun trim(text: String) = text.replace(Regex("""\s+"""), " ").trim().take(180)
}
