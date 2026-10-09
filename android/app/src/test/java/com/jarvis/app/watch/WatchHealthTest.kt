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
    fun `a night comes as phases of three bytes - kind, hour, minute - and an empty one is no night`() {
        // 0x32: 23:40 light, 01:00 deep, 05:30 up.
        val night = Moyoung.parse(Moyoung.packet(0x32, hex("01172802010000051e"))) as Moyoung.Reply.Sleep
        assertEquals(0, night.nightsAgo)
        assertEquals(listOf(1 to 23 * 60 + 40, 2 to 60, 0 to 5 * 60 + 30), night.phases)
        assertEquals(350, com.jarvis.app.brain.BodySense.watchNight(night.phases, java.time.LocalDate.of(2026, 10, 9))!!.minutes)
        // What his watch sent at 13:31 on 10-08: nothing staged.
        assertTrue((Moyoung.parse(Moyoung.packet(0x32, ByteArray(0))) as Moyoung.Reply.Sleep).phases.isEmpty())
        // 0x33 with 1 first is the night before.
        assertEquals(1, (Moyoung.parse(Moyoung.packet(0x33, hex("01" + "011600" + "000600"))) as Moyoung.Reply.Sleep).nightsAgo)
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
