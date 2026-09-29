package com.jarvis.app.watch

import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `the FEE1 candidate reads three little-endian 24-bit numbers, and says nothing from too little`() {
        // 4 238 steps, 2 826 m, 134 kcal — the layout Gadgetbridge reads, unverified on this watch.
        val frame = Moyoung.stepsCandidate(byteArrayOf(0x8E.toByte(), 0x10, 0x00, 0x0A, 0x0B, 0x00, 0x86.toByte(), 0x00, 0x00))!!
        assertEquals(Moyoung.StepsFrame(4238, 2826, 134), frame)
        assertEquals("8e10000a0b00860000", Moyoung.hex(byteArrayOf(0x8E.toByte(), 0x10, 0x00, 0x0A, 0x0B, 0x00, 0x86.toByte(), 0x00, 0x00)))
        assertEquals(Moyoung.StepsFrame(16, null, null), Moyoung.stepsCandidate(byteArrayOf(0x10, 0x00, 0x00, 0x01)))
        assertEquals(null, Moyoung.stepsCandidate(byteArrayOf(0x10, 0x00)))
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
    fun `sync-time sends local wall time as if it were GMT+8, big-endian, then 8`() {
        // The watch keeps GMT+8 internally (Gadgetbridge MoyoungConstants).
        val t = ZonedDateTime.of(2026, 9, 22, 12, 0, 0, 0, ZoneOffset.ofHours(3))
        val p = Moyoung.syncTime(t)
        val w = t.toLocalDateTime().toEpochSecond(ZoneOffset.ofHours(8))
        assertArrayEquals(
            byteArrayOf(((w ushr 24) and 0xFF).toByte(), ((w ushr 16) and 0xFF).toByte(), ((w ushr 8) and 0xFF).toByte(), (w and 0xFF).toByte(), 0x08),
            p.copyOfRange(5, p.size),
        )
    }

    // --- 2026-09-23, from the Dell against the watch: fragments, the real notification shape ----

    @Test
    fun `a long packet goes as 20-byte fragments that rejoin exactly`() {
        val n = Moyoung.notification("Jarvis", "Link check from the Dell. Today: COSC 435 13:00 BSL303, COSC 464 16:00 SRP B01A.")
        val parts = Moyoung.fragments(n)
        assertEquals(listOf(20, 20, 20, 20), parts.dropLast(1).map { it.size })
        assertTrue(parts.last().size in 1..20)
        assertArrayEquals(n, parts.reduce { a, b -> a + b })
        // And the watch's own fragments rejoin by the header's length.
        val r = Moyoung.Reassembler()
        val out = parts.flatMap { r.push(it) }
        assertEquals(1, out.size)
        assertArrayEquals(n, out.single())
    }

    @Test
    fun `two short replies in one notification are both read`() {
        val r = Moyoung.Reassembler()
        val out = r.push(bytes("feea20066d4b" + "feea20066701"))
        assertEquals(2, out.size)
        assertEquals(75, (Moyoung.parse(out[0]) as Moyoung.Reply.HeartRate).bpm)
        assertEquals(Moyoung.Operation.PREVIOUS, (Moyoung.parse(out[1]) as Moyoung.Reply.PhoneOperation).operation)
    }

    @Test
    fun `a notification is the icon byte then sender colon message`() {
        val n = Moyoung.notification("Jar:vis", "Leave by 12:48")
        assertEquals(Moyoung.CMD_SEND_NOTIFICATION, n[4].toInt())
        assertEquals(Moyoung.NOTIFY_SMS, n[5].toInt())
        assertEquals("Jar;vis:Leave by 12:48", String(n.copyOfRange(6, n.size), Charsets.UTF_8))
    }

    @Test
    fun `the buttons parse`() {
        assertEquals(Moyoung.Reply.FindPhone, Moyoung.parse(bytes("feea200662")))
        assertEquals(Moyoung.Operation.PLAY_PAUSE, (Moyoung.parse(bytes("feea20066700")) as Moyoung.Reply.PhoneOperation).operation)
        assertEquals(Moyoung.Operation.NEXT, (Moyoung.parse(bytes("feea20066702")) as Moyoung.Reply.PhoneOperation).operation)
        assertEquals(Moyoung.Reply.Camera, Moyoung.parse(bytes("feea200566")))
        // The unknown 0xF9 the watch sends on connect stays unknown, not a crash.
        assertTrue(Moyoung.parse(bytes("feea2007f90200")) is Moyoung.Reply.Unknown)
    }

    @Test
    fun `the music screen lines carry the status`() {
        val track = Moyoung.musicTrack("13:00 COSC 435 BSL303")
        assertEquals("feea201b4400", hex(track.copyOfRange(0, 6))) // 5 + 1 + 21 bytes
        assertEquals("13:00 COSC 435 BSL303", String(track.copyOfRange(6, track.size), Charsets.UTF_8))
        assertEquals("feea20067b01", hex(Moyoung.musicState(true)))
    }

    private fun bytes(h: String) = ByteArray(h.length / 2) { ((h.substring(it * 2, it * 2 + 2)).toInt(16)).toByte() }

    @Test
    fun `the watch's own settings are the bytes the watch answered to`() {
        val dnd = Moyoung.doNotDisturb(java.time.LocalTime.of(23, 0), java.time.LocalTime.of(7, 0))
        org.junit.Assert.assertEquals(listOf(0x17, 0x00, 0x07, 0x00), dnd.drop(5).map { it.toInt() and 0xFF })
        org.junit.Assert.assertEquals(0x71, dnd[4].toInt() and 0xFF)
        org.junit.Assert.assertEquals(listOf(0x1D, 0x00), Moyoung.sedentaryReminder(false).drop(4).map { it.toInt() and 0xFF })
        org.junit.Assert.assertEquals(listOf(0x18, 0x01), Moyoung.quickView(true).drop(4).map { it.toInt() and 0xFF })
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `a face goes as file 0x6E, asked for chunk by chunk, acknowledged at the end`() {
        // 240 × 296 × 2 = 142 080 bytes = 0x00022B00.
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0x00, 0x02, 0x2B, 0x00), Moyoung.fileStart(Moyoung.FILE_USER_FACE, 142_080))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0, 0, 0, 0), Moyoung.fileFinish(0x6E))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x05, 0x29), Moyoung.showBackground())
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x06, 0x19, 0x07), Moyoung.pickFace(7))
        assertEquals(Moyoung.Reply.FileRequest(0x6E, 300), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x07, 0x6E, 0x01, 0x2C)))
        assertEquals(Moyoung.Reply.FileDone(0x6E, 0xDEADBEEFL), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0xDE, 0xAD, 0xBE, 0xEF)))
    }

    @Test
    fun `chunks are 244 bytes by number, the last one short, none past the end`() {
        val data = ByteArray(142_080) { it.toByte() }
        assertEquals(244, Moyoung.fileChunk(data, 0)!!.size)
        assertEquals((244 * 5).toByte(), Moyoung.fileChunk(data, 5)!![0])
        assertEquals(142_080 - 582 * 244, Moyoung.fileChunk(data, 582)!!.size)
        assertNull(Moyoung.fileChunk(data, 583))
    }

    @Test
    fun `RGB565 packs 5-6-5, little-endian by default`() {
        // Pure red, green and blue, and the face's warm black (0x070605).
        val px = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF070605.toInt())
        assertArrayEquals(bytes(0x00, 0xF8, 0xE0, 0x07, 0x1F, 0x00, 0x20, 0x00), Moyoung.rgb565(px))
        assertArrayEquals(bytes(0xF8, 0x00, 0x07, 0xE0, 0x00, 0x1F, 0x00, 0x20), Moyoung.rgb565(px, bigEndian = true))
    }
}
