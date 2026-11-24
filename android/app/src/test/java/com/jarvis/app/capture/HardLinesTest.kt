package com.jarvis.app.capture

import com.jarvis.app.capture.Bar.Intent
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lines a person types without thinking, put to the bar on 2026-10-12 (Brian: "put him in tough situations").
 * Each was misread before: a stop became a reminder, "done with" a deadline, "heading to campus" a task,
 * "next week Wednesday" next Monday, "I have an exam" a deadline called "I have an", "skip 428" a unit
 * called SKIP 428, and "gym at 6 every morning" 18:00.
 */
class HardLinesTest {
    private val monday = LocalDate.of(2026, 10, 12)

    @Test
    fun `stopping a reminder in the words people use`() {
        assertEquals(Edits.Edit.StopHabit("vitamins"), Edits.parse("don't remind me about vitamins anymore", monday))
        assertEquals(Edits.Edit.StopHabit("drink water"), Edits.parse("stop reminding me to drink water", monday))
    }

    @Test
    fun `ticking something off`() {
        assertEquals(Edits.Edit.DoneTask("451 assignment"), Edits.parse("done with the 451 assignment", monday))
        assertEquals(Edits.Edit.DoneTask("laundry"), Edits.parse("mark laundry as done", monday))
        assertEquals(Edits.Edit.DoneTask("laundry"), Edits.parse("I'm done with laundry", monday))
        assertEquals(Edits.Edit.DoneTask("434 cat"), Edits.parse("I've submitted the 434 CAT", monday))
        assertEquals(Edits.Edit.DoneTask("laundry"), Edits.parse("laundry is done", monday))
        // "done" alone is the command for what is on show; "done with it" names nothing.
        assertNull(Edits.parse("done with it", monday))
    }

    @Test
    fun `skipping a class by its number`() {
        assertEquals(Edits.Edit.SkipClass("428", monday), Edits.parse("skip 428 today", monday))
        assertEquals(Edits.Edit.SkipClass("482", monday.plusDays(1)), Edits.parse("I won't attend 482 tomorrow", monday))
        assertEquals(Edits.Edit.SkipClass("COSC 434", monday.plusDays(2)), Edits.parse("I'm skipping COSC 434 class on wednesday".replace(" on ", " "), monday))
        // Not a class: the plan's "not today" still reads it.
        assertTrue(Edits.parse("skip gym today", monday) is Edits.Edit.NotToday)
    }

    @Test
    fun `where he is, said short`() {
        assertEquals(Intent.SaysPlace("CAMPUS", going = true), Bar.read("heading to campus", monday))
        assertEquals(Intent.SaysPlace("HOME", going = true), Bar.read("going home", monday))
        assertEquals(Intent.SaysPlace("LECTURE_HALL", going = true), Bar.read("off to class", monday))
        assertEquals(Intent.SaysPlace("HOME", going = false), Bar.read("I'm home", monday))
        assertEquals(Intent.SaysPlace("HOME", going = false), Bar.read("back home", monday))
        assertEquals(Intent.SaysPlace("LIBRARY", going = false), Bar.read("niko library", monday))
        assertNull(Bar.read("walking the dog", monday))
    }

    @Test
    fun `dates and titles from hard lines`() {
        val cat = CaptureParser.parse("COSC 434 CAT next week Wednesday", monday)!!
        assertEquals(LocalDate.of(2026, 10, 21), cat.date)
        assertEquals("COSC 434", cat.unitCode)
        assertEquals(LocalDate.of(2026, 10, 26), CaptureParser.parse("group assignment 435 due in two weeks", monday)!!.date)
        assertEquals(LocalDate.of(2026, 10, 19), CaptureParser.parse("remind me in a week to renew my ID", monday)!!.date)
        val exam = CaptureParser.parse("I have an exam on 3rd December 9am", monday)!!
        assertEquals("Exam", exam.title)
        assertEquals(LocalTime.of(9, 0), exam.time)
        assertEquals("meeting", CaptureParser.parse("there's a meeting at 3", monday)!!.title)
        assertEquals("I have to buy bread", CaptureParser.parse("I have to buy bread", monday)!!.title)
        assertNull(CaptureParser.parse("skip 428 today", monday)!!.unitCode)
        assertEquals(CaptureKind.REMINDER, CaptureParser.parse("nikumbushe kununua maziwa jioni", monday)!!.kind)
        assertEquals("evening", CaptureParser.parse("nikumbushe kununua maziwa jioni", monday)!!.daypart)
    }

    @Test
    fun `from now, at noon, and questions about a time`() {
        val at = monday.atTime(15, 40)
        fun p(s: String) = CaptureParser.parse(s, monday, clock = at)!!
        assertEquals(LocalTime.of(16, 10), p("remind me in 30 minutes to check the food").time)
        assertEquals("check the food", p("remind me in 30 minutes to check the food").title)
        assertEquals(LocalTime.of(17, 40), p("remind me in 2 hours to call dad").time)
        assertEquals(LocalTime.of(16, 40), p("in an hour remind me to leave").time)
        assertEquals(LocalTime.of(16, 10), p("remind me in half an hour to stretch").time)
        // 2026-11-25, 00:18: "alarm 5 mins from now" became his 08:45 wake alarm.
        assertEquals(LocalTime.of(15, 45), p("set an alarm 5 mins from now").time)
        assertEquals(LocalTime.of(15, 45), p("alarm 5 minutes from now").time)
        // Past midnight is tomorrow.
        val late = CaptureParser.parse("remind me in 3 hours to sleep", monday, clock = monday.atTime(22, 30))!!
        assertEquals(monday.plusDays(1), late.date)
        assertEquals(LocalTime.NOON, p("remind me at noon to eat").time)
        assertEquals("buy airtime", p("remind me on Friday morning to buy airtime").title)
        assertEquals("482 proposal", p("submit 482 proposal tomorrow before 10am").title)
        assertEquals("Reminder", p("saa 8 asubuhi").title)
        assertTrue(com.jarvis.app.ai.Ask.isForBrain("am I free tomorrow at 2", p("am I free tomorrow at 2")))
        assertEquals(LocalTime.of(14, 0), p("am I free tomorrow at 2").time)
    }

    @Test
    fun `an hour said with its part of the day`() {
        assertEquals(LocalTime.of(6, 0), (Edits.parse("gym at 6 every morning", monday) as Edits.Edit.AddHabit).at)
        assertEquals(LocalTime.of(22, 0), (Edits.parse("read every night at 10", monday) as Edits.Edit.AddHabit).at)
        assertEquals(LocalTime.of(6, 0), (Bar.read("remind me to stretch every morning at 6", monday) as Intent.Repeat).at)
        assertEquals(Command.Snooze, Commands.parse("snooze my alarm"))
    }
}
