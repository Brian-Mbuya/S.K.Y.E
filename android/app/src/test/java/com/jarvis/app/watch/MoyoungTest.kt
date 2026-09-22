package com.jarvis.app.watch

import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The MoYoung wire format, pinned to the exact bytes Jarvis exchanged with the
 * real watch over BLE. If the framing drifts, the watch stops listening — so
 * these are the contract.
 */
class MoyoungTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun `find-watch is the verified five-byte frame`() {
        // Sent live to the wrist: FE EA 20 05 61.
        assertEquals("feea200561", hex(Moyoung.findWatch()))
    }

    @Test
    fun `trigger heart rate is the verified frame`() {
        assertEquals("feea20056d", hex(Moyoung.triggerHeartRate()))
    }

    @Test
    fun `the size byte counts the whole packet, header included`() {
        // one-byte payload -> size 6
        assertEquals("feea2006410f", hex(Moyoung.packet(0x41, byteArrayOf(0x0f))))
    }

    @Test
    fun `heart-rate reply of 0xff means not worn, a real value parses`() {
        // The live reply was feea20066dff -> no reading.
        assertNull((Moyoung.parse(bytes("feea20066dff")) as Moyoung.Reply.HeartRate).bpm)
        assertEquals(75, (Moyoung.parse(bytes("feea20066d4b")) as Moyoung.Reply.HeartRate).bpm)
    }

    @Test
    fun `a non-MoYoung frame is not parsed`() {
        assertNull(Moyoung.parse(bytes("0011223344")))
        assertNull(Moyoung.parse(bytes("feea")))
    }

    @Test
    fun `battery level is the single byte, clamped`() {
        assertEquals(36, Moyoung.batteryLevel(byteArrayOf(0x24)))
        assertEquals(100, Moyoung.batteryLevel(byteArrayOf(0xF0.toByte())))
    }

    @Test
    fun `standard heart-rate measurement handles 8- and 16-bit`() {
        assertEquals(75, Moyoung.heartRateMeasurement(byteArrayOf(0x00, 0x4b)))
        assertEquals(44, Moyoung.heartRateMeasurement(byteArrayOf(0x01, 0x2c, 0x00))) // 16-bit flag, 0x002c = 44
    }

    @Test
    fun `sync-time carries a big-endian epoch and tz hours`() {
        val t = ZonedDateTime.of(2026, 9, 22, 12, 0, 0, 0, ZoneOffset.ofHours(3))
        val p = Moyoung.syncTime(t)
        val epoch = t.toEpochSecond()
        assertArrayEquals(
            byteArrayOf(
                ((epoch ushr 24) and 0xFF).toByte(),
                ((epoch ushr 16) and 0xFF).toByte(),
                ((epoch ushr 8) and 0xFF).toByte(),
                (epoch and 0xFF).toByte(),
                0x03,
            ),
            p.copyOfRange(5, p.size),
        )
    }

    private fun bytes(h: String) = ByteArray(h.length / 2) { ((h.substring(it * 2, it * 2 + 2)).toInt(16)).toByte() }
}
