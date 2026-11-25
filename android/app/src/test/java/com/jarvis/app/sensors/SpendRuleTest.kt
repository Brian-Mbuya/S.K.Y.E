package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian, 2026-10-29: tills and paybills count; money to a person counts above 100 KSh or when sent to them often. */
class SpendRuleTest {
    private val day = 86_400_000L
    private fun row(code: String, kind: String, kes: Double, to: String?, at: Long) = LedgerRow(code, at, kind, "out", kes, null, null, null, null, to)

    /** Brian, 2026-11-24: "everything even small payments eat up the budget" — every send counts, small ones too. */
    @Test
    fun `every payment counts, small sends too`() {
        assertTrue(Money.isSpend(row("a", "buygoods", 20.0, "KIOSK", 0)))
        assertTrue(Money.isSpend(row("b", "paybill", 50.0, "KPLC", 0)))
        assertTrue(Money.isSpend(row("c", "send", 35.0, "EDWIN", 0)))
        assertTrue(Money.isSpend(row("d", "send", 150.0, "JOHN", 0)))
    }

    @Test
    fun `money in is not spending`() {
        assertFalse(Money.isSpend(row("e", "send", 50.0, "JOHN", 0).copy(direction = "in")))
    }
}
