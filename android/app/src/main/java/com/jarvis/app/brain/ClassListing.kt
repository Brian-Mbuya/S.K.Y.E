package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * A class rep's listing, read line by line against *his* timetable (2026-09-23).
 *
 *     Tomorrow classes
 *     10:00 AM. COSC 428 SRPR 604
 *     4:00 PM  COSC 464 SRP B01A
 *
 * This is the message that became "classes . COSC 428 SRPR 604 4:00 PM COSC
 * SRP B01A" — one reminder at 10:00 with the whole text as its title, for a
 * unit Brian does not even take. A listing is not an event; it is a set of
 * claims about the day, and each claim is checked:
 *
 *  - a unit he does not take is not his business (COSC 428);
 *  - a unit at the time his timetable already says is a confirmation (COSC 464
 *    at 16:00, SRP B01A) — nothing to do, and nothing is shown twice;
 *  - his unit at another time is a MOVED proposal, in another room a VENUE
 *    proposal, on a day it never meets an EXTRA proposal — each one tap away,
 *    through the same Accept/Ignore card as any other class change.
 *
 * Pure Kotlin so the reps' formats are pinned on the JVM.
 */
object ClassListing {
    /** One claim: [time] is when the class starts; [end], when the rep gave a range ("10:00 AM – 1:00 PM"). */
    data class Entry(val time: LocalTime, val unit: String, val venue: String?, val end: LocalTime? = null)

    enum class Verdict { NOT_MINE, MATCHES, MOVED, VENUE, EXTRA }

    data class Line(val entry: Entry, val verdict: Verdict, val slot: CachedSlot?)

    data class Reading(val date: LocalDate, val lines: List<Line>) {
        /** The changes worth a card; confirmations and other people's units are not. */
        fun changes(source: String, excerpt: String): List<ScheduleChange> =
            lines.mapNotNull { line ->
                val kind =
                    when (line.verdict) {
                        Verdict.MOVED -> ScheduleChange.Kind.MOVED
                        Verdict.VENUE -> ScheduleChange.Kind.VENUE
                        Verdict.EXTRA -> ScheduleChange.Kind.EXTRA
                        else -> return@mapNotNull null
                    }
                ScheduleChange(kind, line.entry.unit, date, line.entry.time, line.entry.venue, source.take(60), excerpt.take(160), 0.75, end = line.entry.end)
            }

        /** "COSC 464 at 16:00 is on your timetable; COSC 428 isn't one of your units." */
        val summary: String
            get() {
                val parts = mutableListOf<String>()
                val clock = { t: LocalTime -> "%02d:%02d".format(t.hour, t.minute) }
                lines.filter { it.verdict == Verdict.MATCHES }.takeIf { it.isNotEmpty() }?.let { ok ->
                    parts += ok.joinToString(", ") { "${it.entry.unit} at ${clock(it.entry.time)}" } + (if (ok.size == 1) " is" else " are") + " on your timetable"
                }
                lines.filter { it.verdict == Verdict.MOVED || it.verdict == Verdict.VENUE || it.verdict == Verdict.EXTRA }.forEach {
                    parts +=
                        when (it.verdict) {
                            Verdict.MOVED -> "${it.entry.unit} moved to ${clock(it.entry.time)} — tap Accept on the card"
                            Verdict.VENUE -> "${it.entry.unit} in ${it.entry.venue} — tap Accept on the card"
                            else -> "extra ${it.entry.unit} at ${clock(it.entry.time)} — tap Accept on the card"
                        }
                }
                lines.filter { it.verdict == Verdict.NOT_MINE }.map { it.entry.unit }.distinct().takeIf { it.isNotEmpty() }?.let { others ->
                    parts += others.joinToString(", ") + (if (others.size == 1) " isn't one of your units" else " aren't your units")
                }
                return parts.joinToString("; ").replaceFirstChar { it.uppercase() } + "."
            }
    }

