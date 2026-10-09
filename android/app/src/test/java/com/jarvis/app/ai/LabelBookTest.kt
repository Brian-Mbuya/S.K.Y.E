package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dual brain M4 (2026-10-09): his answer to a model's card is that reading's label. */
class LabelBookTest {
    private val now = 1_791_500_000_000L
    private val week = 7L * 24 * 60 * 60_000L

    private fun pending(id: Long, msg: String, at: Long = now) = LabelBook.Pending(id, msg, "434 lec saa nane", "EB1/CS/23", true, "move", "dell", at)

    @Test
    fun `an answer turns the pending reading into a label, once`() {
        val (left, labels) = LabelBook.settle(listOf(pending(1, "m1"), pending(2, "m2")), emptyList(), 1, accepted = true, nowMs = now)
        assertEquals(listOf(2L), left.map { it.changeId })
        assertEquals(1, labels.size)
        assertTrue(labels.single().accepted)
        assertEquals("move", labels.single().kind)
        // Answered again (the card's twin): the newer answer replaces the older.
        val (_, again) = LabelBook.settle(listOf(pending(3, "m1")), labels, 3, accepted = false, nowMs = now)
        assertEquals(listOf(false), again.map { it.accepted })
    }

    @Test
    fun `a card nobody answered for a week is no label`() {
        val (left, labels) = LabelBook.settle(listOf(pending(1, "m1", at = now - week - 1)), emptyList(), 9, accepted = true, nowMs = now)
        assertTrue(left.isEmpty())
        assertTrue(labels.isEmpty())
    }
}
