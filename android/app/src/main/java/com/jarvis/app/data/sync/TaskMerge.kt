package com.jarvis.app.data.sync

import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.OutboxEvent

/**
 * The Dell's task list laid over the phone's, without losing what the phone has not sent yet (2026-10-27, audit 2 N4).
 * Until now a sync replaced the whole table: a task made here and still queued vanished from the list, and a tick or a
 * delete still queued came back as the Dell's old state. The phone is the authority for its own unsent work.
 */
object TaskMerge {
    /**
     * [server] is what the Dell holds; [local] the phone's table; [queued] the writes not yet sent.
     * - a task made here and not yet on the Dell stays;
     * - a task with a queued tick, skip, edit or delete keeps the phone's state (or stays gone, when deleted here);
     * - everything else is the Dell's.
     */
    fun merge(server: List<CachedTask>, local: List<CachedTask>, queued: List<OutboxEvent>): List<CachedTask> {
        if (queued.isEmpty()) return server
        val payloads = queued.map { it.payload }
        fun touched(id: String) = payloads.any { it.contains("\"$id\"") }
        val localById = local.associateBy { it.id }
        val fromDell =
            server.mapNotNull { s ->
                if (!touched(s.id)) return@mapNotNull s
                // His own change, not sent yet: his state wins; a row he deleted here stays deleted.
                localById[s.id]
            }
        val unsent = local.filter { it.id.startsWith(Outbox.LOCAL_TASK_PREFIX) && server.none { s -> s.id == it.id } && touched(Outbox.eventOf(it.id)) }
        return fromDell + unsent
    }
}
