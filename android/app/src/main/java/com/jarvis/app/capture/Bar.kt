package com.jarvis.app.capture

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * What he means by a line in the bar, before anything is saved (2026-10-11, Brian: "when I type something
 * in that bar it should be smart and know what I want … like actual Jarvis"). His own lines on the Dell
 * showed the bar's habit of making a task out of anything it did not know: "Browse the internet for
 * information about chuka University", "Check online for …", "hello", "hey", "we are going to church",
 * "how to send money to my kcb account" were all saved as tasks. Here a line is read for what it asks:
 *
 *  - a greeting is answered;
 *  - "browse / search / look up / check online / google X" is Jarvis's job, not his task;
 *  - "I'm at the library", "we are going to church" tell Jarvis where he is or is going;
 *  - "remind me to X every weekday at 7", "wake me at 6:30 every weekday" repeat, as alarms;
 *  - "move my alarm to 6:30", "no alarm tomorrow", "cancel my 6am alarm", "my alarms" — his alarm clock.
 *
 * Pure: the capture view model carries the intent out.
 */
object Bar {
    sealed interface Intent {
        data class Hello(val words: String) : Intent

        data class Lookup(val query: String) : Intent

        data class SaysPlace(val place: String, val going: Boolean) : Intent

        /** Repeats on [days] (empty: every day) at [at]; [wake] is his wake alarm. */
        data class Repeat(val title: String, val days: Set<DayOfWeek>, val at: LocalTime, val wake: Boolean) : Intent

        data class AlarmMove(val at: LocalTime, val date: LocalDate?) : Intent

        data class AlarmOff(val date: LocalDate?, val at: LocalTime?) : Intent

        data object Alarms : Intent
    }

    private val HELLO =
        Regex("""^(?:hi|hello|hey|hallo|helo|yo|habari|sasa|niaje|mambo|good\s+(?:morning|afternoon|evening|night)|morning|evening)(?:\s+(?:jarvis|skye|there|bro|sir))?[\s!.,?]*$""")
    private val LOOKUP =
        Regex(
            """^(?:(?:jarvis|skye)[,]?\s+)?(?:please\s+|can you\s+|could you\s+)?(?:browse|search|google|look\s*up|check|research|find)(?:\s+(?:the\s+)?(?:internet|web|online|net))?(?:\s+online)?\s+(?:for\s+|about\s+|on\s+|up\s+)?(?:(?:some\s+)?(?:information|info|details|news)\s+(?:about|on|for)\s+)?(.{2,120}?)[.?!]*$""",
        )
    private val INFO = Regex("""^(?:(?:some\s+)?(?:information|info|details|news)\s+(?:about|on|for))\s+(.{2,120}?)[.?!]*$""")
    private val AT_PLACE = Regex("""^(?:i'?m|i\s+am|am|we'?re|we\s+are|im)\s+(?:now\s+|already\s+)?(?:at|in)\s+(?:the\s+|my\s+)?([a-z' ]{3,30}?)(?:\s+now)?[.!]*$""")
    // "heading to campus", "off to class", "on my way to the library": the "I'm" is often left out (2026-10-12).
    private val GOING = Regex("""^(?:(?:i'?m|i\s+am|am|we'?re|we\s+are|im)\s+)?(?:going|heading|headed|off|on\s+my\s+way|leaving\s+for|walking|nakuja|naenda|enroute)\s+(?:back\s+)?(?:to\s+)?(?:the\s+|my\s+)?([a-z' ]{3,30}?)(?:\s+now)?[.!]*$""")
    /** "I'm home", "back home", "home now", "niko library", "nimefika hostel". */
    private val HOME_NOW = Regex("""^(?:(?:i'?m|i\s+am|im|am|we'?re)\s+(?:back\s+)?(home|hostel)|back\s+(?:at\s+)?(home|hostel)|(home|hostel)\s+now|(?:niko|nimefika|tuko|tumefika)\s+(?:kwa\s+|ku\s+)?([a-z' ]{3,30}?))(?:\s+now)?[.!]*$""")
    private val EVERY =
        Regex("""\b(?:every\s+(day|night|evening|morning|weekday|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?|(daily|nightly|weekdays|weekends)|kila\s+siku)\b""")
    private val REMINDISH = Regex("""\b(?:remind|reminder|alarm|wake)\b""")
    private val WAKE = Regex("""\bwake(?:\s+me)?(?:\s+up)?\b|\balarm\b""")
    private val ALARM_MOVE = Regex("""^(?:move|change|push|shift|set|reset)\s+(?:my\s+|the\s+)?(?:wake[- ]?up\s+|morning\s+)?alarm\s+(?:to|for|at)\s+(.+)$""")
    private val ALARM_OFF =
        Regex("""^(?:(?:cancel|delete|remove|turn\s+off|switch\s+off|stop|skip)\s+(?:my\s+|the\s+)?(.*?)\s*(?:wake[- ]?up\s+)?alarms?(?:\s+(.+))?|no\s+alarm\s*(.*))$""")
    private val ALARMS = Regex("""^(?:what|which|show|list|see)\b.*\balarms?\b.*$|^(?:my\s+)?alarms\??$""")

    /** What people call a place, as the place it is. Hillside is his own (2026-10-11). */
    private val PLACES =
        mapOf(
            "home" to "HOME", "house" to "HOME", "hostel" to "HOSTEL", "room" to "HOSTEL", "campus" to "CAMPUS",
            "school" to "CAMPUS", "uni" to "CAMPUS", "university" to "CAMPUS", "class" to "LECTURE_HALL",
            "lecture" to "LECTURE_HALL", "library" to "LIBRARY", "gym" to "GYM", "church" to "CHURCH",
            "town" to "TOWN", "market" to "MARKET", "hillside" to "HILLSIDE", "hospital" to "HOSPITAL",
            "clinic" to "HOSPITAL", "stage" to "STAGE",
        )

    fun place(said: String): String? = PLACES[said.trim().lowercase(Locale.ROOT).removeSuffix(" now").trim()]

    fun read(raw: String, today: LocalDate): Intent? {
        val line = raw.trim()
        val low = line.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        if (low.isEmpty()) return null
        if (HELLO.matches(low)) return Intent.Hello(line)
        // His alarm clock, before anything reads "alarm" as a new reminder.
        if (ALARMS.matches(low)) return Intent.Alarms
        ALARM_MOVE.matchEntire(low)?.let { m ->
            val c = CaptureParser.parse(m.groupValues[1], today)
            c?.time?.let { return Intent.AlarmMove(it, c.date) }
        }
        ALARM_OFF.matchEntire(low)?.let { m ->
            val rest = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3]).joinToString(" ").trim()
            val c = rest.takeIf { it.isNotBlank() }?.let { CaptureParser.parse(it, today) }
            return Intent.AlarmOff(c?.date, c?.time)
        }
        // Repeating: an alarm or a reminder said with "every …".
        if (EVERY.containsMatchIn(low) && REMINDISH.containsMatchIn(low)) repeat(line, low, today)?.let { return it }
        LOOKUP.matchEntire(low)?.let { m ->
            val q = m.groupValues[1].trim()
            // "check the oven", "find my watch": a thing to do or a command, not a search.
            if (!Regex("""^(?:my|the oven|in|out|on)\b""").containsMatchIn(q) && !low.startsWith("find my")) return Intent.Lookup(q)
        }
        INFO.matchEntire(low)?.let { return Intent.Lookup(it.groupValues[1].trim()) }
        GOING.matchEntire(low)?.let { m -> place(m.groupValues[1])?.let { return Intent.SaysPlace(it, going = true) } }
        AT_PLACE.matchEntire(low)?.let { m -> place(m.groupValues[1])?.let { return Intent.SaysPlace(it, going = false) } }
        HOME_NOW.matchEntire(low)?.let { m -> place((1..4).map { m.groupValues[it] }.first { it.isNotBlank() })?.let { return Intent.SaysPlace(it, going = false) } }
        return null
    }

    private fun repeat(line: String, low: String, today: LocalDate): Intent.Repeat? {
        val m = EVERY.find(low) ?: return null
        val word = (m.groupValues[1].ifBlank { m.groupValues[2] }).ifBlank { "day" }
        val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        val days =
            when (word) {
                "weekday", "weekdays" -> weekdays
                "weekend", "weekends" -> setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
                "day", "daily", "night", "nightly", "evening", "morning" -> emptySet()
                else -> {
                    // "every monday and thursday": each day he named.
                    val named = DayOfWeek.entries.filter { low.contains(it.name.lowercase(Locale.ROOT)) }.toSet()
                    named.ifEmpty { setOf(DayOfWeek.valueOf(word.uppercase(Locale.ROOT))) }
                }
            }
        val stripped =
            line.replace(Regex(EVERY.pattern, RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""\b(?:and\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""\s+"""), " ").trim()
        val part = Regex("""\b(morning|evening|night)\b""").find(low)?.groupValues?.get(1)
        // "every morning at 6" is 06:00: the hour is read beside its part of the day (2026-10-12).
        val c0 = CaptureParser.parse(stripped, today) ?: return null
        val c = if (part == null || c0.time == null) c0 else CaptureParser.parse("$stripped $part", today)?.copy(title = c0.title) ?: c0
        val at = c.time ?: when (part ?: word) { "night", "nightly" -> LocalTime.of(21, 0); "evening" -> LocalTime.of(19, 0); "morning" -> LocalTime.of(7, 0); else -> return null }
        val wake = WAKE.containsMatchIn(low) && !Regex("""\bremind\b""").containsMatchIn(low)
        val title = if (wake) "Wake up" else c.title.ifBlank { return null }
        return Intent.Repeat(title.take(80), days, at, wake)
    }

    /** "every weekday", "every Monday and Thursday", "every day": how a repeat is said back. */
    fun days(days: Set<DayOfWeek>): String =
        when {
            days.isEmpty() || days.size == 7 -> "every day"
            days == setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY) -> "every weekday"
            days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> "every weekend"
            else -> "every " + days.sortedBy { it.value }.joinToString(" and ") { it.name.lowercase(Locale.ROOT).replaceFirstChar { c -> c.uppercase() } }
        }
}
