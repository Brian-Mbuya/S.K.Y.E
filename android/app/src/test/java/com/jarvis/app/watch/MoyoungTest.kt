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
    fun `a face goes as file 0x6E, asked for packet by packet, acknowledged at the end`() {
        // 240 × 296 + 140 × 163 pixels, two bytes each = 187 720 bytes = 0x0002DD48 (proven on his watch).
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0x00, 0x02, 0xDD, 0x48), Moyoung.fileStart(Moyoung.FILE_USER_FACE, 187_720))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0, 0, 0, 0), Moyoung.fileAck(0x6E, ok = true))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0xFF, 0xFF, 0xFF, 0xFF), Moyoung.fileAck(0x6E, ok = false))
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x05, 0x39), Moyoung.layoutQuery())
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x05, 0x29), Moyoung.faceQuery())
        assertArrayEquals(bytes(0xFE, 0xEA, 0x20, 0x06, 0x19, 0x06), Moyoung.pickFace(Moyoung.FACE_CUSTOM))
        assertEquals(Moyoung.Reply.FileRequest(0x6E, 300), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x07, 0x6E, 0x01, 0x2C)))
        // The end, with the watch's CRC (0x5539 was his watch's for the Jarvis face, matching ours).
        assertEquals(Moyoung.Reply.FileDone(0x6E, 0x5539), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0xFF, 0xFF, 0x55, 0x39)))
        // The refusal that a file without its thumbnail got: an end before anything was asked for.
        assertEquals(Moyoung.Reply.FileDone(0x6E, 0x0001), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x09, 0x6E, 0xFF, 0xFF, 0x00, 0x01)))
        assertEquals(Moyoung.Reply.FileDone(0x6E, 0xFFFF), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x07, 0x6E, 0xFF, 0xFF)))
        // 0xF3 is the same reply under the SDK's other name.
        assertEquals(Moyoung.Reply.FileRequest(0x6E, 2), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x07, 0xF3, 0x00, 0x02)))
    }

    @Test
    fun `the watch says its packet length, its layout and its face`() {
        assertEquals(Moyoung.Reply.PacketLength(10_240), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x08, 0xBA, 0x01, 0x00, 0x28)))
        // 0xBA 02 is the JieLi face info, not a length.
        assertEquals(0xBA, (Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x08, 0xBA, 0x02, 0x35, 0x03)) as Moyoung.Reply.Unknown).cmd)
        assertEquals(Moyoung.Reply.Face(6), Moyoung.parse(bytes(0xFE, 0xEA, 0x20, 0x06, 0x29, 0x06)))
        // His watch's own answer to 0x39, byte for byte (2026-09-29, after the Dell's first layout write).
        val layout =
            Moyoung.parse(
                bytes(
                    0xFE, 0xEA, 0x20, 0x33, 0x39, 0x00, 0x00, 0x01, 0xFF, 0xFF,
                    0x0D, 0x09, 0x0B, 0x08, 0x02, 0x05, 0x00, 0x08, 0x04, 0x0C, 0x02, 0x04, 0x0F, 0x08, 0x0C, 0x03,
                    0x01, 0x03, 0x02, 0x0D, 0x08, 0x01, 0x0F, 0x02, 0x0E, 0x00, 0x01, 0x0A, 0x07, 0x00, 0x00, 0x00,
                    0x00, 0xF0, 0x00, 0x8C, 0x01, 0x28, 0x00, 0xA3, 0xFF,
                ),
            ) as Moyoung.Reply.Layout
        assertEquals(Moyoung.Reply.Layout(0, 0xFFFF, "d9b825084c24f8c3132d81f2e01a7000", 240, 296, 140, 163, 0xFF), layout)
        assertEquals(187_720, layout.fileSize)
    }

    @Test
    fun `packets are cut at the watch's length, the last one short, none past the end`() {
        val data = ByteArray(187_720) { it.toByte() }
        assertEquals(10_240, Moyoung.fileChunk(data, 0, 10_240)!!.size)
        assertEquals((10_240 * 5).toByte(), Moyoung.fileChunk(data, 5, 10_240)!![0])
        assertEquals(187_720 - 18 * 10_240, Moyoung.fileChunk(data, 18, 10_240)!!.size)
        assertNull(Moyoung.fileChunk(data, 19, 10_240))
        assertEquals(Moyoung.DEFAULT_PACKET, Moyoung.fileChunk(data, 0)!!.size)
    }

    @Test
    fun `the checksum is the SDK's CRC-16 seeded 0xFEEA`() {
        assertEquals(0xFEEA, Moyoung.crc16(ByteArray(0)))
        assertEquals(0xE4D1, Moyoung.crc16(bytes(0x00)))
        assertEquals(0x6CAA, Moyoung.crc16(bytes(0x00, 0x00)))
    }

    @Test
    fun `the face file is the background then the thumbnail, big-endian`() {
        val file = Moyoung.faceFile(intArrayOf(0xFFFF0000.toInt()), intArrayOf(0xFF0000FF.toInt(), 0xFF00FF00.toInt()))
        assertArrayEquals(bytes(0xF8, 0x00, 0x00, 0x1F, 0x07, 0xE0), file)
    }

    @Test
    fun `RGB565 packs 5-6-5, little-endian by default`() {
        // Pure red, green and blue, and the face's warm black (0x070605).
        val px = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF070605.toInt())
        assertArrayEquals(bytes(0x00, 0xF8, 0xE0, 0x07, 0x1F, 0x00, 0x20, 0x00), Moyoung.rgb565(px))
        assertArrayEquals(bytes(0xF8, 0x00, 0x07, 0xE0, 0x00, 0x1F, 0x00, 0x20), Moyoung.rgb565(px, bigEndian = true))
    }
}
