package com.jarvis.app.ai

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13, Brian: "scan news each morning, and informs me on ongoing relevant stuff about the world that i need to
 * know, relevant news, from the data you get in the whatsapp messages". Lines here are shortened stand-ins for what
 * his chats say, never his messages.
 */
class NewsBriefTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 14, 7, 30, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private fun hoursAgo(h: Long) = nowMs - h * 60 * 60_000L

    private val chats =
        listOf(
            "GDG meetup on Google Gemini this Friday",
            "Anyone applying for the Safaricom internship?",
            "internship deadline is 20th",
            "Google I/O extended recap slides",
            "is the strike still on? no lecturer came",
            "mgomo bado iko?",
            "send notes pls",
            "fuel ime panda",
        )

    @Test
    fun `his topics come from what his chats talk about, the most raised first, twice or more`() {
        val got = NewsBrief.interests(chats).map { it.first.name to it.second }
        assertEquals(listOf("the lecturers' strike" to 2, "internships and jobs" to 2, "Google and AI" to 2), got)
        // Said once is not a topic.
        assertTrue(got.none { it.first == "fuel and fares" })
    }

    @Test
    fun `the brief - a headline for each of his topics, then Kenya's that touch his day`() {
        val topics = NewsBrief.interests(chats)
        val strike = topics.first { it.first.name == "the lecturers' strike" }
        val byTopic =
            listOf(
                Triple(strike.first, strike.second, listOf(
                    NewsBook.Item("Teachers' recognition programme launched", "Nation", hoursAgo(3)),
                    NewsBook.Item("UASU says lecturers' strike continues as talks stall", "The Star", hoursAgo(5)),
                    NewsBook.Item("Lecturers' strike: old story", "KBC", hoursAgo(80)),
                )),
            )
        val top =
            listOf(
                NewsBook.Item("Celebrity wedding photos", "Tuko", hoursAgo(1)),
                NewsBook.Item("EPRA raises fuel prices from Tuesday", "Business Daily", hoursAgo(9)),
                NewsBook.Item("UASU says lecturers' strike continues as talks stall", "The Star", hoursAgo(5)),
            )
        val b = NewsBrief.compose(top, byTopic, nowMs, now.toLocalDate())
        assertEquals("UASU says lecturers' strike continues as talks stall", b.lines[0].title)
        assertEquals("the lecturers' strike", b.lines[0].topic)
        // Kenya's: what touches his day before gossip; the strike not said twice.
        assertEquals(listOf("EPRA raises fuel prices from Tuesday", "Celebrity wedding photos"), b.lines.drop(1).map { it.title })
        val n = NewsBrief.notice(b, now, awake = true, inClass = false)!!
        assertEquals("news:2026-10-14", n.key)
        assertTrue(n.why, n.why.contains("the lecturers' strike (2 of your messages)"))
        assertTrue(n.body, n.body.startsWith("• UASU says lecturers' strike continues as talks stall (The Star, Wed) — the lecturers' strike, in your chats"))
        // Not in class, not asleep, not tomorrow.
        assertNull(NewsBrief.notice(b, now, awake = true, inClass = true))
        assertNull(NewsBrief.notice(b, now, awake = false, inClass = false))
        assertNull(NewsBrief.notice(b, now.plusDays(1), awake = true, inClass = false))
        assertTrue(NewsBrief.said(b, zone).startsWith("This morning's news for you:\n• UASU"))
    }

    @Test
    fun `nothing fresh - no lines`() {
        val b = NewsBrief.compose(listOf(NewsBook.Item("Old", "X", hoursAgo(72))), emptyList(), nowMs, LocalDate.of(2026, 10, 14))
        assertTrue(b.lines.isEmpty())
        assertNull(NewsBrief.notice(b, now, awake = true, inClass = false))
    }
}
