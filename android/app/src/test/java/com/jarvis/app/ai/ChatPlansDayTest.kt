package com.jarvis.app.ai

import com.jarvis.app.data.local.HeardMessage
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-03, his Thursday: "Meeting 08:30", "Meeting 08:40", "See Isaac Kahura by 08:30", "Leads Hangout 20:15" and
 * "See GDG Core Team 26/27 20:15", all from Wednesday evening's chats, all on the wrong day. Shortened lines, same shape.
 */
class ChatPlansDayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wed = ZonedDateTime.of(2026, 12, 2, 0, 0, 0, 0, zone)

    private fun line(hhmm: String, who: String, text: String, convo: String = "Isaac Kahura"): HeardMessage {
        val (h, m) = hhmm.split(":").map { it.toInt() }
        val at = wed.withHour(h).withMinute(m).toInstant().toEpochMilli()
        return HeardMessage(id = "$hhmm$who", convo = convo.lowercase(), convoTitle = convo, sender = who, text = text, at = at, group = false, kind = "FYI", summary = "")
    }

    private val isaac = listOf(line("19:54", "Isaac Kahura", "w'll start at 8:30,,,,,ambia watu"), line("20:06", "Isaac Kahura", "tunaanza 8:40,,,,waambie"))

    @Test
    fun `a bare 8-30 sent in the evening is that evening, and once gone it is no plan`() {
        val read = ChatPlans.Read(true, "08:30", "", "Meeting", "", 0.8)
        // Read at 23:00 (the catch-up), Wednesday 20:30 is gone: nothing. It used to be Thursday 08:30.
        assertNull(ChatPlans.vouch(read, "Isaac Kahura", isaac.take(1), wed.withHour(23)))
        // Read at 20:00, while it is ahead: Wednesday 20:30.
        assertEquals(wed.withHour(20).withMinute(30), ChatPlans.vouch(read, "Isaac Kahura", isaac.take(1), wed.withHour(20))!!.at)
    }

    @Test
    fun `the day is the day of the line that says the time`() {
        val gdg = listOf(
            line("19:10", "Isaac Kahura", "join the masterclass before builders jam at 8:15 p.m.", "GDG Core Team 26/27"),
            line("23:19", "Fran", "I propose a Leads Hangout on this Note", "GDG Core Team 26/27"),
        )
        assertNull(ChatPlans.vouch(ChatPlans.Read(true, "20:15", "", "Leads Hangout", "", 0.8), "GDG Core Team 26/27", gdg, wed.withHour(23).withMinute(46)))
    }

    @Test
    fun `a morning plan said at night is still tomorrow morning`() {
        val kim = listOf(line("21:30", "Kim", "Tukutane library at 9", "Kim"))
        assertEquals(wed.plusDays(1).withHour(9), ChatPlans.vouch(ChatPlans.Read(true, "09:00", "", "Library", "", 0.8), "Kim", kim, wed.withHour(22))!!.at)
    }

    @Test
    fun `other people speaking makes it a group`() {
        val gdg = listOf(line("23:19", "Fran", "I propose a Leads Hangout", "GDG Core Team 26/27"))
        assertTrue(ChatPlans.manyVoices("GDG Core Team 26/27", gdg))
        assertFalse(ChatPlans.manyVoices("Isaac Kahura", isaac))
        assertFalse(ChatPlans.manyVoices("Isaac Kahura", isaac + line("20:10", "You", "sawa")))
    }

    @Test
    fun `bare reads only an unmarked clock`() {
        assertTrue(ChatPlans.bare("w'll start at 8:30", 8))
        assertTrue(ChatPlans.bare("w'll start at 8:30", 20))
        assertFalse(ChatPlans.bare("jam at 8:15 p.m.", 20))
        assertFalse(ChatPlans.bare("at 20:15", 20))
        assertFalse(ChatPlans.bare("tukutane saa mbili usiku", 20))
    }
}
