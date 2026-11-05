package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Skye keeps in his own calendar, and how it never clobbers his (2026-11-05). */
class CalendarPlanTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 11, 5, 21, 0, 0, 0, zone) // a Thursday night
    // Fri 472, announced (Announced.week already kept it); a chat's event beside it.
    private val friday = CachedSlot("s472", "c", "COSC 472", "Strategic Information Systems", 4, "10:00", "13:00", "SGT1", "Africa/Nairobi")
    private val chatEvent = CachedSlot("event:aiesec", "c", "AIESEC info session", "", 4, "14:00", "15:00", null, "Africa/Nairobi")
    private val cat = Coursework("COSC 464", "CAT 1 (individual)", "", LocalDateTime.of(2026, 11, 18, 16, 0), null, false, null, "a1")
    private val essay = Coursework("COSC 435", "assignment", "", LocalDateTime.of(2026, 12, 1, 0, 0), null, false, "t1", null)
    private val undated = Coursework("COSC 428", "assignment", "", null, null, false, "t2", null)

    private fun wants() = CalendarPlan.wants(listOf(friday, chatEvent), emptyList(), listOf(cat, essay, undated), now)

    private fun have(w: CalendarPlan.Want, id: Long, title: String = w.title, shift: Long = 0) =
        CalendarPlan.Have(id, w.key, title, CalendarPlan.startMs(w) + shift, CalendarPlan.endMs(w) + shift)

    @Test
    fun `classes, a CAT weeks ahead and a dated assignment; never a chat's event or undated work`() {
        val w = wants()
        assertEquals(listOf("class:COSC 472:2026-11-06", "work:a1", "work:t1"), w.map { it.key })
        assertEquals("COSC 472 · Strategic Information Systems", w[0].title)
        assertEquals("SGT1", w[0].location)
        assertTrue(w[1].busy && !w[1].allDay)
        assertEquals(ZonedDateTime.of(2026, 11, 18, 17, 0, 0, 0, zone), w[1].end)
        // Due on a date, no hour: an all-day line that keeps no hours.
        assertTrue(w[2].allDay && !w[2].busy)
        assertEquals("COSC 435 — assignment due", w[2].title)
    }

    @Test
    fun `an empty calendar gets each once, and a second run writes nothing`() {
        val w = wants()
        val first = CalendarPlan.plan(w, emptyList(), emptyMap(), emptySet(), emptyList(), now)
        assertEquals(3, first.filterIsInstance<CalendarPlan.Op.Insert>().size)
        val haves = w.mapIndexed { i, x -> have(x, i.toLong()) }
        val memory = w.associate { it.key to CalendarPlan.written(it) }
        assertTrue(CalendarPlan.plan(w, haves, memory, emptySet(), emptyList(), now).isEmpty())
    }

    @Test
    fun `his own copy of the CAT is not doubled`() {
        val his = CalendarEvent(9, "464 cat", ZonedDateTime.of(2026, 11, 18, 16, 0, 0, 0, zone), ZonedDateTime.of(2026, 11, 18, 18, 0, 0, 0, zone), false, null, "me")
        val ops = CalendarPlan.plan(wants(), emptyList(), emptyMap(), emptySet(), listOf(his), now)
        assertTrue(ops.none { it is CalendarPlan.Op.Insert && it.want.key == "work:a1" })
    }

    @Test
    fun `a class moved by the group moves Skye's event; one he moved himself is his`() {
        val w = wants()
        val cls = w[0]
        val written = CalendarPlan.Written(cls.title, CalendarPlan.startMs(cls) - 3_600_000L, CalendarPlan.endMs(cls) - 3_600_000L)
        // Skye wrote 09:00, the class is now 10:00, the event still says 09:00: Skye moves it.
        val ops = CalendarPlan.plan(listOf(cls), listOf(have(cls, 1, shift = -3_600_000L)), mapOf(cls.key to written), emptySet(), emptyList(), now)
        assertEquals(listOf(CalendarPlan.Op.Update(1, cls)), ops)
        // He dragged it to 11:00: his now, never touched.
        val his = CalendarPlan.plan(listOf(cls), listOf(have(cls, 1, shift = 3_600_000L)), mapOf(cls.key to CalendarPlan.written(cls)), emptySet(), emptyList(), now)
        assertEquals(listOf(CalendarPlan.Op.Hands(cls.key, "edited")), his)
        assertTrue(CalendarPlan.plan(listOf(cls), emptyList(), emptyMap(), setOf(cls.key), emptyList(), now).isEmpty())
    }

    @Test
    fun `one he deleted is not put back`() {
        val cls = wants()[0]
        assertEquals(listOf(CalendarPlan.Op.Hands(cls.key, "deleted")), CalendarPlan.plan(listOf(cls), emptyList(), mapOf(cls.key to CalendarPlan.written(cls)), emptySet(), emptyList(), now))
    }

    @Test
    fun `a cancelled class goes; what is over and what he edited stay`() {
        val cls = wants()[0]
        val memory = mapOf(cls.key to CalendarPlan.written(cls))
        assertEquals(listOf(CalendarPlan.Op.Delete(1, cls.key)), CalendarPlan.plan(emptyList(), listOf(have(cls, 1)), memory, emptySet(), emptyList(), now))
        val past = CalendarPlan.Have(2, "class:COSC 434:2026-11-05", "COSC 434", now.minusHours(5).toInstant().toEpochMilli(), now.minusHours(2).toInstant().toEpochMilli())
        assertTrue(CalendarPlan.plan(emptyList(), listOf(past), emptyMap(), emptySet(), emptyList(), now).isEmpty())
        val retitled = have(cls, 1, title = "472 with Dr K")
        assertEquals(listOf(CalendarPlan.Op.Hands(cls.key, "edited")), CalendarPlan.plan(emptyList(), listOf(retitled), memory, emptySet(), emptyList(), now))
    }

    @Test
    fun `the key is read back off the description`() {
        assertEquals("work:a1", CalendarPlan.keyIn("Added by Skye. Change or delete it and Skye leaves it alone.\n#skye work:a1"))
        assertEquals(null, CalendarPlan.keyIn("Added by Skye"))
    }
}
