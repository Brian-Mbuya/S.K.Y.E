package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterestsTest {
    private val now = 1_800_000_000_000L

    @Test
    fun `his own high leads and never goes quiet, his low is kept but quiet`() {
        val kept =
            mapOf(
                "Gaming" to Interests.Topic("Gaming", shown = 9, sinceReacted = 9, level = Interests.HIGH),
                "Politics" to Interests.Topic("Politics", reactions = listOf(now), level = Interests.LOW),
                "Jobs" to Interests.Topic("Jobs", sinceReacted = Interests.QUIET_AFTER),
            )
        val ranked = Interests.rank(mapOf("Politics" to 5, "AI" to 2), kept, now)
        assertEquals("Gaming", ranked.first().name)
        assertFalse(ranked.first { it.name == "Gaming" }.quiet)
        assertTrue(ranked.first { it.name == "Politics" }.quiet)
        assertTrue(ranked.first { it.name == "Jobs" }.quiet)
        assertEquals(4, ranked.size)
    }
}
