package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ChatGPT review (2026-10-29): an empty table and an unreadable one must not look the same. */
class DataReadTest {
    @Test
    fun `found empty, unavailable and stale are three different answers`() {
        val empty = DataRead.of { emptyList<String>() }
        val broken = DataRead.of<List<String>> { error("database is locked") }
        val old = DataRead.of { listOf("COSC 464") }.staleAfter(ageMs = 3 * 86_400_000L, limitMs = 86_400_000L)
        assertTrue(empty is DataRead.Found)
        assertTrue(broken is DataRead.Unavailable)
        assertTrue(old is DataRead.Stale)
        assertEquals(emptyList<String>(), broken.rows())
        assertEquals(listOf("COSC 464"), old.rows())
        assertTrue(DataRead.of { listOf(1) }.staleAfter(null, 1) is DataRead.Found)
    }
}
