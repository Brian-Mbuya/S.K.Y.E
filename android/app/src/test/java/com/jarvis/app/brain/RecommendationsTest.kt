package com.jarvis.app.brain

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian's spec §8: one engine, evidence or nothing, a score, HOME only for the critical, never in two places. */
class RecommendationsTest {
    private val now = ZonedDateTime.of(2026, 10, 29, 9, 0, 0, 0, ZoneId.of("Africa/Nairobi"))
    private val ms = now.toInstant().toEpochMilli()

    private fun i(id: String, type: String, level: Int, urgency: Urgency, status: String = "UPCOMING", title: String = "Time to leave", starts: ZonedDateTime? = now.plusHours(1)) =
        Intervention(id, type, id, status, level, urgency, title, "COSC 451 at 10:00, BSL303 · 20 min from home and a long line that goes on and on and on about the walk, the rain and the room so it must be cut down", starts, starts?.minusMinutes(20), null, null, listOf(InterventionAction.GOING, InterventionAction.SKIP, InterventionAction.DISMISS), null)

    @Test
    fun `interventions become recommendations in their tab, cut to size, with evidence`() {
        val recs = Recommendations.of(listOf(i("class:COSC 451", Intervention.TYPE_CLASS, 4, Urgency.URGENT), i("budget:day", Intervention.TYPE_BUDGET, 2, Urgency.NORMAL)), null, ms)
        val cls = recs.first { it.scope == RecScope.TASKS }
        // Whole, never cut with "…" (2026-12-01).
        assertTrue(cls.why.endsWith("must be cut down"))
        assertEquals(listOf("TIMETABLE 10:00"), cls.evidence)
        assertEquals(listOf(InterventionAction.GOING, InterventionAction.SKIP), cls.actions)
        assertEquals(RecScope.MONEY, recs.first { it.interventionId == "budget:day" }.scope)
    }

    @Test
    fun `only the critical reach HOME, at most two, and they leave their tab`() {
        val recs =
            Recommendations.of(
                listOf(
                    i("a", Intervention.TYPE_CLASS, 4, Urgency.URGENT),
                    i("b", Intervention.TYPE_CLASS, 4, Urgency.HIGH),
                    i("c", Intervention.TYPE_BODY, 4, Urgency.URGENT),
                    i("d", Intervention.TYPE_CHANGE, 4, Urgency.URGENT, status = "ASK", title = "Unconfirmed: COSC 435 off?"),
                    i("e", Intervention.TYPE_BUDGET, 2, Urgency.NORMAL),
                ),
                null, ms,
            )
        val placed = Recommendations.place(recs, emptySet(), ms)
        assertEquals(2, placed.home.size)
        assertTrue(placed.home.all { it.critical })
        // A guess is never critical, however loud.
        assertFalse(recs.first { it.interventionId == "d" }.critical)
        val homeIds = placed.home.map { it.id }.toSet()
        assertTrue(placed.tabs.values.flatten().none { it.id in homeIds })
        assertEquals(placed.home.size, placed.promoted.values.sum())
    }

    @Test
    fun `snoozed, not useful and expired items are hidden`() {
        val recs = Recommendations.of(listOf(i("a", Intervention.TYPE_CLASS, 2, Urgency.NORMAL), i("old", Intervention.TYPE_CLASS, 2, Urgency.NORMAL, starts = now.minusHours(1))), null, ms)
        val placed = Recommendations.place(recs, setOf("rec:a"), ms)
        assertTrue(placed.tabs.values.flatten().isEmpty())
    }

    @Test
    fun `body or money with an act gets its own seat on HOME, beside the critical`() {
        val cap = i("runway:x", Intervention.TYPE_BUDGET, 2, Urgency.HIGH, status = "LOW").copy(actions = listOf(InterventionAction.CAP_TODAY, InterventionAction.DISMISS))
        val tip = i("steps-low", Intervention.TYPE_BODY, 1, Urgency.LOW, status = "RAISED").copy(actions = listOf(InterventionAction.DISMISS))
        val recs = Recommendations.of(listOf(i("a", Intervention.TYPE_CLASS, 4, Urgency.URGENT), i("b", Intervention.TYPE_CLASS, 4, Urgency.HIGH), cap, tip), null, ms)
        val placed = Recommendations.place(recs, emptySet(), ms)
        assertEquals(listOf("rec:a", "rec:b", "rec:runway:x"), placed.home.map { it.id })
        // A dismiss-only, low notice stays in its tab.
        assertTrue(placed.tabs.getValue(RecScope.BODY).any { it.id == "rec:steps-low" })
    }
}
