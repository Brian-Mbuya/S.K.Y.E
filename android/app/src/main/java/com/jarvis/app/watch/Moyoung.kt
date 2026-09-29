package com.jarvis.app.watch

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID

/**
 * The MoYoung V2 wire protocol (2026-09-22), ported byte-for-byte from what
 * Jarvis proved against the real watch over BLE from the desktop, cross-checked
 * with Gadgetbridge. This is the language the Oraimo Watch 5 Max speaks — own
 * it and the phone owns the wrist.
 *
 * Pure Kotlin, no Android, so every packet is pinned on the JVM. The transport
 * ([BleWatchProvider]) just moves these bytes over GATT.
 *
 * Frame: `FE EA (0x20|size_hi) size_lo CMD payload…` where `size` is the whole
 * packet length (minimum 5, no payload) and there is no checksum on V2.
 * Commands go to [DATA_OUT] (0xFEE2); replies notify on [DATA_IN] (0xFEE3).
 *
 * 2026-09-23, from the Dell against the watch itself: the link runs at the
 * default ATT MTU (23), so a packet longer than 20 bytes goes as consecutive
 * 20-byte fragments — the watch reassembles by the length in the header. A
 * notification is `type, "Sender:message"` (the watch splits at the first
 * colon); the watch answers the classic alarm query with 0xF9, so alarms are
 * left alone. Read live: face #7, heart rate every 5 min, 10 000-step goal.
 */
