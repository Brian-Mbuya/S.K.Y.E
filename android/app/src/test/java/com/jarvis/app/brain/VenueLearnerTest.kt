package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A building's name out of a task's or class's venue (2026-12-02). */
class VenueLearnerTest {
    @Test
    fun `the building a venue names`() {
        assertEquals("SRP", VenueLearner.building("SRP L502"))
        assertEquals("SRP", VenueLearner.building("SRP. R502"))
        assertEquals("BSR", VenueLearner.building("BSR401"))
        assertEquals("SRP", VenueLearner.building("SRP B01C"))
        assertNull(VenueLearner.building("Online"))
        assertNull(VenueLearner.building("the new lab"))
    }

    @Test
    fun `a meeting's venue is read from its title`() {
        assertEquals("SRP R502", VenueLearner.venueOf("See Mr Saif · SRP R502"))
        assertNull(VenueLearner.venueOf("Gym · gym"))
    }

    @Test
    fun `only a sharp fix during the thing counts`() {
        val on = listOf(VenueLearner.OnNow("SRP L502", 1_000_000L, 4_600_000L))
        assertEquals("SRP", VenueLearner.sampleFor(on, 0.0, 0.0, 20, 2_000_000L))
        assertNull(VenueLearner.sampleFor(on, 0.0, 0.0, 400, 2_000_000L))
        assertNull(VenueLearner.sampleFor(on, 0.0, 0.0, 20, 9_000_000L))
    }
}
