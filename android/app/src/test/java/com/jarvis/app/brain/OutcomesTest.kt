package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every interruption is an experiment; its result is read from the log, never asked (§8). */
class OutcomesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun t(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 9, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    private fun ev(at: Long, type: String, ref: String?, context: Map<String, Any?> = emptyMap(), outcome: String? = null) =
        EventRow(at = at, type = type, refId = ref, context = EventLog.json(context).takeIf { context.isNotEmpty() }, outcome = outcome)

    private val cls = "class:COSC 434:2026-09-21"

    private fun only(events: List<EventRow>, now: Long) = ResponseModel.episodes(events, zone, now).single()

    @Test
    fun `leaving after the alert is acted on, and attending is completed`() {
        val shown = ev(t(21, 12, 5), EventType.INTERVENTION_SHOWN, cls, mapOf("status" to "PREPARE", "attention" to "INTERRUPTIBLE"))
        val left = ev(t(21, 12, 20), EventType.CLASS_STATE, cls, mapOf("state" to "TRAVELLING"))
        val e = only(listOf(shown, left), t(21, 12, 30))
        assertEquals(Outcome.ACTED, e.outcome)
        assertEquals(15 * 60_000L, e.latencyMs)
        assertEquals("INTERRUPTIBLE", e.attention)
        assertEquals(12, e.hour)
        val attended = ev(t(21, 13, 5), EventType.CLASS_STATE, cls, mapOf("state" to "IN_CLASS"), outcome = "in_class")
        assertEquals(Outcome.COMPLETED, only(listOf(shown, left, attended), t(21, 13, 30)).outcome)
    }

    @Test
    fun `a missed class after the alert is a failure`() {
        val shown = ev(t(21, 12, 25), EventType.INTERVENTION_SHOWN, cls, mapOf("status" to "LEAVE_NOW"))
        val missed = ev(t(21, 13, 20), EventType.CLASS_STATE, cls, mapOf("state" to "MISSED"), outcome = "missed")
        val e = only(listOf(shown, missed), t(21, 14, 0))
        assertEquals(Outcome.FAILED, e.outcome)
        assertEquals(false, e.landed)
    }

    @Test
    fun `an answer is acknowledged, a snooze is not a landing`() {
        val shown = ev(t(21, 12, 5), EventType.INTERVENTION_SHOWN, cls, mapOf("status" to "PREPARE"))
        val going = ev(t(21, 12, 7), EventType.INTERVENTION_RESPONSE, cls, mapOf("response" to "going"), outcome = "going")
        assertEquals(Outcome.ACKNOWLEDGED, only(listOf(shown, going), t(21, 12, 8)).outcome)
        val snoozed = ev(t(21, 12, 7), EventType.INTERVENTION_RESPONSE, cls, mapOf("response" to "snoozed"), outcome = "snoozed")
        val e = only(listOf(shown, snoozed), t(21, 12, 8))
        assertEquals(Outcome.SNOOZED, e.outcome)
        assertEquals(false, e.landed)
    }

    @Test
    fun `silence is pending until its window closes, then ignored`() {
        val budget = "budget:day:2026-09-21"
        val shown = ev(t(21, 10, 0), EventType.INTERVENTION_SHOWN, budget, mapOf("status" to "APPROACHING"))
        val pending = only(listOf(shown), t(21, 10, 30))
        assertEquals(Outcome.SHOWN, pending.outcome)
        assertNull("undecided episodes teach nothing", pending.landed)
        assertEquals(Outcome.IGNORED, only(listOf(shown), t(21, 11, 30)).outcome)
    }

    @Test
    fun `behaviour outranks the tap — a swiped charge warning he acted on worked`() {
        val spoke = ev(t(21, 15, 0), EventType.JARVIS_SPOKE, "d1", mapOf("action" to "CHARGE_NOW", "attention" to "AVAILABLE"))
        val swiped = ev(t(21, 15, 1), EventType.NOTIFICATION_DISMISSED, "d1", mapOf("action" to "CHARGE_NOW"), outcome = "dismissed")
        val charged = ev(t(21, 15, 20), EventType.CHARGING_STARTED, null, mapOf("pct" to 14))
        val e = only(listOf(spoke, swiped, charged), t(21, 15, 30))
        assertEquals("NUDGE:CHARGE_NOW", e.kind)
        assertEquals(Outcome.ACTED, e.outcome)
        assertEquals(20 * 60_000L, e.latencyMs)
        assertEquals(Outcome.DISMISSED, only(listOf(spoke, swiped), t(21, 15, 30)).outcome)
        assertEquals(Outcome.IGNORED, only(listOf(spoke), t(21, 16, 30)).outcome)
    }

    @Test
    fun `putting the phone down after a sleep nag is acting on it`() {
        val spoke = ev(t(21, 23, 30), EventType.JARVIS_SPOKE, "d2", mapOf("action" to "SLEEP_NOW"))
        val off = ev(t(21, 23, 38), EventType.SCREEN_OFF, null)
        assertEquals(Outcome.ACTED, only(listOf(spoke, off), t(21, 23, 45)).outcome)
    }

    @Test
    fun `a revision gap is closed by a sitting that evening, dated by the sitting not the verdict`() {
        val spoke = ev(t(21, 17, 0), EventType.JARVIS_SPOKE, "d3", mapOf("action" to "CAT_AT_RISK"))
        // Judged at 23:50, the sitting itself from 20:05.
        val judged = ev(t(21, 23, 50), EventType.BLOCK_JUDGED, "revision:2026-09-21", mapOf("key" to "revision", "seen" to true, "startedAt" to t(21, 20, 5)))
        val e = only(listOf(spoke, judged), t(22, 0, 30))
        assertEquals(Outcome.ACTED, e.outcome)
        assertEquals(3 * 60 * 60_000L + 5 * 60_000L, e.latencyMs)
        // Not seen: still open that evening, ignored once its twelve hours pass.
        val unseen = ev(t(21, 23, 50), EventType.BLOCK_JUDGED, "revision:2026-09-21", mapOf("key" to "revision", "seen" to false))
        assertEquals(Outcome.SHOWN, only(listOf(spoke, unseen), t(21, 23, 55)).outcome)
        assertEquals(Outcome.IGNORED, only(listOf(spoke, unseen), t(22, 5, 1)).outcome)
    }

    @Test
    fun `held back is made irrelevant and teaches nothing about timing`() {
        val e = only(listOf(ev(t(21, 9, 0), EventType.INTERVENTION_SUPPRESSED, "routine:gym:2026-09-21", mapOf("reason" to "busy"))), t(21, 12, 0))
        assertEquals(Outcome.MADE_IRRELEVANT, e.outcome)
        assertNull(e.landed)
    }

    @Test
    fun `each time it was said is its own experiment`() {
        val a = ev(t(21, 12, 5), EventType.INTERVENTION_SHOWN, cls, mapOf("status" to "PREPARE"))
        val b = ev(t(21, 12, 25), EventType.INTERVENTION_SHOWN, cls, mapOf("status" to "LEAVE_NOW"))
        val left = ev(t(21, 12, 31), EventType.CLASS_STATE, cls, mapOf("state" to "TRAVELLING"))
        val eps = ResponseModel.episodes(listOf(a, b, left), zone, t(21, 12, 40))
        assertEquals(listOf("PREPARE", "LEAVE_NOW"), eps.map { it.status })
        // The first window closed when the second alert went out: nothing came of the first.
        assertEquals(Outcome.IGNORED, eps[0].outcome)
        assertEquals(Outcome.ACTED, eps[1].outcome)
    }

    /** The gym heads-up at 06:30 is ignored; at 07:15 it lands. Nothing about that is coded — it is read. */
    @Test
    fun `the log, not a rule, says which hour lands`() {
        val events = mutableListOf<EventRow>()
        for (d in 1..12) {
            val id = "routine:gym:2026-09-%02d".format(d)
            val early = d % 2 == 0
            val shownAt = if (early) t(d, 6, 30) else t(d, 7, 15)
            events += ev(shownAt, EventType.INTERVENTION_SHOWN, id, mapOf("status" to "DUE", "attention" to "INTERRUPTIBLE"))
            if (!early) events += ev(shownAt + 10 * 60_000L, EventType.INTERVENTION_STATE, id, mapOf("state" to "STARTED"), outcome = "in_progress")
        }
        val eps = ResponseModel.episodes(events, zone, t(20, 12, 0))
        val at630 = ResponseModel.landRate(eps, "ROUTINE", 6, Predictor.Daypart.MORNING, AttentionState.INTERRUPTIBLE)!!
        val at715 = ResponseModel.landRate(eps, "ROUTINE", 7, Predictor.Daypart.MORNING, AttentionState.INTERRUPTIBLE)!!
        assertTrue("06:30 lands badly: ${at630.why}", at630.value < 0.25)
        assertTrue("07:15 lands: ${at715.why}", at715.value > 0.75)
        assertEquals(6, at630.samples)
        assertTrue(ResponseModel.summary(eps).single().contains("best around 07:00"))
    }

    @Test
    fun `too little history quotes no rate`() {
        val events = (1..3).map { d -> ev(t(d, 9, 0), EventType.INTERVENTION_SHOWN, "budget:day:$d", mapOf("status" to "APPROACHING")) }
        val eps = ResponseModel.episodes(events, zone, t(20, 9, 0))
        assertNull(ResponseModel.landRate(eps, "BUDGET", 9, Predictor.Daypart.MORNING, AttentionState.AVAILABLE))
        assertTrue(ResponseModel.summary(eps).isEmpty())
    }

    @Test
    fun `the rate carries an add-one prior`() {
        assertEquals(0.8, ResponseModel.rate(3, 3), 1e-9)
        assertEquals(0.5, ResponseModel.rate(0, 0), 1e-9)
    }
}
