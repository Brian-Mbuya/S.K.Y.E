package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * His gym days and time, learned from where he really went (2026-11-25, Brian: "U have got like 2 months of my data and
 * you say no gym days have been set … in 2 months when have i gone to the gym at 9pm"). Exact code over his gym stays
 * ([GymConfirm.visits]): a weekday is his when he went on it at least twice in the window and on a quarter of those
 * weeks; his time is the middle arrival. Nothing is set for him: Body and the planner read it as "usually".
 */
object GymPattern {
    data class Pattern(val days: List<DayOfWeek>, val usual: LocalTime?, val visits: Int, val weeks: Int) {
        val known: Boolean get() = days.isNotEmpty() && usual != null

        /** "Usually Mon, Wed, Fri around 17:30", or how many visits it has seen so far. */
        fun said(): String =
            if (known) "Usually " + days.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) } + " around %02d:%02d".format(usual!!.hour, usual.minute)
            else "$visits gym visit${if (visits == 1) "" else "s"} seen in $weeks weeks — not a pattern yet"

        /** The latest a gym block may start today: his usual time plus 90 minutes, never after 20:00. */
        fun latestStart(): LocalTime = usual?.plusMinutes(90)?.takeIf { it.isBefore(LocalTime.of(20, 0)) } ?: LocalTime.of(20, 0)
    }

    fun of(visits: List<ZonedDateTime>, now: ZonedDateTime, weeks: Int = 8): Pattern {
        val from = now.minusWeeks(weeks.toLong())
        val inWindow = visits.filter { it.isAfter(from) && !it.isAfter(now) }.distinctBy { it.toLocalDate() }
        val byDay = inWindow.groupBy { it.dayOfWeek }
        val days = byDay.filter { (_, v) -> v.size >= maxOf(3, weeks / 4) }.keys.sortedBy { it.value }
        val minutes = inWindow.filter { it.dayOfWeek in days }.map { it.hour * 60 + it.minute }.sorted()
        val usual = minutes.takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }?.let { m -> LocalTime.of(m / 60, (m % 60) / 15 * 15) }
        return Pattern(days, usual, inWindow.size, weeks)
    }
}
