package com.jarvis.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A question's "Answer" opens its options; it is never a button that does nothing (2026-10-22). */
class NeedEntryTest {
    private val actions = listOf(NeedAction("later", "Later"), NeedAction("answer", "Answer", primary = true))

    @Test
    fun answerOnTheCardOpensTheSheet() {
        val handed = mutableListOf<String>()
        var opened = 0
        val e = NeedEntry(NeedsYouItem.of("q:life.gaming", NeedsYouItem.Kind.QUESTION, "When do you usually game?", actions = actions), onAction = { handed += it }, opens = "answer")
        e.tap(actions[1]) { opened++ }
        assertEquals(1, opened)
        assertTrue(handed.isEmpty())
        e.tap(actions[0]) { opened++ }
        assertEquals(listOf("later"), handed)
    }

    @Test
    fun theSheetDoesNotPinTheOpener() {
        val e = NeedEntry(NeedsYouItem.of("q:x", NeedsYouItem.Kind.QUESTION, "Q", actions = actions), onAction = {}, opens = "answer")
        assertEquals(listOf("later"), e.sheetActions.map { it.id })
    }
}
