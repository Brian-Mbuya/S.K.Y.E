package com.jarvis.app.brain

import com.jarvis.app.ai.ChatPlans
import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines Skye missed on Wed 2 Dec 2026 (shortened, as they came). */
class MissedLines1202Test {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wednesday = LocalDate.of(2026, 12, 2)

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) =
        CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    private val slots = listOf(slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"), slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"))

    @Test
    fun `no COSC428 with a comma is today's class off`() {
        val c = ClassChanges.detect("EB1/CS/23: Lekenipl", "No COSC428, continue doing the project and prepare for a sit-in cat(will be done before going home, dates not confirmed)", slots, wednesday)
        assertNotNull(c)
        assertEquals(ScheduleChange.Kind.CANCELLED, c!!.kind)
        assertEquals("COSC 428", c.unit)
        assertEquals(wednesday, c.date)
    }

    @Test
    fun `no on its own before a unit's notes is not a cancellation`() {
        val c = ClassChanges.detect("EB1/CS/23: Lekenipl", "No cosc 428 notes yet, the lecturer will share", slots, wednesday)
        assertTrue(c == null || c.kind != ScheduleChange.Kind.CANCELLED)
    }

    @Test
    fun `a supervisor's project group is read for plans, a club is not`() {
        assertTrue(ChatPlans.workingGroup("Saif's group 4th year project", "Naomi Cs"))
        assertTrue(ChatPlans.workingGroup("Group 7", "Mr Saif"))
        assertFalse(ChatPlans.workingGroup("Chuka University Boxing Team.", "Zissman"))
        assertFalse(ChatPlans.workingGroup("COSC 434 GROUP WORK", "Mr Saif"))
        assertTrue(11 in ChatPlans.hoursSaid("Good morning, let's say around 11.30"))
    }

    @Test
    fun `the room is the last one the thread names`() {
        fun h(text: String) = com.jarvis.app.data.local.HeardMessage(id = text, convo = "saif", convoTitle = "Saif's group 4th year project", sender = "Mr Saif", text = text, at = 0L, group = true, kind = "FYI", summary = text)
        assertEquals("SRP L502", ChatPlans.room(listOf(h("My office SRP. R502"), h("My office SRP. L502"))))
        assertEquals(null, ChatPlans.room(listOf(h("Good morning, let's say around 11.30"))))
        assertEquals(null, ChatPlans.room(listOf(h("finish cosc 434 notes"))))
    }
}
