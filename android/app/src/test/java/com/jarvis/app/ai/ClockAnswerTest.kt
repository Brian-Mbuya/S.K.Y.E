package com.jarvis.app.ai

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2026-10-09: "what time is it" reached the web lookup. [Direct.answer] asks [Clock] first and returns
 * its answer, so every phrasing below is answered before any branch that could call BrainTools.web.
 */
class ClockAnswerTest {
    private val now = ZonedDateTime.of(2026, 10, 9, 9, 43, 0, 0, ZoneId.of("Africa/Nairobi"))

    @Test
    fun `the time, the date and the day come from the phone's clock`() {
        val asks =
            listOf(
                "what time is it", "What time is it?", "time?", "what's the time", "Jarvis, what time is it now",
                "saa ngapi", "ni saa ngapi", "what's the date", "what's today's date", "What’s today’s date?",
                "leo ni tarehe ngapi", "what day is it", "what day is it today", "leo ni siku gani",
            )
        for (q in asks) assertEquals(q, "09:43 · Friday 9 Oct", Clock.answer(q, now))
    }

    @Test
    fun `questions about his own day still go to their own answers`() {
        val mine =
            listOf(
                "what time is my next class", "when do I leave", "what time is the CAT", "what's on today",
                "what time do I leave for 451", "what date is the 434 CAT", "what's the time of the meeting",
            )
        for (q in mine) assertNull(q, Clock.answer(q, now))
    }
}
