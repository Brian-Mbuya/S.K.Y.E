package com.jarvis.app.brain

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** His Friday, 2026-12-04: the exhibition from his calendar and from a group poster, one row; its name from the poster's link. */
class OneOfEachTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val fri = ZonedDateTime.of(2026, 12, 4, 8, 30, 0, 0, zone)

    @Test
    fun `the same start in the same building is one row, the calendar's name and the later end`() {
        val cal = DayPlan.Entry("calendar:1", DayPlan.Kind.EVENT, "ECCU Engineering Exhibition 2026", fri, fri.plusHours(1), place = "BSL001, Chuka University")
        val poster = DayPlan.Entry("event:99", DayPlan.Kind.CLASS, "Free entry", fri, fri.withHour(16).withMinute(30), place = "BSL 003")
        val one = DayPlan.oneOfEach(listOf(poster, cal))
        assertEquals(1, one.size)
        assertEquals("ECCU Engineering Exhibition 2026", one[0].title)
        assertEquals(16, one[0].end.hour)
    }

    @Test
    fun `two classes in different buildings at one time stay two`() {
        val a = DayPlan.Entry("a", DayPlan.Kind.CLASS, "COSC 451", fri, fri.plusHours(2), place = "BSL 303")
        val b = DayPlan.Entry("b", DayPlan.Kind.CLASS, "COSC 464", fri, fri.plusHours(2), place = "SRP B01A")
        assertEquals(2, DayPlan.oneOfEach(listOf(a, b)).size)
    }

    @Test
    fun `a ticket line is not the event's name`() {
        val poster = "🔗 ENGINEERING EXHIBITION DAY · Reserve your spot on … | ENGINEERING EXHIBITION DAY\n📅 Friday, December 4, 2026 · 8:30 AM - 4:30 PM\n📍 BSL 003\n🎟️ Free entry\n👉 Reserve your spot on CampusLink"
        val name = MessageText.headline(poster)
        assertEquals(true, name != null && name.contains("Exhibition", ignoreCase = true))
        assertNull(MessageText.headline("🎟️ Free entry"))
    }
}

class EventRangeTest {
    @Test
    fun `an event's own range sets its end`() {
        assertEquals(java.time.LocalTime.of(16, 30), ClassChanges.rangeEnd("📅 Friday, December 4, 2026 · 8:30 AM - 4:30 PM", java.time.LocalTime.of(8, 30)))
        assertEquals(java.time.LocalTime.of(21, 0), ClassChanges.rangeEnd("⏰ 7 - 9pm", java.time.LocalTime.of(19, 0)))
        assertNull(ClassChanges.rangeEnd("at 8:30 AM", java.time.LocalTime.of(8, 30)))
    }
}
