package com.jarvis.app.brain

import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.Pace
import com.jarvis.app.sensors.Runway
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-11-15, Brian: "body and money data don't do a thing". Each reading must end in an act with its number. */
class LifeSignalsTest {
    private val today = LocalDate.of(2026, 11, 16)
    private val budgets = Budgets(dailyKes = 300.0, weeklyKes = 1500.0)

    private fun night(min: Int) = SleepNight(today, LocalTime.of(3, 0), LocalTime.of(3, 0).plusMinutes(min.toLong()), min)

    private fun money(have: Double, perDay: Double, weekSpent: Double = 500.0): MoneySummary =
        MoneySummary(
            position = com.jarvis.app.sensors.Position(null, null, 0.0, null),
            today = Pace(100.0, 300.0, 0.5),
            week = Pace(weekSpent, 1500.0, 0.5),
            oneOffs = emptyList(),
            byKindThisWeek = emptyMap(),
            transactionsKnown = 20,
            runway = Runway(perDayKes = perDay, haveKes = have, samples = 10),
        )

    @Test
    fun `a short night pulls tonight's bed forward, never before 21_30`() {
        val e = LifeSignals.of(night(3 * 60 + 40), 7 * 60, today, null, budgets, LocalTime.of(23, 0))
        assertTrue(e.shortNight)
        assertTrue(e.veryShortNight)
        assertEquals(LocalTime.of(22, 0), e.bedTonight)
        assertTrue(e.why.first().startsWith("slept 3h40"))
        val early = LifeSignals.of(night(3 * 60), 7 * 60, today, null, budgets, LocalTime.of(22, 0))
        assertEquals(LocalTime.of(21, 30), early.bedTonight)
    }

    @Test
    fun `a normal night changes nothing`() {
        val e = LifeSignals.of(night(7 * 60), 7 * 60, today, null, budgets, LocalTime.of(23, 0))
        assertFalse(e.any)
        assertNull(e.bedTonight)
        // Yesterday's night is not today's.
        assertFalse(LifeSignals.of(night(3 * 60).copy(date = today.minusDays(1)), 7 * 60, today, null, budgets, null).shortNight)
    }

    @Test
    fun `thin money offers a cap that stretches it three days, within his budget and over the floor`() {
        val e = LifeSignals.of(null, null, today, money(have = 240.0, perDay = 200.0), budgets, null)
        assertTrue(e.lowMoney)
        assertEquals(80.0, e.dayCapKes!!, 0.01)
        val broke = LifeSignals.of(null, null, today, money(have = 60.0, perDay = 200.0), budgets, null)
        assertEquals(LifeSignals.CAP_FLOOR_KES, broke.dayCapKes!!, 0.01)
        val fine = LifeSignals.of(null, null, today, money(have = 5000.0, perDay = 200.0), budgets, null)
        assertFalse(fine.lowMoney)
        assertNull(fine.dayCapKes)
    }

    @Test
    fun `a cap or bed already taken is shown as taken, not offered again`() {
        val e = LifeSignals.of(night(3 * 60), 7 * 60, today, money(240.0, 200.0), budgets, LocalTime.of(23, 0), capAlready = 80.0, bedAlready = LocalTime.of(22, 15))
        assertTrue(e.capChosen)
        assertTrue(e.bedChosen)
        assertEquals(LocalTime.of(22, 15), e.bedTonight)
        val alerts = LifeSignals.attach(listOf(alert("body:sleep-short:$today", Intervention.TYPE_BODY, "RAISED"), alert("runway:$today", Intervention.TYPE_BUDGET, "LOW")), e)
        assertTrue(alerts.all { it.actions == listOf(InterventionAction.DISMISS) })
        assertTrue(alerts[0].body.contains("22:15"))
    }

    @Test
    fun `alerts get the act that changes the day`() {
        val e = LifeSignals.of(night(3 * 60), 7 * 60, today, money(240.0, 200.0), budgets, LocalTime.of(23, 0))
        val out = LifeSignals.attach(listOf(alert("body:sleep-short:$today", Intervention.TYPE_BODY, "RAISED"), alert("runway:$today", Intervention.TYPE_BUDGET, "LOW"), alert("budget:day:x", Intervention.TYPE_BUDGET, "APPROACHING")), e)
        assertEquals(InterventionAction.EARLY_BED, out[0].actions.first())
        assertEquals(2, out[0].level)
        assertEquals(InterventionAction.CAP_TODAY, out[1].actions.first())
        assertTrue(out[1].body.contains("KSh 80"))
        // Only approaching the budget: no cap yet.
        assertEquals(listOf(InterventionAction.DISMISS), out[2].actions)
    }

    @Test
    fun `the cap only lowers the day and the bed only moves earlier`() {
        assertEquals(80.0, LifeActions.capped(budgets, 80.0).dailyKes, 0.01)
        assertEquals(300.0, LifeActions.capped(budgets, 500.0).dailyKes, 0.01)
        assertEquals(LocalTime.of(22, 0), LifeActions.earlier(LocalTime.of(23, 0), LocalTime.of(22, 0)))
        assertEquals(LocalTime.of(22, 0), LifeActions.earlier(LocalTime.of(0, 30), LocalTime.of(22, 0)))
        assertEquals(LocalTime.of(21, 45), LifeActions.earlier(LocalTime.of(21, 45), LocalTime.of(22, 0)))
        assertEquals(LocalTime.of(23, 0), LifeActions.earlier(LocalTime.of(23, 0), null))
    }

    private fun alert(id: String, type: String, status: String) =
        Intervention(id, type, id, status, 1, Urgency.LOW, "t", "Body.", null, null, null, null, listOf(InterventionAction.DISMISS), null)
}
