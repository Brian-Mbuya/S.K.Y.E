package com.jarvis.app.brain

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian's pack, brief 01 E (2026-10-19): one large spend, and money about to run out, each said with its numbers. */
class MoneyAlertsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 19, 17, 30, 0, 0, zone)
    private val budgets = Budgets(dailyKes = 200.0, weeklyKes = 1500.0)
    private var n = 0

    private fun row(hoursAgo: Double, kes: Double, kind: String = "buygoods", dir: String = "out", balance: Double? = 900.0, code: String = "C${n++}") =
        LedgerRow(code, now.toInstant().toEpochMilli() - (hoursAgo * 3_600_000).toLong(), kind, dir, kes, 0.0, balance, null, null, null)

    /** Twelve ordinary days of KSh 20–70 spends. */
    private val usual = (1..12).flatMap { d -> listOf(row(d * 24.0, 20.0), row(d * 24.0 + 2, 50.0), row(d * 24.0 + 4, 70.0)) }

    @Test
    fun `one spend over the daily budget and four times his usual is said at once, with why`() {
        val big = row(0.2, 1_200.0, code = "UJJBIG")
        val ledger = usual + big
        val alert = MoneyAlerts.bigSpend(ledger, now, budgets, Money.summary(ledger, now, budgets))
        assertNotNull(alert)
        assertEquals("spend:UJJBIG", alert!!.id)
        assertEquals("A large spend: KSh 1,200", alert.title)
        assertTrue(alert.body, alert.body.contains("KSh 1,200 at a shop at 17:18"))
        assertTrue(alert.body, alert.body.contains("your usual single spend is KSh 50"))
        assertTrue(alert.body, alert.body.contains("your daily budget is KSh 200"))
    }

    @Test
    fun `small spends, an old spend, Fuliza and a reversed payment are not large spends`() {
        assertNull(MoneyAlerts.bigSpend(usual + row(0.1, 60.0), now, budgets, null))
        assertNull(MoneyAlerts.bigSpend(usual + row(5.0, 1_200.0), now, budgets, null))
        assertNull(MoneyAlerts.bigSpend(usual + row(0.1, 1_200.0, kind = "fuliza"), now, budgets, null))
        assertNull(MoneyAlerts.bigSpend(usual + row(0.1, 1_200.0, kind = "deposit", dir = "in"), now, budgets, null))
    }

    @Test
    fun `with little history the bar is his own daily budget`() {
        assertNotNull(MoneyAlerts.bigSpend(listOf(row(0.1, 250.0)), now, budgets, null))
        assertNull(MoneyAlerts.bigSpend(listOf(row(0.1, 150.0)), now, budgets, null))
    }

    @Test
    fun `money that runs out within two days at his own pace is said once a day`() {
        val low = usual.map { it.copy(balanceKes = 120.0) } + row(0.5, 30.0, balance = 90.0)
        val alert = MoneyAlerts.lowRunway(Money.summary(low, now, budgets), now)
        assertNotNull(alert)
        assertEquals("runway:2026-10-19", alert!!.id)
        assertTrue(alert.body, alert.body.startsWith("KSh 90 left after Fuliza"))
        // Plenty left: nothing.
        val plenty = usual.map { it.copy(balanceKes = 9_000.0) }
        assertNull(MoneyAlerts.lowRunway(Money.summary(plenty, now, budgets), now))
    }
}
