package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** v3 T1: one way to say a deadline, the same on Home, Tasks, the lock screen and the widget. */
class DueLabelTest {
    private val mon = LocalDateTime.of(2026, 11, 23, 22, 0)

    @Test fun today() = assertEquals("due today", DueLabel.of(LocalDateTime.of(2026, 11, 23, 23, 59), mon))

    @Test fun tomorrowWithTime() = assertEquals("due tomorrow 08:00", DueLabel.of(LocalDateTime.of(2026, 11, 24, 8, 0), mon))

    @Test fun weekday() = assertEquals("due Thu · in 3 days", DueLabel.of(LocalDateTime.of(2026, 11, 26, 23, 59), mon))

    @Test fun farAway() = assertEquals("due Mon 7 Dec · in 14 days", DueLabel.of(LocalDateTime.of(2026, 12, 7, 23, 59), mon))

    @Test fun past() = assertEquals("was due Sun", DueLabel.of(LocalDateTime.of(2026, 11, 22, 23, 59), mon))

    /** After 23:00 the calendar day still decides: at 23:30 on Mon, a Tue deadline is "tomorrow". */
    @Test fun after23() = assertEquals("due tomorrow", DueLabel.of(LocalDateTime.of(2026, 11, 24, 23, 59), LocalDateTime.of(2026, 11, 23, 23, 30)))

    /** The 23 Nov bug: Home read "due tomorrow · Wednesday" off a reminder, Tasks "Thu · in 3 days". Now both say Thu. */
    @Test fun reminderAndCourseworkSayTheSameDay() {
        val home = DueLabel.absolutise("COSC 428 — assignment is due tomorrow", LocalDate.of(2026, 11, 25), mon)
        val tasks = DueLabel.of(LocalDateTime.of(2026, 11, 26, 23, 59), mon)
        assertEquals("COSC 428 — assignment · due Thu · in 3 days", home)
        assertEquals(tasks, home.substringAfter(" · "))
    }

    @Test fun dueTodayReminder() = assertEquals("COSC 428 — assignment · due Thu · in 3 days", DueLabel.absolutise("COSC 428 — assignment is due today", LocalDate.of(2026, 11, 26), mon))

    @Test fun titleWithoutRelativeDayIsUntouched() = assertEquals("Buy airtime", DueLabel.absolutise("Buy airtime", LocalDate.of(2026, 11, 24), mon))
}
