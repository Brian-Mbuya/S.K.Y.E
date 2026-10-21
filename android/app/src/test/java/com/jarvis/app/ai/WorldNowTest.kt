package com.jarvis.app.ai

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The world around his day (2026-10-20): what a model reads first, and what a task is told when it is made. */
class WorldNowTest {
    private val mon = LocalDate.of(2026, 10, 19)

    @Test
    fun `a model reading his messages knows the day, the holiday and the season`() {
        val line = WorldNow.context(mon)
        assertTrue(line, line.startsWith("Today is Monday 19 October 2026."))
        assertTrue(line, line.contains("Tomorrow is Mashujaa Day, a public holiday."))
        assertTrue(WorldNow.context(mon.plusDays(1)).contains("(Mashujaa Day, a public holiday)"))
    }

    @Test
    fun `a task on a holiday or an office on a weekend is told so, others are left alone`() {
        assertEquals("Tomorrow is Mashujaa Day, a public holiday: offices and campus may be closed.", WorldNow.taskNote("Submit the form tomorrow", mon))
        assertEquals("Saturday is a weekend: offices are usually closed.", WorldNow.taskNote("Go to the finance office on Saturday", mon))
        assertNull(WorldNow.taskNote("Call Faith on Saturday", mon))
        assertNull(WorldNow.taskNote("Buy bread", mon))
    }

    @Test
    fun `the brief carries two headlines at most`() {
        val news = listOf(WorldNow.News("Lecturers announce a strike from Monday", "strike"), WorldNow.News("Fuel prices rise.", "transport"), WorldNow.News("Third", "weather"))
        assertEquals("In the news: Lecturers announce a strike from Monday. Fuel prices rise.", WorldNow.briefLine(news))
        assertNull(WorldNow.briefLine(emptyList()))
    }
}
