package com.jarvis.app.sensors

import org.junit.Assert.assertEquals
import org.junit.Test

/** 2026-10-08: "screen 0h05 today" was the current stretch; today is every stretch since midnight. */
class ScreenTimeTest {
    private val min = 60_000L

    @Test
    fun `every stretch since midnight counts, the open one to now`() {
        val midnight = 0L
        val marks = listOf(-30 * min to true, 10 * min to false, 60 * min to true, 100 * min to false, 200 * min to true)
        // 0–10 (on from before midnight), 60–100, 200–now(230)
        assertEquals(10 + 40 + 30, ScreenTime.minutes(marks, midnight, 230 * min, onNow = true))
        assertEquals(10 + 40, ScreenTime.minutes(marks.dropLast(1), midnight, 230 * min, onNow = false))
    }
}
