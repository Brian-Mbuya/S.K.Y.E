package com.jarvis.app.sensors

import android.content.Context
import com.jarvis.app.brain.HealthCheck
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The watchdog's own record, kept in a small file beside the database rather than in it (2026-10-28, ChatGPT's review:
 * "if the primary database fails, the diagnostics should still be able to show that Skye is degraded"). Every run writes
 * it, a failed run too: when it ran, whether it finished, what it found, what it could not read and for how many runs in
 * a row, and the recoveries it tried. HOME reads it, so a run that failed or a self-check that stopped is said even when
 * the event log cannot be read. Written whole each time to a temp file then renamed, so a crash never leaves half.
 */
@Serializable
data class HealthRecord(
    val at: Long = 0,
    val trigger: String = "",
    /** The run finished; false with [error] when it threw. */
    val ok: Boolean = true,
    val error: String? = null,
    /** Check name → problem, this run. */
    val findings: Map<String, String> = emptyMap(),
    /** Check name → runs in a row it could not be read (absent when read this run). */
    val unknownStreak: Map<String, Int> = emptyMap(),
    /** Failed runs in a row. */
    val failedRuns: Int = 0,
    /** The recoveries tried this run: action name → "done" or the error. */
    val attempts: Map<String, String> = emptyMap(),
) {
    fun streak(): Map<HealthCheck, Int> = unknownStreak.mapNotNull { (k, v) -> runCatching { HealthCheck.valueOf(k) }.getOrNull()?.let { it to v } }.toMap()

    companion object {
        private const val FILE = "health_record.json"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** A self-check older than this has stopped running: the worker and the app both run it. */
        const val STALE_MS = 3 * 60 * 60_000L

        fun read(context: Context): HealthRecord? = runCatching { json.decodeFromString(serializer(), File(context.filesDir, FILE).readText()) }.getOrNull()

        fun write(context: Context, record: HealthRecord) {
            runCatching {
                val tmp = File(context.filesDir, "$FILE.tmp")
                tmp.writeText(json.encodeToString(serializer(), record))
                tmp.renameTo(File(context.filesDir, FILE))
            }
        }

        /**
         * What HOME says from the record alone: a run that failed twice running, or no run for [STALE_MS]. Empty when the
         * watchdog is running and finishing.
         */
        fun problems(record: HealthRecord?, nowMs: Long): List<Pair<String, String>> {
            record ?: return emptyList()
            val out = mutableListOf<Pair<String, String>>()
            if (!record.ok && record.failedRuns >= 2) out += "SELF_CHECK" to "Skye's self-check failed ${record.failedRuns} times in a row: ${record.error?.take(80) ?: "unknown error"}."
            if (nowMs - record.at > STALE_MS) out += "SELF_CHECK" to "Skye's self-check hasn't run for ${(nowMs - record.at) / 3_600_000L} h — Android may be stopping it."
            return out
        }

        /** This run's streaks: one more for each check unknown now, gone for each one read. */
        fun nextStreak(previous: Map<HealthCheck, Int>, unknown: Set<HealthCheck>): Map<String, Int> = unknown.associate { it.name to (previous[it] ?: 0) + 1 }
    }
}
