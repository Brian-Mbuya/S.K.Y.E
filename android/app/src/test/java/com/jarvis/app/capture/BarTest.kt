package com.jarvis.app.capture

import com.jarvis.app.capture.Bar.Intent
import com.jarvis.app.notifications.RepeatBook
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bar knows what he means (2026-10-11). The first lines are his own, from the Dell's task list, where
 * each had been saved as a task: Jarvis's look-ups, greetings and where he was going.
 */
class BarTest {
    private val sunday = LocalDate.of(2026, 10, 11)

    @Test
    fun `his own lines that became tasks are understood`() {
        assertEquals(Intent.Lookup("information about chuka university".removePrefix("information about ")), Bar.read("Browse the internet for information about chuka University", sunday))
        assertEquals(Intent.Lookup("chukai university"), Bar.read("Check online for information about chukai University", sunday))
        assertEquals(Intent.Hello("hello"), Bar.read("hello", sunday))
        assertEquals(Intent.Hello("hey"), Bar.read("hey", sunday))
        assertEquals(Intent.SaysPlace("CHURCH", going = true), Bar.read("we are going to church", sunday))
        assertEquals(Intent.SaysPlace("CHURCH", going = true), Bar.read("am going to church", sunday))
    }

    @Test
    fun `where he is, in his words, his study place included`() {
        assertEquals(Intent.SaysPlace("LIBRARY", going = false), Bar.read("I'm at the library", sunday))
        assertEquals(Intent.SaysPlace("HILLSIDE", going = false), Bar.read("im at hillside now", sunday))
        assertNull(Bar.read("I'm at a loss", sunday))
    }

    @Test
    fun `repeating reminders and alarms`() {
        assertEquals(Intent.Repeat("take vitamins", emptySet(), LocalTime.of(8, 0), wake = false), Bar.read("remind me to take vitamins every day at 8am", sunday))
        val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        assertEquals(Intent.Repeat("Wake up", weekdays, LocalTime.of(6, 30), wake = true), Bar.read("wake me at 6:30 every weekday", sunday))
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), (Bar.read("every monday and thursday at 7pm remind me to call home", sunday) as Intent.Repeat).days)
        // An activity that repeats, with no reminder word, stays a habit for the planner.
        assertNull(Bar.read("read for 20 min every night at 21:00", sunday))
    }

    @Test
    fun `his alarm clock`() {
        assertEquals(Intent.AlarmMove(LocalTime.of(6, 30), null), Bar.read("move my alarm to 6:30", sunday))
        assertEquals(Intent.AlarmOff(sunday.plusDays(1), null), Bar.read("no alarm tomorrow", sunday))
        assertEquals(Intent.AlarmOff(null, LocalTime.of(6, 0)), Bar.read("cancel my 6am alarm", sunday))
        assertEquals(Intent.Alarms, Bar.read("what alarms do I have?", sunday))
        // "wake me at 7" alone is still the parser's alarm, now called "Wake up".
        assertNull(Bar.read("wake me at 7", sunday))
        assertEquals("Wake up", CaptureParser.parse("wake me at 7", sunday)?.title)
    }

    @Test
    fun `ordinary lines are left to the rest`() {
        assertNull(Bar.read("remind me to call mum at 6pm", sunday))
        assertNull(Bar.read("find my watch", sunday))
        assertNull(Bar.read("get cosc 428 papers", sunday))
        assertNull(Bar.read("open whatsapp", sunday))
    }

    @Test
    fun `a repeat rings next on its own days, and a skipped day is skipped`() {
        val zone = ZoneId.of("Africa/Nairobi")
        val r = RepeatBook.Repeat("id", "Wake up", listOf(1, 2, 3, 4, 5), "06:30")
        val sunNight = ZonedDateTime.of(2026, 10, 11, 22, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 10, 12, 6, 30, 0, 0, zone), RepeatBook.next(r, sunNight))
        assertEquals(ZonedDateTime.of(2026, 10, 13, 6, 30, 0, 0, zone), RepeatBook.next(r.copy(skip = listOf("2026-10-12")), sunNight))
        assertTrue(RepeatBook.said(r).startsWith("Every weekday at 06:30"))
    }
}
