package com.jarvis.app.watch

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
 */
object Moyoung {
    private fun u(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    // The MoYoung control service and its channels.
    val SERVICE: UUID = u("feea")
    val DATA_OUT: UUID = u("fee2") // phone -> watch (write without response)
    val DATA_IN: UUID = u("fee3") // watch -> phone (notify)
    val STEPS: UUID = u("fee1") // step/state characteristic (notify, read)

    // Standard BLE services the watch also exposes.
    val HEART_RATE_SERVICE: UUID = u("180d")
    val HEART_RATE_MEASUREMENT: UUID = u("2a37")
    val BATTERY_SERVICE: UUID = u("180f")
    val BATTERY_LEVEL: UUID = u("2a19")
    val CCCD: UUID = u("2902") // client characteristic config, to enable notifications

    // Commands (verified: FIND_WATCH and TRIGGER_HEART_RATE round-tripped live).
    const val CMD_FIND_WATCH = 0x61
    const val CMD_FIND_PHONE = 0x62
    const val CMD_TRIGGER_HEART_RATE = 0x6D
    const val CMD_TIMED_HEART_RATE = 0x2F
    const val CMD_TRIGGER_SPO2 = 0x6B
    const val CMD_SYNC_TIME = 0x31
    const val CMD_SYNC_SLEEP_STEP = 0x33
    const val CMD_SEND_NOTIFICATION = 0x41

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

    /** Make the watch vibrate/ring — "find my watch". Verified live (`FE EA 20 05 61`). */
    fun findWatch(): ByteArray = packet(CMD_FIND_WATCH)

    /** Ask the watch to measure heart rate now; it replies on [DATA_IN] with [CMD_TRIGGER_HEART_RATE]. */
    fun triggerHeartRate(): ByteArray = packet(CMD_TRIGGER_HEART_RATE)

    /** Ask the watch to sync its stored steps + sleep. */
    fun syncSleepAndStep(): ByteArray = packet(CMD_SYNC_SLEEP_STEP)

    /** Set the watch's clock: 4-byte big-endian epoch seconds + a timezone-offset byte (hours). */
    fun syncTime(now: ZonedDateTime): ByteArray {
        val epoch = now.toEpochSecond()
        val tzHours = now.offset.totalSeconds / 3600
        val payload =
            byteArrayOf(
                ((epoch ushr 24) and 0xFF).toByte(),
                ((epoch ushr 16) and 0xFF).toByte(),
                ((epoch ushr 8) and 0xFF).toByte(),
                (epoch and 0xFF).toByte(),
                (tzHours and 0xFF).toByte(),
            )
        return packet(CMD_SYNC_TIME, payload)
    }

    /** Push a short notification to the wrist: one app-type byte, then UTF-8 text (best-effort format). */
    fun notification(text: String, appType: Int = 0): ByteArray {
        val body = text.take(120).toByteArray(Charsets.UTF_8)
        return packet(CMD_SEND_NOTIFICATION, byteArrayOf((appType and 0xFF).toByte()) + body)
    }

    /** What the watch said back. */
    sealed interface Reply {
        /** A measured heart rate, or null when the watch reports no reading (not on the wrist). */
        data class HeartRate(val bpm: Int?) : Reply

        /** Anything Jarvis does not parse yet — kept so the log can grow the protocol. */
        data class Unknown(val cmd: Int, val payload: ByteArray) : Reply
    }

    /** Parse a [DATA_IN] notification. Returns null if it is not a MoYoung frame. */
    fun parse(data: ByteArray): Reply? {
        if (data.size < 5) return null
        if (data[0] != 0xFE.toByte() || data[1] != 0xEA.toByte()) return null
        val cmd = data[4].toInt() and 0xFF
        val payload = if (data.size > 5) data.copyOfRange(5, data.size) else ByteArray(0)
        return when (cmd) {
            CMD_TRIGGER_HEART_RATE, CMD_TIMED_HEART_RATE ->
                Reply.HeartRate(payload.firstOrNull()?.let { it.toInt() and 0xFF }?.takeIf { it in 1..250 })
            else -> Reply.Unknown(cmd, payload)
        }
    }

    /** The standard Battery Level characteristic (0..100), from its single byte. */
    fun batteryLevel(raw: ByteArray): Int? = raw.firstOrNull()?.let { (it.toInt() and 0xFF).coerceIn(0, 100) }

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
