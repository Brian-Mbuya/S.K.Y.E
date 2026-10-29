package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ChatGPT review (2026-10-29): an empty table and an unreadable one must not look the same. */
class ReadTest {
    @Test
    fun `found empty, unavailable and stale are three different answers`() {
        val empty = Read.of { emptyList<String>() }
        val broken = Read.of<List<String>> { error("database is locked") }
        val old = Read.of { listOf("COSC 464") }.staleAfter(ageMs = 3 * 86_400_000L, limitMs = 86_400_000L)
        assertTrue(empty is Read.Found)
        assertTrue(broken is Read.Unavailable)
        assertTrue(old is Read.Stale)
        assertEquals(emptyList<String>(), broken.rows())
        assertEquals(listOf("COSC 464"), old.rows())
        assertTrue(Read.of { listOf(1) }.staleAfter(null, 1) is Read.Found)
    }
}
