package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.capture.Capture
import com.jarvis.app.capture.CaptureParser
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Which day his own "tomorrow" means (2026-10-19, Brian's recommendation pack, brief 01 C: "incorrect 'tomorrow'
 * interpretation if he is still awake after midnight"). Still up at 00:30 on Sunday after Saturday, "tomorrow" is
 * Sunday, the next morning of the same awake stretch, not Monday. Once he has slept, or from [LATE_UNTIL], the
 * calendar decides again.
 *
 * One decision for every place that reads his own words (the bar, edits, the capture line); a chat's words keep the
 * sender's calendar. Only "tomorrow"-type words move: "today", "tonight" and "leo" at 00:30 already mean the calendar
 * day that has begun, and explicit dates and weekdays are never shifted. The resolved date is shown before saving
 * whenever the reference moved ([label]). No model is asked for a date.
 */
object DayReference {
    /** Before this hour, a night he has not slept yet still belongs to the evening before. */
    const val LATE_UNTIL = 5

    data class Ref(
        /** The day his "tomorrow" counts from. */
        val today: LocalDate,
        val calendar: LocalDate,
        /** Why, in his words: "you're still up from Saturday". */
        val why: String,
    ) {
        val shifted: Boolean get() = today != calendar
    }

    private val FORWARD = Regex("""\b(tomorrow|tmrw|tmr|tommorow|tomorow|kesho|keshokutwa|day after tomorrow)\b""", RegexOption.IGNORE_CASE)

    /**
     * The reference at [now]. [lastWake] is when his latest recorded night ended (the phone's or the watch's), null
     * when nothing recorded one: then the clock alone decides (before [LATE_UNTIL] is still the evening before).
     */
    fun of(now: LocalDateTime, lastWake: LocalDateTime?): Ref {
        val cal = now.toLocalDate()
        if (now.hour >= LATE_UNTIL) return Ref(cal, cal, "")
        val sleptSinceMidnight = lastWake != null && !lastWake.isBefore(cal.atStartOfDay()) && !lastWake.isAfter(now)
        if (sleptSinceMidnight) return Ref(cal, cal, "")
        val eve = cal.minusDays(1)
        return Ref(eve, cal, "you're still up from ${eve.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}")
    }

    /** The day [text]'s relative words count from: [Ref.today] only for "tomorrow"-type words, else the calendar. */
    fun baseFor(text: String, ref: Ref): LocalDate = if (ref.shifted && FORWARD.containsMatchIn(text)) ref.today else ref.calendar

    /** [text] parsed against [ref], the chip saying the whole date and why when the reference moved. */
    fun parse(text: String, ref: Ref, units: Set<String> = emptySet()): Capture? {
        val base = baseFor(text, ref)
        val c = CaptureParser.parse(text, base, units) ?: return null
        return if (base != ref.calendar && c.date != null) c.copy(dayLabel = label(c.date, ref)) else c
    }

    /** "Sun 19 Oct · you're still up from Saturday". */
    fun label(date: LocalDate, ref: Ref): String = date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) + " · " + ref.why

    /** When his latest night ended, from the phone's and the watch's records; null when there is none. */
    fun lastWake(context: Context): LocalDateTime? =
        runCatching {
            val log = com.jarvis.app.sensors.BodyLog
            BodySense.nights(log.nights(context, "watch"), emptyList(), log.nights(context, "phone")).lastOrNull()?.let { it.date.atTime(it.wake) }
        }.getOrNull()

    fun now(context: Context, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Ref = of(LocalDateTime.now(zone), lastWake(context))
}
