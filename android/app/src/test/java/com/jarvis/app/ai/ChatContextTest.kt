package com.jarvis.app.ai

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pack the phone's model reads around a line (2026-11-03): the chat's kind, its newest lines, inside the budget. */
class ChatContextTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val at = ZonedDateTime.of(2026, 10, 30, 16, 20, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `only names go for lookup - his blocks, groups he hears from often, never the class group or a number`() {
        val groups = List(5) { "Rotaract" } + List(4) { "GDG Chuka" } + listOf("Gamenights") + List(3) { "EB1/CS/23" } + List(3) { "+254 743 125012" }
        assertEquals(listOf("Rotaract", "GDG Chuka"), TermBook.terms(listOf("Rotaract", "Church"), groups))
        // His phone's first run (2026-11-03): these came back as a sitcom and a murder case.
        val people = List(4) { "Friends" } + List(4) { "Daniel's family" } + List(4) { "Hollime Residents" } + List(3) { "AIESEC Chuka" }
        assertEquals(listOf("AIESEC Chuka"), TermBook.terms(emptyList(), people))
    }

    @Test
    fun `the chat is named by its kind`() {
        assertEquals("his class group, where classes are announced", ChatContext.kindOf("EB1/CS/23", true))
        assertEquals("a club or fellowship group", ChatContext.kindOf("Chuka Love Fellowship🎀😻", true))
        assertEquals("a one-to-one chat with Wilis", ChatContext.kindOf("Wilis", false))
        assertEquals("a unit's study group", ChatContext.kindOf("COSC 434 GROUP WORK", true))
    }

    @Test
    fun `the newest lines are kept and the oldest dropped to fit the budget`() {
        val lines = (0 until 20).map { ChatContext.Line(at + it * 60_000L, "Mercy", "line $it " + "x".repeat(100)) }
        val text = ChatContext.render(ChatContext.Pack("Chuka Love Fellowship", "a club or fellowship group", lines, units = listOf("COSC 428")), zone)
        assertTrue(text.length <= ChatContext.BUDGET)
        assertTrue(text, text.contains("line 19"))
        assertFalse(text, text.contains("line 0 "))
        assertTrue(text, text.startsWith("Chat: Chuka Love Fellowship (a club or fellowship group)."))
        assertTrue(text, text.contains("16:39 Mercy: line 19"))
    }
}
