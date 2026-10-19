package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

/** HOME's rail and Settings' line for the P4 (Brian's pack, 2026-10-19): the precise state, and how old it is. */
class P4StateTest {
    private val now = 1_792_440_000_000L

    @Test
    fun `each verdict is one word on HOME, with its age`() {
        assertEquals("QUEUED 2", P4State.word(P4State.Read("work-waiting", 2, "2026-10-16", now)))
        assertEquals("IDLE", P4State.word(P4State.Read("idle", 0, null, now)))
        assertEquals("OFF", P4State.word(P4State.Read("guardian-stale", 0, null, now)))
        assertEquals("MODEL DOWN", P4State.word(P4State.Read("ollama-down", 1, null, now)))
        assertEquals("12m", P4State.age(now - 12 * 60_000L, now))
        assertEquals("3h", P4State.age(now - 3 * 3_600_000L, now))
        assertEquals("2d", P4State.age(now - 49 * 3_600_000L, now))
    }

    @Test
    fun `the whole line says what waits and when it was checked`() {
        assertEquals(
            "P4 queued: 2 days to read at its next window · last read 2026-10-16 · checked 12m ago",
            P4State.line(P4State.Read("work-waiting", 2, "2026-10-16", now - 12 * 60_000L), now),
        )
    }
}
