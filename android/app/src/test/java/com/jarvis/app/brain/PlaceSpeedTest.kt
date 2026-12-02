package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian, 2026-11-04: "the location, mahn, location, can't we make it more precise and update faster". */
class PlaceSpeedTest {
    private val t0 = 1_793_700_000_000L
    private val min = 60_000L

    @Test
    fun `a new place shows sooner when he has stopped or the wifi says so, five minutes only while moving`() {
        // A print (access points only seen) holds like a spot since 2026-12-01: prints flipped three nearby places.
        assertEquals(300_000L, PlaceDwell.dwellFor("print", "WALKING" to t0))
        assertEquals(90_000L, PlaceDwell.dwellFor("wifi", null))
        assertEquals(120_000L, PlaceDwell.dwellFor("spot", "STATIONARY" to t0))
        assertEquals(300_000L, PlaceDwell.dwellFor("spot", "WALKING" to t0))
        assertEquals(300_000L, PlaceDwell.dwellFor("spot", null))
    }

    @Test
    fun `stopping at the gym shows the gym in two minutes, walking past it does not`() {
        val gym = ResolvedPlace("GYM", "spot", t0)
        val first = PlaceDwell.step("HOME", null, gym, t0, 120_000L)
        assertTrue(first.holding)
        assertEquals("GYM", PlaceDwell.step("HOME", first.pending, gym, t0 + 2 * min, 120_000L).place)
        // Moving: still held at two minutes.
        assertTrue(PlaceDwell.step("HOME", first.pending, gym, t0 + 2 * min, 300_000L).holding)
    }

    @Test
    fun `a fresh fix when he looks or moves, nothing new when still and not looking`() {
        assertFalse(PlaceDwell.wantsFix(100, t0 - 7 * min, t0, interactive = false, moving = false))
        assertTrue(PlaceDwell.wantsFix(100, t0 - 3 * min, t0, interactive = true, moving = false))
        assertFalse(PlaceDwell.wantsFix(100, t0 - 1 * min, t0, interactive = true, moving = false))
        assertTrue(PlaceDwell.wantsFix(100, t0 - 1 * min, t0, interactive = false, moving = true))
        assertFalse(PlaceDwell.wantsFix(30, t0 - 1 * min, t0, interactive = false, moving = true))
        assertTrue(PlaceDwell.wantsFix(null, null, t0, interactive = false, moving = false))
    }

    @Test
    fun `a walking with no word since stops counting after half an hour`() {
        assertTrue(PlaceDwell.moving("WALKING" to t0 - 20 * min, t0))
        assertFalse(PlaceDwell.moving("WALKING" to t0 - 31 * min, t0))
        assertTrue(PlaceDwell.moving("STATIONARY" to t0 - 3 * min, t0))
        assertFalse(PlaceDwell.moving("STATIONARY" to t0 - 6 * min, t0))
        assertFalse(PlaceDwell.moving(null, t0))
    }

    private val book =
        mapOf(
            "LIBRARY" to mapOf("aa" to 5, "bb" to 5, "cc" to 4, "dd" to 1),
            "GYM" to mapOf("ee" to 5, "ff" to 3, "gg" to 2),
        )

    @Test
    fun `the access points name the room, a passing hotspot and a tie do not`() {
        assertEquals("LIBRARY", WifiPrints.match(book, null, listOf("aa", "bb", "cc", "zz")))
        assertEquals("GYM", WifiPrints.match(book, "ee", emptyList()))
        // Seen once at the library: not yet the library's.
        assertNull(WifiPrints.match(book, "dd", emptyList()))
        assertNull(WifiPrints.match(book, null, listOf("aa", "bb")))
        assertNull(WifiPrints.match(book + ("HILLSIDE" to mapOf("aa" to 3, "bb" to 3, "cc" to 3)), null, listOf("aa", "bb", "cc")))
    }

    @Test
    fun `they beat a fix or history, never his word or a network he named`() {
        assertEquals("print", WifiPrints.over(ResolvedPlace("CAMPUS", "spot", t0), "LIBRARY", t0)!!.basis)
        assertEquals("LIBRARY", WifiPrints.over(null, "LIBRARY", t0)!!.place)
        assertEquals("HOME", WifiPrints.over(ResolvedPlace("HOME", "you said", t0), "LIBRARY", t0)!!.place)
        assertEquals("CAMPUS", WifiPrints.over(ResolvedPlace("CAMPUS", "wifi", t0), "LIBRARY", t0)!!.place)
        // A sharp fix at home is not overruled by prints that say another place across town (2026-12-02).
        assertEquals("HOME", WifiPrints.over(ResolvedPlace("HOME", "spot", t0), "HOSTEL", t0)!!.place)
        val learned = WifiPrints.learn(WifiPrints.learn(emptyMap(), "GYM", listOf("x")), "GYM", listOf("x", "y"))
        assertEquals(mapOf("x" to 2, "y" to 1), learned["GYM"])
    }
}
