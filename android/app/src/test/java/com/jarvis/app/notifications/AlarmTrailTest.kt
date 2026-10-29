package com.jarvis.app.notifications

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Each alarm's trail (Brian's pack, brief 01 B, 2026-10-19): asked is not armed, armed is not rung. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class AlarmTrailTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val zone = java.time.ZoneId.of("Africa/Nairobi")
    private val t0 = 1_792_440_000_000L

    @Test
    fun `an alarm's steps are kept in order, and a re-arm moves the time instead of piling up`() {
        AlarmTrail.note(context, "local:1", AlarmTrail.ASKED, "Skye rings it", title = "Test alarm", due = t0 + 120_000, now = t0)
        AlarmTrail.note(context, "local:1", AlarmTrail.ARMED, "alarm clock, checked with the phone", now = t0 + 1)
        AlarmTrail.note(context, "local:1", AlarmTrail.ARMED, "alarm clock, checked with the phone", now = t0 + 60_000)
        AlarmTrail.note(context, "local:1", AlarmTrail.FIRED, "3 s after its time", now = t0 + 123_000)
        AlarmTrail.note(context, "local:1", AlarmTrail.RANG, now = t0 + 123_500)
        AlarmTrail.note(context, "local:1", AlarmTrail.DISMISSED, now = t0 + 140_000)
        val a = AlarmTrail.of(context, "local:1")!!
        assertEquals(listOf(AlarmTrail.ASKED, AlarmTrail.ARMED, AlarmTrail.FIRED, AlarmTrail.RANG, AlarmTrail.DISMISSED), a.steps.map { it.step })
        assertEquals(t0 + 60_000, a.steps[1].at)
        assertEquals("Test alarm", a.title)
        assertEquals(
            "Test alarm 23:02 · asked (Skye rings it) · armed (alarm clock, checked with the phone) · fired (3 s after its time) · rang · dismissed",
            AlarmTrail.line(a, zone),
        )
    }

    @Test
    fun `an alarm the OS did not take says so, and the latest alarm comes first`() {
        AlarmTrail.note(context, "local:a", AlarmTrail.NOT_ARMED, "inexact: exact alarms not allowed", title = "Wake up", due = t0, now = t0)
        AlarmTrail.note(context, "local:b", AlarmTrail.CLOCK_CONFIRMED, title = "Wake up", due = t0, now = t0 + 10)
        val recent = AlarmTrail.recent(context, t0 - 1)
        assertEquals(listOf("local:b", "local:a"), recent.take(2).map { it.id })
        assertTrue(AlarmTrail.line(recent[1], zone).contains("not armed (inexact: exact alarms not allowed)"))
    }
}
