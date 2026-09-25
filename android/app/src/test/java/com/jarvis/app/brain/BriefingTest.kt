package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.BatteryReading
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Jarvis says out loud (2026-09-25): templates over the context, written to be heard. */
class BriefingTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val slots =
        listOf(
            CachedSlot("a", "c", "COSC 461", "Nets", 1, "08:00", "10:00", "SRP R403", zone.id),
            CachedSlot("b", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", zone.id),
        )

    @Test
    fun `the morning brief is the day ahead, said to be heard`() {
        val now = ZonedDateTime.of(2026, 10, 6, 6, 32, 0, 0, zone)
        val cat = CachedAssessment("x", "COSC 472", "CAT", null, "2026-10-08", "10:00", null)
        val ctx = Fixtures.context(now, slots = slots, battery = BatteryReading(0, 35, false)).copy(deadlines = listOf(cat))
        assertEquals(
            "Good morning, sir. It's 6:32 am, Tuesday 6 October. 2 classes today: C O S C 4 6 1 at 8 am in S R P R 4 0 3, then C O S C 4 6 4 at 4 pm in S R P B 0 1 A. " +
                "C A T in C O S C 4 7 2 on Thursday. Phone at 35 percent; worth charging while you get ready.",
            Briefing.morning(ctx),
        )
        assertTrue(Briefing.morning(Fixtures.context(ZonedDateTime.of(2026, 10, 11, 8, 0, 0, 0, zone), slots = slots)).contains("No classes today."))
    }

    @Test
    fun `a status report is now and next`() {
        val now = ZonedDateTime.of(2026, 10, 6, 15, 22, 0, 0, zone)
        val event = ScheduleEngine.current(slots, now, "HOSTEL", now.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "HOSTEL" })!!
        val said = Briefing.status(Fixtures.context(now, slots = slots, nextClass = event, battery = BatteryReading(0, 60, true)))
        assertTrue(said, said.startsWith("It's 3:22 pm. Next, C O S C 4 6 4 at 4 pm in S R P B 0 1 A. Leave by "))
        assertFalse("charging: nothing to say about the battery", said.contains("percent"))
    }

    @Test
    fun `lines written for the screen are said as well as they can be`() {
        assertEquals("Time to leave. C O S C 4 6 4 at 4 pm, SRP B01A, 17 min from hostel.", Briefing.alert("Time to leave", "COSC 464 at 16:00, SRP B01A · 17 min from hostel."))
        assertEquals("Over budget by 240 shillings", Briefing.speakable("Over budget by KSh 240"))
        assertEquals("midday", Briefing.spokenTime(LocalTime.NOON))
        assertEquals("12:15 am", Briefing.spokenTime(LocalTime.of(0, 15)))
        assertEquals("S G T 1", Briefing.code("SGT1"))
        assertEquals("Library", Briefing.code("Library"))
    }
}
