package com.jarvis.app.ai

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-12, Brian: "can it also know current affairs … like the ongoing lecturers strike". The feed's shape is
 * Google News' RSS; the headlines here are written for the test, not copied.
 */
class NewsBookTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 12, 16, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun item(title: String, source: String, date: String) =
        "<item><title>$title - $source</title><link>x</link><pubDate>$date</pubDate><source url=\"https://x\">$source</source></item>"

    private val feed =
        "<?xml version=\"1.0\"?><rss><channel><title>t</title>" +
            item("Lecturers&#39; strike enters fourth week as talks stall", "Daily Paper", "Sun, 11 Oct 2026 06:00:00 GMT") +
            item("Universities ask students to stay home &amp; wait", "Evening Post", "Fri, 09 Oct 2026 09:00:00 GMT") +
            item("Shilling steady against the dollar", "Business Daily", "Mon, 12 Oct 2026 05:00:00 GMT") +
            "</channel></rss>"

    @Test
    fun `headlines are read with their papers, newest first`() {
        val items = NewsBook.parse(feed)
        assertEquals(3, items.size)
        assertEquals("Shilling steady against the dollar", items.first().title)
        assertEquals("Business Daily", items.first().source)
        assertEquals("Lecturers' strike enters fourth week as talks stall", items[1].title)
        assertEquals("Universities ask students to stay home & wait", items[2].title)
    }

    @Test
    fun `a lecturers' strike in the news is said for what it means to him`() {
        val items = NewsBook.parse(feed)
        assertNotNull(NewsBook.strikeOn(items, now))
        val answer = NewsBook.answer(items, now, "lecturers strike Kenya", now, zone)
        assertTrue(answer, answer.contains("• Lecturers' strike enters fourth week as talks stall (Daily Paper, Sun)"))
        assertTrue(answer, answer.contains("a class may not run"))
        // What is about the strike leads; the shilling is not on a strike answer.
        assertTrue(answer, answer.startsWith("• Lecturers' strike"))
        assertTrue(answer, !answer.contains("Shilling"))
        // Called off: no longer said as on.
        val off = NewsBook.parse(item("Lecturers call off strike after deal", "Daily Paper", "Mon, 12 Oct 2026 08:00:00 GMT") + feed)
        assertNull(NewsBook.strikeOn(off, now))
    }

    @Test
    fun `what a question asks the news about`() {
        assertEquals("lecturers strike Kenya", NewsBook.topic("is the lecturers strike still on?"))
        assertEquals("lecturers strike Kenya", NewsBook.topic("mgomo umeisha?"))
        assertNull(NewsBook.topic("what's the news today"))
        assertEquals("safaricom", NewsBook.topic("any news about safaricom"))
        assertTrue(NewsBook.ASKS.containsMatchIn("what's happening in Kenya"))
        // His groups are his messages, not the papers.
        assertTrue(PhoneMind.PERSONAL_DAY.containsMatchIn("what's happening in my groups"))
    }
}
