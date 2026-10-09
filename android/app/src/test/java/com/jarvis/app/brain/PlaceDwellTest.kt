package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-09, his walk home from the library: "kings" 14:34, the gym 14:37, campus 14:38, home 14:52 — each
 * logged as an arrival, and the place predictor learned "after campus he goes to the gym" from walks past it.
 */
class PlaceDwellTest {
    private val m = 60_000L
    private fun spot(place: String, at: Long) = ResolvedPlace(place, "spot", at)

    @Test
    fun `a walk past three spots is not three arrivals - home counts once it holds`() {
        var previous: String? = "LIBRARY"
        var pending: Pair<String, Long>? = null
        val arrivals = mutableListOf<Pair<String, Long>>()
        // Ticks on the walk, then two at home.
        for ((place, at) in listOf("KINGS" to 34L, "GYM" to 37L, "CAMPUS" to 38L, "HOME" to 52L, "HOME" to 58L)) {
            val s = PlaceDwell.step(previous, pending, spot(place, at * m), at * m)
            pending = s.pending
            if (!s.holding && s.place != previous) {
                arrivals += s.place!! to s.since
                previous = s.place
            }
        }
        assertEquals(listOf("HOME" to 52 * m), arrivals)
    }

    @Test
    fun `his word counts at once, a network passed is not a visit, and staying is staying`() {
        // "KINGS" by Wi-Fi at 14:34, gone by 14:37: the phone joined it in passing.
        assertTrue(PlaceDwell.step("LIBRARY", null, ResolvedPlace("KINGS", "wifi", 0), 0).holding)
        assertEquals("HOME" to 0L, PlaceDwell.step("CAMPUS", "HOME" to 0L, ResolvedPlace("HOME", "wifi", 6 * m), 6 * m).let { it.place to it.since })
        assertEquals("GYM", PlaceDwell.step("HOME", null, ResolvedPlace("GYM", "you said", 0), 0).place)
        val still = PlaceDwell.step("LIBRARY", null, spot("LIBRARY", 0), 0)
        assertEquals("LIBRARY", still.place)
        assertFalse(still.holding)
        // In none of his places: he has left; nothing is pending.
        val gone = PlaceDwell.step("LIBRARY", "GYM" to 0L, null, 3 * m)
        assertNull(gone.place)
        assertNull(gone.pending)
    }

    @Test
    fun `the screen shows the last place until a new one has held`() {
        val last = "LIBRARY" to 0L
        val passing = PlaceDwell.shown(spot("GYM", 10 * m), last, null, 10 * m)!!
        assertEquals("LIBRARY", passing.place)
        val held = PlaceDwell.shown(spot("GYM", 16 * m), last, "GYM" to 10 * m, 16 * m)!!
        assertEquals("GYM", held.place)
        assertTrue(PlaceDwell.step("LIBRARY", "GYM" to 10 * m, spot("GYM", 12 * m), 12 * m).holding)
    }

    @Test
    fun `the predictor reads past passes already on record`() {
        fun ev(place: String, from: String, min: Long) =
            com.jarvis.app.data.local.EventRow(at = min * m, type = EventType.PLACE_CHANGED, refId = place, context = """{"from":"$from"}""", outcome = null)
        val log = listOf(ev("LIBRARY", "HOME", 0), ev("KINGS", "LIBRARY", 143), ev("GYM", "KINGS", 146), ev("CAMPUS", "GYM", 147), ev("HOME", "CAMPUS", 161))
        val moves = Predictor.transitionsFromEvents(log).map { it.from to it.to }
        assertEquals(listOf("HOME" to "LIBRARY", "LIBRARY" to "CAMPUS", "CAMPUS" to "HOME"), moves)
    }
}
