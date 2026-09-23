package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** A change to the timetable that a message announced, waiting for one tap. */
data class ScheduleChange(
    val kind: Kind,
    val unit: String,
    /** The day it applies to; the next day that unit meets when the message did not say. */
    val date: LocalDate,
    /** The new start, for MOVED and EXTRA; the time of an ASSESSMENT. */
    val time: LocalTime?,
    val venue: String?,
    /** "CS Year 4 · Kelvin" — where it came from, never the whole message. */
    val source: String,
    /** The sentence that said so. */
    val excerpt: String,
    val confidence: Double,
) {
    enum class Kind {
        CANCELLED,
        MOVED,
        VENUE,
        EXTRA,
        ASSESSMENT,
        /** Not a class: a club meeting, a talk, a match — [unit] is its name ("Rotaract"). */
        EVENT,
    }

    /** "COSC 434 on Monday: cancelled" — the card's one line. */
    val headline: String
        get() {
            val day = date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            return when (kind) {
                Kind.CANCELLED -> "$unit $day: no class?"
                Kind.MOVED -> "$unit $day moved to ${time?.toString() ?: "?"}${venue?.let { " in $it" } ?: ""}?"
                Kind.VENUE -> "$unit $day in ${venue ?: "?"}?"
                Kind.EXTRA -> "Extra $unit $day at ${time?.toString() ?: "?"}${venue?.let { " in $it" } ?: ""}?"
                Kind.ASSESSMENT -> "$unit CAT/test $day${time?.let { " at $it" } ?: ""}?"
                Kind.EVENT -> "Add $unit, $day ${time?.toString() ?: ""}${venue?.let { " at $it" } ?: ""}?".replace("  ", " ")
            }
        }
}

/**
 * Class changes, read off the messages that announce them (§ "WhatsApp
 * messages about classes to reorganise my schedule", 2026-09-21). No model:
 * a unit code the phone knows, a word that means cancelled / moved /
 * venue / make-up / CAT, and the day and time the way the capture bar reads
 * them. What it finds is a *proposal* — one tap accepts it, and only then
 * does the timetable bend. Wrong guesses cost one "Ignore".
 *
 * Pure Kotlin so every phrasing that matters is pinned on the JVM.
 */
object ClassChanges {
    private val UNIT = Regex("""\b([a-z]{3,4})\s?-?\s?(\d{3})\b""")
    private val BARE_UNIT = Regex("""\b(\d{3})\b""")
    private val ROOM = Regex("""\b((?:srp|bsl|bsr|lt|lh|elh|msb|csb|lab)\s?[a-z]?\d{1,4}[a-z]?)\b""")
    private val CANCEL = Regex("""\b(no (?:class|lecture|lesson|session)|cancel+ed|cancel|not (?:be )?(?:coming|there|in|available|happening|holding)|won'?t (?:be|make it|hold)|will not (?:be|hold)|off today|is off|postponed|no lec\b|hakuna (?:class|lecture|darasa|lec)|(?:class|lecture|lec) haiko|haiko|haitakuwa|imeahirishwa)""")
    private val MOVE = Regex("""\b(moved|shifted|rescheduled|pushed|changed|instead|starts? at|will (?:now )?be at|now at)\b""")
    private val VENUE = Regex("""\b(venue|room|hall|lab|meet in|(?:we(?:'ll| will)|will|now) be in|shifted to|is in)\b""")
    private val EXTRA = Regex("""\b(make[- ]?up|extra (?:class|lecture|session)|additional (?:class|lecture)|double (?:class|lecture)|recovery (?:class|lecture))\b""")
    private val ASSESS = Regex("""\b(cat\s?\d?|test|quiz|exam|assignment)\b""")

    /** The proposal a message carries, or null when it says nothing the timetable cares about. */
    fun detect(title: String, text: String, slots: List<CachedSlot>, today: LocalDate, source: String = title): ScheduleChange? {
        val low = text.lowercase(Locale.ROOT)
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val unit = unitIn(low, units) ?: unitIn(title.lowercase(Locale.ROOT), units) ?: return null
        val parsed = CaptureParser.parse(text, today, units)
        val time = parsed?.time
        val venue = ROOM.find(low)?.groupValues?.get(1)?.uppercase(Locale.ROOT)?.replace(Regex("""\s+"""), " ")
        val kind =
            when {
                EXTRA.containsMatchIn(low) && time != null -> ScheduleChange.Kind.EXTRA
                ASSESS.containsMatchIn(low) && (time != null || parsed?.date != null) -> ScheduleChange.Kind.ASSESSMENT
                CANCEL.containsMatchIn(low) && !(MOVE.containsMatchIn(low) && time != null) -> ScheduleChange.Kind.CANCELLED
                MOVE.containsMatchIn(low) && time != null -> ScheduleChange.Kind.MOVED
                VENUE.containsMatchIn(low) && venue != null -> ScheduleChange.Kind.VENUE
                CANCEL.containsMatchIn(low) -> ScheduleChange.Kind.CANCELLED
                else -> return null
            }
        val date = resolveDate(parsed?.date, unit, slots, today, kind)
        val confidence = if (unitIn(low, units) != null) 0.8 else 0.6
        return ScheduleChange(
            kind = kind,
            unit = unit,
            date = date,
            time = time,
            venue = venue,
            source = source.take(60),
            excerpt = sentence(text, low, unit),
            confidence = confidence,
        )
    }

