package com.jarvis.app.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2026-10-11, Brian: "locations — just get them from the map, I've got data". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OsmPlacesTest {
    private val body =
        """{"elements":[
          {"type":"node","id":1,"lat":-0.32000,"lon":37.65800,"tags":{"leisure":"fitness_centre","name":"Chuka Fitness"}},
          {"type":"way","id":2,"center":{"lat":-0.31890,"lon":37.65780},"tags":{"amenity":"library","name":"University Library"}},
          {"type":"way","id":3,"center":{"lat":-0.32080,"lon":37.65420},"tags":{"amenity":"university","name":"Chuka University"}},
          {"type":"node","id":4,"lat":-0.32001,"lon":37.65801,"tags":{"amenity":"cafe","name":"Snacks"}}
        ]}"""

    @Test
    fun `the map's places are read with their kinds - a cafe is not one of his`() {
        val pois = OsmPlaces.parse(body)
        assertEquals(listOf("GYM", "LIBRARY", "CAMPUS"), pois.map { it.kind })
        assertEquals("Chuka Fitness", pois.first().name)
    }

    @Test
    fun `standing at the gym on campus is the gym, not the campus around it`() {
        val pois = OsmPlaces.parse(body)
        assertEquals("GYM", OsmPlaces.at(pois, -0.32002, 37.65802, 20)?.kind)
        // Between buildings, inside the university's reach: campus.
        assertEquals("CAMPUS", OsmPlaces.at(pois, -0.32150, 37.65500, 30)?.kind)
        // Far from all of them: nothing.
        assertNull(OsmPlaces.at(pois, -0.40, 37.70, 20))
    }

    @Test
    fun `the question asks for each kind around the point`() {
        val q = OsmPlaces.query(-0.32, 37.658)
        assertEquals(true, q.contains("[leisure=fitness_centre]") && q.contains("[amenity=library]") && q.contains("around:500,-0.320000,37.658000"))
    }
}
