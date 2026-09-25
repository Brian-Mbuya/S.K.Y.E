package com.jarvis.app.watch

import java.util.UUID

/**
 * Read-only discovery of what the watch exposes (2026-09-24, §17 step 3). The
 * Watch 5 Max answered the Dell with MoYoung's `FEEA` and the standard heart
 * rate and battery services — and `AE00`, JieLi's RCSP channel, the route to
 * its faces and files. This names what a link finds so the snapshot shows,
 * link by link, whether that channel is there. It never writes to it: RCSP
 * wants its authentication step first, and a wrong write to a watch he wears
 * is not an experiment worth running.
 */
object WatchDiscovery {
    private val KNOWN =
        mapOf(
            "feea" to "MoYoung",
            "180d" to "heart rate",
            "180f" to "battery",
            "180a" to "device info",
            "1800" to "generic access",
            "1801" to "generic attribute",
            "ae00" to "JieLi RCSP",
        )

    /** The 16-bit form of a Bluetooth base UUID, else the whole thing. */
    fun short(uuid: UUID): String {
        val s = uuid.toString().lowercase()
        return if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) s.substring(4, 8) else s
    }

    /** "feea (MoYoung), 180d (heart rate), ae00 (JieLi RCSP)". */
    fun describe(services: List<UUID>): String =
        services.map { short(it) }.distinct().joinToString(", ") { s -> KNOWN[s]?.let { "$s ($it)" } ?: s }

    /** Whether the JieLi channel a face transfer would use is present. */
    fun hasRcsp(services: List<UUID>): Boolean = services.any { short(it) == "ae00" }
}
