package com.jarvis.app.ai

import com.jarvis.app.brain.Fixtures
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.RoutineSeeds
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Repair notes M2, decision provenance (2026-10-08): every placed block says why, recorded when it was placed. */
class WhyTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val sunday = LocalDate.of(2026, 10, 11)
    private val monday = sunday.plusDays(1)
    private val saturday = sunday.minusDays(1)
    private val routine =
        Routine(enabled = true, gymDays = emptySet(), revisionMinutes = 120, sleepHours = 6.0)
            .let { RoutineSeeds.stated20261007(it)!! }
    private val cosc451 = CachedSlot("f", "c", "COSC 451", "AI", 0, "07:00", "10:00", "BSR401", "Africa/Nairobi")

    @Test
    fun `the wake says what set it - a class, an alarm, a protected morning, nothing early`() {
        assertEquals("COSC 451 at 07:00", RoutinePlanner.wakeReason(routine, listOf(cosc451), monday, zone))
        assertEquals("your alarm", RoutinePlanner.wakeReason(routine, listOf(cosc451), monday, zone, alarm = LocalTime.of(6, 0)))
        assertEquals("Saturday mornings are yours — not before 07:00", RoutinePlanner.wakeReason(routine, emptyList(), saturday, zone, usual = LocalTime.of(5, 0)))
        assertEquals("nothing early — when you usually get up", RoutinePlanner.wakeReason(routine, emptyList(), monday.plusDays(1), zone, usual = LocalTime.of(8, 30)))
    }

    @Test
    fun `sunday night's sleep says it is for monday's class`() {
        val day = RoutinePlanner.day(routine, listOf(cosc451), sunday, zone, usualWake = LocalTime.of(8, 0))
        val sleep = day.single { it.key == "sleep" }
        assertTrue(sleep.note, sleep.note!!.contains("up at 05:45 for COSC 451 at 07:00"))
    }

    @Test
    fun `a revision block says why it sits where it does`() {
        val day = RoutinePlanner.day(routine, emptyList(), monday, zone, focus = "COSC 434 (CAT in 3 days)", usualWake = LocalTime.of(8, 0))
        val revision = day.single { it.key == "revision" }
        assertTrue(revision.note, revision.note!!.startsWith("the best free stretch"))
        val habit = RoutinePlanner.day(routine, emptyList(), monday, zone, focus = "COSC 434", revisionAt = LocalTime.of(14, 0), usualWake = LocalTime.of(8, 0)).single { it.key == "revision" }
        assertEquals("when you usually revise", habit.note)
    }

    @Test
    fun `why is answered from the reason recorded, and the moment as read`() {
        val now = monday.atTime(15, 0).atZone(zone)
        val revision = RoutineItem("revision", "Revision — COSC 434 CAT Thu", now.withHour(18), now.withHour(20), null, note = "moved to 18:00 — still at church")
        val movie = RoutineItem("habit:watch_a_movie", "Watch a movie", now.withHour(22), now.withHour(23), null, note = "every day")
        val ctx = Fixtures.context(now, routineToday = listOf(revision, movie), wake = LocalTime.of(8, 0))
        assertEquals("Revision — COSC 434 CAT Thu is at 18:00 — moved to 18:00 — still at church.", Why.answer(ctx, "why is revision at 6?"))
        assertEquals("Watch a movie is at 22:00 — every day.", Why.answer(ctx, "why is the movie at 10"))
        assertTrue(Why.answer(ctx, "why no gym today?")!!.contains("gym day"))
        assertNull("not a why question", Why.answer(ctx, "when is revision"))
    }

    @Test
    fun `why wake me at 5 45 is a question, never a new alarm`() {
        val c = CaptureParser.parse("why wake me at 5:45", monday)
        assertTrue(Ask.isForBrain("why wake me at 5:45", c))
    }

    @Test
    fun `free day gym says it is the learned hour`() {
        val r = routine.copy(gymDays = DayOfWeek.entries.toSet(), gymStart = LocalTime.of(6, 0), gymMinutes = 60, gymLearned = LocalTime.of(17, 0))
        val gym = RoutinePlanner.day(r, emptyList(), monday, zone, usualWake = LocalTime.of(8, 0)).single { it.key == "gym" }
        assertEquals(LocalTime.of(17, 0), gym.start.toLocalTime())
        assertEquals("no class today — when you usually train", gym.note)
    }
}
