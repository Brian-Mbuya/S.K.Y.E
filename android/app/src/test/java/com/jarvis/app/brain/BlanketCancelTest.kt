package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The feature check, 2026-10-27 (#8): "no classes this week" is every class in the week, not none and not one. */
class BlanketCancelTest {
    // His week as the phone knew it that night (weekday 0 = Monday).
    private val slots =
        listOf(
            CachedSlot("a", "c", "COSC 434", "", 0, "13:00", "16:00", null, "Africa/Nairobi"),
            CachedSlot("b", "c", "COSC 472", "", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
            CachedSlot("c", "c", "COSC 428", "", 2, "10:00", "13:00", "SRP B01C", "Africa/Nairobi"),
            CachedSlot("d", "c", "COSC 435", "", 2, "13:00", "16:00", null, "Africa/Nairobi"),
            CachedSlot("e", "c", "COSC 451", "", 4, "07:00", "10:00", null, "Africa/Nairobi"),
        )
    private val tuesday = LocalDate.of(2026, 10, 27)

    @Test
    fun `no classes this week cancels each class left this week`() {
        val out = ClassChanges.blanket("Guys no classes this week, lecturers are on strike", slots, tuesday, "CS Year 4 · rep")
        assertEquals(listOf("COSC 472" to tuesday, "COSC 428" to tuesday.plusDays(1), "COSC 435" to tuesday.plusDays(1), "COSC 451" to tuesday.plusDays(3)), out.map { it.unit to it.date })
        assertTrue(out.all { it.kind == ScheduleChange.Kind.CANCELLED && it.confidence < 0.8 })
    }

    @Test
    fun `tomorrow, next week, a named unit and a joke`() {
        assertEquals(listOf("COSC 428", "COSC 435"), ClassChanges.blanket("hakuna masomo kesho", slots, tuesday, "x").map { it.unit })
        assertEquals(listOf("COSC 434", "COSC 472", "COSC 428", "COSC 435", "COSC 451"), ClassChanges.blanket("No lectures next week", slots, tuesday, "x").map { it.unit })
        assertTrue("a named unit is detect's", ClassChanges.blanket("no class for COSC 428 this week", slots, tuesday, "x").isEmpty())
        assertTrue(ClassChanges.blanket("no classes this week jk", slots, tuesday, "x").isEmpty())
        assertTrue(ClassChanges.blanket("class this week as usual", slots, tuesday, "x").isEmpty())
    }
}
