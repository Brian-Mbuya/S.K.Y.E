package com.jarvis.app.capture

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * What one line typed into the capture bar means.
 *
 * Pure regex, no network, no model (ambient pivot, phase 2). The parse is shown
 * as chips while the user types and committed on Enter, so it has to be cheap
 * and it has to be *predictable*: the same line always means the same thing.
 * Ambiguous input still saves — as a plain task, never as an error.
 */
enum class CaptureKind {
    DEADLINE,
    REMINDER,
    TASK,
    /** "remove the 16:40 reminder", "cancel wake up": take one back. */
    REMOVE,
}

data class Capture(
    val kind: CaptureKind,
    /** The line as typed, trimmed. Stored verbatim on a task or reminder. */
    val text: String,
    /** The line with the unit, day and time tokens removed — a deadline's title. */
    val title: String,
    /** "COSC 451", when the line names a unit the phone knows. */
    val unitCode: String?,
    /** For a deadline: CAT / Exam / Assignment / Quiz / Deadline. */
    val deadlineKind: String?,
    val date: LocalDate?,
    val time: LocalTime?,
    /** Short label for the chip: "Fri", "Tomorrow", "17/10". */
    val dayLabel: String?,
    /** "morning" / "afternoon" / "evening" / "night", when he said one and no clock time. */
    val daypart: String? = null,
)

