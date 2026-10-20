package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * "I won't be going to any class until Sunday" is his word about his classes, not a job to do (2026-10-20: the bar
 * read it as an errand "by Sun" and offered it as free-time work). The phone's model decides that a line says this
 * ([com.jarvis.app.ai.BarMind], label skip_classes); here only the exact fields are read: the days it covers and the
 * classes in them, each given his Skip once he says yes.
 */
object NotGoing {
    private val WEEKDAYS = DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT) } + DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT).take(3) }

    /**
     * The days a line the model read as "I won't attend class" covers, today first: an exact field, read by rules ("until
     * Sunday", "this week", "tomorrow"); today alone when it names none.
     */
    fun days(text: String, today: LocalDate): ClosedRange<LocalDate> {
        val rest = text.lowercase(Locale.ROOT)
        val end =
            when {
                Regex("""\btomorrow\b|\bkesho\b""").containsMatchIn(rest) -> today.plusDays(1)
                Regex("""\b(?:this|the)\s+week\b|\bwiki hii\b""").containsMatchIn(rest) -> today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                else ->
                    Regex("""\b(?:until|till|til|by|through|to|before)?\s*(?:next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun)\b""").find(rest)?.let { d ->
                        val day = today.with(TemporalAdjusters.nextOrSame(WEEKDAYS.getValue(d.groupValues[1])))
                        if (Regex("""\b(?:until|till|til|before)\b""").containsMatchIn(rest) && day.dayOfWeek == DayOfWeek.MONDAY && day != today) day.minusDays(1) else day
                    } ?: today
            }
        return today..maxOf(today, end)
    }

    /** His classes in [days], as (class id, unit, date): the timetable with the changes he has, events left out. */
    fun classes(days: ClosedRange<LocalDate>, slots: List<com.jarvis.app.data.local.CachedSlot>, changes: List<com.jarvis.app.data.local.ScheduleChangeRow>): List<Triple<String, String, LocalDate>> {
        val out = mutableListOf<Triple<String, String, LocalDate>>()
        var d = days.start
        while (!d.isAfter(days.endInclusive)) {
            ClassChanges.apply(slots, d, changes)
                .filter { it.weekday == d.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                .forEach { out += Triple("class:${it.courseCode}:$d", it.courseCode, d) }
            d = d.plusDays(1)
        }
        return out
    }
}
