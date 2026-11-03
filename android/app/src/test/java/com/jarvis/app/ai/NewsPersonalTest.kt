package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Brian, 2026-11-03: "add some interesting facts and tips in the news and i hope the news personalization works". The
 * numbers: what his High and Low change in the brief's topic order, and a fact matched to his topics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NewsPersonalTest {
    private val now = 1_793_700_000_000L

    @Test
    fun `High leads with no mentions, Low drops a topic his chats raise most`() {
        val mentions = mapOf("tech and AI" to 9, "football" to 5, "the lecturers' strike" to 2)
        val plain = Interests.rank(mentions, emptyMap(), now).filterNot { it.quiet }.map { it.name }
        assertEquals(listOf("tech and AI", "football", "the lecturers' strike"), plain)
        val levels =
            mapOf(
                "fees and HELB" to Interests.Topic("fees and HELB", level = Interests.HIGH),
                "tech and AI" to Interests.Topic("tech and AI", level = Interests.LOW),
            )
        val his = Interests.rank(mentions, levels, now).filterNot { it.quiet }.map { it.name }
        // HIGH: in first place with 0 mentions; LOW: gone from the brief (kept, never said), whatever its 9 mentions.
        assertEquals(listOf("fees and HELB", "football", "the lecturers' strike"), his)
    }

    private val feed =
        """
        {"events":[
          {"year":1957,"text":"The Soviet Union launches Sputnik 2, carrying Laika, the first animal to orbit the Earth."},
          {"year":1993,"text":"Arsenal end a 40-game unbeaten league run in the Premier League."},
          {"year":2014,"text":"One World Trade Center officially opens in New York City."}
        ]}
        """.trimIndent()

    @Test
    fun `the day's fact is the one on his topics, else the newest`() {
        val football = NewsBrief.TOPICS.filter { it.name == "football" }
        assertTrue("a football topic exists", football.isNotEmpty())
        assertEquals("On this day in 1993: Arsenal end a 40-game unbeaten league run in the Premier League.", DidYouKnow.pick(feed, football))
        assertEquals("On this day in 2014: One World Trade Center officially opens in New York City.", DidYouKnow.pick(feed, emptyList()))
    }
}
