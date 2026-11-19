package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-11-19: home all day, every planned slot ignored, and Skye kept saying "revise". */
class AdaptTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 19)
    private fun at(h: Int, m: Int = 0): ZonedDateTime = day.atTime(h, m).atZone(zone)
    private fun slot(id: String, h: Int, due: ZonedDateTime? = null, study: Boolean = true) = Adapt.Slot(id, id, at(h), at(h + 1), study, due)

    private val passed = listOf(slot("COSC 464 — revise", 10), slot("COSC 428 — assignment", 14))
    private val ahead = listOf(slot("COSC 451 — revise", 19, due = at(9).plusDays(5)), slot("COSC 435 — report", 20, due = at(9).plusDays(1)))

    @Test
    fun `home all afternoon with slots ignored eases off and offers a film in the evening`() {
        val r = Adapt.read(Adapt.Inputs(at(18), passed, ahead, "HOME", at(9).toInstant().toEpochMilli(), filmReady = true))
        assertNotNull(r)
        assertEquals(listOf("COSC 451 — revise"), r!!.easeOff.map { it.id })
        // Due within a day: kept, with when.
        assertEquals("COSC 435 — report", r.kept.single().first.id)
        assertTrue(r.offerFilm)
        assertTrue(r.line, r.line.contains("COSC 451") && r.line.contains("film"))
    }

    @Test
    fun `a film is not offered with something due in the next twelve hours`() {
        val tight = listOf(slot("COSC 435 — report", 20, due = at(23)))
        val r = Adapt.read(Adapt.Inputs(at(18), passed, tight, "HOME", at(9).toInstant().toEpochMilli(), filmReady = true))
        assertTrue(r == null || !r.offerFilm)
    }

    @Test
    fun `one slot let pass at the library is just a slot, not a different day`() {
        assertNull(Adapt.read(Adapt.Inputs(at(15), passed.take(1), ahead, "LIBRARY", null, filmReady = true)))
    }

    @Test
    fun `saying you're resting is enough once you are home`() {
        val r = Adapt.read(Adapt.Inputs(at(13), emptyList(), ahead, "HOME", at(9).toInstant().toEpochMilli(), mood = Adapt.Mood.RESTING))
        assertNotNull(r)
        assertFalse("no film at 13:00", r!!.offerFilm)
    }

    @Test
    fun `studying is never eased off, and nothing happens at night`() {
        assertNull(Adapt.read(Adapt.Inputs(at(18), passed, ahead, "HOME", at(9).toInstant().toEpochMilli(), mood = Adapt.Mood.STUDYING)))
        assertNull(Adapt.read(Adapt.Inputs(at(23, 30), passed, ahead, "HOME", at(9).toInstant().toEpochMilli(), filmReady = true)))
    }
}
