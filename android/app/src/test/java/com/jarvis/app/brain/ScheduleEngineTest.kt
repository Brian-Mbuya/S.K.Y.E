package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.TravelRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A 13:00 class produces a calculated prepare / leave time, and the state
 * follows the clock and the place (acceptance 5, 6, 8).
 */
class ScheduleEngineTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    // Monday 21 September 2026.
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 21, h, m, 0, 0, nairobi)

    private val monday = listOf(CachedSlot("s", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"))

    private fun trip(minutes: Int, daysAgo: Long, hour: Int = 12) =
        TravelRow(fromPlace = "HOME", toPlace = "CAMPUS", minutes = minutes, departedAt = at(hour, 0).minusDays(daysAgo).toInstant().toEpochMilli(), dayOfWeek = at(hour, 0).minusDays(daysAgo).dayOfWeek.value, hour = hour)

    private fun current(now: ZonedDateTime, place: String?, placeAt: Long? = now.toInstant().toEpochMilli(), history: List<TravelRow> = emptyList(), responses: Map<String, String> = emptyMap()) =
        ScheduleEngine.current(monday, now, place, placeAt, history, responses, departurePlaceOf = { "HOME" })

    @Test
    fun `the leave time is the start less travel less margin, and prepare comes before it`() {
        val e = current(at(9, 0), "HOME")!!
        // Default home → campus is 25 min; margin 10; prepare 20.
        assertEquals("12:25", e.leaveAt.toLocalTime().toString())
        assertEquals("12:05", e.prepareAt.toLocalTime().toString())
        assertEquals("12:50", e.expectedArrival.toLocalTime().toString())
        assertEquals(ClassState.UPCOMING, e.state)
        assertEquals("class:COSC 434:2026-09-21", e.id)
    }

    @Test
    fun `his own trips replace the default once there are enough of them`() {
        val history = listOf(trip(18, 7), trip(22, 14), trip(20, 21))
        val e = current(at(9, 0), "HOME", history = history)!!
        assertEquals(20, e.travel.minutes)
        assertTrue(e.travel.learned)
        assertEquals("12:30", e.leaveAt.toLocalTime().toString())
    }

    @Test
    fun `the state walks prepare, leave now, running late while he stays at home`() {
        assertEquals(ClassState.PREPARE, current(at(12, 10), "HOME")!!.state)
        assertEquals(ClassState.LEAVE_NOW, current(at(12, 30), "HOME")!!.state)
        assertEquals(ClassState.RUNNING_LATE, current(at(12, 40), "HOME")!!.state)
        assertEquals(ClassState.RUNNING_LATE, current(at(13, 5), "HOME")!!.state)
        assertEquals(ClassState.MISSED, current(at(13, 30), "HOME")!!.state)
    }

    @Test
    fun `an event from a chat is never running late or missed - unless he said he is going`() {
        // 2026-10-09: a club's fellowship and movie night said "running late", then "missed".
        val event = listOf(CachedSlot("event:34", "", "Weekly Fellowship", "Rotaract · Mel", 0, "13:00", "15:00", "BSR 302", "Africa/Nairobi"))
        fun ev(now: ZonedDateTime, responses: Map<String, String> = emptyMap()) =
            ScheduleEngine.current(event, now, "HOME", now.toInstant().toEpochMilli(), emptyList(), responses, departurePlaceOf = { "HOME" })
        assertTrue(ev(at(12, 30))!!.optional)
        assertEquals(ClassState.LEAVE_NOW, ev(at(12, 40))!!.state)
        assertEquals(null, ev(at(13, 30)))
        val i = InterventionEngine.forClass(ev(at(12, 30))!!, "HOME", at(12, 30))!!
        assertEquals(1, i.level)
        assertTrue(i.body, i.body.contains("if you're going"))
        // He said he is going: then it is held to like a class.
        val going = ev(at(13, 30), mapOf("class:Weekly Fellowship:2026-09-21" to "going"))
        assertTrue(going != null && going.state != ClassState.SKIPPED)
    }

    @Test
    fun `leaving home is travelling, the room is arrived, the hour is in class, after it is done`() {
        assertEquals(ClassState.TRAVELLING, current(at(12, 40), "TOWN")!!.state)
        // The phone lost its place after the leave time: that is what walking looks like.
        assertEquals(ClassState.TRAVELLING, current(at(12, 40), null, placeAt = at(12, 27).toInstant().toEpochMilli())!!.state)
        // Campus is on the way to the room, not the room (2026-09-23).
        assertEquals(ClassState.TRAVELLING, current(at(12, 40), "CAMPUS")!!.state)
        assertEquals(ClassState.ARRIVED, current(at(12, 40), "LECTURE_HALL")!!.state)
        assertEquals(ClassState.IN_CLASS, current(at(14, 0), "LECTURE_HALL")!!.state)
        // Campus Wi-Fi during the class, room not learned yet: given the benefit of the doubt.
        assertEquals(ClassState.IN_CLASS, current(at(14, 0), "CAMPUS")!!.state)
        assertNull(current(at(16, 30), "CAMPUS"))
    }

    @Test
    fun `what he says outranks the sensors`() {
        val id = "class:COSC 434:2026-09-21"
        assertEquals(ClassState.TRAVELLING, current(at(12, 30), "HOME", responses = mapOf(id to "going"))!!.state)
        // Skipped: the day moves on to the next class, of which there is none.
        assertNull(current(at(12, 30), "HOME", responses = mapOf(id to "skipped")))
    }

    @Test
    fun `the ticks are the moments the state can change on its own`() {
        val e = current(at(9, 0), "HOME")!!
        assertEquals(listOf("12:05", "12:25", "12:35", "12:50", "13:00", "13:20", "16:00"), ScheduleEngine.ticks(e, at(9, 0)).map { it.toLocalTime().toString() })
    }
}
