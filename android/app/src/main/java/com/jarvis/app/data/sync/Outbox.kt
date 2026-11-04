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
import com.jarvis.app.data.remote.TaskEdit
import com.jarvis.app.data.remote.DigestIn
import com.jarvis.app.data.remote.TaskEditOp
import com.jarvis.app.data.remote.RecordAnswer
import com.jarvis.app.data.remote.PhoneReadingIn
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
class Outbox(
    private val dao: OutboxDao,
    /** Where a write the Dell refused for good is recorded (the event log): its type and why. */
    private val onDrop: suspend (type: String, why: String) -> Unit = { _, _ -> },
    /** A task made here was numbered by the Dell: the phone's row takes the Dell's id (2026-10-27). */
    private val onNumbered: suspend (localId: String, serverId: String) -> Unit = { _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
    /** A task was queued: the phone's own row, under its local id, so it is on his list before the Dell has it. */
    private val onQueuedTask: suspend (localId: String, title: String, detail: String?) -> Unit = { _, _, _ -> },
    /** A CAT or assignment was queued: the phone's own copy, so the plan sees it with the Dell off (audit 2 N6). */
    private val onQueuedAssessment: suspend (localId: String, body: AssessmentCreate) -> Unit = { _, _ -> },
    /** A task was queued while a message was being read: that message, kept as the task's source. */
    private val onTaskOrigin: suspend (title: String, source: com.jarvis.app.notifications.Source) -> Unit = { _, _ -> },
) {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * When the Dell last said "not signed in" (401/403), or null since it last took a write
     * (2026-10-07). While set, the queue waits: an expired token or rotated secret is his to
     * fix, and every task and reminder behind it is kept until he does.
     */
    @Volatile var signInRefusedAt: Long? = null
        private set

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

    /**
     * Queue a task. Returns its event id: the phone's own row for it is [localId] of that id, so a tick, skip, edit or
     * delete made before the Dell numbers it finds the Dell's task once the create lands (2026-10-27; it used to go by
     * the title, or not at all).
     */
    suspend fun queueTask(title: String, detail: String? = null, dueAt: String? = null, eventId: String = UUID.randomUUID().toString()): String {
        dao.enqueue(
            OutboxEvent(
                eventId = eventId,
                type = TYPE_TASK_CREATE,
                payload = json.encodeToString(TaskCreate.serializer(), TaskCreate(title, detail, dueAt, eventId)),
                createdAt = System.currentTimeMillis(),
            )
        )
        runCatching { onQueuedTask(localId(eventId), title, detail) }
        // Made while reading a message: where it came from is kept with it (2026-10-27).
        kotlin.coroutines.coroutineContext[com.jarvis.app.notifications.TaskOrigin]?.let { o -> runCatching { onTaskOrigin(title, o.source) } }
        return eventId
    }

    /** What the Dell numbered each task made here, by its local id, as the creates land. */
    private val numbered = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The Dell's id for [id]: itself when it is the Dell's already, else what its create was given, else null. */
    private fun serverId(id: String): String? = if (id.startsWith("local:")) numbered[id] else id

    /**
     * The create for [localId] landed as [serverId]: every write queued behind it about that task now names the Dell's
     * task, so it survives a restart between the two (the queue is ordered, so the create always goes first).
     */
    private suspend fun renumber(localId: String, serverId: String) {
        numbered[localId] = serverId
        for (e in dao.pending()) {
            val payload =
                when (e.type) {
                    TYPE_TASK_COMPLETE, TYPE_TASK_SKIP, TYPE_TASK_DELETE -> if (e.payload == localId) serverId else null
                    TYPE_TASK_EDIT ->
                        runCatching { json.decodeFromString(TaskEditOp.serializer(), e.payload) }.getOrNull()
                            ?.takeIf { it.id == localId }?.let { json.encodeToString(TaskEditOp.serializer(), it.copy(id = serverId)) }
                    else -> null
                } ?: continue
            dao.delete(e.eventId)
            dao.enqueue(e.copy(payload = payload))
        }
    }

    /** The titles of tasks queued and not yet on the Dell: a task on its way is already his. */
    suspend fun queuedTaskTitles(): List<String> =
        dao.pending().filter { it.type == TYPE_TASK_CREATE }.mapNotNull { runCatching { json.decodeFromString(TaskCreate.serializer(), it.payload).title }.getOrNull() }

    suspend fun queueAssessment(body: AssessmentCreate) {
        val eventId = UUID.randomUUID().toString()
        dao.enqueue(
            OutboxEvent(
                eventId = eventId,
                type = TYPE_ASSESSMENT_CREATE,
                payload = json.encodeToString(AssessmentCreate.serializer(), body),
                createdAt = System.currentTimeMillis(),
            )
        )
        runCatching { onQueuedAssessment(localId(eventId), body) }
    }

    /** The phone's own copies of CATs still queued for the Dell: kept through a sync until the Dell has them (N6). */
    suspend fun queuedAssessmentIds(): Set<String> = dao.pending().filter { it.type == TYPE_ASSESSMENT_CREATE }.map { localId(it.eventId) }.toSet()

    /** A task skipped: it stays skipped on the Dell, so the next sync cannot bring it back (repair notes Y). */
    suspend fun queueTaskSkip(taskId: String) {
        // One made here goes too (2026-10-27: it was dropped, and the create made it on the Dell, pending for good).
        if (taskId.startsWith("local:") && dropUnsentCreate(taskId)) return
        dao.enqueue(OutboxEvent(eventId = UUID.randomUUID().toString(), type = TYPE_TASK_SKIP, payload = taskId, createdAt = System.currentTimeMillis()))
    }

    /**
     * A finished day for the P4 (Brief v2 milestone 1): it waits here until the Dell takes it, however long the Dell is
     * off, so no day is lost. The Dell is idempotent on the day's id, so a resend is the same day.
     */
    suspend fun queueDigest(body: DigestIn) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_DIGEST,
                payload = json.encodeToString(DigestIn.serializer(), body),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** His answer to a question the P4 guessed on (Brief v2 milestone 3): its records confirmed or rejected on the Dell. */
    suspend fun queueRecordAnswer(answer: RecordAnswer) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_RECORD_ANSWER,
                payload = json.encodeToString(RecordAnswer.serializer(), answer),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** A line the phone's model read, for the P4 to check (the teacher, 2026-10-15). The Dell keeps each line once. */
    suspend fun queuePhoneReading(reading: PhoneReadingIn) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_PHONE_READING,
                payload = json.encodeToString(PhoneReadingIn.serializer(), reading),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** What he said about a film (2026-11-04). The Dell keeps each event id once. */
    suspend fun queueFilmFeedback(feedback: com.jarvis.app.data.remote.FilmFeedbackIn) {
        dao.enqueue(
            OutboxEvent(
                eventId = feedback.eventId,
                type = TYPE_FILM_FEEDBACK,
                payload = json.encodeToString(com.jarvis.app.data.remote.FilmFeedbackIn.serializer(), feedback),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** A task edited on the sheet (2026-10-13): by id, or by its old title while the Dell has not numbered it. */
    suspend fun queueTaskEdit(taskId: String, oldTitle: String, edit: TaskEdit) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_TASK_EDIT,
                payload = json.encodeToString(TaskEditOp.serializer(), TaskEditOp(taskId, oldTitle, edit)),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /**
     * A task deleted on his word: gone on the Dell too (repair notes M). One made on this phone and not numbered by the
     * Dell yet ("local:") used to be skipped here, so the create still in the queue made it on the Dell and the next
     * sync brought it back (2026-10-19, Brian's pack, brief 01 D: "a queued create followed by a delete must not
     * resurrect the event"). Now its create leaves the queue if it is still there; if it already went, the Dell's
     * task of that [title] is deleted once the queue reaches this.
     */
    suspend fun queueTaskDelete(taskId: String, title: String? = null) {
        if (taskId.startsWith("local:")) {
            // By its own id first (2026-10-27): its create still queued is withdrawn; already sent, the delete names it and
            // is renumbered to the Dell's id when the create's answer comes, or is sent with it.
            if (dropUnsentCreate(taskId)) return
            numbered[taskId]?.let { id ->
                dao.enqueue(OutboxEvent(eventId = UUID.randomUUID().toString(), type = TYPE_TASK_DELETE, payload = id, createdAt = System.currentTimeMillis()))
                return
            }
            // Made before tasks had ids of their own: by the title, as before.
            title ?: return
            val unsent = dao.pending().filter { it.type == TYPE_TASK_CREATE && runCatching { json.decodeFromString(TaskCreate.serializer(), it.payload).title }.getOrNull() == title }
            if (unsent.isNotEmpty()) {
                unsent.forEach { dao.delete(it.eventId) }
                return
            }
            dao.enqueue(OutboxEvent(eventId = UUID.randomUUID().toString(), type = TYPE_TASK_DELETE, payload = TITLE + title, createdAt = System.currentTimeMillis()))
            return
        }
        dao.enqueue(OutboxEvent(eventId = UUID.randomUUID().toString(), type = TYPE_TASK_DELETE, payload = taskId, createdAt = System.currentTimeMillis()))
    }

    /**
     * A task ticked off. Completing twice is the same completion server-side. One made here and not yet numbered by the
     * Dell keeps its local id until its create lands ([renumber]); it used to be sent as "local:…", refused, and dropped,
     * so the task came back open (2026-10-27).
     */
    suspend fun queueTaskComplete(taskId: String) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_TASK_COMPLETE,
                payload = serverId(taskId) ?: taskId,
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /** Its create still waiting here: withdrawn, and nothing reaches the Dell. True when there was one. */
    private suspend fun dropUnsentCreate(localId: String): Boolean {
        val create = dao.pending().firstOrNull { it.type == TYPE_TASK_CREATE && localId(it.eventId) == localId } ?: return false
        dao.delete(create.eventId)
        // What was queued behind it about the same task goes too: it has nothing to act on.
        dao.pending().filter { it.type in setOf(TYPE_TASK_COMPLETE, TYPE_TASK_SKIP, TYPE_TASK_DELETE) && it.payload == localId }.forEach { dao.delete(it.eventId) }
        return true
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

    /** Everything not yet sent, oldest first (for merging the Dell's lists over the phone's own unsent work). */
    suspend fun queued(): List<OutboxEvent> = dao.pending()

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
            // Payloads set aside this run, and what follows from them: a tick of a task whose create is set aside waits
            // with it, or it would reach the Dell before the task does and be refused.
            val parked = mutableSetOf<String>()
            var i = 0
            while (i < pending.size) {
                val event = pending[i]
                if (parked.isNotEmpty() && parked.any { event.payload.contains(it) }) {
                    i += 1
                    continue
                }
                // Readings travel together: 259 of them were 259 requests on 23 Sep.
                if (event.type == TYPE_CONTEXT_EVENT) {
                    val run = pending.subList(i, pending.size).takeWhile { it.type == TYPE_CONTEXT_EVENT }.take(CONTEXT_BATCH)
                    val outcome = deliverContext(api, auth, run)
                    when (outcome.delivery) {
                        Delivery.ACCEPTED -> run.forEach { dao.delete(it.eventId) }.also { sent += run.size; signInRefusedAt = null }
                        Delivery.REJECTED -> {
                            run.forEach { dao.delete(it.eventId) }
                            dropped(event.type, outcome.why, run.size)
                        }
                        Delivery.UNREACHABLE -> return@withLock sent
                        Delivery.SIGN_IN -> return@withLock sent.also { signInRefusedAt = clock() }
                        Delivery.FAILING ->
                            when (failing(event, outcome.why, run.size)) {
                                Failing.STOP -> return@withLock sent
                                Failing.DROP -> run.forEach { dao.delete(it.eventId) }
                                Failing.PARK -> Unit
                            }
                    }
                    i += run.size
                    continue
                }
                val outcome = deliver(api, auth, event)
                when (outcome.delivery) {
                    Delivery.ACCEPTED -> {
                        dao.delete(event.eventId)
                        failures.remove(event.eventId)
                        sent += 1
                        signInRefusedAt = null
                    }
                    Delivery.REJECTED -> {
                        dao.delete(event.eventId)
                        dropped(event.type, outcome.why, 1)
                    }
                    Delivery.UNREACHABLE -> return@withLock sent
                    // Kept, every one: the token is wrong, not the writes.
                    Delivery.SIGN_IN -> return@withLock sent.also { signInRefusedAt = clock() }
                    // One payload the Dell keeps failing on no longer holds up everything behind it (audit 2 N5).
                    Delivery.FAILING ->
                        when (failing(event, outcome.why, 1)) {
                            Failing.STOP -> return@withLock sent
                            Failing.DROP -> dao.delete(event.eventId)
                            Failing.PARK -> parked += event.eventId
                        }
                }
                i += 1
            }
            sent
        }

    /** A drop is never silent: the diagnostics line, the log, and the event log, with the type and why. */
    private suspend fun dropped(type: String, why: String?, count: Int) {
        val line = "$type ×$count: ${why ?: "refused"}"
        lastRejections = (listOf(line) + lastRejections).take(20)
        runCatching { android.util.Log.w("jarvis.outbox", "dropped $line") }
        runCatching { onDrop(type, why ?: "refused") }
    }

    /** A run of readings in one request; what the Dell refused is kept as a reason, not lost. */
    private suspend fun deliverContext(api: JarvisApi, auth: String, run: List<OutboxEvent>): Outcome =
        try {
            val events = run.mapNotNull { runCatching { json.decodeFromString(ContextEventIn.serializer(), it.payload) }.getOrNull() }
            val result = api.publishContext(auth, ContextBatchIn(events = events))
            if (result.rejected.isNotEmpty()) {
                lastRejections = (result.rejected.map { "${it.eventId}: ${it.reason}" } + lastRejections).take(20)
                runCatching { android.util.Log.w("jarvis.outbox", "the Dell refused ${result.rejected.size} reading(s): ${result.rejected.map { it.reason }.distinct()}") }
            }
            Outcome(Delivery.ACCEPTED)
        } catch (e: retrofit2.HttpException) {
            Outcome(of(e.code()), "HTTP ${e.code()}")
        } catch (e: kotlinx.serialization.SerializationException) {
            Outcome(Delivery.REJECTED, "unreadable payload")
        } catch (e: java.io.IOException) {
            Outcome(Delivery.UNREACHABLE)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome(Delivery.FAILING, e.javaClass.simpleName)
        }

    enum class Delivery {
        ACCEPTED,

        /** The server will never take this payload: dropped, and the drop recorded. */
        REJECTED,
        UNREACHABLE,

        /** 401/403: the token, not the payload. The queue waits for him to sign in again. */
        SIGN_IN,

        /** The Dell answered with a fault (500), or sending threw something that is not the network: counted per payload. */
        FAILING,
    }

    private data class Outcome(val delivery: Delivery, val why: String? = null)

    private suspend fun deliver(api: JarvisApi, auth: String, event: OutboxEvent): Outcome =
        try {
            Outcome(send(api, auth, event), if (event.type in KNOWN) null else "a type this build cannot send")
        } catch (e: retrofit2.HttpException) {
            // The server answered. Whether that is the payload's fault or the token's decides
            // between dropping it and waiting for him (of).
            Outcome(of(e.code()), "HTTP ${e.code()}")
        } catch (e: kotlinx.serialization.SerializationException) {
            Outcome(Delivery.REJECTED, "unreadable payload")
        } catch (e: java.io.IOException) {
            Outcome(Delivery.UNREACHABLE)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A bug in sending, not the network: counted like a Dell fault, so it cannot block the queue for ever.
            Outcome(Delivery.FAILING, e.javaClass.simpleName)
        }

    private suspend fun send(api: JarvisApi, auth: String, event: OutboxEvent): Delivery =
        when (event.type) {
            TYPE_REMINDER_CREATE -> {
                val body = json.decodeFromString(ReminderCreate.serializer(), event.payload)
                api.createReminder(auth, body)
                Delivery.ACCEPTED
            }
            TYPE_TASK_CREATE -> {
                val body = json.decodeFromString(TaskCreate.serializer(), event.payload)
                val made = api.createTask(auth, body)
                // Older creates carry no event id and no local id to renumber.
                if (body.eventId != null) {
                    renumber(localId(event.eventId), made.id)
                    runCatching { onNumbered(localId(event.eventId), made.id) }
                }
                Delivery.ACCEPTED
            }
            TYPE_ASSESSMENT_CREATE -> {
                val body = json.decodeFromString(AssessmentCreate.serializer(), event.payload)
                api.createAssessment(auth, body)
                Delivery.ACCEPTED
            }
            // Readings never come through here: drain sends them in runs (deliverContext).
            // A local id still here means its create never reached the Dell (sent before ids, or refused): nothing to act on.
            TYPE_TASK_COMPLETE -> serverId(event.payload)?.let { api.completeTask(auth, it); Delivery.ACCEPTED } ?: Delivery.REJECTED
            TYPE_TASK_SKIP -> serverId(event.payload)?.let { api.skipTask(auth, it); Delivery.ACCEPTED } ?: Delivery.REJECTED
            TYPE_DIGEST -> {
                api.putDigest(auth, json.decodeFromString(DigestIn.serializer(), event.payload))
                Delivery.ACCEPTED
            }
            TYPE_RECORD_ANSWER -> {
                api.answerRecord(auth, json.decodeFromString(RecordAnswer.serializer(), event.payload))
                Delivery.ACCEPTED
            }
            TYPE_PHONE_READING -> {
                api.putPhoneReadings(auth, listOf(json.decodeFromString(PhoneReadingIn.serializer(), event.payload)))
                Delivery.ACCEPTED
            }
            TYPE_FILM_FEEDBACK -> {
                api.filmFeedback(auth, json.decodeFromString(com.jarvis.app.data.remote.FilmFeedbackIn.serializer(), event.payload))
                Delivery.ACCEPTED
            }
            TYPE_TASK_EDIT -> {
                val op = json.decodeFromString(TaskEditOp.serializer(), event.payload)
                // Made on this phone and not numbered yet: the create went first, so find it by its old title.
                val id = serverId(op.id) ?: api.listTasks(auth).firstOrNull { it.title == op.matchTitle }?.id
                if (id != null) api.editTask(auth, id, op.edit)
                Delivery.ACCEPTED
            }
            TYPE_TASK_DELETE -> {
                // Made here, already on the Dell under its own id: found by its title, as an edit is.
                val id = if (event.payload.startsWith(TITLE)) api.listTasks(auth).firstOrNull { it.title == event.payload.removePrefix(TITLE) }?.id else event.payload
                if (id == null) {
                    Delivery.ACCEPTED
                } else {
                    val r = api.deleteTask(auth, id)
                    if (r.isSuccessful || r.code() == 404) Delivery.ACCEPTED else throw retrofit2.HttpException(r)
                }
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

    companion object {
        private const val TYPE_REMINDER_CREATE = "reminder_create"
        private const val TYPE_REMINDER_DELETE = "reminder_delete"
        private const val TYPE_TASK_CREATE = "task_create"
        private const val TYPE_TASK_COMPLETE = "task_complete"
        private const val TYPE_ASSESSMENT_CREATE = "assessment_create"
        private const val TYPE_CONTEXT_EVENT = "context_event"
        private const val TYPE_TASK_SKIP = "task_skip"
        private const val TYPE_TASK_DELETE = "task_delete"
        private const val TYPE_TASK_EDIT = "task_edit"
        private const val TYPE_DIGEST = "digest"
        private const val TYPE_RECORD_ANSWER = "record_answer"
        private const val TYPE_PHONE_READING = "phone_reading"
        private const val TYPE_FILM_FEEDBACK = "film_feedback"
        /** The phone's row for a task queued under [eventId] (queueTask). */
        fun localId(eventId: String): String = LOCAL_TASK_PREFIX + eventId

        const val LOCAL_TASK_PREFIX = "local:"

        /** The event id a local task row was queued under. */
        fun eventOf(localId: String): String = localId.removePrefix(LOCAL_TASK_PREFIX)

        /** A task delete by title, for one made on the phone (queueTaskDelete). */
        private const val TITLE = "title:"
        private const val CONTEXT_BATCH = 50
        private val KNOWN = setOf(TYPE_REMINDER_CREATE, TYPE_REMINDER_DELETE, TYPE_TASK_CREATE, TYPE_TASK_COMPLETE, TYPE_ASSESSMENT_CREATE, TYPE_CONTEXT_EVENT, TYPE_TASK_SKIP, TYPE_TASK_DELETE, TYPE_TASK_EDIT, TYPE_DIGEST, TYPE_RECORD_ANSWER, TYPE_PHONE_READING, TYPE_FILM_FEEDBACK)

        /**
         * What an HTTP status means for a queued write (2026-10-07). 401/403 is the token —
         * an expired 365-day JWT, a rotated secret — and wiping the queue for it lost every
         * task and reminder behind it; now the queue waits. A timeout or "slow down" is worth
         * another try. Only the rest of 4xx means the payload itself will never be taken.
         */
        fun of(code: Int): Delivery =
            when (code) {
                401, 403 -> Delivery.SIGN_IN
                408, 425, 429 -> Delivery.UNREACHABLE
                in 400..499 -> Delivery.REJECTED
                // The Dell answered and failed on this payload (2026-10-27, audit 2 N5): counted, not waited on forever.
                500, 501 -> Delivery.FAILING
                // 502–504: the gateway in front of a Dell that is down or starting.
                else -> Delivery.UNREACHABLE
            }

        /** A payload the Dell has failed on this many times is set aside for the run; the rest of the queue goes on. */
        const val PARK_AFTER = 3

        /** Failing this long after it was queued, and it is dropped and recorded, never retried for ever. */
        const val GIVE_UP_MS = 24 * 60 * 60_000L

        /** Pure: what the drain does with a payload the Dell has now failed on [failures] times. */
        fun onFailing(failures: Int, ageMs: Long): Failing =
            when {
                failures >= PARK_AFTER && ageMs >= GIVE_UP_MS -> Failing.DROP
                failures >= PARK_AFTER -> Failing.PARK
                else -> Failing.STOP
            }
    }

    /** STOP: wait and try it again first (it may be a blip). PARK: go round it this run. DROP: give up, recorded. */
    enum class Failing { STOP, PARK, DROP }

    /** How many times the Dell has failed on each queued payload, this process. */
    private val failures = mutableMapOf<String, Int>()

    /** One more failure on [event]: what to do about it. */
    private suspend fun failing(event: OutboxEvent, why: String?, count: Int): Failing {
        val n = (failures[event.eventId] ?: 0) + 1
        failures[event.eventId] = n
        val verdict = onFailing(n, clock() - event.createdAt)
        if (verdict == Failing.DROP) {
            failures.remove(event.eventId)
            dropped(event.type, "the Dell failed on it for a day (${why ?: "error"}, $n tries)", count)
        } else if (verdict == Failing.PARK) {
            runCatching { android.util.Log.w("jarvis.outbox", "set aside ${event.type} ${event.eventId}: ${why ?: "error"} ×$n") }
        }
        return verdict
    }
}
