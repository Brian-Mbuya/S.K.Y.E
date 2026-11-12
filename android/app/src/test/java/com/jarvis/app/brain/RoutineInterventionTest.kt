package com.jarvis.app.brain

import com.jarvis.app.data.local.InterventionRow
import com.jarvis.app.sensors.RoutineItem
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gym block he put in his own routine speaks up — the gap that let
 * "gym in 8 min" sit on the card while the phone said nothing. It nudges as
 * the block nears, presses once it is due and unstarted, and goes quiet the
 * moment he starts it or says he is going.
 */
class RoutineInterventionTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 22, h, m, 0, 0, nairobi)

    private fun gym(start: ZonedDateTime = at(10, 15), end: ZonedDateTime = at(11, 15)) =
        RoutineItem(
            key = "gym",
            title = "Gym — Push",
            start = start,
            end = end,
            place = null,
            exercises = listOf("Bench press", "Incline dumbbell press", "Seated shoulder press"),
        )

    @Test
    fun `far from the block, nothing is said`() {
        assertNull(InterventionEngine.forRoutine(gym(), "HOME", at(9, 0), started = false))
    }

    @Test
    fun `inside the lead, a heads-up with the minutes and where he still is`() {
        val iv = InterventionEngine.forRoutine(gym(), "HOME", at(10, 7), started = false)!!
        assertEquals(Intervention.TYPE_ROUTINE, iv.type)
        assertEquals("DUE", iv.status)
        assertEquals(2, iv.level)
        assertTrue(iv.title, iv.title.contains("8 min"))
        assertTrue(iv.body, iv.body.contains("still at home"))
        assertTrue(iv.speaks)
    }

    @Test
    fun `past the start and unstarted, it presses and names where he still is`() {
        val iv = InterventionEngine.forRoutine(gym(), "HOME", at(10, 25), started = false)!!
        assertEquals("DUE", iv.status)
        assertTrue(iv.level >= 3)
        assertTrue(iv.title, iv.title.contains("not started"))
        assertTrue(iv.body, iv.body.contains("Still at home"))
    }

    @Test
    fun `ten minutes over becomes a nag-level`() {
        assertEquals(4, InterventionEngine.forRoutine(gym(), "HOME", at(10, 26), started = false)!!.level)
    }

    @Test
    fun `once started, it is underway and says nothing`() {
        val iv = InterventionEngine.forRoutine(gym(), "GYM", at(10, 25), started = true)!!
        assertEquals("in_progress", iv.outcome)
        assertFalse(iv.speaks)
    }

    @Test
    fun `after the block with nothing logged, it is missed and carries`() {
        val iv = InterventionEngine.forRoutine(gym(), "HOME", at(11, 30), started = false)!!
        assertEquals("missed", iv.outcome)
        assertTrue(iv.body, iv.body.contains("carries"))
    }

    @Test
    fun `at the gym and not yet ticking, nothing nags and nothing is missed`() {
        // 10 Nov: "gym due" at 18:00 and 18:13 while he was there from 17:53, then MISSED at 18:17.
        val due = InterventionEngine.forRoutine(gym(), "GYM", at(10, 40), started = false)!!
        assertEquals("AT_GYM", due.status)
        assertEquals(Urgency.NONE, due.urgency)
        assertFalse(due.speaks)
        val after = InterventionEngine.forRoutine(gym(), "GYM", at(11, 30), started = false)!!
        assertEquals("AT_GYM", after.status)
    }

    @Test
    fun `an unstarted gym presses, but is not urgent like a class`() {
        // URGENT skipped "never lands": the 06:00 gym was pushed nine times on 5 Nov after 0 of 44 had landed.
        val iv = InterventionEngine.forRoutine(gym(), "HOME", at(10, 40), started = false)!!
        assertEquals(Urgency.HIGH, iv.urgency)
    }

    @Test
    fun `only the gym block nudges`() {
        val supper = RoutineItem(key = "supper", title = "Supper", start = at(10, 10), end = at(10, 40), place = null)
        assertNull(InterventionEngine.forRoutine(supper, "HOME", at(10, 15), started = false))
    }

    @Test
    fun `saying I'm going quiets the nag even as it would grow louder`() {
        val start = at(10, 15)
        // Overdue, he taps "going" at level 3; the row records it under the DUE status.
        val going = InterventionEngine.forRoutine(gym(start), "HOME", at(10, 20), started = false)!!
        val answered =
            InterventionRow(
                id = going.id, type = going.type, eventId = going.eventId, status = "DUE",
                level = 3, startsAt = start.toInstant().toEpochMilli(), leaveAt = null,
                destination = null, currentPlace = "HOME", response = "going",
                respondedAt = at(10, 20).toInstant().toEpochMilli(), createdAt = at(10, 16).toInstant().toEpochMilli(),
                updatedAt = at(10, 20).toInstant().toEpochMilli(), outcome = null,
            )
        // Twelve minutes later it would be level 4, but he already answered: silence.
        val later = InterventionEngine.forRoutine(gym(start), "HOME", at(10, 32), started = false)!!
        val result = InterventionEngine.reconcile(later, answered, at(10, 32))
        assertFalse(result.notify)
    }
}
