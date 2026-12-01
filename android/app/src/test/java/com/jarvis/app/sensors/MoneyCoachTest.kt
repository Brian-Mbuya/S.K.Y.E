package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Money from what he should save (2026-12-01): his usual day, a big day lowering the next, broke said early. */
class MoneyCoachTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val today = LocalDate.of(2026, 12, 1)
    private var n = 0

    private fun at(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()

    private fun spend(d: LocalDate, kes: Double, balance: Double) = LedgerRow("S${n++}", at(d, 18), "buygoods", "out", kes, 0.0, balance, null, null, "SHOP")

    private fun income(d: LocalDate, kes: Double, balance: Double) = LedgerRow("I${n++}", at(d, 9), "receive", "in", kes, null, balance, null, null, "JOHN KAMAU")

    /** 20 days at KSh 400; money in every 7 days (KSh 5,000); the last came in today. */
    private fun life(todaySpend: Double, balanceAfter: Double): List<LedgerRow> {
        val rows = mutableListOf<LedgerRow>()
        (20 downTo 1).forEach { back -> rows += spend(today.minusDays(back.toLong()), 400.0, 1000.0) }
        listOf(21L, 14L, 7L).forEach { back -> rows += income(today.minusDays(back), 5000.0, 6000.0) }
        rows += income(today, 5000.0, balanceAfter + todaySpend)
        if (todaySpend > 0) rows += spend(today, todaySpend, balanceAfter)
        return rows
    }

    private fun period(rows: List<LedgerRow>) = MoneyPeriods.of(MoneyPlan(MoneyPlan.Period.WEEK, 1200, chosen = true), rows, today, zone)

    @Test fun learnsHisUsualDayAndWhatToSave() {
        val rows = life(0.0, 5800.0)
        val c = MoneyCoach.read(rows, period(rows), today, zone)
        assertEquals(400, c.usualDaily)
        // 5,000 in, 7 usual days (2,800) → 2,200 to save (under half of 5,000).
        assertEquals(2200, c.saveTarget)
        assertEquals(MoneyCoach.Status.OK, c.status)
        assertFalse(c.bigDay)
    }

    @Test fun aBigDayLowersTheDaysAfter() {
        val rows = life(2500.0, 3300.0)
        val c = MoneyCoach.read(rows, period(rows), today, zone)
        assertTrue(c.bigDay)
        assertTrue(c.perDayAfter < 400)
        assertTrue(c.todayLeft < 0)
    }

    @Test fun brokeIsSaidEarlyWithTheDay() {
        val rows = life(300.0, 900.0)
        val c = MoneyCoach.read(rows, period(rows), today, zone)
        assertEquals(MoneyCoach.Status.BROKE, c.status)
        // 900 at 400 a day: two more days, so it runs out on the 3rd.
        assertEquals(LocalDate.of(2026, 12, 3), c.runsOut)
        // Nothing can be saved: no saving is taken out of today.
        assertEquals(0, c.canSave)
    }

    @Test fun hisOwnSavingWins() {
        val rows = life(0.0, 5800.0)
        val c = MoneyCoach.read(rows, period(rows), today, zone, hisSaving = 1000)
        assertEquals(1000, c.saveTarget)
        assertTrue(c.saveIsHis)
    }
}
