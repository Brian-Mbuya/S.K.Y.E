package com.jarvis.app.sensors

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Money that a human would recognise (2026-09-22): spending is spending,
 * Fuliza is only *how* it was funded, and the debt is tracked apart from the
 * cash. The invariant that matters (Phase 20 §4): a Fuliza-funded purchase
 * always counts as spending.
 */
class MoneyTest {
    private val sms = "com.google.android.apps.messaging"
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 9, 22, 13, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()

    private fun tx(text: String) = Mpesa.parse(sms, "MPESA", text)!!
    private fun row(text: String) = Money.row(tx(text), nowMs)
    private fun summary(vararg texts: String) = Money.summary(texts.map { row(it) }, now, Budgets())

    @Test
    fun `a cash purchase is spending`() {
        assertTrue(Money.isSpend(row("SAA100 Confirmed. Ksh120.00 paid to CAMPUS CAFE. on 22/9/26 at 12:30 PM. New M-PESA balance is Ksh380.00. Transaction cost, Ksh0.00.")))
    }

    @Test
    fun `a fuliza-funded purchase in two messages counts the purchase, not the drawdown`() {
        val purchase = tx("SAB100 Confirmed. Ksh500.00 paid to CAMPUS CAFE. on 22/9/26 at 12:40 PM. New M-PESA balance is Ksh0.00.")
        val draw = tx("SAB200 Confirmed. Fuliza M-PESA amount is Ksh300.00. Access Fee charged Ksh0.00. Total Fuliza M-PESA outstanding amount is Ksh300.00 due on 22/10/26.")
        assertEquals("buygoods", purchase.kind)
        assertEquals(500.0, purchase.amountKes, 0.001)
        assertEquals("fuliza", draw.kind)
        assertTrue(Money.isSpend(Money.row(purchase, nowMs)))
        assertFalse(Money.isSpend(Money.row(draw, nowMs)))

        val s = Money.summary(listOf(Money.row(purchase, nowMs), Money.row(draw, nowMs)), now, Budgets())
        assertEquals(500.0, s.today.spentKes, 0.001) // 500 spent — not 800 (double), not 0 (ignored)
        assertEquals(300.0, s.position.fulizaOutstandingKes, 0.001)
        assertEquals(-300.0, s.position.effectiveKes!!, 0.001) // cash gone, owes 300
    }

    @Test
    fun `a fuliza-funded purchase in one combined message still counts as spending`() {
        val t =
            tx(
                "SAC100 Confirmed. Ksh500.00 paid to CAMPUS CAFE. on 22/9/26 at 12:45 PM. New M-PESA balance is Ksh0.00. " +
                    "Fuliza M-PESA amount is Ksh300.00. Total Fuliza M-PESA outstanding amount is Ksh300.00 due on 22/10/26.",
            )
        assertEquals("buygoods", t.kind) // the purchase, not the Fuliza drawdown
        assertEquals(500.0, t.amountKes, 0.001)
        assertEquals(300.0, t.fulizaOutstandingKes!!, 0.001) // liability still tracked
        assertTrue(Money.isSpend(Money.row(t, nowMs)))

        val s = Money.summary(listOf(Money.row(t, nowMs)), now, Budgets())
        assertEquals(500.0, s.today.spentKes, 0.001)
        assertEquals(-300.0, s.position.effectiveKes!!, 0.001)
    }

    @Test
    fun `a fuliza repayment is not spending`() {
        val t = tx("SAD100 Confirmed. Ksh300.00 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. Available Fuliza M-PESA limit is Ksh 500.00. M-PESA balance is Ksh 10.00.")
        assertEquals("fuliza_repay", t.kind)
        assertFalse(Money.isSpend(Money.row(t, nowMs)))
    }

    @Test
    fun `a reversal is money in, not spending`() {
        val t = tx("SAE100 Confirmed. Reversal of transaction. You have received Ksh200.00 on 22/9/26. New M-PESA balance is Ksh200.00.")
        assertEquals("reversal", t.kind)
        assertEquals("in", t.direction)
        assertFalse(Money.isSpend(Money.row(t, nowMs)))
    }

    @Test
    fun `spending and funding source stay separate — the invariant`() {
        // A Fuliza-funded purchase increases spending AND increases the debt.
        val s = summary(
            "SAF100 Confirmed. Ksh450.00 paid to DUKA. on 22/9/26 at 12:50 PM. New M-PESA balance is Ksh0.00. " +
                "Fuliza M-PESA amount is Ksh250.00. Total Fuliza M-PESA outstanding amount is Ksh250.00 due on 22/10/26.",
        )
        assertTrue("Fuliza-funded spend must count", s.today.spentKes >= 450.0)
        assertTrue("the debt must be recorded", s.position.fulizaOutstandingKes >= 250.0)
    }

    // --- 2026-09-23: the budget week (Sunday, corrected that evening), reversals, one code in two messages

    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 9, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private fun spend(code: String, amount: Double, atMs: Long, kind: String = "buygoods") =
        com.jarvis.app.data.local.LedgerRow(code, atMs, kind, "out", amount, 0.0, null, null, null, "SHOP")

