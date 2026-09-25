package com.jarvis.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether now is a useful time to speak — read from the phone, the watch and the log (§9). */
class AttentionTest {
    private val now = 1_800_000_000_000L
    private fun ago(min: Long) = now - min * 60_000L

    private fun a(
        sleep: SleepState = SleepState.AWAKE,
        activity: Activity = Activity.UNKNOWN,
        movement: Movement = Movement.UNKNOWN,
        conf: Double = 0.8,
    ) = Assessment(
        movement = Assessed(movement, conf, Provenance.INFERRED),
        sleep = Assessed(sleep, conf, Provenance.INFERRED),
        activity = Assessed(activity, conf, Provenance.INFERRED),
        availability = Assessed(Availability.AVAILABLE, conf, Provenance.INFERRED),
    )

    private fun read(
        assessment: Assessment = a(),
        screenOn: Boolean? = false,
        app: String? = null,
        inCall: Boolean? = null,
        ringer: String? = null,
        jarvisAt: Long? = null,
        dismissals: Int = 0,
        leftBehind: Assessed<Boolean>? = null,
    ) = AttentionModel.read(
        AttentionInputs(now, assessment, screenOn, ago(20), DeviceSignals(foregroundApp = app, inCall = inCall, ringer = ringer), jarvisAt, dismissals, leftBehind),
    ).value

    @Test
    fun `asleep is unavailable`() = assertEquals(AttentionState.UNAVAILABLE, read(a(sleep = SleepState.ASLEEP)))

    @Test
    fun `a call is busy, whatever else is true`() = assertEquals(AttentionState.BUSY, read(screenOn = true, app = "com.whatsapp", inCall = true))

    @Test
    fun `class and the gym are busy`() {
        assertEquals(AttentionState.BUSY, read(a(activity = Activity.IN_CLASS)))
        assertEquals(AttentionState.BUSY, read(a(activity = Activity.EXERCISING)))
    }

    @Test
    fun `a weak class read is not enough to call him busy`() {
        assertTrue(read(a(activity = Activity.IN_CLASS, conf = 0.3)) != AttentionState.BUSY)
    }

    @Test
    fun `looking at Jarvis, or having just answered it, is expecting interaction`() {
        assertEquals(AttentionState.EXPECTING_INTERACTION, read(screenOn = true, app = "com.jarvis.app"))
        assertEquals(AttentionState.EXPECTING_INTERACTION, read(screenOn = true, app = "com.android.chrome", jarvisAt = ago(1)))
    }

    @Test
    fun `a game or a film is mildly occupied, browsing is available`() {
        assertEquals(AttentionState.MILDLY_OCCUPIED, read(screenOn = true, app = "com.supercell.clashofclans"))
        assertEquals(AttentionState.MILDLY_OCCUPIED, read(screenOn = true, app = "com.google.android.youtube"))
        assertEquals(AttentionState.AVAILABLE, read(screenOn = true, app = "com.android.chrome"))
    }

    @Test
    fun `on the move is mildly occupied`() = assertEquals(AttentionState.MILDLY_OCCUPIED, read(a(activity = Activity.TRAVELLING, movement = Movement.VEHICLE)))

    @Test
    fun `awake with the phone down is interruptible`() = assertEquals(AttentionState.INTERRUPTIBLE, read())

    @Test
    fun `batting notifications away backs Jarvis off one step`() {
        assertEquals(AttentionState.MILDLY_OCCUPIED, read(screenOn = true, app = "com.android.chrome", dismissals = 2))
        assertEquals(AttentionState.AVAILABLE, read(screenOn = true, app = "com.android.chrome", dismissals = 1))
    }

    @Test
    fun `a phone left behind cannot reach him`() {
        val left = Assessed(true, 0.6, Provenance.INFERRED, listOf("watch link dropped"))
        assertEquals(AttentionState.UNAVAILABLE, read(leftBehind = left))
    }

    @Test
    fun `silent mode is a hint, not a wall`() = assertEquals(AttentionState.MILDLY_OCCUPIED, read(ringer = "silent"))

    @Test
    fun `apps are classed by package`() {
        assertEquals(AppFocus.JARVIS, AttentionModel.focusOf("com.jarvis.app.debug"))
        assertEquals(AppFocus.GAME, AttentionModel.focusOf("com.tencent.ig"))
        assertEquals(AppFocus.VIDEO, AttentionModel.focusOf("com.netflix.mediaclient"))
        assertEquals(AppFocus.NAVIGATION, AttentionModel.focusOf("com.google.android.apps.maps"))
        assertEquals(AppFocus.SOCIAL, AttentionModel.focusOf("com.whatsapp"))
        assertEquals(AppFocus.OTHER, AttentionModel.focusOf("com.android.settings"))
        assertEquals(AppFocus.NONE, AttentionModel.focusOf(null))
    }
}
