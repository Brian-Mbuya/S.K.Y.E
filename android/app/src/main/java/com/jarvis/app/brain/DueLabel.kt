package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * One way to say when something is due, for every surface (v3 T1, 2026-11-24). On Mon 23 Nov Home said "due tomorrow ·
 * Wednesday" (a reminder's title, written on the day the message came) while Tasks said "due Thu · in 3 days". Both now
 * come from [of]; a reminder whose words say "due tomorrow" is turned back into its date first ([absolutise]).
 */
object DueLabel {
    /** "due today", "due tomorrow 08:00", "due Thu · in 3 days", "due Mon 7 Dec · in 14 days", "was due Tue". */
    fun of(due: LocalDateTime, now: LocalDateTime): String {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), due.toLocalDate())
        val clock = if (due.toLocalTime() == LocalTime.of(23, 59)) "" else " " + "%02d:%02d".format(due.hour, due.minute)
        val day = due.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        return when {
            days < 0 -> "was due $day"
            days == 0L -> "due today$clock"
            days == 1L -> "due tomorrow$clock"
            days < 7 -> "due $day$clock · in $days days"
            else -> "due $day ${due.dayOfMonth} ${due.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} · in $days days"
        }
    }

    private val RELATIVE = Regex("""(?i)\s*(?:[—–-]\s*)?(?:is\s+)?due\s+(today|tonight|tomorrow)\b\.?""")

    /**
     * A title that carries a relative day, made absolute and said as [of] says it: "COSC 428 — assignment is due tomorrow"
     * fired on Wed 25 means due Thu 26, so on Mon 23 it reads "COSC 428 — assignment · due Thu · in 3 days". A title with no
     * relative day is returned as it is.
     */
    fun absolutise(title: String, firedOn: LocalDate, now: LocalDateTime): String {
        val m = RELATIVE.find(title) ?: return title
        val due = if (m.groupValues[1].equals("tomorrow", ignoreCase = true)) firedOn.plusDays(1) else firedOn
        val base = title.removeRange(m.range).trim().trimEnd('—', '–', '-', ' ', '.')
        return "$base · " + of(due.atTime(23, 59), now)
    }

    fun absolutise(title: String, fireAt: ZonedDateTime, now: ZonedDateTime): String = absolutise(title, fireAt.toLocalDate(), now.toLocalDateTime())
}
