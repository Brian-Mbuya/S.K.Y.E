package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One optimal day (2026-11-15): every open task gets a time, nothing overlaps, deadlines win the early slots, and a
 * skipped slot asks why and says what it costs.
 */
class DayPlanTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 16) // a Monday
    private fun at(h: Int, m: Int = 0): ZonedDateTime = day.atTime(h, m).atZone(zone)

    private val cls = DayPlan.of("class:COSC 464:$day", DayPlan.Kind.CLASS, "COSC 464", at(10), at(12), "CAMPUS")
    private val gym = DayPlan.Entry("routine:gym:$day", DayPlan.Kind.ROUTINE, "Gym", at(17), at(18))

    @Test
    fun everyOpenTaskGetsATimeAndNothingOverlaps() {
        val open = listOf(
            DayPlan.Open("t1", "Email the lecturer"),
            DayPlan.Open("t2", "Buy rice", place = "TOWN"),
            DayPlan.Open("t3", "COSC 434 — assignment", due = at(23, 59), minutes = 90, coursework = true),
        )
        val plan = DayPlan.build(listOf(cls, gym), open, at(8), at(21, 30))
        assertTrue(plan.unplaced.isEmpty())
        assertEquals(5, plan.entries.size)
        val sorted = plan.entries.sortedBy { it.start }
        for (i in 0 until sorted.size - 1) assertFalse("${sorted[i].title} overlaps ${sorted[i + 1].title}", sorted[i].overlaps(sorted[i + 1]))
        assertTrue(plan.entries.filter { it.placed }.all { it.why.isNotBlank() })
    }

    @Test
    fun theDeadlineTakesTheFirstFreeStretch() {
        val open = listOf(
            DayPlan.Open("chore", "Laundry", minutes = 60),
            DayPlan.Open("cat", "COSC 434 — CAT prep", due = at(23), minutes = 60, coursework = true),
        )
        val plan = DayPlan.build(listOf(cls), open, at(8), at(21))
        val cat = plan.entries.first { it.id == "cat" }
        val chore = plan.entries.first { it.id == "chore" }
        assertTrue(cat.start < chore.start)
        assertEquals(DayPlan.Kind.DEADLINE, cat.kind)
        assertTrue("a deadline today rings", cat.alarm)
        assertTrue(cat.why.contains("due today"))
    }

    @Test
    fun nothingIsPlacedInThePastOrOverAClass() {
        val plan = DayPlan.build(listOf(cls), listOf(DayPlan.Open("t", "Read notes", minutes = 120)), at(9, 30), at(21))
        val t = plan.entries.first { it.id == "t" }
        assertFalse(t.start.isBefore(at(9, 30)))
        assertFalse(t.overlaps(cls))
        // After the class, with time to walk away from it (2026-12-02).
        assertEquals(at(12, 15), t.start)
    }

    @Test
    fun aFullDaySaysWhyInsteadOfDroppingIt() {
        val wall = DayPlan.Entry("wall", DayPlan.Kind.EVENT, "Workshop", at(8), at(21))
        val plan = DayPlan.build(listOf(wall), listOf(DayPlan.Open("t", "Call mum")), at(8), at(21))
        assertEquals(1, plan.unplaced.size)
        assertTrue(plan.unplaced[0].why.isNotBlank())
    }

    @Test
    fun aSettledTaskIsNotPlacedAgain() {
        val plan = DayPlan.build(emptyList(), listOf(DayPlan.Open("t", "Call mum")), at(8), at(21), settled = setOf("t"))
        assertTrue(plan.entries.isEmpty())
        assertTrue(plan.unplaced.isEmpty())
    }

    @Test
    fun gamingHoursAreKeptFree() {
        val plan = DayPlan.build(emptyList(), listOf(DayPlan.Open("t", "Notes", avoidHours = setOf(8, 9))), at(8), at(21))
        assertEquals(10, plan.entries.single().start.hour)
    }

    @Test
    fun aClassInTwoHoursAndADeadlineTomorrowReachHome() {
        val plan = DayPlan.build(listOf(cls), emptyList(), at(8, 30), at(21))
        val items = Important.of(plan, listOf(Important.Deadline("cat", "COSC 472 — CAT", at(9).plusDays(1), "task-472")), at(8, 30))
        assertEquals(2, items.size)
        assertEquals("COSC 464", items.first().title)
        assertTrue(items.any { it.taskId == "task-472" })
        assertEquals(2, Important.marks(items, at(8, 30)).size + 1) // tomorrow's deadline is not on today's circle
    }

    @Test
    fun aDeadlineNextWeekStaysOffHome() {
        val items = Important.of(DayPlan.Plan(emptyList(), emptyList()), listOf(Important.Deadline("x", "Project", at(9).plusDays(6))), at(8))
        assertTrue(items.isEmpty())
    }

    @Test
    fun neverMoreThanThreeOnHome() {
        val ds = (1..6).map { Important.Deadline("d$it", "Thing $it", at(12 + it)) }
        assertEquals(Important.MAX, Important.of(DayPlan.Plan(emptyList(), emptyList()), ds, at(8)).size)
    }

    @Test
    fun aMissedSlotAsksWhyAndSaysTheCost() {
        val plan = DayPlan.build(listOf(cls), listOf(DayPlan.Open("cat", "COSC 434 — CAT prep", due = at(23), minutes = 60, coursework = true)), at(8), at(21))
        val slot = plan.entries.first { it.id == "cat" }
        val asks = FollowThrough.asks(plan, slot.end.plusMinutes(20), done = emptySet(), asked = emptySet(), facts = FollowThrough.Facts(freeBefore = mapOf("cat" to 30L)))
        val ask = asks.single()
        assertTrue(ask.title.contains("COSC 434"))
        assertTrue(ask.repercussion, ask.repercussion.contains("at risk"))
        assertEquals(FollowThrough.Why.entries.size, ask.answers.size)
    }

    @Test
    fun aDoneOrAnsweredSlotIsNotAskedAgain() {
        val plan = DayPlan.build(emptyList(), listOf(DayPlan.Open("t", "Notes")), at(8), at(21))
        val after = plan.entries.single().end.plusMinutes(10)
        assertTrue(FollowThrough.asks(plan, after, done = setOf("t"), asked = emptySet()).isEmpty())
        val id = FollowThrough.asks(plan, after, emptySet(), emptySet()).single().id
        assertTrue(FollowThrough.asks(plan, after, emptySet(), setOf(id)).isEmpty())
    }

    @Test
    fun nothingIsAskedAtNightOrInClassOrAboutAMeal() {
        val meal = DayPlan.Entry("routine:lunch:$day", DayPlan.Kind.ROUTINE, "Lunch", at(13), at(13, 30))
        val plan = DayPlan.Plan(listOf(meal, gym), emptyList())
        assertTrue(FollowThrough.asks(plan, at(13, 45), emptySet(), emptySet()).isEmpty())
        assertTrue(FollowThrough.asks(plan, at(18, 30), emptySet(), emptySet(), FollowThrough.Facts(quiet = true)).isEmpty())
        val g = FollowThrough.asks(plan, at(18, 30), emptySet(), emptySet(), FollowThrough.Facts(daysSinceGym = 5)).single()
        assertTrue(g.repercussion.contains("5 days"))
    }

    @Test
    fun anOverdueTaskOutranksAnOldOne() {
        val now = at(8)
        val overdue = DayPlan.Open("a", "A", due = now.minusHours(2))
        val old = DayPlan.Open("b", "B", firstSeen = now.minusDays(20))
        assertTrue(DayPlan.score(overdue, now) > DayPlan.score(old, now))
    }

    @Test
    fun theDayEndsAtWindDownAndNeverPastHalfTen() {
        assertEquals(at(21, 30), DayPlan.dayEnd(at(8), LocalTime.of(21, 30), null))
        // 2026-11-19: a wind-down after midnight (his stored 02:30 bed) no longer drags work to 00:30.
        assertEquals(at(22, 30), DayPlan.dayEnd(at(8), LocalTime.of(0, 30), null))
        assertEquals(at(22, 30), DayPlan.dayEnd(at(8), LocalTime.of(23, 45), LocalTime.of(2, 30)))
        // At 23:50 or 00:10 the day has no room left: nothing is offered to revise.
        assertEquals(at(23, 50), DayPlan.dayEnd(at(23, 50), null, LocalTime.of(2, 30)))
        assertEquals(at(0, 10), DayPlan.dayEnd(at(0, 10), LocalTime.of(21, 30), null))
        assertNotNull(DayPlan.dayEnd(at(8), null, null))
        assertNull(DayPlan.Plan(emptyList(), emptyList()).next(at(8)))
    }

    @Test
    fun aPinnedTaskKeepsItsSlotAsTheClockMoves() {
        val pins = mapOf("t" to (at(15) to at(15, 30)))
        val plan = DayPlan.build(emptyList(), listOf(DayPlan.Open("t", "Call mum")), at(9), at(21), pins = pins)
        assertEquals(at(15), plan.entries.single().start)
        // Once it is past it stays where it was, so the skipped slot can be asked about.
        val later = DayPlan.build(emptyList(), listOf(DayPlan.Open("t", "Call mum")), at(16), at(21), pins = pins)
        assertEquals(at(15), later.entries.single().start)
        assertEquals(1, FollowThrough.asks(later, at(16), emptySet(), emptySet()).size)
    }

    @Test
    fun aPinOverAClassIsPlacedAgain() {
        val pins = mapOf("t" to (at(10, 30) to at(11)))
        val plan = DayPlan.build(listOf(cls), listOf(DayPlan.Open("t", "Call mum")), at(9), at(21), pins = pins)
        assertFalse(plan.entries.first { it.id == "t" }.overlaps(cls))
    }

    // --- one voice, and answers that teach (2026-11-16) ---------------------------------------------------------

    private fun ask(id: String, stake: Int) = FollowThrough.Ask("followthrough:$id:$day", id, id, "Skipped: $id?", "What happened?", "It moves to tomorrow.", stake = stake)

    @Test
    fun oneAskAtATimeTheCostliestFirstAndNeverPastTheDailyBudget() {
        val asks = listOf(ask("laundry", 3), ask("cat", 0), ask("gym", 2))
        assertEquals("cat", FollowThrough.gate(asks, askedToday = 0)?.entryId)
        assertEquals("cat", FollowThrough.gate(asks, askedToday = FollowThrough.MAX_ASKS_PER_DAY - 1)?.entryId)
        assertNull(FollowThrough.gate(asks, askedToday = FollowThrough.MAX_ASKS_PER_DAY))
        assertNull(FollowThrough.gate(emptyList(), askedToday = 0))
    }

    @Test
    fun tooTiredMakesItShorterAndEarlierAndSaysSo() {
        val t = DayPlan.Open("t", "Read chapter 4", minutes = 30)
        val learned = FollowThrough.adjust(t, FollowThrough.Learned(FollowThrough.Why.TIRED, 20, day.minusDays(1)), day)
        assertEquals(20L, learned.minutes)
        assertEquals(18, learned.preferBefore)
        val plan = DayPlan.build(emptyList(), listOf(learned), at(8), at(21, 30))
        val e = plan.entries.single()
        assertTrue(e.start.hour < 18)
        assertTrue(e.why, e.why.contains("too tired at 20:00"))
    }

    @Test
    fun aLessonNeverCostsATaskItsPlaceInTheDay() {
        // Tired at 14:00 → tried before 12:00, but the morning is one long class: it still gets the afternoon.
        val morning = DayPlan.of("class:COSC 428:$day", DayPlan.Kind.CLASS, "COSC 428", at(9), at(12, 30), "CAMPUS")
        val t = FollowThrough.adjust(DayPlan.Open("t", "Read chapter 4"), FollowThrough.Learned(FollowThrough.Why.TIRED, 14, day), day)
        val plan = DayPlan.build(listOf(morning), listOf(t), at(9, 30), at(21, 30))
        assertTrue(plan.unplaced.isEmpty())
        assertEquals(at(12, 45), plan.entries.first { it.id == "t" }.start)
    }

    @Test
    fun noTimeLeavesRoomAfterIt() {
        // At 09:00, with a quarter hour to get there (2026-12-02): a half-hour task still just fits before it.
        val meeting = DayPlan.Entry("event:meeting", DayPlan.Kind.EVENT, "Group meeting", at(9), at(10))
        val plain = DayPlan.build(listOf(meeting), listOf(DayPlan.Open("t", "Call the landlord")), at(8), at(21, 30))
        assertEquals(at(8, 15), plain.entries.first { it.id == "t" }.start)
        val t = FollowThrough.adjust(DayPlan.Open("t", "Call the landlord"), FollowThrough.Learned(FollowThrough.Why.NO_TIME, 9, day), day)
        val plan = DayPlan.build(listOf(meeting), listOf(t), at(8), at(21, 30))
        assertEquals(at(10, 15), plan.entries.first { it.id == "t" }.start)
    }

    @Test
    fun anOldLessonIsForgottenAndOtherAnswersChangeNothing() {
        val t = DayPlan.Open("t", "Read chapter 4")
        assertEquals(t, FollowThrough.adjust(t, FollowThrough.Learned(FollowThrough.Why.TIRED, 20, day.minusDays(FollowThrough.LESSON_DAYS + 1)), day))
        assertEquals(t, FollowThrough.adjust(t, FollowThrough.Learned(FollowThrough.Why.FORGOT, 20, day), day))
        assertEquals(t, FollowThrough.adjust(t, null, day))
    }

    // 691, Tuesday evening (Brian: "the tasks left for today are so illogical"): after the gym, three hours of coursework
    // nothing was due for, at home, up to wind-down.
    private val project = DayPlan.Open("p", "Work on COSC 482 — open the computer system project 1", minutes = 60, coursework = true)
    private val group = DayPlan.Open("g", "Work on COSC 482 — group work", minutes = 60, coursework = true)
    private val assignment = DayPlan.Open("a", "Work on COSC 428 — assignment", due = at(23, 59).plusDays(9), minutes = 60, coursework = true)

    @Test
    fun anEveningIsNotFilledWithCourseworkThatCanWait() {
        val supper = DayPlan.Entry("routine:supper:$day", DayPlan.Kind.ROUTINE, "Supper", at(19), at(19, 30))
        val plan = DayPlan.build(listOf(supper), listOf(project, group, assignment), at(19, 27), at(21, 30))
        assertTrue(plan.entries.none { it.placed })
        assertEquals(3, plan.unplaced.size)
        assertTrue(plan.unplaced.all { it.why.isNotBlank() })
        // An old evening slot from before is let go, not kept.
        val kept = DayPlan.build(listOf(supper), listOf(assignment), at(19, 27), at(21, 30), pins = mapOf("a" to (at(20, 30) to at(21, 30))))
        assertTrue(kept.entries.none { it.placed })
    }

    @Test
    fun oneNotUrgentPieceADayInTheDaytimeAndTheNearestFirst() {
        val plan = DayPlan.build(listOf(cls), listOf(project, group, assignment), at(8), at(21, 30))
        val placed = plan.entries.filter { it.placed }
        assertEquals(1, placed.size)
        assertEquals("a", placed.single().id) // the dated one before the undated ones
        assertFalse(placed.single().end.isAfter(at(19)))
        assertEquals(2, plan.unplaced.size)
    }

    @Test
    fun workDueTomorrowStillGetsTheEvening() {
        val soon = DayPlan.Open("s", "Work on COSC 464 — assignment", due = at(9).plusDays(1), minutes = 60, coursework = true)
        val plan = DayPlan.build(emptyList(), listOf(soon, group), at(19, 30), at(21, 30))
        assertEquals(listOf("s"), plan.entries.filter { it.placed }.map { it.id })
    }
}
