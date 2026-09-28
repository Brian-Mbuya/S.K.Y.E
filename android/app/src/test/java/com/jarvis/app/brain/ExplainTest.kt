package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Why did you tell me that — and why didn't you tell me this?" answered from the log (§10). */
class ExplainTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 28, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private fun ev(t: Long, type: String, ref: String?, ctx: Map<String, Any?> = emptyMap(), outcome: String? = null) = EventRow(at = t, type = type, refId = ref, context = EventLog.json(ctx).takeIf { ctx.isNotEmpty() }, outcome = outcome)

    @Test
    fun `each question gets the log's own answer, newest first, and no private words`() {
        val log =
            listOf(
                ev(at(10, 50), EventType.SCHEDULE_CHANGE, "change:4", mapOf("unit" to "COSC 434", "kind" to "CANCELLED", "urgency" to "URGENT", "why" to "act within 90 min: leave by 12:30"), outcome = "new"),
                ev(at(19, 27), EventType.SCHEDULE_CHANGE, null, mapOf("unit" to "COSC 434", "kind" to "MOVED", "why" to "13:00 is already when he expects it"), outcome = "restates"),
                ev(at(12, 0), EventType.INTERVENTION_DEFERRED, "class:COSC 435:2026-09-28", mapOf("why" to "busy — in a call")),
                ev(at(12, 5), EventType.INTERVENTION_SHOWN, "class:COSC 435:2026-09-28", mapOf("status" to "LEAVE_NOW", "why" to "pressing")),
                ev(at(12, 6), EventType.INTERVENTION_RESPONSE, "class:COSC 435:2026-09-28", outcome = "going"),
                ev(at(9, 0), EventType.PREDICTION_CREATED, "CAMPUS", mapOf("kind" to "PLACE", "confidence" to 0.7, "samples" to 12)),
                ev(at(11, 0), EventType.PREDICTION_WRONG, "CAMPUS", mapOf("kind" to "PLACE")),
                ev(at(16, 30), EventType.CLASS_STATE, "class:COSC 434:2026-09-28", mapOf("via" to "correction"), outcome = "cancelled"),
            )
        val trail = Explain.trail(log, zone)
        val by = trail.groupBy { it.question }
        assertTrue(by.getValue(Explain.Question.NOTIFIED).any { it.line == "12:05 COSC 435 (leave now): pressing" })
        assertTrue(by.getValue(Explain.Question.HELD).any { it.line.startsWith("12:00 held COSC 435: busy — in a call") })
        assertTrue(by.getValue(Explain.Question.HELD).any { it.line.contains("restates — 13:00 is already when he expects it") })
        assertTrue(by.getValue(Explain.Question.PREDICTED).single().line.contains("place: CAMPUS · 70% on 12"))
        assertTrue(by.getValue(Explain.Question.AFTER).any { it.line == "12:06 you said going to COSC 435" })
        assertTrue(by.getValue(Explain.Question.AFTER).any { it.line.endsWith("(you corrected it)") })
        assertEquals("newest first", at(19, 27), trail.first().at)
        assertFalse(trail.any { it.line.contains("No 1pm class") })
    }
}
