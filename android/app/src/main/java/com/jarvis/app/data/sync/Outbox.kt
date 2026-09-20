package com.jarvis.app.data.sync

import com.jarvis.app.data.local.OutboxDao
import com.jarvis.app.data.local.OutboxEvent
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.data.remote.ContextBatchIn
import com.jarvis.app.data.remote.ContextEventIn
import com.jarvis.app.data.remote.ReminderCreate
import com.jarvis.app.data.remote.SessionFeedbackDto
import com.jarvis.app.data.remote.TaskCreate
import com.jarvis.app.data.remote.VerifyBatchIn
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Writes the phone made while it could not reach the server.
 *
 * Offline visibility is only half of surviving a dead Dell. If tapping "Did it"
 * on a lecture-hall wifi drop silently does nothing, the planner never learns
 * from that hour and the user learns not to trust the button — so the outbox
 * preserves *continuity*, not just the ability to read.
 *
 * Every event carries a client-generated id and is replayed against an endpoint
 * that is idempotent on it (non-negotiable 6). That is what makes a retry safe:
 * a queue that drains twice over a flaky link must not record two study
 * sessions for one hour.
 */
class Outbox(private val dao: OutboxDao) {

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class BlockFeedback(
        val planItemId: String,
        val outcome: String,
        val actualMinutes: Int,
    )

    /** Queue what happened in a block. Safe to call whether or not the server is up. */
    suspend fun queueBlockFeedback(planItemId: String, outcome: String, actualMinutes: Int) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_BLOCK_FEEDBACK,
                payload =
                    json.encodeToString(
                        BlockFeedback.serializer(),
                        BlockFeedback(planItemId, outcome, actualMinutes),
                    ),
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    /**
     * Queue a capture-bar reminder. The outbox event id travels as the
     * server's `event_id`, so a retry of this row is the same reminder.
     */
    suspend fun queueReminder(text: String, fireAtIso: String, tz: String) {
        val eventId = UUID.randomUUID().toString()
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

    /**
     * A question swiped right on the deck. Verification is idempotent on the
     * server, so a swipe made on a dead link is safe to replay later — and it
     * must be queued, because the planner's next block depends on the count.
     */
    suspend fun queueVerify(questionId: String) {
        dao.enqueue(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                type = TYPE_QUESTION_VERIFY,
                payload = json.encodeToString(VerifyBatchIn.serializer(), VerifyBatchIn(listOf(questionId))),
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
    suspend fun drain(api: JarvisApi, auth: String): Int {
        var sent = 0
        for (event in dao.pending()) {
            val outcome = deliver(api, auth, event)
            when (outcome) {
                Delivery.ACCEPTED -> {
                    dao.delete(event.eventId)
                    sent += 1
                }
                Delivery.REJECTED -> dao.delete(event.eventId)
                Delivery.UNREACHABLE -> return sent
            }
        }
        return sent
    }

    private enum class Delivery {
        ACCEPTED,
        REJECTED,
        UNREACHABLE,
    }

    private suspend fun deliver(api: JarvisApi, auth: String, event: OutboxEvent): Delivery =
        try {
            when (event.type) {
                TYPE_BLOCK_FEEDBACK -> {
                    val body =
                        json.decodeFromString(BlockFeedback.serializer(), event.payload)
                    api.recordBlock(
                        auth,
                        body.planItemId,
                        SessionFeedbackDto(
                            outcome = body.outcome,
                            actualMinutes = body.actualMinutes,
                        ),
                    )
                    Delivery.ACCEPTED
                }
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
                TYPE_CONTEXT_EVENT -> {
                    val body = json.decodeFromString(ContextEventIn.serializer(), event.payload)
                    api.publishContext(auth, ContextBatchIn(events = listOf(body)))
                    Delivery.ACCEPTED
                }
                TYPE_QUESTION_VERIFY -> {
                    val body = json.decodeFromString(VerifyBatchIn.serializer(), event.payload)
                    api.verifyQuestions(auth, body)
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
        const val TYPE_BLOCK_FEEDBACK = "block_feedback"
        const val TYPE_REMINDER_CREATE = "reminder_create"
        const val TYPE_TASK_CREATE = "task_create"
        const val TYPE_ASSESSMENT_CREATE = "assessment_create"
        const val TYPE_CONTEXT_EVENT = "context_event"
        const val TYPE_QUESTION_VERIFY = "question_verify"
    }
}