object Moyoung {
    private fun u(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    // The MoYoung control service and its channels.
    val SERVICE: UUID = u("feea")
    val DATA_OUT: UUID = u("fee2") // phone -> watch (write without response)
    val DATA_IN: UUID = u("fee3") // watch -> phone (notify)
    val STEPS: UUID = u("fee1") // step/state characteristic (notify, read)
    val FILE_DATA: UUID = u("fee6") // phone -> watch file bytes (a face, a background)

    // Standard BLE services the watch also exposes.
    val HEART_RATE_SERVICE: UUID = u("180d")
    val HEART_RATE_MEASUREMENT: UUID = u("2a37")
    val BATTERY_SERVICE: UUID = u("180f")
    val BATTERY_LEVEL: UUID = u("2a19")
    val CCCD: UUID = u("2902") // client characteristic config, to enable notifications

    /** Bytes a single write may carry at the default MTU (23 − 3). */
    const val DEFAULT_CHUNK = 20

    // Commands (verified live: FIND_WATCH, TRIGGER_HEART_RATE and the queries).
    const val CMD_FIND_WATCH = 0x61
    const val CMD_FIND_PHONE = 0x62
    const val CMD_TRIGGER_HEART_RATE = 0x6D
    const val CMD_TIMED_HEART_RATE = 0x2F
    const val CMD_TRIGGER_SPO2 = 0x6B
    const val CMD_SYNC_TIME = 0x31
    const val CMD_SYNC_SLEEP_STEP = 0x33
    const val CMD_SEND_NOTIFICATION = 0x41
    const val CMD_SET_MUSIC_INFO = 0x44
    const val CMD_SET_WEATHER_LOCATION = 0x45
    const val CMD_NOTIFY_WEATHER_CHANGE = 0x64
    const val CMD_SWITCH_CAMERA_VIEW = 0x66
    const val CMD_NOTIFY_PHONE_OPERATION = 0x67
    const val CMD_SET_MUSIC_STATE = 0x7B
    const val CMD_ADVANCED_QUERY = 0xB9
    /** The watch's own settings Jarvis takes over (2026-09-23; each answered a query from the Dell). */
    const val CMD_SET_QUICK_VIEW = 0x18
    const val CMD_SET_SEDENTARY_REMINDER = 0x1D
    const val CMD_SET_DO_NOT_DISTURB_TIME = 0x71
    const val ARG_ADVANCED_SET_CALENDAR = 0x08

    // Notification icons. "Other apps" is switched off on Brian's watch (query 44 → 0),
    // so Jarvis speaks under the SMS icon, which is on.
    const val NOTIFY_SMS = 1
    const val NOTIFY_OTHER = 11

    /** What the music screen's buttons send (CMD_NOTIFY_PHONE_OPERATION). */
    enum class Operation(val code: Int) {
        PLAY_PAUSE(0), PREVIOUS(1), NEXT(2), REJECT_CALL(3), VOLUME_UP(4), VOLUME_DOWN(5), PLAY(6), PAUSE(7);

        companion object {
            fun of(code: Int): Operation? = entries.firstOrNull { it.code == code }
        }
    }

    /** Build a framed packet for [cmd] with an optional [payload]. */
    fun packet(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val size = 5 + payload.size
        return byteArrayOf(
            0xFE.toByte(),
            0xEA.toByte(),
            (0x20 or (size ushr 8)).toByte(),
            (size and 0xFF).toByte(),
            cmd.toByte(),
        ) + payload
    }

    /** A packet as the writes that carry it: consecutive [chunk]-byte pieces, in order. */
    fun fragments(packet: ByteArray, chunk: Int = DEFAULT_CHUNK): List<ByteArray> {
        require(chunk > 0)
        return (packet.indices step chunk).map { packet.copyOfRange(it, minOf(it + chunk, packet.size)) }
    }

    /** The whole length a frame says it has, from its first fragment; null if it is not a frame. */
    fun frameLength(first: ByteArray): Int? {
        if (first.size < 4 || first[0] != 0xFE.toByte() || first[1] != 0xEA.toByte()) return null
        val b2 = first[2].toInt() and 0xFF
        val high = if (b2 >= 0x20) b2 - 0x20 else 0
        return (high shl 8) or (first[3].toInt() and 0xFF)
    }

    /** Joins the watch's fragments back into packets, by the length in each header. */
    class Reassembler {
        private var buffer = ByteArray(0)
        private var need = 0

        /** Feed one notification; returns the packets it completed (usually zero or one). */
        fun push(fragment: ByteArray): List<ByteArray> {
            val out = mutableListOf<ByteArray>()
            var data = fragment
            while (data.isNotEmpty()) {
                if (buffer.isEmpty()) {
                    val length = frameLength(data) ?: return out.also { reset() } // not a frame: drop it
                    if (length < 5) return out.also { reset() }
                    need = length
                }
                val take = minOf(need - buffer.size, data.size)
                buffer += data.copyOfRange(0, take)
                data = data.copyOfRange(take, data.size)
                if (buffer.size >= need) {
                    out += buffer
                    reset()
                }
            }
            return out
        }

        private fun reset() {
            buffer = ByteArray(0)
            need = 0
        }
    }

    // --- files: a face or a background, driven by the watch (2026-09-29) --------------------
    //
    // From dawfu (MIT) and DaFup (facts only): the phone says "file F, N bytes"; the watch asks
    // for each 244-byte chunk by number; the phone answers on FEE6; the watch ends with a
    // checksum, and the phone acknowledges. File 0x6E is the user's own face (6), 0x74 the
    // gallery slot (13). NOT YET PROVEN ON HIS WATCH — scripts/watch/push_face.py proves it from
    // the desktop first; the phone's button for it is marked a test until then.

    /** The user's own face: where a custom background goes. */
    const val FILE_USER_FACE = 0x6E

    /** Bytes per requested chunk, as the watch counts them. Needs an MTU of 247 or more. */
    const val FILE_CHUNK = 244

    fun fileStart(fileId: Int, size: Int): ByteArray =
        byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x20, 0x09, fileId.toByte(), (size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte())

    fun fileFinish(fileId: Int): ByteArray = byteArrayOf(0xFE.toByte(), 0xEA.toByte(), 0x20, 0x09, fileId.toByte(), 0, 0, 0, 0)

    /** Show the background face. */
    fun showBackground(): ByteArray = packet(0x29)

    /** Pick face [n]. */
    fun pickFace(n: Int): ByteArray = packet(0x19, byteArrayOf(n.toByte()))

    /** Chunk [n] of [data], or null past the end. */
    fun fileChunk(data: ByteArray, n: Int): ByteArray? {
        val from = n.toLong() * FILE_CHUNK
        if (n < 0 || from >= data.size) return null
        return data.copyOfRange(from.toInt(), minOf(data.size, from.toInt() + FILE_CHUNK))
    }

    /** ARGB pixels as RGB565, two bytes a pixel, little-endian unless [bigEndian]. */
    fun rgb565(pixels: IntArray, bigEndian: Boolean = false): ByteArray {
        val out = ByteArray(pixels.size * 2)
        for ((i, px) in pixels.withIndex()) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val v = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b ushr 3)
            val hi = (v ushr 8).toByte()
            val lo = v.toByte()
            if (bigEndian) {
                out[2 * i] = hi
                out[2 * i + 1] = lo
            } else {
                out[2 * i] = lo
                out[2 * i + 1] = hi
            }
        }
        return out
    }

    /** Make the watch vibrate/ring — "find my watch". Verified live (`FE EA 20 05 61`). */
    fun findWatch(): ByteArray = packet(CMD_FIND_WATCH)

    /** Ask the watch to measure heart rate now; it replies on [DATA_IN] with [CMD_TRIGGER_HEART_RATE]. */
    fun triggerHeartRate(): ByteArray = packet(CMD_TRIGGER_HEART_RATE)

    /** Ask the watch to sync its stored steps + sleep. */
    fun syncSleepAndStep(): ByteArray = packet(CMD_SYNC_SLEEP_STEP)

    /**
     * The watch keeps its clock in GMT+8 whatever the phone's zone: a moment is
     * sent as the local wall-clock time *read as if* it were GMT+8.
     */
    fun watchTime(local: LocalDateTime): Long = local.toEpochSecond(ZoneOffset.ofHours(8))

    /** Set the watch's clock: 4-byte big-endian watch time, then the (ignored) zone byte 8. */
    fun syncTime(now: ZonedDateTime): ByteArray {
        val t = watchTime(now.toLocalDateTime())
        val payload =
            byteArrayOf(
                ((t ushr 24) and 0xFF).toByte(),
                ((t ushr 16) and 0xFF).toByte(),
                ((t ushr 8) and 0xFF).toByte(),
                (t and 0xFF).toByte(),
                8,
            )
        return packet(CMD_SYNC_TIME, payload)
    }

    /**
     * A notification on the wrist: the icon byte, then "Sender:message" — the
     * watch shows the part before the first colon as who it is from, so a colon
     * in the sender is replaced. Kept short: the wrist is a glance.
     */
    fun notification(sender: String, text: String, type: Int = NOTIFY_SMS): ByteArray {
        val who = sender.replace(':', ';').take(24)
        val body = "$who:${text.replace('\n', ' ').take(160)}".toByteArray(Charsets.UTF_8)
        return packet(CMD_SEND_NOTIFICATION, byteArrayOf((type and 0xFF).toByte()) + body)
    }

    /** The music screen's title line — Jarvis's status line on the wrist. */
    fun musicTrack(text: String): ByteArray = packet(CMD_SET_MUSIC_INFO, byteArrayOf(0) + text.take(40).toByteArray(Charsets.UTF_8))

    /** The music screen's second line. */
    fun musicArtist(text: String): ByteArray = packet(CMD_SET_MUSIC_INFO, byteArrayOf(1) + text.take(40).toByteArray(Charsets.UTF_8))

    /** Whether the music screen shows "playing" — the status line is only drawn while it does. */
    fun musicState(playing: Boolean): ByteArray = packet(CMD_SET_MUSIC_STATE, byteArrayOf(if (playing) 1 else 0))

    /** Do-not-disturb from [from] to [until]; 00:00–00:00 is off. {start_h, start_m, end_h, end_m}. */
    fun doNotDisturb(from: java.time.LocalTime, until: java.time.LocalTime): ByteArray =
        packet(CMD_SET_DO_NOT_DISTURB_TIME, byteArrayOf(from.hour.toByte(), from.minute.toByte(), until.hour.toByte(), until.minute.toByte()))

    /** The watch's own "sat too long" buzz. */
    fun sedentaryReminder(on: Boolean): ByteArray = packet(CMD_SET_SEDENTARY_REMINDER, byteArrayOf(if (on) 1 else 0))

    /** Raise-to-wake. */
    fun quickView(on: Boolean): ByteArray = packet(CMD_SET_QUICK_VIEW, byteArrayOf(if (on) 1 else 0))

    /** The weather screen's place name, which some faces print under the clock. */
    fun weatherLocation(text: String): ByteArray = packet(CMD_SET_WEATHER_LOCATION, text.take(24).toByteArray(Charsets.UTF_8))

    /** Calendar (experimental — unverified on the Watch 5 Max, off by default): clear the list. */
    fun calendarClear(): ByteArray = packet(CMD_ADVANCED_QUERY, byteArrayOf(ARG_ADVANCED_SET_CALENDAR.toByte(), 0x06))

    /** Calendar: item [index] (0..11) with its title, start/end clock and start as watch time, little-endian. */
    fun calendarItem(index: Int, title: String, start: LocalDateTime, end: LocalDateTime): ByteArray {
        val t = title.take(30).toByteArray(Charsets.UTF_8)
        val w = watchTime(start)
        val tail =
            byteArrayOf(
                start.hour.toByte(), start.minute.toByte(), end.hour.toByte(), end.minute.toByte(),
                (w and 0xFF).toByte(), ((w ushr 8) and 0xFF).toByte(), ((w ushr 16) and 0xFF).toByte(), ((w ushr 24) and 0xFF).toByte(),
            )
        return packet(CMD_ADVANCED_QUERY, byteArrayOf(ARG_ADVANCED_SET_CALENDAR.toByte(), 0x00, index.toByte(), t.size.toByte()) + t + tail)
    }

    /** Calendar: the list is complete. */
    fun calendarFinished(): ByteArray = packet(CMD_ADVANCED_QUERY, byteArrayOf(ARG_ADVANCED_SET_CALENDAR.toByte(), 0x05))

    /** What the watch said back, or did. */
    sealed interface Reply {
        /**
         * A measured heart rate, or null when the watch has no reading. [notWorn]
         * is the watch's own 0xFF: it is not on a wrist (verified live, 22 Sep).
         */
        data class HeartRate(val bpm: Int?, val notWorn: Boolean = false) : Reply

        /** The "find my phone" button — Jarvis answers with what is next. */
        data object FindPhone : Reply

        /** A button on the music screen. */
        data class PhoneOperation(val operation: Operation?, val code: Int) : Reply

        /** The camera button (the remote shutter screen). */
        data object Camera : Reply

        /** The watch asks for the weather again (after a workout, or opening that screen). */
        data object WeatherRequest : Reply

        /** The watch asks for chunk [chunk] of file [fileId]. */
        data class FileRequest(val fileId: Int, val chunk: Int) : Reply

        /** The watch has the whole file; [checksum] is its own (algorithm unknown). */
        data class FileDone(val fileId: Int, val checksum: Long) : Reply

        /** Anything Jarvis does not parse yet — kept so the log can grow the protocol. */
        data class Unknown(val cmd: Int, val payload: ByteArray) : Reply
    }

    /** Parse a complete [DATA_IN] packet (see [Reassembler]). Returns null if it is not a MoYoung frame. */
    fun parse(data: ByteArray): Reply? {
        if (data.size < 5) return null
        if (data[0] != 0xFE.toByte() || data[1] != 0xEA.toByte()) return null
        val cmd = data[4].toInt() and 0xFF
        val payload = if (data.size > 5) data.copyOfRange(5, data.size) else ByteArray(0)
        return when (cmd) {
            CMD_TRIGGER_HEART_RATE, CMD_TIMED_HEART_RATE -> {
                val raw = payload.firstOrNull()?.let { it.toInt() and 0xFF }
                Reply.HeartRate(raw?.takeIf { it in 1..250 }, notWorn = raw == 0xFF)
            }
            CMD_FIND_PHONE -> Reply.FindPhone
            CMD_NOTIFY_PHONE_OPERATION -> {
                val code = payload.firstOrNull()?.toInt()?.and(0xFF) ?: -1
                Reply.PhoneOperation(Operation.of(code), code)
            }
            CMD_SWITCH_CAMERA_VIEW -> Reply.Camera
            CMD_NOTIFY_WEATHER_CHANGE -> Reply.WeatherRequest
            FILE_USER_FACE, 0x74 ->
                when (payload.size) {
                    2 -> Reply.FileRequest(cmd, ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF))
                    4 -> Reply.FileDone(cmd, payload.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) })
                    else -> Reply.Unknown(cmd, payload)
                }
            else -> Reply.Unknown(cmd, payload)
        }
    }

    /** The standard Battery Level characteristic (0..100), from its single byte. */
    fun batteryLevel(raw: ByteArray): Int? = raw.firstOrNull()?.let { (it.toInt() and 0xFF).coerceIn(0, 100) }

    /** One read of [STEPS], as the candidate layout would have it. */
    data class StepsFrame(val steps: Int, val distanceM: Int?, val kcal: Int?)

    /**
     * FEE1 read raw (2026-09-24). Its layout is **not verified on this watch**:
     * this is the MoYoung layout Gadgetbridge reads — steps, metres, kcal as
     * three little-endian 24-bit numbers. It is logged beside Health Connect's
     * count and used for nothing else until a device run shows the two agree.
     */
    fun stepsCandidate(raw: ByteArray): StepsFrame? {
        fun u24(i: Int): Int? = if (raw.size >= i + 3) (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8) or ((raw[i + 2].toInt() and 0xFF) shl 16) else null
        return u24(0)?.let { StepsFrame(it, u24(3), u24(6)) }
    }

    fun hex(raw: ByteArray): String = raw.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** The standard Heart Rate Measurement characteristic (0x2A37): flags byte, then 8- or 16-bit BPM. */
    fun heartRateMeasurement(raw: ByteArray): Int? {
        if (raw.isEmpty()) return null
        val flags = raw[0].toInt()
        val sixteenBit = flags and 0x01 == 0x01
        return if (sixteenBit) {
            if (raw.size < 3) null else ((raw[1].toInt() and 0xFF) or ((raw[2].toInt() and 0xFF) shl 8)).takeIf { it in 1..250 }
        } else {
            if (raw.size < 2) null else (raw[1].toInt() and 0xFF).takeIf { it in 1..250 }
        }
    }
}
