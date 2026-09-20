package com.jarvis.app.sensors

import java.time.LocalDateTime
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Every shape Safaricom prints, pinned. The message is the ledger. */
class MpesaTest {
    private val sms = "com.google.android.apps.messaging"

    private fun parse(text: String) = Mpesa.parse(sms, "MPESA", text)!!

    @Test
    fun `sent to a person`() {
        val t =
            parse(
                "RJK4X1 Confirmed. Ksh2,340.00 sent to JANE DOE 0712345678 on 20/9/26 at 11:20 AM. " +
                    "New M-PESA balance is Ksh8,105.50. Transaction cost, Ksh33.00. Amount you can transact within the day is 499,000.00."
            )
        assertEquals("RJK4X1", t.code)
        assertEquals("send", t.kind)
        assertEquals("out", t.direction)
        assertEquals(2340.0, t.amountKes, 0.001)
        assertEquals("JANE DOE", t.counterparty)
        assertEquals(33.0, t.feeKes!!, 0.001)
        assertEquals(8105.5, t.balanceKes!!, 0.001)
        assertEquals(LocalDateTime.of(2026, 9, 20, 11, 20), t.at)
    }

    @Test
    fun `received`() {
        val t = parse("RJK4X2 Confirmed.You have received Ksh500.00 from JOHN DOE 0712345678 on 20/9/26 at 1:15 PM New M-PESA balance is Ksh1,000.00.")
        assertEquals("receive", t.kind)
        assertEquals("in", t.direction)
        assertEquals("JOHN DOE", t.counterparty)
        assertEquals(1000.0, t.balanceKes!!, 0.001)
    }

    @Test
    fun `pay bill and buy goods`() {
        val bill = parse("RJK4X3 Confirmed. Ksh1,000.00 sent to KPLC PREPAID for account 12345678 on 20/9/26 at 2:00 PM New M-PESA balance is Ksh500.00. Transaction cost, Ksh0.00.")
        assertEquals("paybill", bill.kind)
        assertEquals("KPLC PREPAID", bill.counterparty)
        val till = parse("RJK4X4 Confirmed. Ksh120.00 paid to CAMPUS CAFE. on 20/9/26 at 12:30 PM.New M-PESA balance is Ksh380.00. Transaction cost, Ksh0.00.")
        assertEquals("buygoods", till.kind)
        assertEquals("CAMPUS CAFE", till.counterparty)
        assertEquals(120.0, till.amountKes, 0.001)
    }

    @Test
    fun `withdraw deposit and airtime`() {
        val w = parse("RJK4X5 Confirmed.on 20/9/26 at 3:00 PMWithdraw Ksh500.00 from 123456 - AGENT NAME New M-PESA balance is Ksh100.00. Transaction cost, Ksh29.00.")
        assertEquals("withdraw", w.kind)
        assertEquals("out", w.direction)
        assertEquals("123456 - AGENT NAME", w.counterparty)
        val d = parse("RJK4X7 Confirmed. On 20/9/26 at 5:00 PM Give Ksh1,000.00 cash to AGENT NAME New M-PESA balance is Ksh1,050.00.")
        assertEquals("deposit", d.kind)
        assertEquals("in", d.direction)
        val a = parse("RJK4X6 confirmed.You bought Ksh50.00 of airtime on 20/9/26 at 4:00 PM.New M-PESA balance is Ksh50.00. Transaction cost, Ksh0.00.")
        assertEquals("airtime", a.kind)
        assertEquals(50.0, a.amountKes, 0.001)
    }

    @Test
    fun `fuliza is an overdraft - the balance is gone and a debt is due`() {
        val t =
            parse(
                "UIK897122Z Confirmed. Fuliza M-PESA amount is Ksh 36.60. Access Fee charged Ksh 0.37. " +
                    "Total Fuliza M-PESA outstanding amount is Ksh36.97 due on 20/10/26. To check daily charges, Dial *334#OK Select Query Charges"
            )
        assertEquals("fuliza", t.kind)
        assertEquals("out", t.direction)
        assertEquals(36.6, t.amountKes, 0.001)
        assertEquals(0.37, t.feeKes!!, 0.001)
        assertEquals(0.0, t.balanceKes!!, 0.001)
        assertEquals(36.97, t.fulizaOutstandingKes!!, 0.001)
        assertEquals("2026-10-20", t.fulizaDue)
        val f = t.features()
        assertEquals("36.97", f["fuliza_outstanding_kes"]!!.jsonPrimitive.content)
        assertNull(f["text"])
    }

    @Test
    fun `fuliza repayment clears the debt`() {
        val t = parse("RJK4X8 Confirmed. Ksh 36.97 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. Available Fuliza M-PESA limit is Ksh 500.00. M-PESA balance is Ksh 10.00.")
        assertEquals("fuliza_repay", t.kind)
        assertEquals(0.0, t.fulizaOutstandingKes!!, 0.001)
        assertEquals(10.0, t.balanceKes!!, 0.001)
        // The real one, 20 Sep 18:17: the balance printed without "Ksh".
        val real =
            parse(
                "UIK8971J9E Confirmed. Ksh 36.97 from your M-PESA has been used to fully pay your outstanding Fuliza M-PESA. " +
                    "Available Fuliza M-PESA limit is Ksh 300.00. Your M-PESA balance is 463.03."
            )
        assertEquals(463.03, real.balanceKes!!, 0.001)
        assertEquals(0.0, real.fulizaOutstandingKes!!, 0.001)
    }

    @Test
    fun `m-shwari and reversals`() {
        val save = parse("RJK4X9 Confirmed. Ksh500.00 transferred to M-Shwari account on 20/9/26 at 6:00 PM. M-PESA balance is Ksh300.00.")
        assertEquals("mshwari", save.kind)
        assertEquals("out", save.direction)
        val back = parse("RJK4Y2 Confirmed. Ksh200.00 transferred from M-Shwari account on 21/9/26 at 9:00 AM. M-PESA balance is Ksh500.00.")
        assertEquals("in", back.direction)
        val rev = parse("RJK4Y0 Confirmed. Reversal of transaction RJK4X1 has been successfully processed. Ksh2,340.00 has been credited to your M-PESA account. New M-PESA balance is Ksh10,445.50.")
        assertEquals("reversal", rev.kind)
        assertEquals("in", rev.direction)
        assertEquals(2340.0, rev.amountKes, 0.001)
    }

    @Test
    fun `not money`() {
        assertNull(Mpesa.parse("com.whatsapp", "Jane", "see you at 2"))
        assertNull(Mpesa.parse(sms, "MPESA", "Your M-PESA statement is ready"))
        assertNull(Mpesa.parse(sms, "MPESA", "Failed. Insufficient funds in your M-PESA account to send Ksh500.00"))
        assertNull(Mpesa.parse(sms, "MPESA", "See all your balances now https://saf.cx/kWQpy"))
    }

    @Test
    fun `dates in the two ways safaricom prints them`() {
        assertEquals("2026-10-20", Mpesa.isoDate("20/10/26"))
        assertEquals("2026-10-20", Mpesa.isoDate("20/10/2026"))
        assertNull(Mpesa.isoDate("nonsense"))
    }
}
