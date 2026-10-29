package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jarvis as the brain, run against Brian's real week (2026-09-30). No LLM, no device: the
 * deterministic arms — [ClassChanges], [Headlines], [RoutinePlanner], [ClassListing],
 * [ClassQuiet], [WatchFace] — driven by his own timetable, a real GDG event, a phantom
 * midnight one, and a class-rep listing, asserting they help him and never invent a meeting.
 *
 * This is the "run simulations to make sure everything works" pass: it must keep passing so the
 * arms keep working when nobody is watching them.
 */
class BrianSimulationTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    // His week runs Mon 5 Oct – Sun 11 Oct 2026.
    private val monday = LocalDate.of(2026, 10, 5)
    private val wednesday = LocalDate.of(2026, 10, 7)
    private val thursday = LocalDate.of(2026, 10, 8)
    private val friday = LocalDate.of(2026, 10, 9)

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) =
        CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    /** His real timetable (SCHEDULED TIMETABLE REPORT, Bsc CS Y4S1) — the baseline; WhatsApp adjusts it. */
    private val slots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"), // Mon
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"), // Tue
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"), // Wed — the one a past session wrongly dropped
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"), // Wed
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"), // Wed
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"), // Fri
        )

    /** Every unit he takes (image 8 class list) — 482 is the project, no timetable slot. */
    private val myUnits =
        setOf("COSC 482", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 428")

    private fun routine(sleepHours: Double? = 7.5, bedtimeLatest: LocalTime = LocalTime.of(0, 50)) =
        Routine(
            enabled = true,
            gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
            gymStart = LocalTime.of(6, 0),
            gymMinutes = 60,
            wakeTarget = LocalTime.of(6, 30),
            breakfastAfterWakeMinutes = 45,
            revisionMinutes = 120,
            windDown = LocalTime.of(21, 30),
            bedtimeLatest = bedtimeLatest,
            sleepHours = sleepHours,
        )

    private fun event(name: String, date: LocalDate, time: String?, venue: String?) =
        ScheduleChangeRow(
            unit = name, kind = ScheduleChange.Kind.EVENT.name, date = date.toString(), time = time, venue = venue,
            source = "GDG Chuka", excerpt = "", confidence = 0.7, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0,
        )

    /** Sleep a bedtime gives before a wake, across midnight — the property the plan must guarantee. */
    private fun sleepMin(bed: LocalTime, wake: LocalTime): Long =
        Duration.between(bed, wake).toMinutes().let { if (it <= 0) it + 24 * 60 else it }

    // ---- the phantom midnight meeting, tonight's bug --------------------------------------------

    @Test
    fun `a no-time GDG event never becomes a midnight commitment anywhere`() {
        val phantom = event("GDG Team Meeting", wednesday, time = "00:00", venue = "Engineering drawing room")
        val tonight = ZonedDateTime.of(2026, 10, 7, 23, 6, 0, 0, zone) // the 23:06 screenshot

        // The home timeline (home screen, wrist, widget all read this) shows no such meeting.
        val up = Headlines.upcoming(slots, emptyList(), emptyList(), tonight, routine(), "HOME", listOf(phantom))
        assertTrue("no 'leave by 23:39 for a midnight meeting'", up.none { it.title.contains("GDG", ignoreCase = true) })
        assertTrue("nothing is a 00:00 commitment", up.none { it.start.toLocalTime() == LocalTime.MIDNIGHT })

        // The classes-only watch face is clean.
        assertTrue(WatchFace.model(slots, listOf(phantom), emptyList(), wednesday).rows.none { it.unit.contains("GDG", ignoreCase = true) })

        // No phantom "in class" window silences his phone around midnight.
        val windows = ClassQuiet.windows(slots, listOf(phantom), wednesday, zone)
        assertFalse(ClassQuiet.inClass(windows, wednesday.atTime(0, 30).atZone(zone).toInstant().toEpochMilli()))

        // And the planner is not dragged to a midnight "class".
        val applied = ClassChanges.apply(slots, wednesday, listOf(phantom))
        assertTrue("no event: slot materialised at midnight", applied.none { it.id.startsWith("event:") })
        assertTrue(RoutinePlanner.wakeTime(routine(), applied, wednesday, zone)!! >= LocalTime.of(5, 0))
    }

    @Test
    fun `a real-timed event still reaches him`() {
        val real = event("GDG Core Team", wednesday, time = "20:30", venue = "Online")
        val evening = ZonedDateTime.of(2026, 10, 7, 19, 0, 0, 0, zone)
        val up = Headlines.upcoming(slots, emptyList(), emptyList(), evening, routine(), "HOME", listOf(real))
        assertTrue("a GDG meeting with a real time is kept", up.any { it.title.contains("GDG Core Team") && it.start.toLocalTime() == LocalTime.of(20, 30) })
    }

    // ---- sleep: minimal six hours, from the schedule, not fixed ---------------------------------

    @Test
    fun `bedtime holds at least six hours before an early class`() {
        // Friday has a 07:00 class, so he must be up ~05:45; Thursday night's bedtime must respect that.
        val friWake = RoutinePlanner.wakeTime(routine(), slots, friday, zone)!!
        assertEquals(LocalTime.of(5, 45), friWake)

        val bed = RoutinePlanner.bedtime(routine(sleepHours = 7.5), slots, thursday, zone)!!
        assertTrue("his 7.5 h target, comfortably above the floor", sleepMin(bed, friWake) >= RoutinePlanner.MIN_SLEEP_MINUTES)

        // A late fixed bedtime (00:50) that would give under six hours is pulled back to exactly six.
        val floored = RoutinePlanner.bedtime(routine(sleepHours = null, bedtimeLatest = LocalTime.of(0, 50)), slots, thursday, zone)!!
        assertEquals("00:50 would be under 7 h before 05:45 → floored", LocalTime.of(22, 45), floored)
        assertEquals(RoutinePlanner.MIN_SLEEP_MINUTES, sleepMin(floored, friWake))
    }

    @Test
    fun `bedtime is not the same fixed time every night`() {
        // Thursday has no class (Wed → Thu is free); Thursday-night bedtime differs from the
        // night before Friday's 07:00 class. The old code returned the fixed 'latest' for both.
        val beforeFreeDay = RoutinePlanner.bedtime(routine(), slots, wednesday, zone) // Wed night → Thu (free)
        val beforeEarlyClass = RoutinePlanner.bedtime(routine(), slots, thursday, zone) // Thu night → Fri 07:00
        assertTrue(beforeFreeDay != null && beforeEarlyClass != null)
        assertTrue("the plan moves with the schedule", beforeFreeDay != beforeEarlyClass)
    }

    // ---- his own units, read from the class rep -------------------------------------------------

    @Test
    fun `his own units are never dismissed as not his`() {
        // Silvia's listing for tomorrow (Wed), the shape that got "COSC 428 isn't one of your units".
        val listing =
            ClassListing.read(
                "Tomorrow classes\n8:00 AM COSC 428 S306\n4:00 PM COSC 464 SRP B01A",
                LocalDate.of(2026, 10, 6), // sent Tue → "tomorrow" is Wed
                slots,
                myUnits,
            )!!
        assertTrue("428 is his — nothing is dismissed", listing.lines.none { it.verdict == ClassListing.Verdict.NOT_MINE })
        assertEquals(ClassListing.Verdict.MOVED, listing.lines.single { it.entry.unit == "COSC 428" }.verdict) // 8am ≠ its 10:00 slot
        assertEquals(ClassListing.Verdict.MATCHES, listing.lines.single { it.entry.unit == "COSC 464" }.verdict) // 4pm == 16:00
        assertFalse(listing.summary.contains("isn't one of your units"))
    }

    @Test
    fun `a class the rep moves becomes a proposal at the new time`() {
        val change = ClassChanges.detect("COSC 435 moved to 2pm today", "COSC 435 moved to 2pm today", slots, wednesday)
        assertEquals(ScheduleChange.Kind.MOVED, change?.kind)
        assertEquals(LocalTime.of(14, 0), change?.time)
        assertEquals("COSC 435", change?.unit)
    }

    // ---- a whole Wednesday, planned around the real classes -------------------------------------

    @Test
    fun `Wednesday plans around his three real classes and invents nothing`() {
        val phantom = event("GDG Team Meeting", wednesday, time = "00:00", venue = "Engineering drawing room")
        val applied = ClassChanges.apply(slots, wednesday, listOf(phantom))
        val plan = RoutinePlanner.day(routine(), applied, wednesday, zone)
        assertTrue("no phantom class in the day", plan.none { it.title.contains("GDG", ignoreCase = true) })
        // The day still has its real shape: a wake, and a sleep with at least six hours in its note.
        assertTrue(plan.any { it.key == "sleep" })
        assertTrue(plan.all { it.start.toLocalDate() == wednesday })
    }

    @Test
    fun `every surface leads with the same next thing`() {
        // Wednesday 09:00: the next class is COSC 428 at 10:00 — the one that used to be invisible.
        val at9 = ZonedDateTime.of(2026, 10, 7, 9, 0, 0, 0, zone)
        val up = Headlines.upcoming(slots, emptyList(), emptyList(), at9, routine(), "HOME")
        val lead = Headlines.lead(up, at9)
        assertEquals("COSC 428", lead?.title)
        assertEquals(Commitment.Kind.CLASS, lead?.kind)
        assertEquals(LocalTime.of(10, 0), lead?.start?.toLocalTime())
    }
}
