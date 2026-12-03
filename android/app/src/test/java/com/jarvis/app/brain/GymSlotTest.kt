package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Brian, 2026-12-02: "how am I supposed to go to the gym for 30 mins then go and see my supervisor". */
class GymSlotTest {
    private val h = 3_600_000L
    private val m = 60_000L
    private val day = 1_796_150_000_000L / (24 * h) * (24 * h) // a midnight, UTC

    @Test
    fun `a gym clear of everything stays where it is`() {
        assertEquals(day + 17 * h, DayTick.gymSlot(emptyList(), day + 17 * h, day + 18 * h, 15 * m, day + 9 * h, day + 20 * h))
    }

    @Test
    fun `a meeting right after the gym pushes it past the meeting, with the walk`() {
        // Gym 16:00–17:00, the supervisor 17:00–17:45: no time to walk from the gym; the gym goes after the meeting.
        val meeting = (day + 17 * h) to (day + 17 * h + 45 * m)
        val start = DayTick.gymSlot(listOf(meeting), day + 16 * h, day + 17 * h, 15 * m, day + 9 * h, day + 20 * h)!!
        // Not before the meeting ends plus the room to get there, on a quarter hour, and the whole hour fits.
        assertEquals(true, start >= meeting.second + 15 * m)
        assertEquals(0L, start % (15 * m))
    }

    @Test
    fun `nowhere left before his latest start gives nothing`() {
        val evening = (day + 16 * h) to (day + 21 * h)
        assertNull(DayTick.gymSlot(listOf(evening), day + 17 * h, day + 18 * h, 15 * m, day + 9 * h, day + 20 * h))
    }
}
