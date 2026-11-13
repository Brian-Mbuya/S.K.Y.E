package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A forwarded meeting invite is the class, held online, never a CAT (2026-11-13). On 12 Nov the class group forwarded
 * the conference invite for COSC 451, Friday 07:30; it became "COSC 451 CAT/test Friday 07:30" on his list, and the
 * class was not on his day. The lines here are made up in the same shape; his own are not kept in the repo.
 */
class MeetingInviteTest {
    private val thursday = LocalDate.of(2026, 11, 12)
    private val friday = thursday.plusDays(1)
    private val slots =
        listOf(
            CachedSlot("m", "c1", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"),
            CachedSlot("f", "c4", "COSC 451", "ADB", 4, "07:00", "10:00", null, "Africa/Nairobi"),
        )

    private fun detect(text: String) = ClassChanges.detect("CS Year 4", text, slots, thursday)

    private fun isClass(c: ScheduleChange) = c.kind == ScheduleChange.Kind.MOVED || c.kind == ScheduleChange.Kind.EXTRA

    @Test
    fun `the conference's own invite is the class at the time it gives`() {
        val invite =
            listOf(
                "Web Conference - Join Meeting: COSC 451 ADVANCED DATABASE",
                "You are invited to a Web Conferencing Meeting.",
                "Meeting Name: COSC 451 ADVANCED DATABASE",
                "Summary: RELATIONAL ALGEBRA",
                "When: Fri Nov 13 07:30:00 2026",
                "To join the meeting: https://conference.example/abc/",
                "Please test your audio before you join.",
            ).joinToString("\n")
        val c = detect(invite)!!
        assertTrue(c.kind.name, isClass(c))
        assertEquals("COSC 451", c.unit)
        assertEquals(friday, c.date)
        assertEquals(LocalTime.of(7, 30), c.time)
    }

    @Test
    fun `the rep's line under it says the same class`() {
        val c = detect("Cosc 451 tomorrow we use this link from 7:30")!!
        assertTrue(c.kind.name, isClass(c))
        assertEquals(friday, c.date)
        assertEquals(LocalTime.of(7, 30), c.time)
    }

    @Test
    fun `a CAT sent with a link is still a CAT`() {
        val c = detect("COSC 451 CAT tomorrow 8am, join the meeting with this link")!!
        assertEquals(ScheduleChange.Kind.ASSESSMENT, c.kind)
    }
}
