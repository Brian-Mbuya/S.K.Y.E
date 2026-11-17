package com.jarvis.app.brain

import com.jarvis.app.ai.ChatPlans
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-11-16: a roomless 22:00 group meeting had him leaving for campus at 21:47; a unit chat read as a person. */
class RemoteMeetingTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    private fun at(h: Int) = ZonedDateTime.of(2026, 11, 16, h, 0, 0, 0, nairobi)

    @Test
    fun aRoomlessChatMeetingAtNightIsHeldOnAScreen() {
        assertTrue(ScheduleEngine.remote("COSC 482 group meeting", null, at(22), optional = true))
        assertTrue(ScheduleEngine.remote("COSC 482 group meeting", "", at(5), optional = true))
    }

    @Test
    fun itsOwnWordsSaySo() {
        assertTrue(ScheduleEngine.remote("Virtual Debate at 8pm", null, at(20), optional = true))
        assertTrue(ScheduleEngine.remote("Zoom with the team", null, at(10), optional = false))
    }

    @Test
    fun aDaytimeMeetingOrARoomKeepsTheTrip() {
        assertFalse(ScheduleEngine.remote("COSC 482 group meeting", null, at(14), optional = true))
        assertFalse(ScheduleEngine.remote("COSC 482 group meeting", "SRP B01A", at(22), optional = true))
        assertFalse(ScheduleEngine.remote("COSC 434", null, at(22), optional = false))
    }

    @Test
    fun aUnitChatIsNeverAPerson() {
        assertTrue(ChatPlans.UNIT_CHAT.containsMatchIn("COSC 434 GRO"))
        assertFalse(ChatPlans.UNIT_CHAT.containsMatchIn("Peggy"))
        assertFalse(ChatPlans.UNIT_CHAT.containsMatchIn("Cynthia WhatsApp"))
    }
}
