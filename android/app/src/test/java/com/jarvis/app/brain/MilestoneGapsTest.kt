package com.jarvis.app.brain

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.places.Geofences
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.RoutineSeeds
import com.jarvis.app.ui.DismissedBook
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The repair-notes gaps closed on 2026-10-08: G (the learned gym hour), short stops, dismissals that stay gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MilestoneGapsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 10, 12)
    private val routine =
        Routine(enabled = true, gymDays = DayOfWeek.entries.toSet(), gymStart = LocalTime.of(6, 0), gymMinutes = 60, revisionMinutes = 120, sleepHours = 6.0)
            .let { RoutineSeeds.stated20261007(it)!! }
    private val cosc451 = CachedSlot("f", "c", "COSC 451", "AI", 0, "07:00", "10:00", "BSR401", "Africa/Nairobi")

    @Test
    fun `G - a free day's gym sits at the hour he really goes, a class day keeps the plan`() {
        val learned = routine.copy(gymLearned = LocalTime.of(17, 30))
        assertEquals(LocalTime.of(17, 30), RoutinePlanner.gymWindow(learned, emptyList(), monday, zone)?.first)
        // A 07:00–10:00 class: the plan works round the class from the routine's 06:00, not the free-day hour.
        assertEquals(LocalTime.of(10, 15), RoutinePlanner.gymWindow(learned, listOf(cosc451), monday, zone)?.first)
        // Nothing learned yet: the routine's own hour, as before.
        assertEquals(LocalTime.of(6, 0), RoutinePlanner.gymWindow(routine, emptyList(), monday, zone)?.first)
    }

    @Test
    fun `G - the learned hour survives a restart and ignores nonsense`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertNull(GymLearned.read(ctx))
        GymLearned.write(ctx, LocalTime.of(17, 30))
        assertEquals(LocalTime.of(17, 30), GymLearned.read(ctx))
        GymLearned.write(ctx, LocalTime.of(3, 0))
        assertEquals(LocalTime.of(17, 30), GymLearned.read(ctx))
    }

    @Test
    fun `fences go round the places an errand waits on, and only those`() {
        val market = NamedSpot("Naivas Chuka", -0.33, 37.65, 60, "MARKET")
        val library = NamedSpot("Library", -0.32, 37.66, 150, "LIBRARY")
        val home = NamedSpot("Home", -0.31, 37.64, 150, "HOME")
        val spots = listOf(market, library, home)
        assertEquals(listOf(market), Geofences.wanted(spots, listOf("MARKET", null)))
        assertEquals(listOf(home), Geofences.wanted(spots, listOf("LEAVE:HOME")))
        assertEquals(listOf(library), Geofences.wanted(spots, listOf("library")))
        assertTrue(Geofences.wanted(spots, listOf(null)).isEmpty())
        // Every place he has is fenced too (2026-10-22: arrivals were noticed a tick or two late), errands' places first.
        assertEquals(listOf(home, market, library), Geofences.wanted(spots, listOf("LEAVE:HOME"), everyPlace = true))
        // A 60 m spot is fenced at 100 m: smaller fences miss indoors.
        assertTrue(Geofences.signature(listOf(market)).endsWith(":100"))
        assertEquals(Geofences.signature(listOf(market, library)), Geofences.signature(listOf(library, market)))
    }

    @Test
    fun `a dismissed card stays gone after a restart, for two days`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val t = 1_760_000_000_000L
        DismissedBook.add(ctx, "proposal:42", t)
        assertTrue("proposal:42" in DismissedBook.load(ctx, t + 60_000))
        assertFalse("proposal:42" in DismissedBook.load(ctx, t + 3L * 24 * 60 * 60_000))
    }

    private val at = { h: Int, m: Int -> monday.atTime(h, m).atZone(zone) }

    @Test
    fun `R - revision sat early is done, and its evening slot is free for what slipped`() {
        val revision = com.jarvis.app.sensors.RoutineItem("revision", "Revision", at(18, 0), at(20, 0), null)
        val laundry = com.jarvis.app.sensors.RoutineItem("chore:laundry", "Laundry", at(13, 0), at(15, 30), null)
        val (items, moves) = AdaptivePlan.replan(listOf(laundry, revision), emptyList(), at(16, 0), setOf("revision"), LocalTime.of(22, 0))
        assertTrue("revision gone: $items", items.none { it.key == "revision" })
        // The slipped chore gets its whole 2.5 h at once: nothing holds 18:00 any more.
        assertEquals(LocalTime.of(16, 0), moves.single().toStart)
        assertEquals(at(18, 30), items.single { it.key == "chore:laundry" }.end)
        // Not done: it keeps its slot.
        assertTrue(AdaptivePlan.replan(listOf(revision), emptyList(), at(16, 0), emptySet(), LocalTime.of(22, 0)).first.any { it.key == "revision" })
    }

    @Test
    fun `Q - a message that moves today's class moves the plan with it`() {
        fun row(time: String) =
            com.jarvis.app.data.local.ScheduleChangeRow(id = 1, unit = "COSC 451", kind = ScheduleChange.Kind.MOVED.name, date = monday.toString(), time = time, venue = null, source = "x", excerpt = "x", confidence = 0.8, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        val before = RoutinePlanner.gymWindow(routine, listOf(cosc451), monday, zone)
        val moved = ClassChanges.apply(listOf(cosc451), monday, listOf(row("14:00")))
        assertEquals("14:00", moved.single().startTime)
        val after = RoutinePlanner.gymWindow(routine, moved, monday, zone)
        // 07:00 class: the gym waits till after it; moved to 14:00, the 06:00 gym fits before it.
        assertEquals(LocalTime.of(10, 15), before?.first)
        assertEquals(LocalTime.of(6, 0), after?.first)
    }

    @Test
    fun `online means no travel - join, never leave, never missed for not being in a room`() {
        val meet = CachedSlot("m", "c", "COSC 434", "SE", 0, "09:00", "11:00", "Google Meet", "Africa/Nairobi")
        val slot = ScheduleEngine.today(listOf(meet), at(8, 0)).single()
        val early = ScheduleEngine.resolve(slot, at(8, 50), "HOME", null, emptyList(), emptyMap(), null, 20)
        assertEquals(ClassState.PREPARE, early.state)
        assertEquals(at(9, 0), early.leaveAt)
        assertEquals("Join COSC 434 at 09:00", InterventionEngine.forClass(early, "HOME", at(8, 50))?.title)
        val during = ScheduleEngine.resolve(slot, at(9, 30), "HOME", null, emptyList(), emptyMap(), null, 20)
        assertEquals(ClassState.IN_CLASS, during.state)
        assertTrue(Links.online("Zoom"))
        assertTrue(Links.online("https://meet.google.com/abc"))
        assertFalse(Links.online("BSR 401"))
        assertFalse("a room called Teamsville is not a call", Links.online("Teamsville Hall"))
    }

    @Test
    fun aLateChatMeetingWithNoPlaceGetsNoTrip() {
        val z = java.time.ZoneId.of("Africa/Nairobi")
        fun t(h: Int) = java.time.LocalDate.of(2026, 11, 16).atTime(h, 0).atZone(z)
        // "COSC 482 group meeting 22:00" had "leave 21:47 for campus" (2026-11-16).
        assertTrue(Links.noTrip(null, t(22), optional = true))
        assertTrue(Links.noTrip("", t(5), optional = true))
        assertTrue(Links.noTrip("Zoom", t(10), optional = false))
        assertFalse("a daytime event may well be somewhere", Links.noTrip(null, t(14), optional = true))
        assertFalse("a class is never guessed at", Links.noTrip(null, t(22), optional = false))
        assertFalse("a named place is a place", Links.noTrip("Hillside", t(22), optional = true))
    }
}
