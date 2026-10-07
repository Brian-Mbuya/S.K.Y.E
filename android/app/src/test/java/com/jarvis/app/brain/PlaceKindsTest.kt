package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A place named from the map, not from him — and a question only when the map has no name. */
class PlaceKindsTest {
    @Test
    fun `a named place of a known kind files under that kind`() {
        val g = PlaceKinds.classify(Geocoded(feature = "Chuka University Library", locality = "Chuka"))
        assertEquals(PlaceKinds.Guess("Chuka University Library", "LIBRARY", true), g)
        assertEquals("GYM", PlaceKinds.classify(Geocoded(feature = "Iron Temple Gym", locality = "Chuka")).category)
        // The market is its own kind now, inside the town area (2026-10-07).
        assertEquals("MARKET", PlaceKinds.classify(Geocoded(feature = "Naivas Supermarket Chuka", locality = "Chuka")).category)
        assertEquals("CAMPUS", PlaceKinds.classify(Geocoded(feature = "Chuka University", locality = "Chuka")).category)
    }

    @Test
    fun `a named place of no known kind is saved under its own name`() {
        val g = PlaceKinds.classify(Geocoded(feature = "Starwoods Garden", thoroughfare = "Kerugoya-Karatina Rd", locality = "Kerugoya"))
        assertTrue(g.confident)
        assertNull(g.category)
        assertEquals("STARWOODS_GARDEN", PlaceKinds.placeOf(g))
        // A church is a kind now (2026-10-07), so it matches his weekly Church block.
        assertEquals("CHURCH", PlaceKinds.placeOf(PlaceKinds.classify(Geocoded(feature = "PCEA Chuka Parish", locality = "Chuka"))))
    }

    @Test
    fun `a plus code, a house number or a bare street is a question, with the street already written`() {
        val code = PlaceKinds.classify(Geocoded(feature = "8M2W+Q7", subLocality = "Ndagani", locality = "Chuka"))
        assertEquals(PlaceKinds.Guess("Ndagani, Chuka", null, false), code)
        val house = PlaceKinds.classify(Geocoded(feature = "12", thoroughfare = "Moi Avenue", locality = "Chuka"))
        assertEquals(PlaceKinds.Guess("Moi Avenue, Chuka", null, false), house)
        // The street again as the feature is not a name either.
        assertFalse(PlaceKinds.classify(Geocoded(feature = "Moi Avenue", thoroughfare = "Moi Avenue", locality = "Chuka")).confident)
        // A market road in town says town, though it is still asked.
        assertEquals("TOWN", PlaceKinds.classify(Geocoded(thoroughfare = "Market Road", locality = "Chuka", lines = listOf("Market Road, Chuka"))).category)
    }

    @Test
    fun `half an hour within 120 m is a stay, looked up once`() {
        val t0 = 1_800_000_000_000L
        var a = PlaceKinds.step(null, -0.3300, 37.6500, t0)
        a = PlaceKinds.step(a, -0.3302, 37.6501, t0 + 15 * 60_000L)
        assertFalse(PlaceKinds.dwelt(a))
        a = PlaceKinds.step(a, -0.3301, 37.6502, t0 + 31 * 60_000L)
        assertTrue(PlaceKinds.dwelt(a))
        assertFalse(PlaceKinds.dwelt(a.copy(done = true)))
        // Walking off 500 m starts a new stay.
        val moved = PlaceKinds.step(a, -0.3345, 37.6500, t0 + 32 * 60_000L)
        assertEquals(t0 + 32 * 60_000L, moved.since)
        // So does a long gap with no sharp fix.
        assertEquals(t0 + 120 * 60_000L, PlaceKinds.step(a, -0.3301, 37.6502, t0 + 120 * 60_000L).since)
    }
}