object CaptureParser {
    private val UNIT = Regex("""\b([a-z]{4})\s*-?\s*(\d{3})\b""")
    private val BARE_UNIT = Regex("""\b(\d{3})\b""")
    /** Four-letter words before a unit's number that are not its code: "skip 428" is COSC 428, not "SKIP 428" (2026-10-12). */
    private val NOT_UNIT =
        setOf("skip", "with", "done", "from", "have", "call", "page", "room", "unit", "into", "over", "past", "last", "next", "this", "that", "only", "both", "miss", "move", "drop", "send", "read", "mark", "test", "quiz", "exam", "lab", "make", "take", "pass", "fail", "also", "just", "late", "cats", "notes", "ya", "kwa", "leo")
    private val NUMBER_WORDS = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "a couple of" to 2, "couple of" to 2)
    private val TIME_12 = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)\b""")
    private val TIME_24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    /** "at 4", "by 6": an hour with nothing after it that makes it a date, a unit or minutes. */
    private val BARE_AT = Regex("""\b(?:at|by)\s+(1[0-2]|[1-9])\b(?![:./\d]|\s*(?:am|pm|min|mins|minutes|hours?|days?|weeks?|th|st|nd|rd))""")
    // 3/10, 3/10/2026, 3-10-26, 3.10.2026 — day first, as Kenya writes it.
    private val DATE_DM = Regex("""\b(\d{1,2})[/.\-](\d{1,2})(?:[/.\-](\d{2}|\d{4}))?\b""")
    private val MONTHS =
        listOf(
            "january", "february", "march", "april", "may", "june", "july", "august",
            "september", "october", "november", "december",
        )
    private val MONTH_ALT = MONTHS.joinToString("|") { "${it.take(3)}(?:${it.drop(3)})?" }
    // "3 oct", "3rd october", "oct 3", "october 3rd", with an optional year.
    private val DATE_DAY_MONTH =
        Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+($MONTH_ALT)\.?(?:\s+(\d{4}))?\b""")
    private val DATE_MONTH_DAY =
        Regex("""\b($MONTH_ALT)\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:,?\s+(\d{4}))?""")
    private val IN_DAYS = Regex("""\bin\s+(\d{1,2}|a couple of|couple of|an?|one|two|three|four|five|six|seven|eight|nine|ten)\s+(day|days|week|weeks)\b""")
    private val NEXT_WEEK = Regex("""\bnext\s+week\b""")
    private val IN_SPAN =
        Regex("""\b(?:in|after|baada ya)\s+(\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|half an?)\s*(minutes?|mins?|hours?|hrs?|h|dakika|masaa|saa)(\s+and a half)?\b""")
    /** "5 mins from now", "an hour from now" (2026-11-25: "alarm 5 mins from now" became his 08:45 wake alarm). */
    private val FROM_NOW =
        Regex("""\b(\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|half an?)\s*(minutes?|mins?|hours?|hrs?|h|dakika|masaa|saa)(\s+and a half)?\s+from\s+now\b""")
    private val NOON = Regex("""\b(?:at\s+)?(noon|midday|midnight)\b""")
    private val ORDINAL_DAY =Regex("""\b(?:on|by|to|till|until|before|due)\s+(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)\b(?!\s+(?:floor|year|time|place|edition|anniversary))""")
    /** "Wednesday next week", "next week Wednesday": that day of the week after this one (2026-10-12: read as next Monday). */
    private val WEEKDAY_NEXT_WEEK = Regex("""\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\s+(?:of\s+)?next\s+week\b|\bnext\s+week(?:'?s)?\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b""")
    private val DEADLINE_WORDS =
        Regex("""\b(cat|exam|assignment|due|submit|submission|deadline|quiz|test)\b""")
    // "nikumbushe" is "remind me" in Swahili (2026-10-12: it was saved as a task).
    private val REMIND = Regex("""\b(?:remind(?:er)?|nikumbushe|unikumbushe|kumbusha)\b""")
    // "remove", "delete", "cancel" at the start of the line: an undo, not a thing to save.
    private val REMOVE = Regex("""^\s*(remove|delete|cancel|clear|forget)\b""")
    private val REMOVE_NOISE = Regex("""\b(the|that|my|reminder|reminders|alarm|alarms)\b""")
    // "wake me up", "wake up", "alarm": the alarm clock, whatever he called it.
    private val WAKE = Regex("""\b(wake(?:\s+me)?(?:\s+up)?|alarm)\b""")
    // "remind me to", "reminder:" — the instruction, not the reminder.
    // "remind me on to buy airtime": what was left once "Friday morning" was taken out (2026-10-12).
    private val LEAD_IN = Regex("""^(remind\s+me\s+(?:(?:on|at|in|by|every|this|the|and)\s+)*(?:to|of|about)?|u?nikumbushe(?:\s+ku)?|(?:i|we)\s+(?:have|got|'ve\s+got)\s+(?:a|an|my|our|the)\b|there(?:'s|\s+is)\s+(?:a|an)|reminder:?|set\s+(?:an?\s+)?(?:alarm|reminder)\s*(?:for|to|at)?)(?:\s+|$)""", RegexOption.IGNORE_CASE)
    // A preposition left dangling once its date or time was taken out: "wake me up at".
    private val DANGLING = Regex("""\s+(at|on|in|by|for|to|the|a|an|and|of)$""", RegexOption.IGNORE_CASE)

    /** Edge words that say nothing once the rest is read: English and the Swahili his groups write. */
    private val EDGE_WORDS = setOf("due", "by", "on", "is", "at", "the", "a", "an", "before", "until", "till", "ya", "ni", "na", "kwa", "la", "za", "wa", "cha", "itakuwa", "iko")

    fun tidyEnds(title: String): String {
        val words = title.split(Regex("""\s+""")).filter { it.isNotBlank() }.toMutableList()
        while (words.isNotEmpty() && words.first().lowercase(Locale.ROOT).trim(',', '.', ':') in EDGE_WORDS) words.removeAt(0)
        while (words.isNotEmpty() && words.last().lowercase(Locale.ROOT).trim(',', '.', ':') in EDGE_WORDS) words.removeAt(words.lastIndex)
        return words.joinToString(" ")
    }
    private val DAYS =
        mapOf(
            "monday" to DayOfWeek.MONDAY,
            "mon" to DayOfWeek.MONDAY,
            "tuesday" to DayOfWeek.TUESDAY,
            "tue" to DayOfWeek.TUESDAY,
            "tues" to DayOfWeek.TUESDAY,
            "wednesday" to DayOfWeek.WEDNESDAY,
            "wed" to DayOfWeek.WEDNESDAY,
            "thursday" to DayOfWeek.THURSDAY,
            "thu" to DayOfWeek.THURSDAY,
            "thur" to DayOfWeek.THURSDAY,
            "thurs" to DayOfWeek.THURSDAY,
            "friday" to DayOfWeek.FRIDAY,
            "fri" to DayOfWeek.FRIDAY,
            "saturday" to DayOfWeek.SATURDAY,
            "sat" to DayOfWeek.SATURDAY,
            "sunday" to DayOfWeek.SUNDAY,
            "sun" to DayOfWeek.SUNDAY,
        )
    // "kesho" and "leo" — tomorrow and today in Swahili, as the class group writes them.
    private val DAY_WORD =
        Regex("""\b(?:(next|this)\s+)?(today|tonight|tomorrow|kesho|leo|${DAYS.keys.joinToString("|")})\b""")

    private val STOPWORDS = setOf("at", "on", "in", "by", "for", "the", "today", "tonight", "tomorrow", "kesho", "leo", "me", "remind me", "remind me to")
    // "this evening", "in the morning", "tonight": a part of the day, when no clock time is given.
    private val DAYPART = Regex("""\b(?:(?:this|in the|the)\s+)?(morning|afternoon|evening|tonight|night|asubuhi|mchana|jioni|usiku)\b""")
    private val SWAHILI_PART = mapOf("asubuhi" to "morning", "mchana" to "afternoon", "jioni" to "evening", "usiku" to "night", "tonight" to "night")

    private fun monthOf(word: String): Int = MONTHS.indexOfFirst { it.startsWith(word.take(3)) } + 1

    private fun yearOf(raw: String): Int? =
        when (raw.length) {
            0 -> null
            2 -> 2000 + raw.toInt()
            else -> raw.toInt()
        }

    /**
     * A day/month with no year means the next time it comes round, unless it passed in the last [PAST_DAYS] days: then it
     * is a post about something already over, read late (2026-12-01: "Saturday, 24th October" seen in November became
     * an event on 24 Oct 2027, and "27 November" read on the 28th a masterclass in 2027).
     */
    private fun upcoming(today: LocalDate, month: Int, day: Int, year: Int?): LocalDate? =
        runCatching {
                if (year != null) LocalDate.of(year, month, day)
                else {
                    val candidate = LocalDate.of(today.year, month, day)
                    if (candidate.isBefore(today.minusDays(PAST_DAYS))) candidate.plusYears(1) else candidate
                }
            }
            .getOrNull()

    /** How far back a yearless date is still read as this year's (a late-read post), not next year's. */
    const val PAST_DAYS = 90L

    /**
     * @param knownUnits unit codes the phone has cached ("COSC 451"), so a bare
     *   "451" resolves only to a unit that exists and "300 pages" stays text.
     */
    fun parse(
        raw: String,
        today: LocalDate,
        knownUnits: Set<String> = emptySet(),
        /** Now, for "in 30 minutes"; the phone's clock when not given (tests give it). */
        clock: java.time.LocalDateTime? = null,
        /** The line is a task, whatever words it holds (device audit D10: "audit test task by friday" lost "test"). */
        asTask: Boolean = false,
    ): Capture? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val low = text.lowercase(Locale.ROOT)
        val strip = mutableListOf<IntRange>()
        val remove = REMOVE.find(low)?.also { strip += it.range }
        if (remove != null) REMOVE_NOISE.findAll(low).forEach { strip += it.range }

        var unit: String? = null
        UNIT.findAll(low).firstOrNull { it.groupValues[1] !in NOT_UNIT }?.let { m ->
            val code = "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}"
            if (knownUnits.isEmpty() || code in knownUnits) {
                unit = code
                strip += m.range
            }
        }
        if (unit == null) {
            for (m in BARE_UNIT.findAll(low)) {
                val candidates = knownUnits.filter { it.endsWith(" " + m.groupValues[1]) }
                if (candidates.size == 1) {
                    unit = candidates.single()
                    strip += m.range
                    break
                }
            }
        }

        var time: LocalTime? = null
        var relDate: LocalDate? = null
        // "in 30 minutes", "in 2 hours", "in an hour", "baada ya dakika 20": from now (2026-10-12: all were saved with no time).
        (IN_SPAN.find(low) ?: FROM_NOW.find(low))?.let { m ->
            val n = m.groupValues[1].let { w -> if (w.startsWith("half")) 0 else w.toIntOrNull() ?: NUMBER_WORDS[w] ?: 1 }
            val unitWord = m.groupValues[2]
            val minutes = when {
                m.groupValues[1].startsWith("half") -> 30L
                unitWord.startsWith("h") || unitWord.startsWith("saa") || unitWord.startsWith("masaa") -> n * 60L + if (m.groupValues[3].isNotBlank()) 30 else 0
                else -> n.toLong()
            }
            if (minutes in 1..24 * 60) {
                val at = (clock ?: java.time.LocalDateTime.now()).plusMinutes(minutes)
                time = at.toLocalTime().withSecond(0).withNano(0)
                relDate = at.toLocalDate()
                strip += m.range
            }
        }
        // "at noon", "at midnight".
        if (time == null) NOON.find(low)?.let { m ->
            time = if (m.groupValues[1] == "midnight") LocalTime.of(23, 59) else LocalTime.NOON
            strip += m.range
        }
        // Swahili hours first (2026-10-11): "saa nane" is 14:00, and "saa 2:30" is 08:30, not 02:30.
        if (time == null) com.jarvis.app.brain.SwahiliTime.find(low)?.let { f ->
            time = f.time
            strip += f.range
        }
        if (time == null) TIME_12.find(low)?.let { m ->
            var hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (m.groupValues[3] == "pm" && hour < 12) hour += 12
            if (m.groupValues[3] == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                time = LocalTime.of(hour, minute)
                strip += m.range
            }
        }
        if (time == null) {
            TIME_24.find(low)?.let { m ->
                time = LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())
                strip += m.range
            }
        }
        // "at 4" with no am/pm and no colon (repair notes L, 2026-10-07: it fell back to 09:00). The
        // sensible next one: 1–7 is the afternoon or evening, 8–11 the morning, unless the words say
        // otherwise ("4 in the morning", "at 9 tonight").
        if (time == null) {
            BARE_AT.find(low)?.let { m ->
                val h = m.groupValues[1].toInt()
                // "am" only after a number: "am I free tomorrow at 2" is not the morning (2026-10-12: it read 02:00).
                val morning = Regex("""\b(morning|asubuhi|dawn|wake)\b|\d\s*am\b""").containsMatchIn(low)
                val evening = Regex("""\b(evening|tonight|night|jioni|usiku|pm|afternoon)\b""").containsMatchIn(low)
                val hour =
                    when {
                        h == 12 -> 12
                        morning -> h
                        evening && h < 12 -> h + 12
                        h in 1..7 -> h + 12
                        else -> h
                    }
                if (hour in 0..23) {
                    time = LocalTime.of(hour, 0)
                    strip += m.range
                }
            }
        }

        var date: LocalDate? = null
        var dayLabel: String? = null
        var byWeekday = false
        val shortDate = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        // A date, in any of the ways people write one, before the day words
        // — "3 oct" must not be read as a task called "3 oct".
        DATE_DAY_MONTH.find(low)?.let { m ->
            val month = monthOf(m.groupValues[2])
            upcoming(today, month, m.groupValues[1].toInt(), yearOf(m.groupValues[3]))?.let {
                date = it
                dayLabel = it.format(shortDate)
                strip += m.range
            }
        }
        if (date == null) {
            DATE_MONTH_DAY.find(low)?.let { m ->
                val month = monthOf(m.groupValues[1])
                upcoming(today, month, m.groupValues[2].toInt(), yearOf(m.groupValues[3]))?.let {
                    date = it
                    dayLabel = it.format(shortDate)
                    strip += m.range
                }
            }
        }
        if (date == null) {
            DATE_DM.find(low)?.let { m ->
                // "2.30pm" was already taken as a time; do not read it again as a date.
                if (strip.any { it.first <= m.range.first && m.range.first <= it.last }) return@let
                val day = m.groupValues[1].toInt()
                val month = m.groupValues[2].toInt()
                upcoming(today, month, day, yearOf(m.groupValues[3]))?.let {
                    date = it
                    dayLabel = it.format(shortDate)
                    strip += m.range
                }
            }
        }
        if (date == null) {
            // "extended to 20th", "due by the 5th": a day of this month, or next month's once it has passed (2026-10-12).
            ORDINAL_DAY.find(low)?.let { m ->
                val d = m.groupValues[1].toInt()
                val thisMonth = runCatching { today.withDayOfMonth(d) }.getOrNull()
                val day = if (thisMonth != null && !thisMonth.isBefore(today)) thisMonth else runCatching { today.plusMonths(1).withDayOfMonth(d) }.getOrNull()
                if (day != null) {
                    date = day
                    dayLabel = day.format(shortDate)
                    strip += m.groups[1]!!.range.first..m.range.last
                }
            }
        }
        if (date == null) {
            WEEKDAY_NEXT_WEEK.find(low)?.let { m ->
                val dow = DAYS.getValue(m.groupValues[1].ifBlank { m.groupValues[2] })
                date = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1).with(TemporalAdjusters.nextOrSame(dow))
                dayLabel = date!!.format(shortDate)
                strip += m.range
            }
        }
        if (date == null) {
            IN_DAYS.find(low)?.let { m ->
                val n = (m.groupValues[1].toIntOrNull() ?: NUMBER_WORDS.getValue(m.groupValues[1])).toLong()
                date = if (m.groupValues[2].startsWith("week")) today.plusWeeks(n) else today.plusDays(n)
                dayLabel = date!!.format(shortDate)
                strip += m.range
            }
        }
        if (date == null) {
            NEXT_WEEK.find(low)?.let { m ->
                date = today.plusWeeks(1)
                dayLabel = date!!.format(shortDate)
                strip += m.range
            }
        }
        if (date == null) {
            // keshokutwa, jana, Jumatano: the Swahili days his groups write (2026-10-11).
            com.jarvis.app.brain.SwahiliTime.dayAt(low, today)?.let { (d, range) ->
                date = d
                byWeekday = d == today
                dayLabel = d.format(shortDate)
                strip += range
            }
        }
        if (date == null) {
            DAY_WORD.find(low)?.let { m ->
                val qualifier = m.groupValues[1]
                when (val word = m.groupValues[2]) {
                    "today",
                    "leo",
                    "tonight" -> {
                        date = today
                        dayLabel = "Today"
                    }
                    "tomorrow",
                    "kesho" -> {
                        date = today.plusDays(1)
                        dayLabel = "Tomorrow"
                    }
                    else -> {
                        val dow = DAYS.getValue(word)
                        // "friday" is the coming one, today included; "next
                        // friday" is the one after that.
                        val coming = today.with(TemporalAdjusters.nextOrSame(dow))
                        date = if (qualifier == "next") coming.plusWeeks(1) else coming
                        byWeekday = true
                        dayLabel =
                            dow.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }.take(3)
                    }
                }
                strip += m.range
            }
        }

        if (date == null && relDate != null) {
            date = relDate
            dayLabel = if (relDate == today) "Today" else if (relDate == today.plusDays(1)) "Tomorrow" else relDate!!.format(shortDate)
        }

        var daypart: String? = null
        if (time == null) {
            DAYPART.find(low)?.let { m ->
                daypart = SWAHILI_PART[m.groupValues[1]] ?: m.groupValues[1]
                strip += m.range
            }
        }

        var deadlineKind: String? = null
        DEADLINE_WORDS.find(low)?.takeIf { !asTask }?.let { m ->
            deadlineKind =
                when (m.groupValues[1]) {
                    "cat" -> "CAT"
                    "exam", "test" -> "Exam"
                    "assignment" -> "Assignment"
                    "quiz" -> "Quiz"
                    else -> "Deadline"
                }
            // The word becomes the deadline's kind; what is left is its title.
            strip += m.range
        }
        val wake = WAKE.containsMatchIn(low)
        val kind =
            when {
                remove != null -> CaptureKind.REMOVE
                deadlineKind != null -> CaptureKind.DEADLINE
                time != null || wake || daypart != null || REMIND.containsMatchIn(low) -> CaptureKind.REMINDER
                else -> CaptureKind.TASK
            }

        val title =
            buildString {
                    var index = 0
                    for (range in strip.sortedBy { it.first }) {
                        if (range.first > index) append(text, index, range.first)
                        index = maxOf(index, range.last + 1)
                    }
                    if (index < text.length) append(text, index, text.length)
                }
                .replace(Regex("""\s+"""), " ")
                .trim(' ', ',', '-', '—')
                .replace(LEAD_IN, "")
                .replace(DANGLING, "")
                .trim(' ', ',', '-', '—', ':')
                // Words left at the edges once the unit, day and time are taken (2026-10-12, seen on the
                // emulator: "COSC 451 assignment due Friday 5pm" was titled "due", a Swahili CAT "ya 434 ni").
                .let { tidyEnds(it) }
                .let { left ->
                    when {
                        // The alarm clock is called what it is, not "wake me up at".
                        wake -> "Wake up"
                        // "at", "on", "today" on their own are what is left of a line
                        // that was all date and time — the line itself is the title;
                        // for a removal it means "whatever is at that time".
                        // A line that was only a time ("saa 8 asubuhi", "at 5") is a reminder called Reminder, not the time again (2026-10-12).
                        left.isEmpty() || left.lowercase(Locale.ROOT) in STOPWORDS -> if (remove != null) "" else deadlineKind ?: if (kind == CaptureKind.REMINDER && time != null) "Reminder" else text
                        else -> left
                    }
                }

        // Today's weekday at a time already gone is next week's (2026-10-14: "CAT ya 434 ni Jumatano saa tatu asubuhi",
        // typed on a Wednesday at 17:00, was dated that morning).
        val now = clock ?: java.time.LocalDateTime.now()
        val at = time
        if (byWeekday && date == today && at != null && now.toLocalDate() == today && at < now.toLocalTime()) {
            date = today.plusWeeks(1)
            dayLabel = date!!.format(shortDate)
        }

        return Capture(
            kind = kind,
            text = text,
            title = title,
            unitCode = unit,
            deadlineKind = deadlineKind,
            date = date,
            time = time,
            dayLabel = dayLabel,
            daypart = daypart,
        )
    }
}
