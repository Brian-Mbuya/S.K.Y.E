package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A class on a public holiday is a gap only he can fill (2026-10-19: Tuesday 20 Oct was Mashujaa Day on his own
 * "Holidays in Kenya" calendar, and Skye still planned a 05:45 wake for COSC 472 at 07:00). The holiday is a fact from
 * his calendar; whether the class is on is not, so it is asked, never assumed: "It's on" keeps the day as planned, "No
 * class" is his own word that it is off (the wake and the trip go with it). Today and tomorrow only, once each.
 */
object Holidays {
    data class Ask(val unit: String, val date: LocalDate, val holiday: String, val start: String) {
        val id get() = "holiday:$unit:$date"
    }

    private const val PREFS = "holiday_answers"

    fun isHoliday(e: CalendarEvent): Boolean = e.allDay && (e.calendar?.contains("holiday", ignoreCase = true) == true)

    /** The holiday on [day]: his holidays calendar first (it carries one-off gazetted days), else Kenya's table. */
    fun on(day: LocalDate, calendar: List<CalendarEvent>): String? =
        KenyaHolidays.on(day)?.let { it.name + if (it.expected) " (expected)" else "" }
            ?: calendar.firstOrNull { isHoliday(it) && it.start.toLocalDate() == day && declared(it.title) }?.title

    /**
     * A day off the government declared, as Google's holiday calendar names one ("Public holiday", "Bank holiday",
     * "(declared)"). Not every all-day event there is one: the calendar carries observances too (2026-10-27, the feature
     * check), and an observance is not a day the classes are off.
     */
    private fun declared(title: String): Boolean = Regex("""(?i)\b(public|bank)\s+holiday\b|\bdeclared\b|\bgazett""").containsMatchIn(title)

    /**
     * The day before a holiday, said once in the evening (2026-10-19, Brian: "tomorrow is a holiday which i never knew
     * about"): "Tomorrow is Mashujaa Day, a public holiday".
     */
    fun eve(now: java.time.ZonedDateTime, calendar: List<CalendarEvent>): BodySense.Notice? {
        if (now.hour !in 17..22) return null
        val tomorrow = now.toLocalDate().plusDays(1)
        val name = on(tomorrow, calendar) ?: return null
        return BodySense.Notice("holiday-eve:$tomorrow", "Tomorrow is $name", "A public holiday in Kenya. Classes are often off — Skye will ask about any you have.", "Kenya's public holidays and your holidays calendar")
    }

    /** His classes today and tomorrow that fall on a public holiday, not yet answered or already off. */
    fun asks(today: LocalDate, calendar: List<CalendarEvent>, slots: List<CachedSlot>, changes: List<ScheduleChangeRow>, answered: (String) -> Boolean): List<Ask> =
        listOf(today, today.plusDays(1)).flatMap { day ->
            val holiday = on(day, calendar) ?: return@flatMap emptyList()
            ClassChanges.apply(slots, day, changes)
                .filter { it.weekday == day.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                .map { Ask(it.courseCode, day, holiday, it.startTime.take(5)) }
                .filter { !answered(it.id) }
        }

    fun title(a: Ask, today: LocalDate): String {
        val day = if (a.date == today) "Today" else a.date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        return "$day is ${a.holiday}: is ${a.unit} at ${a.start} still on?"
    }

    fun answered(context: Context, id: String): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(id, false)

    fun answer(context: Context, id: String) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()

    /** His answer taken back ("472 is on tomorrow"): the class is on, and is not asked again. */
    fun forget(context: Context, id: String) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()
}
