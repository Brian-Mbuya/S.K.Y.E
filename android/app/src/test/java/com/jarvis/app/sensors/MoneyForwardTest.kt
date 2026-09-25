package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Money forward, not just back (2026-09-25): how long it lasts, and Fuliza as a deadline. */
class MoneyForwardTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    /** Sunday evening, 11 October. */
    private val now = ZonedDateTime.of(2026, 10, 11, 18, 0, 0, 0, zone)

    private fun at(day: Int, hour: Int = 12) = LocalDate.of(2026, 10, day).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun out(code: String, day: Int, kind: String, kes: Double, balance: Double? = null, owed: Double? = null, due: String? = null) =
        LedgerRow(code, at(day), kind, "out", kes, null, balance, owed, due, null)

    /** Eight days of M-Pesa, 3–10 October: his usual day is KSh 155 (the median; the paybill is a one-off). */
    private fun week(balance: Double) =
        listOf(
            out("A3", 3, "buygoods", 100.0),
            out("A4", 4, "buygoods", 150.0),
            out("A5", 5, "send", 200.0),
            LedgerRow("A6", at(6), "receive", "in", 500.0, null, null, null, null, "Mum"), // a day with a message and no spending
            out("A7", 7, "buygoods", 250.0),
            out("A8", 8, "buygoods", 180.0),
            out("B8", 8, "paybill", 5000.0),
            out("A9", 9, "airtime", 120.0),
            out("A10", 10, "buygoods", 160.0, balance = balance),
        )

    @Test
    fun `what he has lasts as long as his usual day allows, from the days the ledger holds`() {
        val r = Money.runway(week(1240.0), now, Budgets())!!
        assertEquals(155.0, r.perDayKes, 0.01)
        assertEquals(8, r.samples)
        assertEquals(LocalDate.of(2026, 10, 19), r.until(now.toLocalDate()))
        assertEquals("At your usual KSh 155 a day, KSh 1,240 lasts to about 19 Oct (8 days of M-Pesa).", Money.runwayLine(r, now.toLocalDate()))
        assertEquals("At your usual KSh 155 a day, KSh 600 lasts to about Wednesday (8 days of M-Pesa).", Money.runwayLine(Money.runway(week(600.0), now, Budgets())!!, now.toLocalDate()))
        // It rides on the summary every surface reads.
        assertEquals(r, Money.summary(week(1240.0), now, Budgets()).runway)
    }

    @Test
    fun `too few days, or nothing left, says nothing`() {
        assertNull("six days of M-Pesa", Money.runway(week(1240.0).filterNot { it.code == "A3" || it.code == "A4" }, now, Budgets()))
        assertNull("nothing left after Fuliza", Money.runway(week(0.0) + out("F1", 10, "buygoods", 10.0, balance = 0.0, owed = 90.0, due = "2026-10-12").copy(at = at(10, 13)), now, Budgets()))
    }

    @Test
    fun `a partial repayment lowers what is owed, a full one clears it and its date`() {
        val drawn = out("F1", 9, "buygoods", 300.0, balance = 0.0, owed = 300.0, due = "2026-10-12")
        val part = LedgerRow("R1", at(10), "fuliza_repay", "out", 100.0, null, 0.0, null, null, "Fuliza")
        assertEquals(200.0, Money.position(listOf(drawn, part)).fulizaOutstandingKes, 0.01)
        assertEquals("2026-10-12", Money.position(listOf(drawn, part)).fulizaDue)
        val rest = part.copy(code = "R2", at = at(10, 14), amountKes = 200.0)
        assertEquals(0.0, Money.position(listOf(drawn, part, rest)).fulizaOutstandingKes, 0.001)
        assertNull(Money.position(listOf(drawn, part, rest)).fulizaDue)
    }

    @Test
    fun `Fuliza owed is a deadline on the day its message names`() {
        val owed = Position(balanceKes = 0.0, balanceAt = null, fulizaOutstandingKes = 200.0, fulizaDue = "2026-10-12")
        val deadline = Headlines.fuliza(owed, now).single()
        assertEquals(Commitment.Kind.DEADLINE, deadline.kind)
        assertEquals("Repay Fuliza KSh 200", deadline.title)
        assertEquals(LocalDate.of(2026, 10, 12).atTime(23, 59).atZone(zone), deadline.start)
        assertTrue("it is tomorrow's", Headlines.tomorrow(listOf(deadline), now).isNotEmpty())
        assertTrue("past its day", Headlines.fuliza(owed.copy(fulizaDue = "2026-10-10"), now).isEmpty())
        assertTrue("nothing owed", Headlines.fuliza(owed.copy(fulizaOutstandingKes = 0.0), now).isEmpty())
        assertTrue("no date in the messages", Headlines.fuliza(owed.copy(fulizaDue = null), now).isEmpty())
    }
}
