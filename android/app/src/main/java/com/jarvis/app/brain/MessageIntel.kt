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
    enum class Kind { RESCHEDULE, CANCELLED, VENUE, EXTRA, ONLINE_CLASS, CAT, ASSIGNMENT, GROUP_WORK, DEADLINE }

    /** What accepting the notice creates. */
    enum class Action { SCHEDULE_CHANGE, ASSESSMENT, TASK, REMINDER }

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
    )

    private val ONLINE = Regex("""\b(online|virtual|zoom|google meet|gmeet|teams|e-?learning)\b""")
    private val CLASS_WORD = Regex("""\b(class|lecture|lesson|session)\b""")
    private val CAT = Regex("""\b(cat\s?\d?|\bc\.a\.t\b|test|quiz|exam|assessment)\b""")
    private val ASSIGNMENT = Regex("""\b(assignment|hand ?in|submit|submission|due|task|write[- ]?up|report)\b""")
    private val GROUP = Regex("""\b(group(?:s| work| discussion)?|presentation|present(?:ing|ations)?|demo|proposal)\b""")
    private val DEADLINE = Regex("""\b(respond by|reply by|fill (?:in |out )?the form|form (?:will be )?(?:closed|closes)|deadline|submit .* by|by (?:end of|eod)|before (?:the )?end of (?:the )?day|closes? at|closing at)\b""")
    private val MARKS = Regex("""\b(\d{1,3})\s?(?:marks|%)\b""")
    private val PAGES = Regex("""\bnot more than\s?(\d{1,2})\s?pages\b""")

    /**
     * Every notice a message carries, most confident first. A pasted timetable
     * listing that only repeats the known schedule yields nothing (correct).
     */
    fun read(title: String, text: String, slots: List<CachedSlot>, today: LocalDate, source: String = title): List<Notice> {
        val low = text.lowercase(Locale.ROOT)
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val unit = unitIn(low, units) ?: unitIn(title.lowercase(Locale.ROOT), units)
        val parsed = CaptureParser.parse(text, today, units)
        val at = parsed?.let { p -> p.date?.let { d -> LocalDateTime.of(d, p.time ?: LocalTime.of(8, 0)) } ?: p.time?.let { LocalDateTime.of(today, it) } }
        val out = mutableListOf<Notice>()

        // 1) A timetable change is the strongest signal — reuse the pinned detector.
        ClassChanges.detect(title, text, slots, today, source)?.let { c ->
            val kind = when (c.kind) {
                ScheduleChange.Kind.MOVED -> Kind.RESCHEDULE
                ScheduleChange.Kind.CANCELLED -> Kind.CANCELLED
                ScheduleChange.Kind.VENUE -> Kind.VENUE
                ScheduleChange.Kind.EXTRA -> Kind.EXTRA
                ScheduleChange.Kind.ASSESSMENT -> Kind.CAT
            }
            val action = if (c.kind == ScheduleChange.Kind.ASSESSMENT) Action.ASSESSMENT else Action.SCHEDULE_CHANGE
            out += Notice(kind, action, c.unit, c.headline.removeSuffix("?"), c.excerpt, c.time?.let { LocalDateTime.of(c.date, it) }, c.venue, source.take(60), c.confidence)
        }

        // 2) Online class — a class that meets somewhere other than a room.
        if (ONLINE.containsMatchIn(low) && CLASS_WORD.containsMatchIn(low) && unit != null && out.none { it.kind == Kind.RESCHEDULE || it.kind == Kind.EXTRA }) {
            out += Notice(Kind.ONLINE_CLASS, Action.REMINDER, unit, "$unit — online class", trim(text), at, null, source.take(60), 0.7)
        }

        // 3) CAT / exam that the timetable detector did not already catch.
        if (out.none { it.kind == Kind.CAT } && catLike(low) && unit != null) {
            out += Notice(Kind.CAT, Action.ASSESSMENT, unit, "$unit — ${catLabel(low)}", trim(text), at, null, source.take(60), 0.7)
        }

        // 4) Assignment / write-up — a task with a due time if one was named.
        if (ASSIGNMENT.containsMatchIn(low) && !catLike(low) && (unit != null || GROUP.containsMatchIn(low))) {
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
            out += Notice(Kind.DEADLINE, Action.REMINDER, unit, deadlineLabel(low), trim(text), at, null, source.take(60), 0.6)
        }

        return out.distinctBy { it.kind to it.unit }.sortedByDescending { it.confidence }
    }

    private fun catLike(low: String) = Regex("""\b(cat\s?\d?|\bc\.a\.t\b|test|quiz|exam)\b""").containsMatchIn(low)

    private fun catLabel(low: String): String =
        when {
            Regex("""\bcat\s?2\b""").containsMatchIn(low) -> "CAT 2"
            Regex("""\bcat\s?1\b""").containsMatchIn(low) -> "CAT 1"
            low.contains("cat") -> "CAT"
            low.contains("exam") -> "exam"
            low.contains("quiz") -> "quiz"
            else -> "test"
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
        return null
    }

    private fun trim(text: String) = text.replace(Regex("""\s+"""), " ").trim().take(180)
}
