package com.jarvis.app.launcher

import com.jarvis.app.capture.CaptureParser
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drawer's search is also where he tells Jarvis things (v8): the row says what Enter will do. */
class TellLineTest {
    private val tuesday = LocalDate.of(2026, 10, 6)

    private fun tell(line: String, matched: Boolean, units: Set<String> = emptySet()) = TellLine.of(line, CaptureParser.parse(line, tuesday, units), matched)

    @Test
    fun `looking for an app stays a search`() {
        assertNull("a few letters of WhatsApp", tell("wh", matched = true))
        assertNull("an app's name", tell("camera", matched = true))
        assertNull(tell("   ", matched = false))
    }

    @Test
    fun `nothing called that, and the line is for Jarvis`() {
        assertEquals(TellLine("TASK", "“buy bread”"), tell("buy bread", matched = false))
    }

    @Test
    fun `a time, a day or a reminder is for Jarvis even when an app matches`() {
        val reminder = tell("remind me to call mum at 5pm", matched = false)
        assertNotNull(reminder)
        assertEquals("REMINDER", reminder!!.kind)
        assertTrue(reminder.detail, reminder.detail.contains("17:00") && reminder.detail.contains("call mum"))
        val cat = tell("COSC 472 CAT thursday", matched = true, units = setOf("COSC 472"))
        assertEquals("DEADLINE", cat!!.kind)
        assertTrue(cat.detail, cat.detail.startsWith("COSC 472"))
    }

    @Test
    fun `commands are said as what they do`() {
        assertEquals(TellLine("TIMER", "20 min"), tell("timer 20", matched = false))
        assertEquals(TellLine("OPEN", "whatsapp"), tell("open whatsapp", matched = false))
        assertEquals(TellLine("ASK", "what's next"), tell("what's next", matched = false))
        assertEquals(TellLine("DIRECTIONS", "home"), tell("take me home", matched = false))
        // "status" is said out loud (2026-09-25); the closed list round-trips it like any other.
        assertEquals(TellLine("STATUS", "where the day stands"), tell("status report", matched = false))
        assertEquals(com.jarvis.app.capture.Command.Status, com.jarvis.app.capture.Commands.fromJson(com.jarvis.app.capture.Commands.toJson(com.jarvis.app.capture.Command.Status)))
    }
}
