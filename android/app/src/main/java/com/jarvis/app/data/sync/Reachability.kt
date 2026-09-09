package com.jarvis.app.data.sync

import com.jarvis.app.data.local.SyncStateEntity

/**
 * What Jarvis can currently do, said plainly.
 *
 * There is no spinner here on purpose. A spinner claims "wait and this will
 * resolve", which is false when the Dell is off; the user needs to know they
 * are reading yesterday's plan so they can decide whether to trust it, and that
 * is a fact about the data rather than a transient state of the network.
 */
enum class Reachability {
    /** The server answered. Everything works. */
    ONLINE,

    /** The server did not answer, but there is local data to run on. */
    DEGRADED,

    /** No server and nothing cached. The only honest answer is that we do not know. */
    OFFLINE,
}

/**
 * The status line, derived from what actually synced rather than from a ping.
 *
 * Reachability is computed from the *domains the screen is showing*: a plan
 * that came back fine while the timetable failed is not "online", because the
 * timetable on screen is stale. Deriving it from a connectivity check instead
 * would report ONLINE with a dead Dell on a live wifi, which is precisely the
 * lie this exists to stop.
 */
data class ConnectionStatus(
    val reachability: Reachability,
    /** Millis since the oldest shown domain last succeeded, or null if never. */
    val staleForMillis: Long?,
    val pendingWrites: Int,
) {
    val isUsable: Boolean
        get() = reachability != Reachability.OFFLINE

    /** "last sync 18 min ago" — the number the user actually needs. */
    fun staleLabel(): String? {
        val millis = staleForMillis ?: return null
        val minutes = millis / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 60 * 24 -> "${minutes / 60} h ago"
            else -> "${minutes / (60 * 24)} d ago"
        }
    }

    companion object {
        /**
         * Build the status from sync rows.
         *
         * [hasLocalData] decides DEGRADED from OFFLINE, and it is passed in
         * rather than inferred from the rows: a domain can have succeeded once
         * and hold nothing, and a screen with no rows to draw is offline
         * whatever the timestamps say.
         */
        fun from(
            rows: List<SyncStateEntity>,
            domains: List<String>,
            hasLocalData: Boolean,
            pendingWrites: Int = 0,
            now: Long = System.currentTimeMillis(),
        ): ConnectionStatus {
            val relevant = rows.filter { it.domain in domains }
            val anyFailing = relevant.any { it.failures > 0 }
            val allSucceededOnce = relevant.isNotEmpty() && relevant.all { it.lastSuccessAt > 0L }

            // The oldest success across the shown domains, because the screen is
            // only as fresh as its stalest part.
            val oldestSuccess =
                relevant.filter { it.lastSuccessAt > 0L }.minOfOrNull { it.lastSuccessAt }
            val staleFor = oldestSuccess?.let { (now - it).coerceAtLeast(0L) }

            val reachability =
                when {
                    !anyFailing && allSucceededOnce -> Reachability.ONLINE
                    hasLocalData -> Reachability.DEGRADED
                    else -> Reachability.OFFLINE
                }
            return ConnectionStatus(
                reachability = reachability,
                staleForMillis = staleFor,
                pendingWrites = pendingWrites,
            )
        }
    }
}
