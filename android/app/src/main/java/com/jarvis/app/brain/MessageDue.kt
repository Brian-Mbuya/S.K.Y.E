package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * When a task made from a message is due, read from the message in exact code (2026-11-16, Brian: "every task needs a
 * reminder/deadline … so nothing piles up hidden"). Until now a task from a chat ("Brian please print the group report
 * before Monday") went on his list with no due at all, so the day planner could only place it by age and no alarm
 * ever came. No model touches the date or the time: [CaptureParser] reads the day, its clock rules read the time.
 *
 *  - a day and a clock: that moment ("send it by Friday 5pm");
 *  - a day and no clock: 08:00 when it is "by"/"before" that day (it must be done as the day starts), else 18:00;
 *  - a part of the day: morning 09:00, afternoon 14:00, evening 19:00, night 21:00 — today, or that day;
 *  - a clock only ("before 5"): today at that time, or tomorrow when it has passed;
 *  - nothing said: null — the planner places it by age, as before.
 *
 * A due already past when the line was sent is not a due (an old notification read late): null.
 */
object MessageDue {
    private val BEFORE = Regex("""\b(by|before|kabla)\b""")
    /** "before 5", "kabla ya 4": an hour the capture parser leaves alone (it reads only "at"/"by" bare hours). */
    private val BEFORE_HOUR = Regex("""\b(?:before|kabla ya|kabla)\s+(1[0-2]|[1-9])\b(?![:./\d]|\s*(?:am|pm|min|mins|minutes|hours?|days?|weeks?|th|st|nd|rd))""")
    private val WEEKDAY = Regex("""\b(mon|tues?|wed(?:nes)?|thu(?:rs)?|fri|sat(?:ur)?|sun)(?:day)?\b""")
    private val PARTS = mapOf("morning" to LocalTime.of(9, 0), "afternoon" to LocalTime.of(14, 0), "evening" to LocalTime.of(19, 0), "night" to LocalTime.of(21, 0))

    fun of(text: String, sentAt: ZonedDateTime, units: Set<String> = emptySet()): ZonedDateTime? {
        val local = sentAt.toLocalDateTime()
        val parsed = CaptureParser.parse(text, local.toLocalDate(), units, clock = local, asTask = true) ?: return null
        val low = text.lowercase(Locale.ROOT)
        // A bare school hour: 7–11 is the morning, 12 noon, 1–6 the afternoon (no one is asked for a file by 3 am).
        val bare = BEFORE_HOUR.find(low)?.groupValues?.get(1)?.toInt()?.let { h -> LocalTime.of(if (h in 1..6) h + 12 else h, 0) }
        val time = parsed.time ?: bare ?: parsed.daypart?.let { PARTS[it] }
        val at: LocalDateTime =
            when {
                parsed.date != null && time != null -> parsed.date.atTime(time)
                parsed.date != null -> parsed.date.atTime(if (BEFORE.containsMatchIn(low)) LocalTime.of(8, 0) else LocalTime.of(18, 0))
                time != null -> local.toLocalDate().atTime(time).let { if (it.isAfter(local)) it else it.plusDays(1) }
                else -> return null
            }
        // "before Monday" said on a Monday is next Monday, not this morning.
        val named = if (!at.isAfter(local) && parsed.date == local.toLocalDate() && WEEKDAY.containsMatchIn(low)) at.plusDays(7) else at
        return named.atZone(sentAt.zone).takeIf { it.isAfter(sentAt) }
    }

    fun of(text: String, sentAtMs: Long, zone: ZoneId = ZoneId.systemDefault(), units: Set<String> = emptySet()): ZonedDateTime? =
        of(text, java.time.Instant.ofEpochMilli(sentAtMs).atZone(zone), units)
}
