package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** One meaning per buzz: go, know, done (2026-11-17). */
class BuzzTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int = 0) = LocalDate.of(2026, 11, 17).atTime(h, m).atZone(zone)

    private fun iv(type: String = Intervention.TYPE_CLASS, leave: Int? = null, start: Int? = null) =
        Intervention(
            "i", type, "e", "UPCOMING", 2, Urgency.NORMAL, "t", "b",
            startsAt = start?.let { at(it) }, leaveAt = leave?.let { at(it, 30) }, destination = null, currentPlace = null, actions = emptyList(), outcome = null,
        )

    @Test
    fun aLeaveTimeThatIsHereIsGo() {
        assertEquals(Buzz.GO, Buzz.of(iv(leave = 9, start = 10), at(9, 25)))
        assertEquals(Buzz.GO, Buzz.of(iv(leave = 9, start = 10), at(9, 45)))
        assertEquals("an hour early is only a heads-up", Buzz.HEADS_UP, Buzz.of(iv(leave = 9, start = 10), at(8, 30)))
        assertEquals("once it has started there is nowhere to leave for", Buzz.HEADS_UP, Buzz.of(iv(leave = 9, start = 10), at(10, 5)))
    }

    @Test
    fun whatSheAlreadyDidIsOneSoftTapAndTheRestIsTwo() {
        assertEquals(Buzz.DONE, Buzz.of(iv(type = Intervention.TYPE_ADJUST), at(9)))
        assertEquals(Buzz.HEADS_UP, Buzz.of(iv(type = Intervention.TYPE_BUDGET), at(9)))
        assertEquals(Buzz.HEADS_UP, Buzz.of(iv(type = Intervention.TYPE_CHANGE), at(9)))
    }

    @Test
    fun theThreeFeelDifferent() {
        val lengths = Buzz.entries.map { b -> b.pattern.drop(1).filterIndexed { i, _ -> i % 2 == 0 }.let { it.size to it.sum() } }
        assertEquals(3, lengths.toSet().size)
        assertFalse(Buzz.GO.pattern.contentEquals(Buzz.HEADS_UP.pattern))
    }
}
