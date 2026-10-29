package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian's pack, brief 04 (2026-10-19): a forecast says what its number means, and its numbers are scored later. */
class CalibrationTest {
    private var at = 1_792_000_000_000L

    private fun verdict(right: Boolean, p: Double?, kind: String = PredictionKind.PLACE): EventRow {
        at += 60_000
        val fields = buildString {
            append("{\"kind\":\"$kind\"")
            if (p != null) append(",\"p\":$p")
            append("}")
        }
        return EventRow(at = at, type = if (right) EventType.PREDICTION_CONFIRMED else EventType.PREDICTION_WRONG, refId = "CAMPUS", context = fields, outcome = null)
    }

    @Test
    fun `brier against the kind's own hit rate, and only verdicts that carry their chance`() {
        // Said 0.8 and right 8 of 10; said 0.2 and wrong 9 of 10: honest numbers.
        val log = List(8) { verdict(true, 0.8) } + List(2) { verdict(false, 0.8) } + List(9) { verdict(false, 0.2) } + verdict(true, 0.2) + verdict(true, null)
        val c = PredictionLedger.calibration(log).single()
        assertEquals(20, c.n)
        assertEquals(0.13, c.brier, 1e-9)
        assertEquals(0.2475, c.baseline, 1e-9)
        assertTrue(c.skill > 0.3)
        assertTrue(ForecastWords.calibration(c), ForecastWords.calibration(c).endsWith("its chances have been honest and useful"))
        assertEquals(listOf(10, 10), c.bins.map { it.n })
    }

    @Test
    fun `a forecast on few times says warming up, not a number`() {
        assertEquals("warming up: seen 5 comparable times, too few to give a chance", ForecastWords.place("CAMPUS", 0.51, 5))
        assertEquals("51% chance your next place is campus, from 12 comparable times", ForecastWords.place("CAMPUS", 0.51, 12))
        assertEquals("44% chance what comes next looks like travel then gym, from 9 comparable times", ForecastWords.activity("TRAVEL→GYM", 0.44, 9))
    }
}
