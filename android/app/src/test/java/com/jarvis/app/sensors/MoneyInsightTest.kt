package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MONEY's four weeks (2026-10-28, Brian: "where are the spending range, time, hour, tips"): numbers from the ledger only. */
class MoneyInsightTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 28, 20, 0, 0, 0, zone)
    private var n = 0

    private fun spend(daysAgo: Long, hour: Int, kes: Double, kind: String = "buygoods", to: String? = "MAMA MBOGA SHOP", fee: Double? = null) =
        LedgerRow("C${n++}", now.minusDays(daysAgo).withHour(hour).withMinute(10).toInstant().toEpochMilli(), kind, "out", kes, fee, 100.0, null, null, to)

    @Test
    fun `nothing spent is no insight`() {
        assertNull(MoneyInsights.of(emptyList(), now, Budgets()))
    }

    @Test
    fun `evening spender with small buys and fees gets each tip with its number`() {
        val rows =
            (1L..20L).flatMap { d -> listOf(spend(d, 19, 60.0), spend(d, 20, 40.0), spend(d, 9, 30.0, kind = "send", to = "JOHN DOE", fee = 7.0)) } +
                spend(0, 19, 400.0)
        val i = MoneyInsights.of(rows, now, Budgets())!!
        assertEquals(7, i.days.size)
        assertTrue(i.days.last().today)
        assertEquals(400.0, i.days.last().kes, 0.01)
        // His usual day is 130 every day.
        assertEquals(130.0, i.median, 0.01)
        val evening = i.bands.first { it.name == "Evening" }
        assertTrue(evening.share > 0.7)
        assertEquals(19, i.peakHour)
        assertEquals("Mama Mboga Shop", i.top.first().first)
        assertEquals(140.0, i.feesKes, 0.01)
        assertTrue(i.tips.joinToString("\n"), i.tips.any { it.contains("evening") && it.contains("19:00") })
        assertTrue(i.tips.any { it.contains("small buys under KSh 100") })
        assertTrue(i.tips.any { it.contains("fees cost you KSh 140") })
        assertTrue(i.tips.any { it.contains("above your usual day") })
    }

    @Test
    fun `a rent-sized one-off and a reversal are not spending`() {
        val rows = listOf(spend(1, 10, 3000.0, kind = "paybill", to = "LANDLORD"), spend(2, 12, 120.0)) +
            LedgerRow("R1", now.minusDays(2).withHour(13).toInstant().toEpochMilli(), "reversal", "in", 120.0, null, null, null, null, "C1")
        val i = MoneyInsights.of(rows, now, Budgets())
        assertNull(i)
    }
}
