package com.jarvis.app.places

import com.jarvis.app.brain.PlaceKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "wtf is Chuka" (2026-11-03): where the geocoder names only the town, the nearest named place does. Made-up places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NearbyPlacesTest {
    private val json =
        """
        {"elements":[
          {"type":"way","center":{"lat":-0.32270,"lon":37.65310},"tags":{"name":"Elimu Hostel","building":"dormitory"}},
          {"type":"node","lat":-0.32180,"lon":37.65400,"tags":{"name":"Upendo Chapel","amenity":"place_of_worship"}},
          {"type":"node","lat":-0.32231,"lon":37.65312,"tags":{"name":"Mama Wanjiku Kitchen","amenity":"restaurant"}}
        ]}
        """.trimIndent()

    @Test
    fun `named places come nearest first, with their distance and kind`() {
        val pois = NearbyPlaces.parse(json, -0.32230, 37.65310)
        assertEquals(listOf("Mama Wanjiku Kitchen", "Elimu Hostel", "Upendo Chapel"), pois.map { it.name })
        assertTrue(pois.first().metres < 10)
        assertEquals("restaurant", pois.first().kind)
    }

    @Test
    fun `a town from the geocoder gives way to the place he is at, a far one is only near`() {
        val town = PlaceKinds.Guess("Chuka", null, confident = false)
        val pois = NearbyPlaces.parse(json, -0.32230, 37.65310)
        val at = PlaceKinds.withNearby(town, pois)
        assertEquals("Mama Wanjiku Kitchen", at.label)
        assertEquals("EATERY", at.category)
        assertTrue(at.confident)
        val far = PlaceKinds.withNearby(town, NearbyPlaces.parse(json, -0.32100, 37.65500))
        assertTrue(far.label, far.label.startsWith("near "))
        assertFalse(far.confident)
        // A name the geocoder gave stands.
        val named = PlaceKinds.Guess("Chuka University Library", "LIBRARY", confident = true)
        assertEquals(named, PlaceKinds.withNearby(named, pois))
    }

    @Test
    fun `a church on the map is filed as CHURCH`() {
        val pois = NearbyPlaces.parse(json, -0.32180, 37.65400)
        assertEquals("CHURCH", PlaceKinds.withNearby(PlaceKinds.Guess("Chuka", null, false), pois).category)
    }
}
