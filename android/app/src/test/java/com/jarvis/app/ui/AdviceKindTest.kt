package com.jarvis.app.ui

import com.jarvis.app.brain.Intervention
import org.junit.Assert.assertEquals
import org.junit.Test

/** Test phone, 2026-12-02: the morning news and "Rain coming in the next 3 hours" were labelled BODY on HOME. */
class AdviceKindTest {
    @Test
    fun `a body notice is labelled by what it is about`() {
        assertEquals("NEWS", adviceKind(Intervention.TYPE_BODY, "body:news:2026-12-02"))
        assertEquals("WEATHER", adviceKind(Intervention.TYPE_BODY, "body:rain-ahead:2026-12-02:afternoon"))
        assertEquals("PHONE", adviceKind(Intervention.TYPE_BODY, "body:phone-long:2026-12-02:1"))
        assertEquals("BODY", adviceKind(Intervention.TYPE_BODY, "body:sleep-short:2026-12-02"))
        assertEquals("MONEY", adviceKind(Intervention.TYPE_BUDGET, "budget:x"))
    }
}
