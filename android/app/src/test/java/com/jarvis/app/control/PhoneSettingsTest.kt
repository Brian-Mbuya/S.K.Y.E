package com.jarvis.app.control

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneSettingsTest {
    @Test
    fun `a percent goes to the phone's level and comes back the same`() {
        for (pct in 0..100) assertEquals(pct, PhoneSettings.toPct(PhoneSettings.toLevel(pct)))
        assertEquals(255, PhoneSettings.toLevel(100))
        assertEquals("screen timeout 2 min", PhoneSettings.label("timeout", 120))
        assertEquals("Do Not Disturb on", PhoneSettings.label("dnd", 1))
    }
}
