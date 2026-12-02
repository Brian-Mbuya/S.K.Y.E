package com.jarvis.app.brain

import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Sensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Found on the test phone, 2026-12-02: "I'm at the gym" with the GPS asleep never saved where the gym is. */
class SaidSpotTest {
    private val t0 = 1_796_200_000_000L
    private val min = 60_000L
    private fun fix(at: Long, acc: Int = 12) = Sensors.Fix(lat = -0.3330, lon = 37.6500, accuracyM = acc, atMillis = at, provider = "gps")

    @Test
    fun `a sharp still fix after his word saves the place`() {
        val spot = PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min), moving = false, spots = emptyList(), nowMs = t0 + 4 * min)!!
        assertEquals("GYM", spot.place)
        assertEquals("gym · you said", spot.label)
        assertEquals(80, spot.radiusM)
    }

    @Test
    fun `not while moving, not with a rough or old fix, not long after his word`() {
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min), moving = true, spots = emptyList(), nowMs = t0 + 4 * min))
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min, acc = 90), moving = false, spots = emptyList(), nowMs = t0 + 4 * min))
        // A fix from before he spoke is where he was, not where he said.
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 - 20 * min), moving = false, spots = emptyList(), nowMs = t0 + 4 * min))
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 40 * min), moving = false, spots = emptyList(), nowMs = t0 + 41 * min))
        assertNull(PlaceResolver.saidSpot(null, fix(t0), moving = false, spots = emptyList(), nowMs = t0))
    }

    @Test
    fun `not again where a spot of that place already covers him`() {
        val gym = NamedSpot(label = "gym", lat = -0.3331, lon = 37.6501, radiusM = 80, place = "GYM")
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min), moving = false, spots = listOf(gym), nowMs = t0 + 4 * min))
        // A gym spot across town does not stop this one.
        val other = gym.copy(lat = -0.3500, lon = 37.6700)
        assertEquals("GYM", PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min), moving = false, spots = listOf(other), nowMs = t0 + 4 * min)!!.place)
    }

    @Test
    fun `"at the gym" said from inside his home spot saves no gym there`() {
        val home = NamedSpot(label = "home", lat = -0.3330, lon = 37.6500, radiusM = 150, place = "HOME")
        assertNull(PlaceResolver.saidSpot("GYM" to t0, fix(t0 + 3 * min), moving = false, spots = listOf(home), nowMs = t0 + 4 * min))
    }
}
