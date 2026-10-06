package com.jarvis.app.ai

import com.jarvis.app.ai.Briefing.Topic
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.HeardMessage
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The on-phone brain's deterministic edges (2026-10-07): what reaches the model, and what never needs it. */
class PhoneBrainTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 7, 9, 5, 0, 0, zone)
    private val today = LocalDate.of(2026, 10, 7)

    @Test
    fun `a reminder with a time stays with the parser, a question goes to the brain`() {
        val remind = CaptureParser.parse("remind me to call mum at 6pm", today)
        assertFalse(Ask.isForBrain("remind me to call mum at 6pm", remind))
        assertTrue(Ask.isForBrain("should I go to the gym or revise?", CaptureParser.parse("should I go to the gym or revise?", today)))
        assertTrue(Ask.isForBrain("what did Davis say", CaptureParser.parse("what did Davis say", today)))
        assertFalse(Ask.isForBrain("buy bread", CaptureParser.parse("buy bread", today)))
    }

    @Test
    fun `remember is kept as said, without a model`() {
        assertEquals("I don't gym on Fridays", Ask.remember("remember that I don't gym on Fridays."))
        assertEquals("my mum's birthday is 3 March", Ask.remember("Jarvis, remember my mum's birthday is 3 March"))
        assertNull(Ask.remember("do you remember what I said"))
    }

    @Test
    fun `money and next class are answered from the brain, not guessed`() {
        val sections =
            mapOf(
                Topic.NOW to "Now: Wed 7 Oct, 09:05.",
                Topic.MONEY to "Money: M-Pesa balance KSh 616, this week KSh 2492 of 1500 (KSh 992 over the week's budget).",
                Topic.NEXT to "Next class: COSC 428 today at 10:00 in SRP B01C; leave by 09:40 (10 min walk).",
            )
        assertEquals(sections[Topic.MONEY], Answers.direct("am I over budget this week?", sections))
        assertEquals(sections[Topic.NEXT], Answers.direct("when do I leave for class", sections))
        // Reasoning is the model's: "should" is not a read-back.
        assertNull(Answers.direct("should I spend less money?", sections))
        // Nothing known is said plainly, never invented.
        assertEquals("No open tasks.", Answers.direct("what tasks do I have", sections))
    }

    @Test
    fun `tomorrow wins over today in what's on tomorrow`() {
        val sections = mapOf(Topic.TODAY to "Plan for today", Topic.TOMORROW to "Tomorrow (Thu 8 Oct): no classes, reminders or events.")
        assertEquals(sections[Topic.TOMORROW], Answers.direct("what's on tomorrow?", sections))
    }

    @Test
    fun `a tool call written as text is still a tool call, read in his zone`() {
        val text = "<tool>\n{\"name\": \"remind\", \"arguments\": {\"title\": \"Call Mum\", \"at\": \"2026-10-07T18:00:00\"}}\n</tool>"
        val calls = PhoneMind.textCalls(text, now)
        assertEquals(1, calls.size)
        assertEquals("remind", calls[0].tool)
        assertEquals("Call Mum", calls[0].args["title"])
        assertEquals("2026-10-07T18:00+03:00", calls[0].args["at"])
    }

    @Test
    fun `the web is asked the subject, not the question`() {
        assertEquals("president of Kenya", PhoneMind.webQuery("who is the president of Kenya?"))
        assertEquals("photosynthesis", PhoneMind.webQuery("Jarvis, what is photosynthesis"))
        assertEquals("davis", PhoneMind.messageQuery("what did Davis say in the group?"))
    }

    @Test
    fun `only the tools the words could want are shown`() {
        assertTrue(PhoneMind.toolsFor("how was your day").isEmpty())
        assertTrue("web_lookup" in PhoneMind.toolsFor("who is the president of Kenya"))
        assertTrue("search_messages" in PhoneMind.toolsFor("what did Davis say in the group"))
        assertTrue("add_task" in PhoneMind.toolsFor("I need to buy chocolate for Tess"))
    }

    @Test
    fun `a task is ticked by its words, and none when nothing matches`() {
        val open = listOf(CachedTask("1", "COSC 434 — CAT (group project)", null, "pending", 0), CachedTask("2", "laundry", null, "pending", 0))
        assertEquals("2", BrainTools.bestMatch("did the laundry", open)?.id)
        assertEquals("1", BrainTools.bestMatch("finished the group project", open)?.id)
        assertNull(BrainTools.bestMatch("call Michelle", open))
    }

    @Test
    fun `his messages are searched by name, newest last`() {
        val at = now.toInstant().toEpochMilli()
        val msgs =
            listOf(
                HeardMessage("a", "c1", "GDG Chuka Main", "Davis", "Whatcha think of it now?", at - 3_600_000, true, "ASK", "asked"),
                HeardMessage("b", "c2", "Angie", null, "Wapi", at - 60_000, false, "ASK", "asked"),
                HeardMessage("c", "c1", "GDG Chuka Main", "Davis", "When you're done, check them", at - 1_000, true, "ASK", "asked"),
            )
        val hits = BrainTools.searchMessages(msgs, "davis", zone)
        assertEquals(2, hits.size)
        assertTrue(hits.all { "Davis in GDG Chuka Main" in it })
        assertTrue(hits.last().contains("check them"))
        assertNotNull(BrainTools.searchMessages(msgs, "angie", zone).singleOrNull())
    }
}
