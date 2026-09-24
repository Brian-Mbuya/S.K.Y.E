package com.jarvis.app.brain

import com.jarvis.app.watch.WatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watch is a second witness, and a witness is only as good as the time
 * of its testimony (2026-09-24). Stale watch data is never current.
 */
class WatchFusionTest {
    private val now = 1_800_000_000_000L
    private fun ago(min: Long) = now - min * 60_000L

    @Test
    fun `a heart rate measured hours ago is not a current one, however recently it was read`() {
        // The old bug: Health Connect read this tick, sample from the morning.
        val w = WatchState(heartRate = 58, heartRateAt = ago(9 * 60), heartRateSource = "health", healthReadAt = now)
        assertNull(WatchFusion.freshHeartRate(w, now))
        assertEquals(WatchPresence.ABSENT, WatchFusion.presence(w, now).value)
    }

    @Test
    fun `a heart rate from ten minutes ago still describes him`() {
        val w = WatchState(heartRate = 72, heartRateAt = ago(10), heartRateSource = "health")
        assertEquals(72, WatchFusion.freshHeartRate(w, now))
        val p = WatchFusion.presence(w, now)
        assertEquals(WatchPresence.PRESENT, p.value)
        assertEquals(Provenance.OBSERVED, p.basis)
        assertEquals(ago(10), p.at)
    }

    @Test
    fun `the newest witness wins, and a reading outside the living range is none`() {
        val ble = WatchFusion.Sample(80, ago(3), "ble")
        val hc = WatchFusion.Sample(64, ago(30), "health")
        assertEquals(ble, WatchFusion.latest(ble, hc))
        assertEquals(hc, WatchFusion.latest(WatchFusion.Sample(1, ago(1), "ble"), hc))
        assertNull(WatchFusion.latest(null, null))
    }

    @Test
    fun `connected means the link is up and spoke recently, not that data exists`() {
        assertEquals(WatchPresence.CONNECTED, WatchFusion.presence(WatchState(connected = true, lastSeenAt = ago(2)), now).value)
        // An open handle that has said nothing for an hour is not a connection.
        assertEquals(WatchPresence.STALE, WatchFusion.presence(WatchState(connected = true, lastSeenAt = ago(60)), now).value)
        assertEquals(WatchPresence.UNKNOWN, WatchFusion.presence(WatchState(), now).value)
    }

    @Test
    fun `off the wrist after the last pulse means the pulse no longer counts`() {
        val w = WatchState(connected = true, lastSeenAt = ago(1), heartRate = 70, heartRateAt = ago(8), offWristAt = ago(2))
        assertNull(WatchFusion.freshHeartRate(w, now))
        val worn = WatchFusion.worn(w, now)!!
        assertFalse(worn.value)
        // …and a pulse measured after the off-wrist reply puts it back on.
        val back = w.copy(heartRateAt = ago(1), offWristAt = ago(5))
        assertTrue(WatchFusion.worn(back, now)!!.value)
    }

    @Test
    fun `nothing recent says whether it is worn`() {
        assertNull(WatchFusion.worn(WatchState(heartRate = 70, heartRateAt = ago(90)), now))
    }

    @Test
    fun `a reading from the future is refused`() {
        assertNull(WatchFusion.freshHeartRate(WatchState(heartRate = 70, heartRateAt = now + 10 * 60_000L), now))
    }

    @Test
    fun `the phone left behind needs a dropped link, a still phone and nobody touching it`() {
        val dropped = WatchState(connected = false, linkLostAt = ago(25), bluetoothOn = true)
        val left = WatchFusion.phoneLeftBehind(dropped, now, lastInteractiveAt = ago(40), phoneStill = true)!!
        assertTrue(left.value)
        assertEquals(Provenance.INFERRED, left.basis)
        // Touched since the drop: he has the phone.
        assertFalse(WatchFusion.phoneLeftBehind(dropped, now, lastInteractiveAt = ago(5), phoneStill = true)!!.value)
        // Too soon after the drop to say anything (a Bluetooth hiccup).
        assertNull(WatchFusion.phoneLeftBehind(dropped.copy(linkLostAt = ago(4)), now, ago(40), true))
        // Bluetooth off explains the drop.
        assertNull(WatchFusion.phoneLeftBehind(dropped.copy(bluetoothOn = false), now, ago(40), true))
        // Link back: nothing to say.
        assertNull(WatchFusion.phoneLeftBehind(dropped.copy(connected = true), now, ago(40), true))
    }
}
