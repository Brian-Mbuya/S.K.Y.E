package com.jarvis.app.brain

/**
 * "Jarvis health" (2026-09-22, Phase 14/24): a lightweight, explainable read on
 * whether the substrate is actually working — is each signal fresh, is the watch
 * talking, is the link up, is prediction earning its keep. Failures are
 * legible ("Watch data stale for 18m"), not a bare "watch error".
 *
 * Pure Kotlin over explicit inputs, so it is testable and a future diagnostics
 * screen (or a model) can render it without re-deriving anything.
 */
object Diagnostics {
    data class Line(val system: String, val status: String, val healthy: Boolean)

    /** A signal is fresh if seen within [staleAfterMs]; otherwise its age is spelled out. */
    fun freshness(system: String, atMs: Long?, now: Long, staleAfterMs: Long): Line {
        if (atMs == null || atMs <= 0) return Line(system, "NO DATA", healthy = false)
        val age = now - atMs
        val fresh = age <= staleAfterMs
        return Line(system, "${if (fresh) "FRESH" else "STALE"} · ${ago(age)} AGO", fresh)
    }

    /** The whole picture, one line per subsystem. */
    fun report(
        now: Long,
        placeAt: Long?,
        screenAt: Long?,
        batteryAt: Long?,
        watchConnected: Boolean,
        watchSeenAt: Long?,
        lastSyncAt: Long?,
        eventCount: Int,
        predictionCorrect: Int,
        predictionTotal: Int,
    ): List<Line> {
        val out = mutableListOf<Line>()
        out += freshness("LOCATION", placeAt, now, 30 * 60_000L)
        out += freshness("SCREEN", screenAt, now, 30 * 60_000L)
        out += freshness("BATTERY", batteryAt, now, 30 * 60_000L)
        out +=
            if (!watchConnected) {
                Line("WATCH", "DISCONNECTED", healthy = false)
            } else {
                val f = freshness("WATCH", watchSeenAt, now, 20 * 60_000L)
                Line("WATCH", "CONNECTED · ${f.status.substringAfter("· ")}", f.healthy)
            }
        out += freshness("LINK", lastSyncAt, now, 60 * 60_000L)
        out += Line("LEARNING", "$eventCount EVENTS", eventCount > 0)
        out +=
            if (predictionTotal <= 0) {
                Line("PREDICTION", "WARMING UP", healthy = true)
            } else {
                Line("PREDICTION", "$predictionCorrect/$predictionTotal CORRECT", predictionCorrect * 2 >= predictionTotal)
            }
        return out
    }

    /** Anything unhealthy, for a one-glance "is something wrong". */
    fun problems(lines: List<Line>): List<Line> = lines.filterNot { it.healthy }

    private fun ago(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m"
            else -> "${s / 3600}h"
        }
    }
}
