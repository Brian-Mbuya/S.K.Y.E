package com.jarvis.app.cognition

import com.jarvis.app.brain.AttentionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dual brain M2 (2026-10-09): the silent brain's record and its gate. */
class CognitionTest {
    private val now = 1_791_500_000_000L
    private val hour = 60 * 60_000L
    private val read = Job.of(Job.MESSAGE_READ, "m1", now - hour, expiresAt = now + 20 * hour, needsModel = true)
    private val review = Job.of(Job.PREDICTION_REVIEW, "place:1", now - hour, expiresAt = now + 40 * hour, needsModel = false, maxTries = 1)
    private val ok = Conditions(now, battery = 80)

    @Test
    fun `a missing model file makes model jobs wait with that reason, never fail`() {
        // 15 Oct brief: "a missing phone model file produces an explicit unavailable state rather than fake inference".
        val gone = ok.copy(modelPresent = false, charging = true)
        assertEquals(Gate.Wait("the model file is not on the phone"), Gate.check(read, gone))
        assertEquals("waiting: the model file is not on the phone", Queue.why(read, gone))
        assertEquals(Gate.Run, Gate.check(review, gone))
        assertEquals("ready: runs on the next tick", Queue.why(read, ok))
        assertEquals("waiting: battery 20%", Queue.why(read, ok.copy(battery = 20)))
        assertEquals("done: moved", Queue.why(read.copy(state = Job.DONE, result = "moved"), ok))
    }

    @Test
    fun `the gate - battery, charger, heat, his hands on the phone, and time`() {
        assertEquals(Gate.Run, Gate.check(read, ok))
        assertTrue(Gate.check(read, ok.copy(battery = 20)) is Gate.Wait)
        assertEquals("charging lifts the battery rule", Gate.Run, Gate.check(read, ok.copy(battery = 20, charging = true)))
        assertTrue(Gate.check(read, ok.copy(thermal = Gate.WARM)) is Gate.Wait)
        assertTrue(Gate.check(read, ok.copy(attention = AttentionState.AVAILABLE)) is Gate.Wait)
        assertEquals("on the charger he can use the phone", Gate.Run, Gate.check(read, ok.copy(attention = AttentionState.AVAILABLE, charging = true)))
        assertEquals(Gate.Expire, Gate.check(read, ok.copy(nowMs = now + 21 * hour)))
        assertTrue(Gate.check(read.copy(notBefore = now + hour), ok) is Gate.Wait)
        // A review needs no model: a flat battery or a warm phone does not hold it.
        assertEquals(Gate.Run, Gate.check(review, ok.copy(battery = 5, thermal = 4, attention = AttentionState.EXPECTING_INTERACTION)))
    }

    @Test
    fun `one thought is queued once, cheap ones run first, model ones a few at a time`() {
        val jobs = Queue.add(emptyList(), listOf(read, review, read))
        assertEquals(2, jobs.size)
        assertEquals(jobs, Queue.add(jobs, listOf(read.copy(createdAt = now))))
        val more = (2..6).map { Job.of(Job.MESSAGE_READ, "m$it", now - hour + it, expiresAt = now + 20 * hour, needsModel = true) }
        val next = Queue.next(Queue.add(jobs, more), ok, limit = 4)
        assertEquals(Job.PREDICTION_REVIEW, next.first().type)
        assertEquals(5, next.size)
    }

    @Test
    fun `every job ends - done, failed after its tries, or expired - and ended ones go after a week`() {
        val once = Queue.ended(Queue.trying(read), ok = false, result = "no reading", nowMs = now)
        assertEquals(Job.QUEUED, once.state)
        val twice = Queue.ended(Queue.trying(once), ok = false, result = "no reading", nowMs = now)
        assertEquals(Job.FAILED, twice.state)
        assertEquals(Job.DONE, Queue.ended(Queue.trying(read), ok = true, result = "read", nowMs = now).state)
        val expired = Queue.expire(listOf(read), now + 21 * hour).single()
        assertEquals(Job.EXPIRED, expired.state)
        assertTrue(Queue.prune(listOf(expired), now + 21 * hour + 8 * 24 * hour).isEmpty())
        assertEquals(1, Queue.prune(listOf(read), now + 30 * 24 * hour).size)
    }
}
