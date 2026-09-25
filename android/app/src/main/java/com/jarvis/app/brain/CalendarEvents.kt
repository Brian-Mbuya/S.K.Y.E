package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One event from the phone's calendars — his Google Calendar, synced to the
 * phone by his Google account — as Jarvis keeps it (2026-09-25). Read on the
 * phone, used on the phone: never in the Dell's snapshot, never at the model
 * boundary. [busy] is the event's own "show me as busy"; an all-day event has
 * [allDay] and runs from [start] (the day's start) to [end] (the next day's).
 */
data class CalendarEvent(
    val id: Long,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val allDay: Boolean,
    val location: String?,
    val calendar: String?,
    val busy: Boolean = true,
)

/**
 * His calendars in the one context (Brian, 2026-09-25: "link it with calendars,
 * google accounts … let it be omnipresent"). No OAuth and no Dell: Android keeps
 * a copy of every synced Google calendar, so this works with the phone alone.
 *
 * Pure: the Android side reads the rows ([com.jarvis.app.sensors.Calendars]).
 */
object CalendarEvents {
    /**
     * The event is a class he already has from the timetable — his calendar
     * holding the same unit — so it would only be said twice: its title names
     * the unit's code and it overlaps that unit's class.
     */
    fun duplicatesClass(e: CalendarEvent, slots: List<CachedSlot>): Boolean {
        if (e.allDay) return false
        val title = squash(e.title)
        return slots.any { slot ->
            val code = squash(slot.courseCode)
            if (code.isBlank() || !title.contains(code)) return@any false
            val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: e.start.zone
            val day = e.start.withZoneSameInstant(zone).toLocalDate()
            if (slot.weekday != day.dayOfWeek.value - 1) return@any false
            val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: return@any false
            val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: start.plusHours(1)
            val classStart = day.atTime(start).atZone(zone)
            val classEnd = day.atTime(end).atZone(zone)
            e.start.isBefore(classEnd) && e.end.isAfter(classStart)
        }
    }

    /** What is his to keep in mind: not a duplicate of a class, not over yet. */
    fun relevant(events: List<CalendarEvent>, slots: List<CachedSlot>, now: ZonedDateTime): List<CalendarEvent> =
        events.filter { it.end.isAfter(now) && !duplicatesClass(it, slots) }.sortedBy { it.start }

    /**
     * The stretches the planner must keep revision and chores off, per day: timed
     * events that show him as busy. An all-day event (a birthday, a holiday) takes
     * no hours.
     */
    fun busyByDay(events: List<CalendarEvent>, zone: ZoneId): Map<LocalDate, List<Pair<LocalTime, LocalTime>>> =
        events.filter { it.busy && !it.allDay }
            .flatMap { e ->
                val s = e.start.withZoneSameInstant(zone)
                val t = e.end.withZoneSameInstant(zone)
                if (s.toLocalDate() == t.toLocalDate()) listOf(s.toLocalDate() to (s.toLocalTime() to t.toLocalTime()))
                // Over midnight: the rest of the first day, and the next day up to its end.
                else listOf(s.toLocalDate() to (s.toLocalTime() to LocalTime.of(23, 59)), t.toLocalDate() to (LocalTime.MIDNIGHT to t.toLocalTime()))
            }
            .groupBy({ it.first }, { it.second })

    private fun squash(s: String): String = s.uppercase().filter { it.isLetterOrDigit() }
}