    /**
     * "10:00 AM – 1:00 PM", "10-1pm", "13:00 to 16:00": a class from its first time to its
     * second. Read before single times, so that a range's end is never taken for a start
     * (2026-09-28: Osborne's "10:00 AM – 1:00 PM COSC 435" became COSC 435 at 13:00, and
     * "1:00 PM – 4:00 PM COSC 434" moved his 13:00 class to 16:00).
     */
    private val RANGE =
        Regex(
            """\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?\s*(?:–|—|-|to|till|until)\s*(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?(?![a-z0-9])""",
            RegexOption.IGNORE_CASE,
        )
    private val TIME = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)(?![a-z])|\b([01]?\d|2[0-3])[:.]([0-5]\d)\b""", RegexOption.IGNORE_CASE)
    private val UNIT = Regex("""\b([A-Za-z]{4})\s?-?\s?(\d{3})\b""")
    // Chuka's rooms print as a block and a number: SRPR 604, SRP B01A, BSL303, SRP R403, LH 2, S303.
    private val VENUE = Regex("""^\W*([A-Z]{1,5}\s?[A-Z]?\d{1,4}[A-Z]?|[a-z]{1,4}\d{2,4}[a-z]?)\b""")
    private val HEADER = Regex("""\b(classes|lectures|timetable|schedule)\b""", RegexOption.IGNORE_CASE)
    private val CHANGE_WORDS =
        Regex("""\b(cancel+ed|cancel|postponed|no (?:class|lecture)|won'?t|will not|not be|moved|shifted|rescheduled|instead|make[- ]?up|cat\s?\d?|exam|quiz|test)\b""", RegexOption.IGNORE_CASE)

    /**
     * The listing in [text], dated from the day word it carries (resolved
     * against [today], the day the message was sent), or null when it is not
     * a listing — fewer than two (time, unit) claims and no "classes" header.
     *
     * @param myUnits every unit he takes (the courses, not only the ones with
     *   slots — COSC 473 meets on no fixed slot and is still his).
     */
    fun read(raw: String, today: LocalDate, slots: List<CachedSlot>, myUnits: Set<String>): Reading? {
        val text = MessageText.normalize(raw)
        val prefixes = DEFAULT_PREFIXES + (myUnits + slots.map { it.courseCode }).map { it.uppercase(Locale.ROOT).substringBefore(' ') }
        // A message that cancels or moves something is a change, not a listing —
        // ClassChanges reads those, and "COSC 435 classes at 1pm are cancelled"
        // must never come back as "on your timetable".
        if (CHANGE_WORDS.containsMatchIn(text)) return null
        val entries = entries(text, prefixes)
        if (entries.isEmpty()) return null
        // One claim is a listing only under a header that comes first ("Tomorrow classes: …").
        val header = HEADER.find(text)
        val firstClaim = clocks(text).firstOrNull()?.range?.first ?: text.length
        if (entries.size < 2 && (header == null || header.range.first > firstClaim)) return null
        val date = dateOf(text, today)
        val weekday = date.dayOfWeek.value - 1
        val mine = myUnits.map { it.uppercase(Locale.ROOT) }.toSet() + slots.map { it.courseCode.uppercase(Locale.ROOT) }
        val lines =
            entries.map { e ->
                if (e.unit !in mine) return@map Line(e, Verdict.NOT_MINE, null)
                val sameDay = slots.filter { it.courseCode.equals(e.unit, ignoreCase = true) && it.weekday == weekday }
                val atTime = sameDay.firstOrNull { s -> runCatching { LocalTime.parse(s.startTime) }.getOrNull()?.let { kotlin.math.abs(java.time.Duration.between(it, e.time).toMinutes()) <= 10 } == true }
                when {
                    atTime != null && e.venue != null && atTime.venue != null && norm(atTime.venue) != norm(e.venue) -> Line(e, Verdict.VENUE, atTime)
                    atTime != null -> Line(e, Verdict.MATCHES, atTime)
                    sameDay.isNotEmpty() -> Line(e, Verdict.MOVED, sameDay.first())
                    else -> Line(e, Verdict.EXTRA, null)
                }
            }
        return Reading(date, lines)
    }

    /** Department prefixes a unit code can start with when nothing better is known. */
    val DEFAULT_PREFIXES = setOf("COSC", "MATH", "STAT", "PHYS", "CHEM", "BIOL", "ECON", "COMM", "BCOM", "BBIT", "ENGL", "EDUC", "HIST", "GEOG", "AGRI", "INFO", "COMP", "SOFT", "ACCT", "BUSS", "SPAN", "FREN")

    /**
     * Every (time, unit, room) claim, in the order written, whichever way round
     * the rep wrote it. A code counts as a unit only with a department prefix
     * ([prefixes]) — "SRPR 604" is four letters and three digits too, and it is
     * a room.
     */
    fun entries(raw: String, prefixes: Set<String> = DEFAULT_PREFIXES): List<Entry> {
        val text = MessageText.normalize(raw)
        val clocks = clocks(text)
        val times = clocks.map { it.range to it.start }
        val units =
            UNIT.findAll(text)
                .filter { it.groupValues[1].uppercase(Locale.ROOT) in prefixes }
                .map { m -> m.range to "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}" }
                .toList()
        if (times.isEmpty() || units.isEmpty()) return emptyList()
        // "10:00 AM. COSC 428 …" (time first) or "COSC 428 at 10am …" (unit first).
        val timeFirst = times.first().first.first < units.first().first.first
        val out = mutableListOf<Entry>()
        for ((index, unit) in units.withIndex()) {
            val (range, code) = unit
            val nextUnitAt = units.getOrNull(index + 1)?.first?.first ?: text.length
            val prevUnitEnd = units.getOrNull(index - 1)?.first?.last ?: -1
            val found =
                if (timeFirst) times.lastOrNull { it.first.last < range.first && it.first.first > prevUnitEnd }
                else times.firstOrNull { it.first.first > range.last && it.first.first < nextUnitAt }
            val time = found?.second ?: continue
            val end = clocks.firstOrNull { it.range == found.first }?.end
            // The room sits right after the unit (time-first lines) or right after
            // the time (unit-first lines), before the next claim starts.
            val nextTimeAt = times.firstOrNull { it.first.first > range.last }?.first?.first ?: text.length
            val regions =
                if (timeFirst) listOf(range.last + 1 until minOf(nextTimeAt, nextUnitAt))
                else listOf(found.first.last + 1 until nextUnitAt, range.last + 1 until found.first.first)
            val venue =
                regions.firstNotNullOfOrNull { r ->
                    if (r.isEmpty()) null else VENUE.find(text.substring(r.first, r.last + 1))?.groupValues?.get(1)?.replace(Regex("""\s+"""), " ")?.uppercase(Locale.ROOT)
                }
            out += Entry(time, code, venue, end)
        }
        return out.distinct()
    }

    /** A time on the page: where it is, when it starts, and when it ends if it was a range. */
    private data class Clock(val range: IntRange, val start: LocalTime, val end: LocalTime?)

    /** Every time in [text], ranges first and whole, in the order written. */
    private fun clocks(text: String): List<Clock> {
        val out = mutableListOf<Clock>()
        for (m in RANGE.findAll(text)) {
            val g = m.groupValues
            // A bare "10-1" is not a range of times; one side must say am/pm or carry minutes.
            if (g[3].isEmpty() && g[6].isEmpty() && g[2].isEmpty() && g[5].isEmpty()) continue
            val endPm = g[6].takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.startsWith("p")
            val end = clock(g[4].toInt(), g[5], endPm) ?: continue
            // "10-1pm": a start without its own am/pm is on the end's side of noon, unless that would put it after the end.
            val startPm =
                g[3].takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.startsWith("p")
                    ?: endPm?.let { pm -> if (pm && g[1].toInt() in 1..11 && clock(g[1].toInt(), g[2], true)?.isAfter(end) == true) false else pm }
            val start = clock(g[1].toInt(), g[2], startPm) ?: continue
            out += Clock(m.range, start, end.takeIf { it.isAfter(start) })
        }
        for (m in TIME.findAll(text)) {
            if (out.any { m.range.first in it.range }) continue
            timeOf(m)?.let { out += Clock(m.range, it, null) }
        }
        return out.sortedBy { it.range.first }
    }

    /** An hour and minutes as a time: [pm] true or false for a 12-hour clock, null for a 24-hour one. */
    private fun clock(hour: Int, minutes: String, pm: Boolean?): LocalTime? =
        runCatching {
            val m = minutes.ifEmpty { "0" }.toInt()
            when (pm) {
                null -> LocalTime.of(hour, m)
                true -> LocalTime.of(if (hour < 12) hour + 12 else hour, m)
                false -> LocalTime.of(if (hour == 12) 0 else hour, m)
            }
        }.getOrNull()

    private fun timeOf(m: MatchResult): LocalTime? {
        val g = m.groupValues
        return runCatching {
            if (g[3].isNotEmpty()) {
                var hour = g[1].toInt()
                val minute = g[2].ifEmpty { "0" }.toInt()
                val pm = g[3].lowercase(Locale.ROOT).startsWith("p")
                if (pm && hour < 12) hour += 12
                if (!pm && hour == 12) hour = 0
                LocalTime.of(hour, minute)
            } else LocalTime.of(g[4].toInt(), g[5].toInt())
        }.getOrNull()
    }

    /** The day the listing is for: its day word, else today. */
    private fun dateOf(text: String, today: LocalDate): LocalDate {
        val low = text.lowercase(Locale.ROOT)
        if (Regex("""\b(tomorrow|kesho)\b""").containsMatchIn(low)) return today.plusDays(1)
        if (Regex("""\b(today|leo)\b""").containsMatchIn(low)) return today
        CaptureParser.parse(text, today)?.date?.let { return it }
        return today
    }

    private fun norm(venue: String) = venue.uppercase(Locale.ROOT).replace(Regex("""[^A-Z0-9]"""), "")
}
