package com.jarvis.app.data.sync

import com.jarvis.app.data.local.OutboxDao
import com.jarvis.app.data.local.OutboxEvent
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.data.remote.ContextBatchIn
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.data.remote.ReminderCreate
import com.jarvis.app.data.remote.ReminderDelete
import com.jarvis.app.data.remote.TaskCreate
import java.util.UUID
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Writes the phone made while it could not reach the server.
 *
 * Offline visibility is only half of surviving a dead Dell. If a reminder
 * typed on a lecture-hall wifi drop silently does nothing, the user learns not
 * to trust the field — so the outbox preserves *continuity*, not just the
 * ability to read.
 *
 * Every event carries a client-generated id and is replayed against an endpoint
 * that is idempotent on it (non-negotiable 6). That is what makes a retry safe:
 * a queue that drains twice over a flaky link must not record two study
 * sessions for one hour.
 */
class Outbox(private val dao: OutboxDao) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * One drain at a time (2026-09-23). The worker, the screen and the message
     * reader all drain on a reconnect; two at once sent the same rows twice and
     * the Dell's unique key turned the second into a 500 that stopped the queue.
     */
    private val draining = kotlinx.coroutines.sync.Mutex()

    /** What the Dell last refused, and why — the diagnostics line, never silent again. */
    @Volatile var lastRejections: List<String> = emptyList()
        private set

    /**
     * Queue a capture-bar reminder. The outbox event id travels as the
     * server's `event_id`, so a retry of this row is the same reminder.
     */
    suspend fun queueReminder(text: String, fireAtIso: String, tz: String, eventId: String = UUID.randomUUID().toString()) {
        dao.enqueue(
            OutboxEvent(
                eventId = eventId,
                type = TYPE_REMINDER_CREATE,
                payload =
                    json.encodeToString(
                        ReminderCreate.serializer(),
                        ReminderCreate(text = text, fireAt = fireAtIso, tz = tz, eventId = eventId),
                    ),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /**
     * Delete a reminder on the Dell: by its id when the window gave us one,
     * else by the capture's event id — the server keeps it as
     * `client_event_id`, so a reminder the phone created can be found again
     * even before its window row arrived. A create still waiting in this
     * queue is simply withdrawn; nothing to undo on the server then.
     */
    suspend fun queueReminderDelete(serverId: String?, clientEventId: String?) {
        if (clientEventId != null && dao.pending().any { it.eventId == clientEventId && it.type == TYPE_REMINDER_CREATE }) {
            dao.delete(clientEventId)
            return
        }
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_REMINDER_DELETE,
                payload = json.encodeToString(ReminderDelete.serializer(), ReminderDelete(id = serverId, eventId = clientEventId)),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun queueTask(title: String, detail: String? = null) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_TASK_CREATE,
                payload = json.encodeToString(TaskCreate.serializer(), TaskCreate(title, detail)),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun queueAssessment(body: AssessmentCreate) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_ASSESSMENT_CREATE,
                payload = json.encodeToString(AssessmentCreate.serializer(), body),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** A task ticked off. Completing twice is the same completion server-side. */
    suspend fun queueTaskComplete(taskId: String) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_TASK_COMPLETE,
                payload = taskId,
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** Queue one observation for the context bus. Idempotent on its event id server-side. */
    suspend fun queueContext(event: ContextEventIn) {
        dao.enqueue(
            OutboxEvent(
                eventId = event.eventId,
                type = TYPE_CONTEXT_EVENT,
                payload = json.encodeToString(ContextEventIn.serializer(), event),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun pendingCount(): Int = dao.pending().size

    /**
     * Send everything queued, oldest first. Returns how many were accepted.
     *
     * An event is deleted only once the server has taken it. A failure leaves
     * the row in place and stops the drain: the queue is ordered, and skipping
     * past a stuck event to send later ones would reorder the user's own
     * history of their day.
     *
     * A *rejected* event is a different thing from an unreachable server, and
     * is dropped rather than retried forever — a payload the server will never
     * accept would otherwise block every write behind it, permanently.
     */
    suspend fun drain(api: JarvisApi, auth: String): Int =
        draining.withLock {
            var sent = 0
            val pending = dao.pending()
            var i = 0
            while (i < pending.size) {
                val event = pending[i]
                // Readings travel together: 259 of them were 259 requests on 23 Sep.
                if (event.type == TYPE_CONTEXT_EVENT) {
                    val run = pending.subList(i, pending.size).takeWhile { it.type == TYPE_CONTEXT_EVENT }.take(CONTEXT_BATCH)
                    when (deliverContext(api, auth, run)) {
                        Delivery.ACCEPTED -> run.forEach { dao.delete(it.eventId) }.also { sent += run.size }
                        Delivery.REJECTED -> run.forEach { dao.delete(it.eventId) }
                        Delivery.UNREACHABLE -> return@withLock sent
                    }
                    i += run.size
                    continue
                }
                when (deliver(api, auth, event)) {
                    Delivery.ACCEPTED -> {
                        dao.delete(event.eventId)
                        sent += 1
                    }
                    Delivery.REJECTED -> dao.delete(event.eventId)
                    Delivery.UNREACHABLE -> return@withLock sent
                }
                i += 1
            }
            sent
        }

    /** A run of readings in one request; what the Dell refused is kept as a reason, not lost. */
    private suspend fun deliverContext(api: JarvisApi, auth: String, run: List<OutboxEvent>): Delivery =
        try {
            val events = run.mapNotNull { runCatching { json.decodeFromString(ContextEventIn.serializer(), it.payload) }.getOrNull() }
            val result = api.publishContext(auth, ContextBatchIn(events = events))
            if (result.rejected.isNotEmpty()) {
                lastRejections = (result.rejected.map { "${it.eventId}: ${it.reason}" } + lastRejections).take(20)
                android.util.Log.w("jarvis.outbox", "the Dell refused ${result.rejected.size} reading(s): ${result.rejected.map { it.reason }.distinct()}")
            }
            Delivery.ACCEPTED
        } catch (e: retrofit2.HttpException) {
            if (e.code() in 400..499) Delivery.REJECTED else Delivery.UNREACHABLE
        } catch (e: kotlinx.serialization.SerializationException) {
            Delivery.REJECTED
        } catch (e: Exception) {
            Delivery.UNREACHABLE
        }

    private enum class Delivery {
        ACCEPTED,
        REJECTED,
        UNREACHABLE,
    }

    private suspend fun deliver(api: JarvisApi, auth: String, event: OutboxEvent): Delivery =
        try {
            when (event.type) {
                TYPE_REMINDER_CREATE -> {
                    val body = json.decodeFromString(ReminderCreate.serializer(), event.payload)
                    api.createReminder(auth, body)
                    Delivery.ACCEPTED
                }
                TYPE_TASK_CREATE -> {
                    val body = json.decodeFromString(TaskCreate.serializer(), event.payload)
                    api.createTask(auth, body)
                    Delivery.ACCEPTED
                }
                TYPE_ASSESSMENT_CREATE -> {
                    val body = json.decodeFromString(AssessmentCreate.serializer(), event.payload)
                    api.createAssessment(auth, body)
                    Delivery.ACCEPTED
                }
                // Readings never come through here: drain sends them in runs (deliverContext).
                TYPE_TASK_COMPLETE -> {
                    api.completeTask(auth, event.payload)
                    Delivery.ACCEPTED
                }
                TYPE_REMINDER_DELETE -> {
                    val body = json.decodeFromString(ReminderDelete.serializer(), event.payload)
                    val id = body.id ?: api.reminders(auth).firstOrNull { it.clientEventId == body.eventId }?.id
                    // Nothing on the Dell by that name: already gone, or never arrived. Done either way.
                    if (id != null) api.deleteReminder(auth, id)
                    Delivery.ACCEPTED
                }
                // A type this build does not understand was queued by a newer
                // one. Dropping it is better than blocking the queue behind
                // something this version can never send.
                else -> Delivery.REJECTED
            }
        } catch (e: retrofit2.HttpException) {
            // The server answered and said no. Retrying will not change that.
            if (e.code() in 400..499) Delivery.REJECTED else Delivery.UNREACHABLE
        } catch (e: kotlinx.serialization.SerializationException) {
            Delivery.REJECTED
        } catch (e: Exception) {
            Delivery.UNREACHABLE
        }

    private companion object {
        const val TYPE_REMINDER_CREATE = "reminder_create"
        const val TYPE_REMINDER_DELETE = "reminder_delete"
        const val TYPE_TASK_CREATE = "task_create"
        const val TYPE_TASK_COMPLETE = "task_complete"
        const val TYPE_ASSESSMENT_CREATE = "assessment_create"
        const val TYPE_CONTEXT_EVENT = "context_event"
        const val CONTEXT_BATCH = 50
    }
}
