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
}
