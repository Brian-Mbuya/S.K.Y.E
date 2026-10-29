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
     * The days a "no classes" line covers: an exact field, read by rules. "until Sunday", "by Sun", "this week" run from
     * today; "tomorrow" is tomorrow alone and "on Friday" Friday alone (2026-10-28, Brian: "told skye no classes tomorrow
     * yet they aren't crossed off" — tomorrow had also taken today's classes with it); today when it names none.
     */
    fun days(text: String, today: LocalDate): ClosedRange<LocalDate> {
        val rest = text.lowercase(Locale.ROOT)
        val span = Regex("""\b(?:until|till|til|by|through|before)\b""").containsMatchIn(rest)
        Regex("""\b(?:this|the)\s+week\b|\bwiki hii\b""").find(rest)?.let { return today..today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)) }
        val day =
            when {
                Regex("""\btomorrow\b|\bkesho\b""").containsMatchIn(rest) -> today.plusDays(1)
                else ->
                    Regex("""\b(?:next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun)\b""").find(rest)?.let { d ->
                        val day = today.with(TemporalAdjusters.nextOrSame(WEEKDAYS.getValue(d.groupValues[1])))
                        if (Regex("""\b(?:until|till|til|before)\b""").containsMatchIn(rest) && day.dayOfWeek == DayOfWeek.MONDAY && day != today) day.minusDays(1) else day
                    } ?: return today..today
            }
        return if (span) today..maxOf(today, day) else day..day
    }

    /**
     * A line that plainly says his classes are off, read without the model (2026-10-28: Gemma gave no label in time and
     * "no classes tomorrow" was saved as a task). Only the unmistakable shapes; a unit named is a class change, not this.
     */
    fun plainly(text: String): Boolean {
        val t = text.trim().lowercase(Locale.ROOT)
        if (t.endsWith("?") || Regex("""\b[a-z]{3,4}\s?\d{3}\b|\b\d{3}\b""").containsMatchIn(t)) return false
        return PLAIN.containsMatchIn(t)
    }

    private val PLAIN =
        Regex(
            """^(?:i have |i've got |there(?:'s| is| are) )?no (?:more )?(?:class|classes|lectures?|lecs?)\b""" +
                """|^(?:skip|cancel|drop) (?:all )?(?:my |the )?(?:class|classes|lectures?)\b""" +
                """|^(?:i'?m |i am )?not (?:going|attending) (?:to )?(?:any )?(?:class|classes|lectures?)\b""" +
                """|^i (?:won'?t|will not) (?:go to|attend|be in|be going to) (?:any )?(?:class|classes|lectures?)\b""" +
                """|^hakuna (?:masomo|class|lec)""",
        )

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

/**
 * His "not going" written as the class being off that day: an accepted CANCELLED change from him, settled, so it is
 * crossed off on TODAY with Undo, gone from HOME's NEXT, and no "leave by" (2026-10-27). One place for a Skip from a
 * class's card and from "no classes tomorrow" in the bar (2026-10-28: the bar's Skip was a skip only, not crossed off).
 */
suspend fun crossOff(db: com.jarvis.app.data.local.JarvisDatabase, unit: String, date: String, nowMs: Long) {
    val rowId =
        db.scheduleChangeDao().put(
            com.jarvis.app.data.local.ScheduleChangeRow(
                unit = unit, kind = ScheduleChange.Kind.CANCELLED.name, date = date, time = null, venue = null,
                source = "You", excerpt = "You're not going.", confidence = 1.0, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED,
                createdAt = nowMs, decidedAt = nowMs,
            ),
        )
    ClassChangeIntake.settle(db, rowId, nowMs)
    EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$rowId", mapOf("unit" to unit, "kind" to "CANCELLED", "date" to date, "via" to "him", "why" to "skipping"), outcome = "accepted", at = nowMs)
}
