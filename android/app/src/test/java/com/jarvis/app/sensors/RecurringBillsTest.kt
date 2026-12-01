package com.jarvis.app.sensors

import com.jarvis.app.data.local.LedgerRow
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bills on a rhythm, any payee, learned from his real KPLC payments (29 Oct to 30 Nov 2026). */
class RecurringBillsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private var n = 0

    private fun out(at: String, amount: Double, who: String, kind: String = "paybill") =
        LedgerRow("B${n++}", LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli(), kind, "out", amount, 0.0, null, null, null, who)

    private val kplc = listOf("2026-10-29", "2026-11-06", "2026-11-10", "2026-11-17", "2026-11-26", "2026-11-30").mapIndexed { i, d -> out("${d}T10:00", listOf(150.0, 150.0, 100.0, 150.0, 150.0, 150.0)[i], "KPLC PREPAID") }

    /** A snack shop he drops into whenever: gaps of 0 to 12 days, amounts all over. */
    private val snacks = listOf("2026-10-28" to 35.0, "2026-10-31" to 120.0, "2026-11-01" to 35.0, "2026-11-04" to 200.0, "2026-11-16" to 35.0, "2026-11-18" to 70.0, "2026-11-29" to 35.0).map { (d, a) -> out("${d}T19:00", a, "WESTVIEW SNACK CENTER", "buygoods") }

    @Test fun learnsKenyaPower() {
        val bills = RecurringBills.learn(kplc + snacks, LocalDate.of(2026, 12, 1), zone)
        val k = bills.single { it.payee == "Kplc Prepaid" }
        assertEquals(150, k.usualKes)
        assertEquals(7, k.everyDays)
        assertEquals(LocalDate.of(2026, 12, 7), k.nextDue)
        assertTrue(bills.none { it.payee.startsWith("Westview") })
    }

    @Test fun dueBeforeThePeriodEnds() {
        val bills = RecurringBills.learn(kplc, LocalDate.of(2026, 12, 1), zone)
        assertEquals(1, RecurringBills.due(bills, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7)).size)
        assertEquals(0, RecurringBills.due(bills, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 4)).size)
    }

    @Test fun savingSuggestionIsTwentyPercentRounded() {
        assertEquals(1300, MoneySavings.suggest(6500))
        assertEquals(650, MoneySavings.suggest(6500, MoneySavings.GENTLE))
    }
}
