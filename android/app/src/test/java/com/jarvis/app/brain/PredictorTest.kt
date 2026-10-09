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
        assertTrue("confidence reflects the weekday mornings", p.confidence > 0.7)
        // Monday the 21st reads from weekday mornings only (the 14th–18th): the
        // Saturday campus trip and the Sunday town trip are a different kind of day.
        assertEquals(5, p.samples)
        assertTrue(p.why.single().contains("weekday mornings"))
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

    private fun move(from: String, to: String, day: Int, hour: Int = 8, month: Int = 9) =
        Predictor.Transition(from, to, ZonedDateTime.of(2026, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli())

    @Test
    fun `weekends are their own kind of day`() {
        // Weekday mornings to campus (Mon 7th – Fri 11th, Mon 14th – Fri 18th), weekend mornings to town.
        val moves = (7..11).map { move("HOME", "CAMPUS", it) } + (14..18).map { move("HOME", "CAMPUS", it) } +
            listOf(12, 13, 19, 20).map { move("HOME", "TOWN", it) }
        assertEquals("CAMPUS", Predictor.nextPlace(moves, "HOME", morning(21))!!.place) // Monday
        val saturday = Predictor.nextPlace(moves, "HOME", morning(26))!!
        assertEquals("TOWN", saturday.place)
        assertEquals(4, saturday.samples)
    }

    @Test
    fun `recent moves outweigh old ones`() {
        // Five months ago he went to the gym from home; this month, to campus. Equal counts.
        val old = (1..5).map { move("HOME", "GYM", it, month = 4) }
        val recent = (14..18).map { move("HOME", "CAMPUS", it) }
        val p = Predictor.nextPlace(old + recent, "HOME", morning(21), minShare = 0.4)!!
        assertEquals("CAMPUS", p.place)
        assertTrue("the old habit barely counts: ${p.confidence}", p.confidence > 0.9)
    }

    @Test
    fun `where he came from sharpens where he goes next`() {
        // From campus: after arriving from home he goes to the library; after arriving from town, home.
        val moves = mutableListOf<Predictor.Transition>()
        for (d in listOf(7, 8, 9, 10, 11, 14)) {
            moves += move("HOME", "CAMPUS", d, 8)
            moves += move("CAMPUS", "LIBRARY", d, 10)
        }
        for (d in listOf(15, 16, 17, 18)) {
            moves += move("TOWN", "CAMPUS", d, 8)
            moves += move("CAMPUS", "HOME", d, 10)
        }
        val afterTown = Predictor.nextPlace(moves, "CAMPUS", morning(21).withHour(10), previous = "TOWN")!!
        assertEquals("HOME", afterTown.place)
        assertTrue(afterTown.why.single().contains("after town"))
        assertEquals("LIBRARY", Predictor.nextPlace(moves, "CAMPUS", morning(21).withHour(10), previous = "HOME")!!.place)
        // Without the order-2 hint, the plain table is split 6:4 and names the library.
        assertEquals("LIBRARY", Predictor.nextPlace(moves, "CAMPUS", morning(21).withHour(10))!!.place)
    }

    @Test
    fun `the timetable breaks a tie but never predicts alone`() {
        val tied = listOf(move("HOME", "CAMPUS", 14), move("HOME", "CAMPUS", 15), move("HOME", "TOWN", 16), move("HOME", "TOWN", 17))
        val nudged = Predictor.nextPlace(tied, "HOME", morning(18), expected = "CAMPUS" to "a class at 10:00")!!
        assertEquals("CAMPUS", nudged.place)
        assertTrue(nudged.why.contains("a class at 10:00"))
        assertEquals(4, nudged.samples) // pseudo-moves are not samples
        // Two real moves plus the prior do not clear the floor.
        assertNull(Predictor.nextPlace(tied.take(2), "HOME", morning(18), expected = "CAMPUS" to "a class"))
    }

    @Test
    fun `the event store is the transition log`() {
        fun changed(at: Long, to: String, from: String?) =
            // Ten minutes apart: a stay under five is a place passed on the way (PlaceDwell).
            com.jarvis.app.data.local.EventRow(at = at * 600_000L, type = EventType.PLACE_CHANGED, refId = to, context = EventLog.json(mapOf("from" to from, "basis" to "wifi")), outcome = null)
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
        assertEquals(listOf(3L * 600_000L, 5L * 600_000L), t.map { it.at })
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