    /** A unit code the phone knows, written any of the ways people write it. */
    private fun unitIn(low: String, units: Set<String>): String? {
        for (m in UNIT.findAll(low)) {
            val code = "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}"
            if (code in units) return code
        }
        for (m in BARE_UNIT.findAll(low)) {
            val hits = units.filter { it.endsWith(" " + m.groupValues[1]) }
            if (hits.size == 1) return hits.single()
        }
        return null
    }

    /**
     * The day the change is about: the one the message named, else the next
     * day that unit meets (today included) — a "no class" on a day with no
     * class is a message about the next one.
     */
    private fun resolveDate(said: LocalDate?, unit: String, slots: List<CachedSlot>, today: LocalDate, kind: ScheduleChange.Kind): LocalDate {
        if (said != null) return said
        if (kind == ScheduleChange.Kind.EXTRA || kind == ScheduleChange.Kind.ASSESSMENT) return today
        val days = slots.filter { it.courseCode.equals(unit, ignoreCase = true) }.map { DayOfWeek.of(it.weekday + 1) }.toSet()
        if (days.isEmpty()) return today
        var day = today
        repeat(7) {
            if (day.dayOfWeek in days) return day
            day = day.plusDays(1)
        }
        return today
    }

    /** The sentence that names the unit, trimmed. */
    private fun sentence(text: String, low: String, unit: String): String {
        val parts = text.split(Regex("""(?<=[.!?\n])\s+"""))
        val hit = parts.firstOrNull { it.lowercase(Locale.ROOT).contains(unit.lowercase(Locale.ROOT).replace(" ", "")) || it.lowercase(Locale.ROOT).contains(unit.lowercase(Locale.ROOT)) }
        return (hit ?: text).trim().take(160)
    }

    // --- applying what he accepted ----------------------------------------------------------

    /**
     * The timetable for [date] with the accepted changes applied: a
     * cancelled class is gone, a moved one starts when the message said, a
     * new venue replaces the room, an extra class is added.
     */
    fun apply(slots: List<CachedSlot>, date: LocalDate, accepted: List<ScheduleChangeRow>): List<CachedSlot> {
        val today = accepted.filter { it.status == ScheduleChangeRow.ACCEPTED && it.date == date.toString() }
        if (today.isEmpty()) return slots
        val weekday = date.dayOfWeek.value - 1
        val out = mutableListOf<CachedSlot>()
        for (slot in slots) {
            if (slot.weekday != weekday) {
                out += slot
                continue
            }
            val changes = today.filter { it.unit.equals(slot.courseCode, ignoreCase = true) }
            if (changes.any { it.kind == ScheduleChange.Kind.CANCELLED.name }) continue
            var s = slot
            changes.firstOrNull { it.kind == ScheduleChange.Kind.MOVED.name && it.time != null }?.let { c ->
                val start = LocalTime.parse(c.time)
                val length = java.time.Duration.between(LocalTime.parse(slot.startTime), LocalTime.parse(slot.endTime))
                s = s.copy(startTime = start.toString(), endTime = start.plus(length).toString(), venue = c.venue ?: s.venue)
            }
            changes.firstOrNull { it.kind == ScheduleChange.Kind.VENUE.name && it.venue != null }?.let { c -> s = s.copy(venue = c.venue) }
            out += s
        }
        for (c in today.filter { it.kind == ScheduleChange.Kind.EXTRA.name && it.time != null }) {
            val base = slots.firstOrNull { it.courseCode.equals(c.unit, ignoreCase = true) } ?: continue
            val start = LocalTime.parse(c.time)
            out += base.copy(id = "extra:${c.id}", weekday = weekday, startTime = start.toString(), endTime = start.plusHours(2).toString(), venue = c.venue ?: base.venue)
        }
        // An event he added: on the day's timeline like a class — get ready, leave by — for two hours.
        for (c in today.filter { it.kind == ScheduleChange.Kind.EVENT.name && it.time != null }) {
            val start = LocalTime.parse(c.time)
            val tz = slots.firstOrNull()?.tz ?: java.time.ZoneId.systemDefault().id
            out += CachedSlot(id = "event:${c.id}", courseId = "", courseCode = c.unit, courseTitle = c.source, weekday = weekday, startTime = start.toString(), endTime = start.plusHours(2).let { if (it < start) LocalTime.of(23, 59) else it }.toString(), venue = c.venue, tz = tz)
        }
        return out
    }
}