    @Test
    fun `the week starts on Monday, not seven days ago`() {
        val wednesday = ZonedDateTime.of(2026, 9, 23, 9, 3, 0, 0, zone)
        val rows =
            listOf(
                // Last week: Thursday's big day — outside this week now.
                spend("T17A", 649.0, at(17, 15, 45), "paybill"),
                spend("T17B", 197.0, at(17, 22, 29)),
                // Sunday is the last day of last week (his week starts on Monday, 2026-11-24).
                spend("T20A", 230.0, at(20, 14, 4), "paybill"),
                // Brian's real Monday and Tuesday.
                spend("M21A", 20.0, at(21, 8, 21), "paybill"),
                spend("M21B", 50.0, at(21, 8, 44)),
                spend("M21C", 50.0, at(21, 8, 52), "send"),
                spend("M21D", 60.0, at(21, 15, 32)),
                spend("M21E", 50.0, at(21, 15, 35), "send"),
                spend("M21F", 155.0, at(21, 18, 58), "send"),
                spend("T22A", 20.0, at(22, 15, 59), "paybill"),
            )
        val s = Money.summary(rows, wednesday, Budgets())
        assertEquals(405.0, s.week.spentKes, 0.001)
        assertEquals(0.0, s.today.spentKes, 0.001)
        assertEquals(ZonedDateTime.of(2026, 9, 21, 0, 0, 0, 0, zone), Money.weekStart(wednesday))
        // Two days and nine hours into the week, not six-sevenths of it.
        assertEquals((2 * 24 + 9 + 3 / 60.0) / (7 * 24), s.week.elapsed, 0.001)
    }

    @Test
    fun `on a Monday morning the week is just Monday`() {
        val monday = ZonedDateTime.of(2026, 9, 28, 7, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 9, 28, 0, 0, 0, 0, zone), Money.weekStart(monday))
        val sunday = ZonedDateTime.of(2026, 9, 27, 23, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 9, 21, 0, 0, 0, 0, zone), Money.weekStart(sunday))
    }

    @Test
    fun `a reversal cancels the payment it reversed`() {
        val wednesday = ZonedDateTime.of(2026, 9, 23, 18, 0, 0, 0, zone)
        val paid = spend("UIH896NYZX", 558.0, at(23, 15, 18), "paybill")
        val again = spend("UIH896NZHO", 649.0, at(23, 15, 45), "paybill")
        val named = Mpesa.parse(sms, "MPESA", "UIH89POQPH Confirmed. Reversal of transaction UIH896NYZX has been successfully processed. Ksh558.00 has been credited to your M-PESA account. New M-PESA balance is Ksh1,520.40.")!!
        assertEquals("UIH896NYZX", named.counterparty)
        val s = Money.summary(listOf(paid, again, Money.row(named, at(23, 15, 44))), wednesday, Budgets(dailyKes = 150.0))
        // 649 was spent; the 558 came back.
        assertEquals(649.0, s.today.spentKes, 0.001)
    }

    @Test
    fun `a reversal that names no code cancels the same amount just before it`() {
        val wednesday = ZonedDateTime.of(2026, 9, 23, 18, 0, 0, 0, zone)
        val paid = spend("W23A", 80.0, at(23, 12, 0))
        val reversal = com.jarvis.app.data.local.LedgerRow("W23R", at(23, 12, 20), "reversal", "in", 80.0, null, null, null, null, null)
        val s = Money.summary(listOf(paid, reversal), wednesday, Budgets())
        assertEquals(0.0, s.today.spentKes, 0.001)
    }

    @Test
    fun `a purchase and its Fuliza notice under one code merge instead of the purchase vanishing`() {
        val draw = Money.row(tx("UIM8978UJI Confirmed. Fuliza M-PESA amount is Ksh 82.97. Access Fee charged Ksh 0.83. Total Fuliza M-PESA outstanding amount is Ksh83.80 due on 22/10/26."), at(22, 10, 52))
        val purchase = Money.row(tx("UIM8978UJI Confirmed. Ksh112.00 paid to CHIPS PARLOR. on 22/9/26 at 10:52 AM. New M-PESA balance is Ksh0.00. Transaction cost, Ksh0.00."), at(22, 10, 52))
        // The Fuliza notice landed first (what happened on 22 Sep).
        val merged = Money.merge(draw, purchase)!!
        assertEquals("buygoods", merged.kind)
        assertEquals(112.0, merged.amountKes, 0.001)
        assertEquals(83.80, merged.fulizaOutstandingKes!!, 0.001)
        assertTrue(Money.isSpend(merged))
        // The other order keeps the purchase and adds the debt.
        val other = Money.merge(purchase, draw)!!
        assertEquals("buygoods", other.kind)
        assertEquals(83.80, other.fulizaOutstandingKes!!, 0.001)
        // A true duplicate changes nothing.
        assertEquals(null, Money.merge(purchase, purchase))
        assertEquals(null, Money.merge(merged, purchase))
    }
}
