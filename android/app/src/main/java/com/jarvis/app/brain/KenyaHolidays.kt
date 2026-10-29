package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay

/**
 * Kenya's public holidays, known on the phone without his calendar or the internet (2026-10-19, Brian: "add holidays,
 * like tomorrow is a holiday which i never knew about and which Skye is unaware"). The fixed days of the Public
 * Holidays Act and the constitution, Good Friday and Easter Monday from the date of Easter, Idd-ul-Fitr on the dates the
 * government gazetted or is expected to (marked "expected" until it is), and the rule that a holiday on a Sunday moves
 * to the Monday. A one-off day the government declares comes from his holidays calendar ([Holidays]), which Google keeps
 * up to date; this table is the floor under it.
 */
object KenyaHolidays {
    data class Holiday(val date: LocalDate, val name: String, val expected: Boolean = false)

    private val FIXED =
        listOf(
            MonthDay.of(1, 1) to "New Year's Day",
            MonthDay.of(5, 1) to "Labour Day",
            MonthDay.of(6, 1) to "Madaraka Day",
            MonthDay.of(10, 10) to "Mazingira Day",
            MonthDay.of(10, 20) to "Mashujaa Day",
            MonthDay.of(12, 12) to "Jamhuri Day",
            MonthDay.of(12, 25) to "Christmas Day",
            MonthDay.of(12, 26) to "Boxing Day",
        )

    /** Idd-ul-Fitr by year: the date follows the moon, so it is "expected" until gazetted. */
    private val IDD = mapOf(2026 to LocalDate.of(2026, 3, 20), 2027 to LocalDate.of(2027, 3, 10), 2028 to LocalDate.of(2028, 2, 27))

    /** Western Easter Sunday (the anonymous Gregorian computus). */
    fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }

    fun of(year: Int): List<Holiday> {
        val out = mutableListOf<Holiday>()
        for ((md, name) in FIXED) {
            val d = md.atYear(year)
            out += Holiday(d, name)
            // On a Sunday, the Monday after is the day off.
            if (d.dayOfWeek == DayOfWeek.SUNDAY) out += Holiday(d.plusDays(1), "$name (observed)")
        }
        val e = easter(year)
        out += Holiday(e.minusDays(2), "Good Friday")
        out += Holiday(e.plusDays(1), "Easter Monday")
        IDD[year]?.let { out += Holiday(it, "Idd-ul-Fitr", expected = true) }
        return out.sortedBy { it.date }
    }

    fun on(date: LocalDate): Holiday? = of(date.year).firstOrNull { it.date == date }
}
