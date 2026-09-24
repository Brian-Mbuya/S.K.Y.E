package com.jarvis.app.brain

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Learn where he tends to go next from his own history — with confidence, never as fact (Phase 5/6). */
class PredictorTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun morning(day: Int) = ZonedDateTime.of(2026, 9, day, 8, 0, 0, 0, zone)

    /** A week of "HOME → CAMPUS in the morning", plus one stray HOME → TOWN. */
    private fun homeTransitions(): List<Predictor.Transition> {
        val out = mutableListOf<Predictor.Transition>()
        for (d in 14..19) out += Predictor.Transition("HOME", "CAMPUS", morning(d).toInstant().toEpochMilli())
        out += Predictor.Transition("HOME", "TOWN", morning(20).toInstant().toEpochMilli())
        return out
    }

    @Test
    fun `transitions come from consecutive distinct places`() {
        val log = listOf(1L to "HOME", 2L to "HOME", 3L to "CAMPUS", 4L to "CAMPUS", 5L to "HOME")
        val t = Predictor.transitions(log)
        assertEquals(2, t.size) // HOME→CAMPUS, CAMPUS→HOME (repeats collapsed)
        assertEquals("HOME" to "CAMPUS", t[0].from to t[0].to)
    }

    @Test
    fun `predicts the usual next place with a confidence`() {
        val p = Predictor.nextPlace(homeTransitions(), "HOME", morning(21))!!
        assertEquals("CAMPUS", p.place)
        assertTrue("confidence reflects 6 of 7", p.confidence > 0.7)
        assertEquals(7, p.samples)
    }

    @Test
    fun `too few observations says nothing`() {
        val few = listOf(Predictor.Transition("GYM", "HOME", morning(20).toInstant().toEpochMilli()))
        assertNull(Predictor.nextPlace(few, "GYM", morning(21)))
    }

    @Test
    fun `no clear favourite says nothing`() {
        val split =
            listOf(
                Predictor.Transition("TOWN", "HOME", morning(14).toInstant().toEpochMilli()),
                Predictor.Transition("TOWN", "CAMPUS", morning(15).toInstant().toEpochMilli()),
                Predictor.Transition("TOWN", "GYM", morning(16).toInstant().toEpochMilli()),
                Predictor.Transition("TOWN", "LIBRARY", morning(17).toInstant().toEpochMilli()),
            )
        assertNull(Predictor.nextPlace(split, "TOWN", morning(18))) // 1/4 each, below the share floor
    }

    @Test
    fun `an unknown current place predicts nothing`() {
        assertNull(Predictor.nextPlace(homeTransitions(), "", morning(21)))
    }

    @Test
    fun `the event store is the transition log`() {
        fun changed(at: Long, to: String, from: String?) =
            com.jarvis.app.data.local.EventRow(at = at, type = EventType.PLACE_CHANGED, refId = to, context = EventLog.json(mapOf("from" to from, "basis" to "wifi")), outcome = null)
        val events =
            listOf(
                changed(3, "CAMPUS", "HOME"),
                changed(1, "HOME", null), // the first place ever seen: no move
                changed(5, "HOME", "CAMPUS"),
                changed(7, "HOME", "HOME"), // not a move
                com.jarvis.app.data.local.EventRow(at = 8, type = EventType.ARRIVED_PLACE, refId = "TOWN", context = null, outcome = null),
            )
        val t = Predictor.transitionsFromEvents(events)
        assertEquals(listOf("HOME" to "CAMPUS", "CAMPUS" to "HOME"), t.map { it.from to it.to })
        assertEquals(listOf(3L, 5L), t.map { it.at })
    }

    @Test
    fun `verdicts drive accuracy, and prediction never changes the facts`() {
        assertTrue(Predictor.wasCorrect("CAMPUS", "campus"))
        assertTrue(!Predictor.wasCorrect("CAMPUS", "TOWN"))
        assertEquals(2 to 3, Predictor.accuracy(listOf(true, false, true)))
        // purity: predicting twice from the same input yields the same result, mutates nothing
        val t = homeTransitions()
        val a = Predictor.nextPlace(t, "HOME", morning(21))
        val b = Predictor.nextPlace(t, "HOME", morning(21))
        assertEquals(a, b)
        assertEquals(7, t.size)
    }
}
