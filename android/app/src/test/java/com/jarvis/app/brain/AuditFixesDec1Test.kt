package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 30 Nov audit's bugs, pinned (build 747). */
class AuditFixesDec1Test {
    /** GYM, ROTARACT and HOSTEL share access points: a one-point lead names nothing; a clear lead does. */
    @Test fun wifiPrintNeedsAClearLead() {
        val book =
            mapOf(
                "GYM" to (1..6).associate { "ap$it" to 5 },
                "HOSTEL" to (3..8).associate { "ap$it" to 5 },
            )
        // ap1..ap6 seen: GYM 6, HOSTEL 4 — not twice, not 4 more.
        assertNull(WifiPrints.match(book, null, (1..6).map { "ap$it" }))
        // Only GYM's own: GYM 2? below the overlap; add more of its own.
        val gymOnly = book + ("GYM" to (1..12).associate { "ap$it" to 5 })
        assertEquals("GYM", WifiPrints.match(gymOnly, null, (1..12).map { "ap$it" }))
    }

    /** A print holds five minutes like a spot; a joined network stays quick. */
    @Test fun printHoldsLikeASpot() {
        assertEquals(PlaceDwell.DWELL_MS, PlaceDwell.dwellFor("print", null))
        assertEquals(PlaceDwell.WIFI_DWELL_MS, PlaceDwell.dwellFor("wifi", null))
    }

    /** At 01:58 the watch's half-synced night is not "last night"; at 07:00 the phone's is. */
    @Test fun noLastNightBeforeMorning() {
        val sun = LocalDate.of(2026, 11, 29)
        val watch = listOf(SleepNight(sun, LocalTime.of(22, 41), LocalTime.of(1, 34), 147))
        assertTrue(BodySense.nights(watch, emptyList(), emptyList(), sun.atTime(1, 58)).none { it.date == sun })
        val phone = listOf(SleepNight(sun, LocalTime.of(5, 5), LocalTime.of(10, 32), 313))
        assertEquals(313, BodySense.nights(watch, emptyList(), phone, sun.atTime(11, 0)).last().minutes)
    }

    /** COSC 472 moved to Tue 10:30 on Monday: the week's slots carry it, so tomorrow's wake is not built off 07:00. */
    @Test fun weekCarriesTomorrowsMove() {
        val mon = LocalDate.of(2026, 11, 30)
        val slot = CachedSlot("s1", "c", "COSC 472", "Systems", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi")
        val moved = ScheduleChangeRow(id = 93, unit = "COSC 472", kind = ScheduleChange.Kind.MOVED.name, date = "2026-12-01", time = "10:30", venue = null, source = "EB1/CS/23", excerpt = "", confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        assertEquals("07:00", ClassChanges.apply(listOf(slot), mon, listOf(moved)).single().startTime)
        assertEquals("10:30", ClassChanges.applyWeek(listOf(slot), mon, listOf(moved)).single { it.weekday == 1 }.startTime)
    }
}
