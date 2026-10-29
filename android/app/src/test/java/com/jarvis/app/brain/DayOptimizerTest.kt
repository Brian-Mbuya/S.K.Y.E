package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedTask
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-08, Thursday noon, a free day at home: "no library, no gym, no nothing … what's the need for
 * prediction if it doesn't suggest to do something". The free time is offered a use, from his own record.
 */
class DayOptimizerTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val noon = ZonedDateTime.of(2026, 10, 8, 11, 50, 0, 0, zone)
    private val ms = { h: Int, m: Int -> noon.withHour(h).withMinute(m).toInstant().toEpochMilli() }

    private fun thursday(): JarvisContext {
        val library = Session(SessionKind.STUDY, ms(14, 43) - 86_400_000L, ms(18, 14) - 86_400_000L, 0.45, Provenance.INFERRED, listOf("at the library"), place = "LIBRARY")
        val movie = com.jarvis.app.sensors.RoutineItem("weekly:movie", "Movie Night", noon.withHour(18).withMinute(0), noon.withHour(20).withMinute(0), "SGT1")
        val sleep = com.jarvis.app.sensors.RoutineItem("sleep", "Sleep", noon.withHour(23).withMinute(45), null, null)
        val cat = CachedTask("t1", "COSC 464 CAT/test Tuesday", "there will be a cat", "pending", 0)
        return Fixtures.context(noon, place = "HOME", sessions = listOf(library), routineToday = listOf(movie, sleep), bedtime = java.time.LocalTime.of(23, 45))
            .copy(
                coursework = CourseworkBook.open(listOf(cat), emptyList(), noon.toLocalDate()),
                gymHabit = RoutineHabit(started = 5, missed = 1, startDelayMinutes = null, durationMinutes = 60, bestHour = 17),
            )
    }

    @Test
    fun `a free day is offered revision at the library and the gym at his hour`() {
        val ctx = thursday()
        assertEquals("the CAT title without a dash is coursework", 1, ctx.coursework.size)
        val s = DayOptimizer.suggest(ctx)
        val study = s.first { it.kind == "study" }
        assertEquals("Revise COSC 464 at the library or Hillside", study.title)
        assertEquals("LIBRARY", study.place)
        assertTrue(study.why, study.why.contains("library"))
        // Walk to the library first: 11:55 + 15 min, on the quarter hour.
        assertEquals(12, study.start.hour)
        assertEquals(15, study.start.minute)
        val gym = s.first { it.kind == "gym" }
        assertEquals(17, gym.start.hour)
        assertTrue(gym.end <= noon.withHour(18).withMinute(0))
        assertTrue(gym.why.contains("5 of 6"))
        // Never on top of each other, never over what holds the clock.
        assertTrue(s.zipWithNext().all { (a, b) -> !a.end.isAfter(b.start) })
    }

    @Test
    fun `what he took or turned down is not offered again, and a friday keeps its no-gym rule`() {
        val ctx = thursday()
        val first = DayOptimizer.suggest(ctx)
        val again = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(decided = first.map { it.id }.toSet()))
        assertTrue(again.isEmpty())
        val friday = ctx.copy(now = noon.plusDays(1), routine = ctx.routine.copy(dayRules = mapOf(java.time.DayOfWeek.FRIDAY to com.jarvis.app.sensors.DayRule(noGym = true))))
        assertTrue(DayOptimizer.suggest(friday).none { it.kind == "gym" })
    }

    @Test
    fun `the first suggestion is said as it comes up, not hours before and not while he is busy`() {
        val ctx = thursday()
        val s = DayOptimizer.suggest(ctx).first()
        val said = InterventionEngine.forSuggestion(s, ctx.copy(now = s.start.minusMinutes(10)))
        assertNotNull(said)
        assertTrue(said!!.title, said.title.startsWith("Free till"))
        assertEquals(listOf(InterventionAction.ACCEPT, InterventionAction.DISMISS), said.actions)
        assertNull(InterventionEngine.forSuggestion(s, ctx.copy(now = s.start.minusHours(3))))
    }
}
