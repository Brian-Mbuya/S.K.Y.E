package com.jarvis.app.brain

import com.jarvis.app.sensors.NamedSpot
import org.junit.Assert.assertEquals
import org.junit.Test

/** GPS and Wi-Fi together (2026-12-02): a place the Wi-Fi named gets a GPS point; a spot he named wins. */
class PlaceLearnedTest {
    @Test
    fun `a learned place joins his spots unless he named one for it`() {
        val mine = listOf(NamedSpot("home", -0.3223, 37.6531, 150, "HOME"), NamedSpot("Gym", -0.320, 37.657, 150, "GYM"))
        val learned = listOf(NamedSpot("learned · hostel", -0.3210, 37.6540, 120, "HOSTEL"), NamedSpot("learned · gym", -0.3199, 37.6575, 120, "GYM"))
        val all = PlaceResolver.withLearned(mine, learned)
        assertEquals(listOf("HOME", "GYM", "HOSTEL"), all.map { it.place })
        assertEquals("Gym", all.first { it.place == "GYM" }.label)
    }
}
