package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.Sensors
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Saturday 10 October 2026, read off his phone (Brian: "does location mean nothing to him, I was at the gym, yet it
 * didn't register it … I'm at home, it's saying revise … gym 9am to 1pm on Saturdays yet I'm recommended 5pm … two
 * gym … any accidental hit and it's marked completed … just made plans with someone at 4pm"). Each test is one of
 * those, as it happened.
 */
class BrianSaturdayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val saturday = LocalDate.of(2026, 10, 10)
    private fun at(h: Int, m: Int = 0) = saturday.atTime(h, m).atZone(zone)
    private fun ms(h: Int, m: Int = 0) = at(h, m).toInstant().toEpochMilli()

    // --- where he is ---------------------------------------------------------------------------------

    private val gymSpot = NamedSpot("gym · you said", -0.3170, 37.6460, 80, "GYM")
    private val homeSpot = NamedSpot("home", -0.3300, 37.6500, 120, "HOME")
    private val atGym = Sensors.Fix(-0.3170, 37.6461, 20, ms(11, 0), "gps")

    @Test
    fun `at the gym on campus wifi, a sharp fix in the gym spot says gym - not campus`() {
        val r = PlaceResolver.resolve(ms(11, 0), "ChukaUniversity", mapOf("ChukaUniversity" to "CAMPUS"), atGym, listOf(gymSpot, homeSpot), "CAMPUS" to ms(10, 37))!!
        assertEquals("GYM", r.place)
        // His home's network is not overruled by a spot next door.
        val home = PlaceResolver.resolve(ms(13, 0), "Brian", mapOf("Brian" to "HOME"), atGym.copy(atMillis = ms(13, 0)), listOf(gymSpot, homeSpot), "HOME" to ms(12, 17))!!
        assertEquals("HOME", home.place)
    }

    @Test
    fun `his word that he is at the gym holds against campus wifi - it was "it remained at campus"`() {
        val rough = atGym.copy(accuracyM = 400)
        val r = PlaceResolver.resolve(ms(11, 0), "ChukaUniversity", mapOf("ChukaUniversity" to "CAMPUS"), rough, emptyList(), "CAMPUS" to ms(10, 37), said = "GYM" to ms(10, 55))!!
        assertEquals("GYM", r.place)
        // His home Wi-Fi does end it: he has gone home.
        val home = PlaceResolver.resolve(ms(12, 20), "Brian", mapOf("Brian" to "HOME"), rough.copy(atMillis = ms(12, 20)), emptyList(), "GYM" to ms(11, 50), said = "GYM" to ms(10, 55))!!
        assertEquals("HOME", home.place)
    }

    // --- the gym -------------------------------------------------------------------------------------

    private fun change(place: String, h: Int, m: Int) = EventRow(at = ms(h, m), type = EventType.PLACE_CHANGED, refId = place, context = null, outcome = null)
    private val today = listOf(change("CAMPUS", 10, 37), change("GYM", 11, 22), change("CAMPUS", 11, 58), change("HOME", 12, 17))

    @Test
    fun `half an hour at the gym is a gym day, ticked or not, and is said once`() {
        val pulse = listOf(11 * 60 + 30 to 142, 11 * 60 + 35 to 151, 9 * 60 to 70)
        assertEquals(setOf(saturday), GymConfirm.visitDays(today, zone, ms(13, 0), { pulse }, 80))
        // Passing it is not a visit.
        assertTrue(GymConfirm.visitDays(listOf(change("GYM", 14, 37), change("CAMPUS", 14, 38)), zone, ms(15, 0), { pulse }, 80).isEmpty())
        val (arrived, left) = GymConfirm.visitToday(today, ms(13, 0), zone, pulse, 80)!!
        val n = BodySense.gymLogged(at(13, 0), arrived, left, pulse)
        assertEquals("Gym done — 36 min", n.title)
        assertEquals("11:22–11:58 · pulse up to 151 · counted for today.", n.body)
        // Still there: said as it goes.
        val still = GymConfirm.visitToday(listOf(change("GYM", 11, 22)), ms(11, 50), zone, pulse, 80)!!
        assertNull(still.second)
    }

    private fun gymDay(now: ZonedDateTime, lastGym: LocalDate?) =
        DayOptimizer.suggest(
            Fixtures.context(now, place = "HOME", wake = LocalTime.of(8, 20), bedtime = LocalTime.of(2, 20))
                .copy(routine = Routine(enabled = true, gymOpen = mapOf(DayOfWeek.SATURDAY to (LocalTime.of(9, 0) to LocalTime.of(13, 0))))),
            extra = DayOptimizer.Inputs(lastGym = lastGym),
        ).filter { it.kind == "gym" }

    @Test
    fun `the gym is offered inside his Saturday hours - never at 17-00 - and not once he has been`() {
        val morning = gymDay(at(8, 30), lastGym = saturday.minusDays(5)).single()
        assertTrue("${morning.start}", !morning.start.toLocalTime().isBefore(LocalTime.of(9, 0)) && !morning.end.toLocalTime().isAfter(LocalTime.of(13, 0)))
        assertEquals("no gym since Mon", morning.why)
        // After 13:00 the gym is shut: no offer at all, rather than one at 17:00.
        assertTrue(gymDay(at(14, 0), lastGym = saturday.minusDays(5)).isEmpty())
        // Been today: nothing.
        assertTrue(gymDay(at(8, 30), lastGym = saturday).isEmpty())
        // And it is said out loud, not left as a card.
        assertEquals(Urgency.NORMAL, InterventionEngine.forSuggestion(morning, Fixtures.context(morning.start.minusMinutes(10), place = "HOME"))!!.urgency)
    }

    // --- one gym, not two ----------------------------------------------------------------------------

    private fun reminder(title: String, at: ZonedDateTime) = ReminderEventEntity("local:x", 1, "reminder", "reminders", at.toInstant().toEpochMilli(), title, "Reminder", true, "jarvis://today")

    @Test
    fun `a taken offer is on the day once, and its reminder goes when it is done`() {
        val pickBlock = RoutineItem("pick:gym:gym", "Gym", at(17), at(18), "GYM", "you took this")
        val r = reminder("Gym · gym", at(17))
        assertTrue(DayOptimizer.madeFor(r, "Gym", at(17).toInstant().toEpochMilli()))
        val ctx = Fixtures.context(at(13), place = "HOME", routineToday = listOf(pickBlock)).copy(reminders = listOf(r, reminder("Fill the form by 20:30", at(20))))
        val day = com.jarvis.app.ui.Headlines.upcoming(ctx)
        assertEquals(1, day.count { it.title.startsWith("Gym") })
        // The gym done, the block gone: its reminder is an orphan.
        val taken = listOf(DayOptimizer.Pick("gym:Gym:2026-10-10", "gym", "Gym", "GYM", at(17).toInstant().toEpochMilli(), at(18).toInstant().toEpochMilli()))
        assertEquals(listOf(r), DayOptimizer.orphans(listOf(r), taken, emptyList(), ms(13)))
        assertTrue(DayOptimizer.orphans(listOf(r), taken, listOf(pickBlock), ms(13)).isEmpty())
    }

    // --- revision ------------------------------------------------------------------------------------

    @Test
    fun `revision at the library is said as a trip while he is at home, and not once he is there`() {
        val revision = RoutineItem("revision", "Revision — COSC 434 for Mon · CATs in 22 days", at(12), at(14), "LIBRARY", null)
        val trip = InterventionEngine.forTrip(revision, "HOME", at(11, 45), at(11, 50))!!
        assertEquals("Revision at the library, 12:00", trip.title)
        assertEquals("Leave by 11:50 — you're at home.", trip.body)
        assertNull(InterventionEngine.forTrip(revision, "LIBRARY", at(11, 45), at(11, 50)))
        assertNull(InterventionEngine.forTrip(revision, "HOME", at(10, 0), at(11, 50)))
        // His word, stated once: revision is at the library.
        assertEquals("LIBRARY", com.jarvis.app.sensors.RoutineSeeds.stated20261010(Routine(enabled = true))!!.places["revision"])
    }

    @Test
    fun `a CAT long past due is not "no due date yet" - revision moves on and he is asked once if it went in`() {
        val task = CachedTask("t1", "COSC 434 — CAT (group project)", "", "pending", 0)
        val cat = CachedAssessment("a1", "COSC 434", "cat", "COSC 434 — CAT (group project)", "2026-10-05", "13:00:00", null)
        val open = CourseworkBook.open(listOf(task), listOf(cat), saturday)
        assertEquals(LocalDate.of(2026, 10, 5), open.single().due?.toLocalDate())
        assertNull(CourseworkBook.focus(open, saturday.atTime(9, 0)))
        // In his exam season revision readies his next class instead.
        val slots = listOf(CachedSlot("s1", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", zone.id))
        assertEquals("COSC 434 for Mon · CATs in 22 days", ExamSeason.revisionFocus(saturday, slots))
        val cards = CheckIns.cards(at(10), emptyList(), emptyMap(), emptySet(), overdue = mapOf(task.title to at(13).minusDays(5).toInstant().toEpochMilli()))
        assertEquals("Done: COSC 434 — CAT (group project)?", cards.single().title)
    }

    // --- the 4pm plan --------------------------------------------------------------------------------

    private fun line(text: String, group: Boolean, h: Int = 11, m: Int = 45) = MessageReader.Line("@michelle.kobe", "@michelle.kobe", text, ms(h, m), group)

    @Test
    fun `a time said to him one-to-one is plans he made - offered as a card`() {
        val units = setOf("COSC 434", "COSC 464")
        val plan = ChatRead.plan(line("Its from 4:00pm", group = false), units, at(11, 45))
        assertNotNull(plan)
        assertEquals(at(16).toLocalDateTime(), plan!!.at)
        // A group's time is the group rules' to read; a unit named is a class; a time gone is nothing; a price is not a time.
        assertNull(ChatRead.plan(line("Its from 4:00pm", group = true), units, at(11, 45)))
        assertNull(ChatRead.plan(line("COSC 464 is at 4pm", group = false), units, at(11, 45)))
        assertNull(ChatRead.plan(line("It was at 9am", group = false), units, at(11, 45)))
        assertNull(ChatRead.plan(line("It's 150 bob", group = false), units, at(11, 45)))
    }

    @Test
    fun `the plan card is a plan with that person - never a class, never "check the group", never renamed`() {
        val row =
            com.jarvis.app.data.local.ScheduleChangeRow(
                id = 44, unit = "With @michelle.kobe", kind = ScheduleChange.Kind.EVENT.name, date = "2026-10-10", time = "16:00", venue = null,
                source = "@michelle.kobe · @michelle.kobe", excerpt = "Its from 4:00pm", confidence = 0.5, status = "proposed", createdAt = ms(13, 47), decidedAt = null,
            )
        val card = InterventionEngine.forChange(row, at(14))
        assertEquals("With @michelle.kobe · today 16:00?", card.title)
        assertEquals("@michelle.kobe: “Its from 4:00pm” — add it to your day?", card.body)
        assertTrue(!Consequence.namedForChat(row))
        assertTrue(Consequence.fromDirectChat(row))
    }
}
