package com.jarvis.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NEEDS YOU's limits are kept in code (the UI brief §4c, roadmap M2), whoever wrote the words. */
class NeedsYouItemTest {
    @Test
    fun `a 600-character item makes a clean card and keeps every word for the sheet`() {
        val long = "Skye noticed you spent more than usual this week. ".repeat(13).trim()
        assertTrue(long.length >= 600)
        val i = NeedsYouItem.of("money", NeedsYouItem.Kind.ALERT, "You're KSh 834 over this week's budget, which is more than the whole of last week's spending", long)
        // The card says it whole (2026-12-01, "every message can be read fully"); only a 600-character detail is cut.
        assertEquals("You're KSh 834 over this week's budget, which is more than the whole of last week's spending", i.title)
        assertTrue(i.detail.length <= NeedsYouItem.DETAIL_MAX)
        assertTrue(i.detail.endsWith("…"))
        val body = i.body!!
        assertTrue(body.contains(long))
    }

    @Test
    fun `a short item is left as it is, with no body`() {
        val i = NeedsYouItem.of("q", NeedsYouItem.Kind.QUESTION, "When do your exams start?", "Your plan ramps up three weeks before.")
        assertEquals("When do your exams start?", i.title)
        assertEquals("Your plan ramps up three weeks before.", i.detail)
        assertNull(i.body)
    }

    @Test
    fun `at most three chips and four answers, each answer ten characters at most`() {
        val i =
            NeedsYouItem.of(
                "a", NeedsYouItem.Kind.ALERT, "t",
                chips = listOf("SPENT 2,334", "BUDGET 1,500", "M-PESA 569", "ONE TOO MANY"),
                actions = listOf("Accept", "Remind me tonight", "Ignore", "Later", "Never").map { NeedAction(it.lowercase(), it) },
            )
        assertEquals(3, i.chips.size)
        assertEquals(4, i.actions.size)
        assertTrue(i.actions.all { it.label.length <= NeedsYouItem.LABEL_MAX })
        assertEquals("Remind me…", i.actions[1].label)
        // The id an answer hands back is never cut.
        assertEquals("remind me tonight", i.actions[1].id)
    }
}
