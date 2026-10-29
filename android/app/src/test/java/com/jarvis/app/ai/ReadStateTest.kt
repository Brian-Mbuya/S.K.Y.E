package com.jarvis.app.ai

import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.data.remote.UnderstandOut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual brain M1 (2026-10-09): the phone's model reads what the Dell could not. Until today the Dell's
 * call marked a line "asked" before it was made, so with the Dell off a line was read by neither brain.
 */
class ReadStateTest {
    private val at = 1_791_500_000_000L
    private val min = 60_000L
    private val line = HeardMessage("1", "eb1/cs/23", "EB1/CS/23", "Isaac", "434 lecturer says 2pm instead of 1 tomorrow", at, true, "FYI", "")

    private fun waiting(h: HeardMessage, now: Long) = MessageMind.waiting(listOf(h), now).isNotEmpty()

    @Test
    fun `1 - the Dell unreachable - the phone reads it at once`() {
        val failed = ReadState.dellAnswered(ReadState.dellAsked(line, at + 5_000), skipped = null, error = java.io.IOException("Dell off"), applied = false)
        assertEquals(ReadState.FAILED, failed.dellOutcome)
        assertFalse(failed.modelAsked)
        assertTrue(waiting(failed, at + 1 * min))
    }

    @Test
    fun `2 - the Dell skipped it, over its cap - the phone reads it`() {
        val skipped = ReadState.dellAnswered(ReadState.dellAsked(line, at + 5_000), skipped = "daily call cap (600) reached", error = null, applied = false)
        assertEquals(ReadState.SKIPPED, skipped.dellOutcome)
        assertTrue(waiting(skipped, at + 1 * min))
    }

    @Test
    fun `3 - asked and never answered - the phone's after twenty minutes, not before`() {
        val asked = ReadState.dellAsked(line, at + 5_000)
        assertFalse(waiting(asked, at + 5_000 + 19 * min))
        assertTrue(waiting(asked, at + 5_000 + 20 * min))
    }

    @Test
    fun `4 - the Dell read it, whatever it said - never read again`() {
        for (applied in listOf(true, false)) {
            val read = ReadState.dellAnswered(ReadState.dellAsked(line, at + 5_000), skipped = null, error = null, applied = applied)
            assertEquals(ReadState.READ, read.dellOutcome)
            assertFalse(waiting(read, at + 2 * 60 * min))
        }
        // fyi and noise too: a reading that changed nothing is still a reading.
        val noise = UnderstandOut(kind = "noise", confidence = 0.8)
        assertEquals("noise", noise.kind)
    }

    @Test
    fun `5 - the phone failed twice - left failed, not tried again`() {
        val once = ReadState.phoneAnswered(ReadState.phoneTrying(line), read = false)
        assertTrue(waiting(once, at + 30 * min))
        val twice = ReadState.phoneAnswered(ReadState.phoneTrying(once), read = false)
        assertEquals(ReadState.FAILED, twice.phoneOutcome)
        assertEquals(2, twice.phoneTries)
        assertFalse(waiting(twice, at + 60 * min))
        // A try counted before a crash still counts.
        assertFalse(waiting(ReadState.phoneTrying(ReadState.phoneTrying(line)), at + 60 * min))
        // Read: done.
        assertFalse(waiting(ReadState.phoneAnswered(ReadState.phoneTrying(line), read = true), at + 60 * min))
    }

    @Test
    fun `6 - never sent to the Dell - the phone reads it at once`() {
        // 2026-10-20: Gemma reads first; the Dell checks its readings afterwards.
        assertTrue(waiting(line, at + 1 * min))
        assertTrue(waiting(line, at + 20 * min))
        assertFalse("a day old is not news", waiting(line, at + 25 * 60 * min))
    }

    @Test
    fun `the Dell back on - it reads what it missed while off, unless something already acted on it`() {
        val failed = ReadState.dellAnswered(ReadState.dellAsked(line, at + 5_000), skipped = null, error = java.io.IOException("Dell off"), applied = false)
        assertTrue(ReadState.dellRetry(failed, at + 60 * min))
        // The phone's model read it as news: the Dell still gets its look.
        assertTrue(ReadState.dellRetry(failed.copy(phoneOutcome = ReadState.READ, kind = "FYI"), at + 60 * min))
        // The phone's model made something of it: left alone.
        assertFalse(ReadState.dellRetry(failed.copy(phoneOutcome = ReadState.READ, kind = "MOVE"), at + 60 * min))
        // Asked and never answered: after a quarter hour, not before.
        val asked = ReadState.dellAsked(line, at + 5_000)
        assertFalse(ReadState.dellRetry(asked, at + 5_000 + 10 * min))
        assertTrue(ReadState.dellRetry(asked, at + 5_000 + 16 * min))
        // Read, or older than a day: never again.
        assertFalse(ReadState.dellRetry(ReadState.dellAnswered(asked, null, null, applied = true), at + 60 * min))
        assertFalse(ReadState.dellRetry(failed, at + 25 * 60 * min))
    }
}
