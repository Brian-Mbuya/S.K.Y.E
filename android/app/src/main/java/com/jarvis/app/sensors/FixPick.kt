package com.jarvis.app.sensors

/**
 * Which fix to believe (2026-11-15). "Newest wins" let a fresh ±2.3 km cell guess beat a three-minute-old
 * ±15 m GPS fix, and the place flickered in the library all afternoon. A fix is judged by how far it could
 * be wrong *now*: its stated error plus what he could have walked since it was taken. Pure, so it is tested.
 */
object FixPick {
    /** A minute of age costs this much trust, in metres: about what he covers on foot. */
    const val AGE_COST_M_PER_MIN = 70.0

    /** Fixes older than this say nothing about now; they are only a fallback when nothing else exists. */
    const val STALE_MS = 60 * 60_000L

    /** How far this fix could be wrong now: its error, plus a walk for every minute since. */
    fun doubt(accuracyM: Int, atMillis: Long, nowMs: Long): Double =
        accuracyM + ((nowMs - atMillis).coerceAtLeast(0L) / 60_000.0) * AGE_COST_M_PER_MIN

    /** The fix to believe: least doubt among the fresh; the newest of the stale when that is all there is. */
    fun best(fixes: List<Sensors.Fix>, nowMs: Long): Sensors.Fix? {
        val fresh = fixes.filter { nowMs - it.atMillis in 0..STALE_MS }
        return fresh.minByOrNull { doubt(it.accuracyM, it.atMillis, nowMs) }
            ?: fixes.maxByOrNull { it.atMillis }
    }
}
