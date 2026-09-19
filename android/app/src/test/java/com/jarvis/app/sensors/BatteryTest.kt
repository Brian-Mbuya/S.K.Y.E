package com.jarvis.app.sensors

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryTest {
    private val hour = 3_600_000L

    @Test
    fun `drain is percent lost per hour between two unplugged readings`() {
        val before = BatteryReading(atMillis = 0, pct = 60, charging = false)
        val after = BatteryReading(atMillis = 2 * hour, pct = 48, charging = false)
        assertEquals(6.0, Battery.drainPctPerHour(before, after)!!, 0.001)
    }

    @Test
    fun `no rate without a previous reading, while charging, or too soon`() {
        val now = BatteryReading(atMillis = hour, pct = 50, charging = false)
        assertNull(Battery.drainPctPerHour(null, now))
        assertNull(Battery.drainPctPerHour(BatteryReading(0, 40, charging = true), now))
        assertNull(Battery.drainPctPerHour(BatteryReading(0, 60, false), now.copy(charging = true)))
        assertNull(Battery.drainPctPerHour(BatteryReading(hour - 60_000, 51, false), now))
        // Level went up without charging: not a rate.
        assertNull(Battery.drainPctPerHour(BatteryReading(0, 40, false), now))
    }

    @Test
    fun `minutes at full count from when it first read full`() {
        assertNull(Battery.pluggedFullMinutes(null, 10 * hour))
        assertEquals(90, Battery.pluggedFullMinutes(hour, hour + 90 * 60_000L))
    }

    @Test
    fun `the features are numbers and booleans on the names the server rules read`() {
        val f =
            Battery.features(
                BatteryReading(0, 12, charging = false),
                drainPctPerHour = 5.26,
                pluggedFullMinutes = null,
            )
        assertEquals(12, f["battery_pct"]!!.jsonPrimitive.intOrNull)
        assertFalse(f["charging"]!!.jsonPrimitive.booleanOrNull!!)
        assertEquals(5.3, f["drain_pct_per_hour"]!!.jsonPrimitive.doubleOrNull!!, 0.001)
        assertNull(f["plugged_full_minutes"])

        val full =
            Battery.features(BatteryReading(0, 100, charging = true), drainPctPerHour = 4.0, pluggedFullMinutes = 75)
        assertTrue(full["charging"]!!.jsonPrimitive.booleanOrNull!!)
        assertEquals(0.0, full["drain_pct_per_hour"]!!.jsonPrimitive.doubleOrNull!!, 0.0)
        assertEquals(75, full["plugged_full_minutes"]!!.jsonPrimitive.intOrNull)
    }
}
