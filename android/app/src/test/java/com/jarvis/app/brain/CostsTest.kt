package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What his choices cost, measured, with what each line rests on (2026-09-28). */
class CostsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 9, 30, 21, 0, 0, 0, zone)
    private fun day(n: Long) = now.toLocalDate().minusDays(n)

    private fun week(classes: ClassWeek? = null, gym: BlockWeek? = null, revision: BlockWeek? = null) =
        WeekReview(now.toLocalDate().minusDays(3), now.toLocalDate(), classes, gym, revision, null, null)

    @Test
    fun `the hours he should sleep, and what tonight asks of him`() {
        assertEquals("Sleep 7 h 30 m: in bed by 22:45 for 06:15.", Costs.sleepPlan(7.5, LocalTime.of(22, 45), LocalTime.of(6, 15)))
        // He never said: the usual advice, said as advice.
        assertTrue(Costs.sleepPlan(null, null, LocalTime.of(6, 0))!!.contains("the usual advice: 7–9 h"))
        // A bedtime that cannot give it says so.
        assertTrue(Costs.sleepPlan(8.0, LocalTime.of(0, 30), LocalTime.of(6, 0))!!.endsWith("your bedtime of 00:30 gives 5 h 30 m."))
    }

    @Test
    fun `a short week of sleep is owed hours, on enough nights and not before`() {
        val short = listOf(day(1) to 330, day(2) to 360, day(3) to 300, day(4) to 400)
        val line = Costs.lines(Costs.Inputs(now, 7.5, short, null, LocalTime.of(6, 15), null)).single { it.key == "sleep" }
        assertEquals("Short on sleep: 6 h 50 m owed this week", line.headline)
        assertEquals(2, line.severity)
        assertEquals("4 nights, measured", line.basis)
        // Two nights are not a week: only tonight's plan, no verdict.
        val two = Costs.lines(Costs.Inputs(now, 7.5, short.take(2), null, LocalTime.of(6, 15), null)).single { it.key == "sleep" }
        assertEquals("Tonight", two.headline)
        assertEquals(0, two.severity)
    }

    @Test
    fun `missed classes, a low unit, skipped gym and unseen revision before a CAT`() {
        val lines =
            Costs.lines(
                Costs.Inputs(
                    now, 7.5, emptyList(), null, null,
                    week(ClassWeek(3, 2, 0, 1, 0, listOf("COSC 434", "COSC 472")), BlockWeek(1, 3), BlockWeek(1, 3)),
                    attendance = mapOf("COSC 434" to (5 to 9), "COSC 451" to (4 to 4)),
                    nextTest = "COSC 451 CAT" to now.toLocalDate().plusDays(2),
                ),
            ).associateBy { it.key }
        val classes = lines.getValue("classes")
        assertEquals("Classes: 3 of 5 this week", classes.headline)
        assertTrue(classes.detail, classes.detail.contains("Missed COSC 434, COSC 472") && classes.detail.contains("COSC 434 attendance 55% (5 of 9)"))
        assertTrue("451 is fine", !classes.detail.contains("COSC 451"))
        assertEquals(2, lines.getValue("gym").severity)
        assertTrue(lines.getValue("revision").detail.endsWith("COSC 451 CAT in 2 days."))
    }

    @Test
    fun `the phone is judged against his own usual, not a number from nowhere`() {
        val usual = listOf(200, 220, 190, 240, 210)
        val heavy = Costs.lines(Costs.Inputs(now, null, emptyList(), null, null, null, screenToday = 340, screenDays = usual, socialToday = 150)).single { it.key == "phone" }
        assertEquals("Phone: 5 h 40 m today", heavy.headline)
        assertEquals("2 h 10 m over your usual 3 h 30 m, 2 h 30 m of it social.", heavy.detail)
        // A normal day says nothing; three days are not a usual.
        assertNull(Costs.lines(Costs.Inputs(now, null, emptyList(), null, null, null, screenToday = 230, screenDays = usual)).firstOrNull { it.key == "phone" })
        assertNull(Costs.lines(Costs.Inputs(now, null, emptyList(), null, null, null, screenToday = 500, screenDays = usual.take(3))).firstOrNull { it.key == "phone" })
    }
}
