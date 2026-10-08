package com.jarvis.app.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His watch's own records, as the oraimo app's sync carried them on 2026-10-08 13:31 (overheard in logcat):
 * the pulse log five minutes apart, and steps by hour. The bytes below are the frames as they came.
 */
class WatchHealthTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun `the pulse log is a quarter of the day, five minutes a reading`() {
        // 0x35, quarter 2 (12:00–18:00): readings from 12:55 to 13:30.
        val payload = "02" + "00".repeat(11) + "68624d556a636c59" + "00".repeat(72 - 19)
        val reply = Moyoung.parse(Moyoung.packet(0x35, hex(payload))) as Moyoung.Reply.PulseLog
        assertTrue(reply.today)
        assertEquals(2, reply.quarter)
        assertEquals(104, reply.bpm[11])
        // The newest is 13:30, 89 bpm — logged at 13:32, as he watched.
        assertEquals((13 * 60 + 30) to 89, Moyoung.latestPulse(reply))
        // 0x3C is yesterday's.
        assertTrue(!(Moyoung.parse(Moyoung.packet(0x3C, hex("00" + "00".repeat(72)))) as Moyoung.Reply.PulseLog).today)
    }

    @Test
    fun `steps come by the hour, two bytes each, and the second day is today`() {
        val payload = "01" + "00000000c000" + "00".repeat(48 - 6)
        val reply = Moyoung.parse(Moyoung.packet(0x59, hex(payload))) as Moyoung.Reply.HourlySteps
        assertEquals(Moyoung.STEPS_TODAY, reply.day)
        assertEquals(192, reply.steps[2])
        assertEquals(192, reply.total)
    }
}
