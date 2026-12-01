package com.jarvis.app.brain

import com.jarvis.app.ai.Advisor
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.sensors.RoutineItem
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-09, Brian: "still no gym and library or just going out, what's the prediction and recommendation
 * doing … what is the purpose of prediction if it can't tell me what I want to do before I say it".
 */
class OffersTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 9, 13, 0, 0, 0, zone) // a Friday
    private fun at(h: Int, m: Int = 0) = now.withHour(h).withMinute(m)
    private val ms = { h: Int -> at(h).toInstant().toEpochMilli() }

    private fun day(revision: Boolean): JarvisContext {
        val sleep = RoutineItem("sleep", "Sleep", at(23, 45), null, null)
        val items = listOfNotNull(RoutineItem("revision", "Revision — COSC 464 CAT", at(14), at(16), null).takeIf { revision }, sleep)
        val cat = CachedTask("t1", "COSC 464 CAT/test Tuesday", "", "pending", 0)
        return Fixtures.context(now, place = "HOME", routineToday = items, bedtime = LocalTime.of(23, 45))
            .copy(coursework = CourseworkBook.open(listOf(cat), emptyList(), now.toLocalDate()))
            // He goes to a gym (Saturdays in his routine): the gym is offered only to someone who does (2026-12-01).
            .let { c -> c.copy(routine = c.routine.copy(gymDays = setOf(java.time.DayOfWeek.SATURDAY))) }
    }

    @Test
    fun `no gym anywhere - none is offered`() {
        val c = Fixtures.context(now, place = "HOME", bedtime = LocalTime.of(23, 45))
        assertTrue(DayOptimizer.suggest(c, extra = DayOptimizer.Inputs(lastGym = null, rainNext3h = 10)).none { it.kind == "gym" })
    }

    @Test
    fun `no gym on record - it is still offered, late afternoon, saying so`() {
        val s = DayOptimizer.suggest(day(revision = false), extra = DayOptimizer.Inputs(lastGym = null, rainNext3h = 10))
        val gym = s.single { it.kind == "gym" }
        assertEquals(17, gym.start.hour)
        assertEquals("no gym on record yet", gym.why)
        // Trained yesterday: not today.
        val trained = DayOptimizer.suggest(day(revision = false), extra = DayOptimizer.Inputs(lastGym = now.toLocalDate().minusDays(1)))
        assertTrue(trained.none { it.kind == "gym" })
        val week = DayOptimizer.suggest(day(revision = false), extra = DayOptimizer.Inputs(lastGym = LocalDate.of(2026, 10, 1)))
        assertEquals("no gym in 8 days", week.single { it.kind == "gym" }.why)
        // His own gym habit already on the day: no second gym offered beside it (2026-10-12, the emulator's HOME:
        // NOW "Gym 16:07–17:07" and SUGGESTED "17:30 Gym · no gym on record yet").
        val withHabit = day(revision = false).let { c -> c.copy(routineToday = c.routineToday + RoutineItem("habit:gym", "Gym", at(16), at(17), null)) }
        assertTrue(DayOptimizer.suggest(withHabit, extra = DayOptimizer.Inputs(lastGym = null, rainNext3h = 10)).none { it.kind == "gym" })
    }

    @Test
    fun `home since the morning - the planned revision is offered at the library, and a walk`() {
        val ctx = day(revision = true)
        val s = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(homeSince = ms(7), rainNext3h = 10, lastGym = now.toLocalDate()))
        val library = s.single { it.kind == "study" }
        assertEquals("Revise COSC 464 at the library or Hillside", library.title)
        assertEquals("LIBRARY", library.place)
        assertEquals(at(14), library.start)
        assertEquals(at(16), library.end)
        assertTrue(library.why, library.why.contains("home 6 h"))
        assertTrue(s.any { it.kind == "walk" && it.why.startsWith("home 6 h") })
        // Raining: nobody is sent out.
        val wet = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(homeSince = ms(7), rainNext3h = 90, lastGym = now.toLocalDate()))
        assertTrue(wet.none { it.kind == "walk" || it.kind == "study" })
    }

    @Test
    fun `at the library, or after a long sitting, no sitting is offered`() {
        // 2026-10-09: five hours at the library, "Revise COSC 464" offered every quarter hour.
        val there = day(revision = false).copy(place = "LIBRARY")
        assertTrue(DayOptimizer.suggest(there, extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).none { it.kind == "study" })
        val sat = Session(SessionKind.STUDY, ms(9), ms(11), 0.6, Provenance.INFERRED, listOf("study apps"))
        assertTrue(DayOptimizer.suggest(day(revision = false).copy(sessions = listOf(sat)), extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).none { it.kind == "study" })
        assertTrue(DayOptimizer.suggest(day(revision = false), extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).any { it.kind == "study" })
    }

    @Test
    fun `where he usually goes next is offered before he says it`() {
        val ctx = day(revision = false).copy(nextPlace = Predictor.PlacePrediction("LIBRARY", 0.6, 9, listOf("Fri afternoons")))
        val s = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(lastGym = now.toLocalDate()))
        // The study offer already goes to the library; a separate "off to the library" is not added on top.
        assertTrue(s.any { it.kind == "study" && it.place == "LIBRARY" })
        assertTrue(s.none { it.kind == "place" })
        val town = day(revision = false).copy(nextPlace = Predictor.PlacePrediction("TOWN", 0.5, 7, emptyList(), when_ = "on weekday afternoons"), coursework = emptyList())
        val offer = DayOptimizer.suggest(town, extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).single { it.kind == "place" }
        assertEquals("Off to the town", offer.title)
        assertEquals("you often go on weekday afternoons (50%)", offer.why)
        // A guess resting on every move at any hour says nothing about now (2026-10-09: "when have I even gone to
        // the library at this time"), and a place predictor right 32 times in 109 has not earned an offer.
        val untimed = town.copy(nextPlace = Predictor.PlacePrediction("TOWN", 0.5, 7, emptyList()))
        assertTrue(DayOptimizer.suggest(untimed, extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).none { it.kind == "place" })
        val poor = town.copy(predictionAccuracy = listOf(Accuracy(PredictionKind.PLACE, 32, 109, null)))
        assertTrue(DayOptimizer.suggest(poor, extra = DayOptimizer.Inputs(lastGym = now.toLocalDate())).none { it.kind == "place" })
    }

    @Test
    fun `nothing is offered in the night, and nothing is placed in it`() {
        // 04:31 Friday, asleep with the screen lit: "05:00 Off to the campus" was offered (2026-10-09).
        val night = ZonedDateTime.of(2026, 10, 9, 4, 31, 0, 0, zone)
        val ctx =
            Fixtures.context(night, place = "HOME", wake = LocalTime.of(5, 45), bedtime = LocalTime.of(23, 45), nextPlace = Predictor.PlacePrediction("CAMPUS", 0.47, 9, emptyList()))
                .let { c -> c.copy(routine = c.routine.copy(gymDays = setOf(java.time.DayOfWeek.SATURDAY))) }
        assertEquals(RoutineState.SLEEP_WINDOW, ctx.state)
        assertTrue(DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(lastGym = null)).isEmpty())
        // Up at 05:50: the day's offers start at the wake, never before it, and end before bed.
        val morning = ctx.copy(now = night.withHour(5).withMinute(50))
        val s = DayOptimizer.suggest(morning, windows = listOf(Advisor.Window(night.withHour(3), night.withHour(23).withMinute(59))), extra = DayOptimizer.Inputs(lastGym = null))
        assertTrue(s.isNotEmpty())
        assertTrue(s.all { !it.start.isBefore(morning.now) && !it.end.isAfter(night.withHour(23).withMinute(15)) })
    }

    @Test
    fun `a block moved by hand starts where he put it and keeps its length`() {
        val gym = RoutineItem("pick:gym:gym", "Gym", at(17), at(18), "GYM", "you took this")
        val moved = PlanMoves.apply(listOf(gym), mapOf("pick:gym:gym" to LocalTime.of(18, 30))).single()
        assertEquals(at(18, 30), moved.start)
        assertEquals(at(19, 30), moved.end)
        assertEquals("moved by you · you took this", moved.note)
    }
}
