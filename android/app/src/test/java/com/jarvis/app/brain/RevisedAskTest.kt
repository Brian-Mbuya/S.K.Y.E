package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** After the library or Hillside, Skye asks what he revised (2026-10-22, Brian: "I am not static"). */
class RevisedAskTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val units = listOf("COSC 428", "COSC 435", "COSC 464")

    private fun at(h: Int, m: Int = 0) = ZonedDateTime.of(2026, 10, 22, h, m, 0, 0, zone)

    private fun moved(to: String, h: Int, m: Int = 0) = EventRow(at = at(h, m).toInstant().toEpochMilli(), type = EventType.PLACE_CHANGED, refId = to, context = null, outcome = null)

    @Test
    fun `a stay at the library, once he has left, asks what he revised there`() {
        val day = listOf(moved("HOME", 7), moved("LIBRARY", 10), moved("CAMPUS", 12, 10))
        val q = Questions.revisedAsk(day, units, at(12, 30))!!
        assertEquals("What did you revise at the library?", q.ask)
        assertTrue(q.why.startsWith("You were there 2h 10m"))
        assertEquals(units + Questions.NOTHING_MUCH, q.options)
        assertEquals(Questions.Kind.MANY, q.kind)
        assertTrue(q.id.startsWith("${Questions.REVISED}:2026-10-22:"))
    }

    @Test
    fun `not while he is still there, not for a walk through, not about another day`() {
        assertNull(Questions.revisedAsk(listOf(moved("HILLSIDE", 14)), units, at(16)))
        assertNull(Questions.revisedAsk(listOf(moved("LIBRARY", 10), moved("CAMPUS", 10, 20)), units, at(11)))
        assertNull(Questions.revisedAsk(listOf(moved("GYM", 10), moved("HOME", 12)), units, at(13)))
        // Left more than eight hours ago: the moment has passed.
        assertNull(Questions.revisedAsk(listOf(moved("LIBRARY", 8), moved("HOME", 10)), units, at(19)))
    }
}
