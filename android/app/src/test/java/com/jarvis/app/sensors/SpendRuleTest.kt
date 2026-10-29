package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian, 2026-10-29: tills and paybills count; money to a person counts above 100 KSh or when sent to them often. */
class SpendRuleTest {
    private val day = 86_400_000L
    private fun row(code: String, kind: String, kes: Double, to: String?, at: Long) = LedgerRow(code, at, kind, "out", kes, null, null, null, null, to)

    @Test
    fun `tills and paybills always count, small one-off sends do not`() {
        assertTrue(Money.isSpend(row("a", "buygoods", 20.0, "KIOSK", 0)))
        assertTrue(Money.isSpend(row("b", "paybill", 50.0, "KPLC", 0)))
        assertFalse(Money.isSpend(row("c", "send", 80.0, "JOHN", 0)))
        assertTrue(Money.isSpend(row("d", "send", 150.0, "JOHN", 0)))
    }

    @Test
    fun `small sends to the same person three times a week count`() {
        val rows = listOf(row("1", "send", 50.0, "MAMA MBOGA", 0), row("2", "send", 40.0, "Mama Mboga", day), row("3", "send", 60.0, "MAMA MBOGA", 3 * day), row("4", "send", 50.0, "ALEX", day))
        assertTrue(Money.isSpend(rows[0], rows))
        assertFalse(Money.isSpend(rows[3], rows))
    }
}
