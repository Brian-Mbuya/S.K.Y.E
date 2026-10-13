package com.jarvis.app.brain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * His exam season, as he said it (2026-10-09, Brian: "reminder to not miss gym and classes coz cats begin in
 * November and the finals are in December"). Not a guess: the months are his words; the days within them are
 * the widest reading of them until a timetable says otherwise. From four weeks before the CATs, every class
 * and every free afternoon is said with what is coming.
 */
object ExamSeason {
    val CATS_FROM: LocalDate = LocalDate.of(2026, 11, 1)
    // "exams usually start on the 9th of December" (Brian, 2026-10-13).
    val FINALS_FROM: LocalDate = LocalDate.of(2026, 12, 9)
    val FINALS_UNTIL: LocalDate = LocalDate.of(2026, 12, 23)

    /** The run-up starts four weeks before the CATs. */
    const val RUN_UP_DAYS = 28L

    fun inSeason(day: LocalDate): Boolean = !day.isBefore(CATS_FROM.minusDays(RUN_UP_DAYS)) && !day.isAfter(FINALS_UNTIL)

    /** "CATs in 23 days", "CATs this month · finals in 12 days", "finals in 4 days"; null out of season. */
    fun line(day: LocalDate): String? {
        if (!inSeason(day)) return null
        val toCats = ChronoUnit.DAYS.between(day, CATS_FROM)
        val toFinals = ChronoUnit.DAYS.between(day, FINALS_FROM)
        return when {
            toCats > 0 -> "CATs in ${days(toCats)}"
            toFinals > 0 -> "CATs this month · finals in ${days(toFinals)}"
            else -> "finals on"
        }
    }

    /**
     * What revision is for when nothing dated is near, in the run-up (2026-10-10, Brian: "i gave you my semester
     * dates … you haven't acted on them"): the unit of his next class, so each day readies the next lecture and the
     * whole timetable is gone over before the CATs. Null out of season.
     */
    fun revisionFocus(day: LocalDate, slots: List<com.jarvis.app.data.local.CachedSlot>): String? {
        val season = line(day) ?: return null
        val next =
            (1..7).asSequence().map { day.plusDays(it.toLong()) }.firstNotNullOfOrNull { d ->
                slots.filter { it.weekday == d.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                    .minByOrNull { it.startTime }?.let { d to it.courseCode }
            }
        return next?.let { (d, unit) -> "$unit for ${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} · $season" } ?: season
    }

    /** What a class means now: said in its heads-up, so a skip has a cost he can see. */
    fun classStake(day: LocalDate): String? = line(day)?.let { "$it — this class counts" }

    private fun days(n: Long) = if (n == 1L) "1 day" else "$n days"
}
