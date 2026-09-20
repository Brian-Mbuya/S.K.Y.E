package com.jarvis.app.data.remote

import com.jarvis.app.ui.jarvis.JarvisContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class HealthDto(val status: String, val version: String)

@Serializable
data class ChatRequest(
    val message: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    /** Id of a failed message being re-sent, so the server reuses that row. */
    @SerialName("retry_of") val retryOf: String? = null,
    @SerialName("attachment_ids") val attachmentIds: List<String>,
    @SerialName("device_context") val deviceContext: DeviceContext,
    /**
     * What the user is looking at, as ids. The server mirrors this with
     * `extra="forbid"`, so a field added here and not there is refused whole
     * rather than dropped — the boundary fails loudly on the way in.
     */
    @SerialName("screen_context") val screenContext: JarvisContext? = null,
    /**
     * An id for this turn, generated here, so the app can ask the server what
     * the turn is doing while it waits. Display only — the answer does not
     * depend on it.
     */
    @SerialName("turn_id") val turnId: String? = null,
)

/** One thing Jarvis is doing, and how far into the turn it started. */
@Serializable data class ProgressStepDto(val label: String, val ms: Int = 0)

/**
 * What the turn is doing right now.
 *
 * An unknown turn comes back empty rather than 404: the first poll races the
 * request that creates the board.
 */
@Serializable
data class TurnProgressDto(
    val steps: List<ProgressStepDto> = emptyList(),
    val done: Boolean = false,
    val ms: Int = 0,
)

@Serializable
data class ConversationSummaryDto(
    val id: String,
    val title: String? = null,
    @SerialName("message_count") val messageCount: Int = 0,
    @SerialName("updated_at") val updatedAt: String? = null,
    /** This chat has an unfinished job, so reopening it resumes something. */
    @SerialName("has_active_task") val hasActiveTask: Boolean = false,
)

@Serializable
data class ConversationDetailDto(
    val id: String,
    val title: String? = null,
    val messages: List<StoredMessageDto> = emptyList(),
    val objective: String? = null,
    @SerialName("next_step") val nextStep: String? = null,
)

@Serializable
data class StoredMessageDto(
    val id: String,
    val role: String,
    val content: String,
    val status: String = "complete",
)

/** The body of a 502 from /chat: enough to retry without duplicating. */
@Serializable
data class ChatFailureDto(
    val message: String = "",
    val ref: String = "",
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("retry_of") val retryOf: String? = null,
)

@Serializable
data class ChatFailureEnvelope(val detail: ChatFailureDto)

@Serializable
data class ChatResponse(
    val reply: String,
    @SerialName("conversation_id") val conversationId: String,
    val model: String,
    /** Academic writes this turn made. Non-empty means the cache is stale. */
    val changed: List<String> = emptyList(),
    /** Present when the turn made a reversible change worth offering to undo. */
    val undo: UndoOfferDto? = null,
    /**
     * Present when the work outgrew the request and became a durable job.
     *
     * The reply is then an acknowledgement, not an answer: the answer arrives
     * in this conversation when the job finishes. Null on an older server,
     * which simply behaves as it always did.
     */
    val job: JobRefDto? = null,
)

/** A durable job to follow. `state` distinguishes queued from already running. */
@Serializable
data class JobRefDto(
    val id: String,
    val state: String,
    val lane: String,
    val reason: String = "",
)

/** One persisted progress line from a durable job. */
@Serializable data class JobProgressDto(val label: String, val at: String? = null)

/**
 * A durable job as the server sees it right now.
 *
 * `delivered` matters: work can finish and still not have reached the
 * conversation, and those are different problems with different fixes.
 */
@Serializable
data class JobDto(
    val id: String,
    val state: String,
    val lane: String,
    @SerialName("lane_reason") val laneReason: String = "",
    val request: String = "",
    @SerialName("conversation_id") val conversationId: String = "",
    val progress: List<JobProgressDto> = emptyList(),
    val result: String? = null,
    val delivered: Boolean = false,
    @SerialName("failure_step") val failureStep: String? = null,
    @SerialName("failure_reason") val failureReason: String? = null,
) {
    /** Nothing will move this on its own any more. */
    val settled: Boolean
        get() = state == "COMPLETED" || state == "FAILED" || state == "CANCELLED"
}

@Serializable
data class UndoOfferDto(
    @SerialName("change_id") val changeId: String,
    val summary: String,
)

@Serializable
data class UndoRequest(@SerialName("change_id") val changeId: String? = null)

@Serializable
data class ChangeDto(
    @SerialName("change_id") val changeId: String,
    val summary: String,
    val action: String,
    @SerialName("entity_type") val entityType: String,
    val undone: Boolean = false,
)

@Serializable
data class IngestResponse(
    @SerialName("document_id") val documentId: String,
    val status: String,
    val sha256: String,
    val duplicate: Boolean = false,
)

@Serializable
data class DocumentStatusResponse(
    val id: String,
    val filename: String,
    @SerialName("ocr_status") val ocrStatus: String,
    @SerialName("ocr_engine") val ocrEngine: String? = null,
    @SerialName("page_count") val pageCount: Int = 0,
)

/** The device reports only its IANA zone. Location is out of scope — see the spec, §10. */
@Serializable
data class DeviceContext(val timezone: String)

@Serializable
data class DocumentListItem(
    val id: String,
    val filename: String,
    @SerialName("doc_type") val docType: String,
    @SerialName("course_id") val courseId: String? = null,
    @SerialName("ocr_status") val ocrStatus: String,
    @SerialName("page_count") val pageCount: Int,
)

@Serializable
data class QuestionDto(
    val id: String,
    @SerialName("document_id") val documentId: String,
    val number: String,
    val text: String,
    val marks: Int? = null,
    @SerialName("verified_by_user") val verifiedByUser: Boolean,
)

@Serializable
data class ExtractResponseDto(
    @SerialName("document_id") val documentId: String,
    val extracted: Int,
    val questions: List<QuestionDto> = emptyList(),
)

@Serializable
data class AttemptDto(
    val id: String,
    @SerialName("question_id") val questionId: String,
    @SerialName("is_correct") val isCorrect: Boolean,
)

/** One card in the verification deck: the question plus where it came from. */
@Serializable
data class DeckQuestionDto(
    val id: String,
    @SerialName("document_id") val documentId: String? = null,
    val number: String,
    val text: String,
    val marks: Int? = null,
    @SerialName("page_no") val pageNo: Int? = null,
    @SerialName("verified_by_user") val verifiedByUser: Boolean = false,
    @SerialName("course_code") val courseCode: String? = null,
    @SerialName("document_name") val documentName: String? = null,
)

@Serializable data class VerifyBatchIn(val ids: List<String>)

@Serializable data class VerifyBatchOut(val verified: Int, val remaining: Int)

@Serializable
data class QuestionCorrection(
    val number: String? = null,
    val text: String? = null,
    val marks: Int? = null,
)

@Serializable
data class AttemptRequest(
    @SerialName("is_correct") val isCorrect: Boolean,
    val confidence: Int? = null,
)

@Serializable
data class AnalyticsSummaryDto(
    @SerialName("verified_questions") val verifiedQuestions: Int,
    @SerialName("attempted_questions") val attemptedQuestions: Int,
    @SerialName("total_attempts") val totalAttempts: Int,
    val correct: Int,
    val accuracy: Double,
)

@Serializable
data class WeakQuestionDto(
    @SerialName("question_id") val questionId: String,
    val text: String,
    val attempts: Int,
    val correct: Int,
    val accuracy: Double,
)

@Serializable
data class TopicRatingDto(
    @SerialName("topic_id") val topicId: String,
    @SerialName("topic_name") val topicName: String,
    val rating: Double,
    val matches: Int,
)

@Serializable
data class TopicRatingsDto(
    val locked: Boolean,
    @SerialName("verified_attempts") val verifiedAttempts: Int,
    val needed: Int,
    val ratings: List<TopicRatingDto> = emptyList(),
)

@Serializable
data class DueReviewDto(
    @SerialName("question_id") val questionId: String,
    val text: String,
)

@Serializable
data class PendingActionDto(
    val id: String,
    val tool: String,
    val summary: String,
    val status: String,
)

@Serializable
data class ActionResultDto(val status: String = "")

@Serializable
data class NextClassDto(
    @SerialName("course_code") val courseCode: String = "",
    @SerialName("course_title") val courseTitle: String = "",
    @SerialName("start_time") val startTime: String = "",
    @SerialName("end_time") val endTime: String = "",
    val venue: String = "",
    @SerialName("starts_at") val startsAt: String = "",
)

@Serializable
data class DeadlineDto(
    @SerialName("course_code") val courseCode: String = "",
    val kind: String = "",
    @SerialName("assessment_date") val assessmentDate: String = "",
)

@Serializable
data class TodayOverviewDto(
    @SerialName("next_class") val nextClass: NextClassDto? = null,
    @SerialName("today_classes") val todayClasses: List<NextClassDto> = emptyList(),
    val deadlines: List<DeadlineDto> = emptyList(),
)

@Serializable
data class UnitNextClass(
    val weekday: Int = 0,
    @SerialName("start_time") val startTime: String = "",
    @SerialName("end_time") val endTime: String = "",
    val venue: String = "",
    @SerialName("starts_at") val startsAt: String = "",
)

@Serializable
data class UnitCardDto(
    val id: String,
    val code: String,
    val title: String,
    val semester: String = "",
    @SerialName("next_class") val nextClass: UnitNextClass? = null,
    @SerialName("materials_count") val materialsCount: Int = 0,
    @SerialName("questions_count") val questionsCount: Int = 0,
    @SerialName("verified_questions") val verifiedQuestions: Int = 0,
    val attempts: Int = 0,
    val accuracy: Double? = null,
)

@Serializable
data class TaskDto(
    val id: String,
    val title: String,
    val detail: String? = null,
    val status: String = "pending",
)

@Serializable
data class TaskCreate(val title: String, val detail: String? = null)

@Serializable
data class GeneratedQuestionDto(
    val id: String,
    val number: String = "",
    val text: String,
    val marks: Int? = null,
    val difficulty: String? = null,
)

@Serializable
data class PracticePaperDto(
    @SerialName("course_id") val courseId: String,
    val grounded: Boolean = false,
    val generated: Int = 0,
    @SerialName("total_marks") val totalMarks: Int = 0,
    @SerialName("difficulty_distribution") val difficultyDistribution: Map<String, Int> = emptyMap(),
    val note: String = "",
    val questions: List<GeneratedQuestionDto> = emptyList(),
)

// --- Phase 2: manual semester setup ---------------------------------------

@Serializable
data class ProfileDto(
    val exists: Boolean,
    @SerialName("user_id") val userId: String,
    val tz: String? = null,
    @SerialName("display_name") val displayName: String? = null,
)

@Serializable
data class ProfileUpdate(val tz: String, @SerialName("display_name") val displayName: String? = null)

@Serializable
data class SemesterDto(
    val id: String,
    val label: String,
    @SerialName("starts_on") val startsOn: String? = null,
    @SerialName("ends_on") val endsOn: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
)

@Serializable
data class SemesterCreate(
    val label: String,
    @SerialName("starts_on") val startsOn: String? = null,
    @SerialName("ends_on") val endsOn: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = true,
)

@Serializable
data class CourseDto(
    val id: String,
    val code: String,
    val title: String,
    val semester: String,
    @SerialName("credit_hours") val creditHours: Double? = null,
    val lecturer: String? = null,
)

@Serializable
data class CourseCreate(
    val code: String,
    val title: String = "",
    val lecturer: String? = null,
    @SerialName("credit_hours") val creditHours: Double? = null,
)

@Serializable
data class CoursePatch(
    val code: String? = null,
    val title: String? = null,
    val lecturer: String? = null,
)

/** What a timetable PDF did once read on the Dell. */
@Serializable
data class TimetableImportDto(
    val imported: Int,
    @SerialName("already_there") val alreadyThere: Int,
    @SerialName("units_created") val unitsCreated: List<String> = emptyList(),
    val reader: String = "",
    val unparsed: List<String> = emptyList(),
    val slots: List<TimetableSlotDto> = emptyList(),
)

@Serializable
data class TimetableSlotDto(
    val id: String,
    @SerialName("course_id") val courseId: String,
    @SerialName("course_code") val courseCode: String,
    @SerialName("course_title") val courseTitle: String,
    val weekday: Int,
    @SerialName("start_time") val startTime: String,
    @SerialName("end_time") val endTime: String,
    val venue: String? = null,
    val tz: String,
)

@Serializable
data class TimetableCreate(
    @SerialName("course_id") val courseId: String,
    val weekdays: List<Int>,
    @SerialName("start_time") val startTime: String,
    @SerialName("end_time") val endTime: String,
    val venue: String? = null,
)

@Serializable
data class TimetablePatch(
    val weekday: Int? = null,
    @SerialName("start_time") val startTime: String? = null,
    @SerialName("end_time") val endTime: String? = null,
    val venue: String? = null,
)

@Serializable
data class AssessmentDto(
    val id: String,
    @SerialName("course_id") val courseId: String,
    @SerialName("course_code") val courseCode: String,
    val kind: String,
    val title: String? = null,
    @SerialName("assessment_date") val assessmentDate: String,
    @SerialName("due_time") val dueTime: String? = null,
    val weight: Double? = null,
    val notes: String? = null,
)

@Serializable
data class AssessmentCreate(
    @SerialName("course_id") val courseId: String,
    val kind: String,
    val title: String? = null,
    @SerialName("assessment_date") val assessmentDate: String,
    @SerialName("due_time") val dueTime: String? = null,
    val weight: Double? = null,
    val notes: String? = null,
)

// --- Phase 3: reminder window ---------------------------------------------

@Serializable
data class ReminderWindowDto(
    @SerialName("generated_at") val generatedAt: String,
    @SerialName("horizon_days") val horizonDays: Int,
    val timezone: String,
    val events: List<ReminderEventDto>,
)

@Serializable
data class ReminderEventDto(
    val id: String,
    @SerialName("alarm_id") val alarmId: Int,
    val kind: String,
    val channel: String,
    @SerialName("fire_at") val fireAt: String,
    val title: String,
    val body: String,
    val exact: Boolean,
    @SerialName("deep_link") val deepLink: String,
)

@Serializable
data class OnboardingDto(
    val complete: Boolean,
    @SerialName("next_step") val nextStep: String? = null,
    @SerialName("has_profile") val hasProfile: Boolean = false,
    @SerialName("has_timezone") val hasTimezone: Boolean = false,
    @SerialName("has_semester") val hasSemester: Boolean = false,
    @SerialName("unit_count") val unitCount: Int = 0,
    @SerialName("slot_count") val slotCount: Int = 0,
    @SerialName("assessment_count") val assessmentCount: Int = 0,
)

// --- Phase 4/5: documents, review queue, grounded answers ------------------

@Serializable
data class PageDto(
    val id: String,
    @SerialName("page_no") val pageNo: Int,
    val text: String,
    @SerialName("ocr_engine") val ocrEngine: String,
    @SerialName("ocr_confidence") val ocrConfidence: Double? = null,
    @SerialName("needs_review") val needsReview: Boolean = false,
    val corrected: Boolean = false,
)

@Serializable
data class PageCorrection(val text: String)

@Serializable
data class IngestJobDto(
    val id: String,
    @SerialName("document_id") val documentId: String,
    val stage: String,
    val status: String,
    val attempts: Int = 0,
    @SerialName("pages_done") val pagesDone: Int = 0,
    @SerialName("pages_total") val pagesTotal: Int = 0,
    val error: String? = null,
)

@Serializable
data class QaRequest(
    val question: String,
    val unit: String? = null,
    @SerialName("doc_type") val docType: String? = null,
    val limit: Int = 6,
)

@Serializable
data class QaSourceDto(
    @SerialName("document_id") val documentId: String,
    val title: String,
    val page: Int,
    val heading: String? = null,
)

@Serializable
data class QaResponse(
    val answer: String,
    val grounded: Boolean,
    val sources: List<QaSourceDto> = emptyList(),
    val note: String? = null,
)

@Serializable
data class ReindexResult(val documents: Int, val chunks: Int, val skipped: Int)

// --- planner (Phase 7) -------------------------------------------------------
// The deterministic planner has existed server-side since Phase 7 and the app
// has never called it. `reasons` is the planner's own arithmetic, rendered as
// given: the app must not restate it more persuasively, and neither may Jarvis.

@Serializable
data class PlanItemDto(
    val id: String,
    val title: String,
    val kind: String = "revision",
    @SerialName("start_at") val startAt: String,
    @SerialName("end_at") val endAt: String,
    val minutes: Int = 0,
    val status: String = "planned",
    val locked: Boolean = false,
    @SerialName("priority_score") val priorityScore: Double = 0.0,
    val reasons: List<String> = emptyList(),
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("course_id") val courseId: String? = null,
    @SerialName("topic_id") val topicId: String? = null,
)

@Serializable
data class TodayFocusDto(
    @SerialName("plan_date") val planDate: String = "",
    val items: List<PlanItemDto> = emptyList(),
    @SerialName("free_minutes") val freeMinutes: Int = 0,
    @SerialName("scheduled_minutes") val scheduledMinutes: Int = 0,
    @SerialName("reviews_due") val reviewsDue: Int = 0,
    @SerialName("generated_at") val generatedAt: String? = null,
)

@Serializable
data class PlanDto(
    @SerialName("plan_date") val planDate: String = "",
    val timezone: String = "",
    @SerialName("free_minutes") val freeMinutes: Int = 0,
    @SerialName("scheduled_minutes") val scheduledMinutes: Int = 0,
    val items: List<PlanItemDto> = emptyList(),
)

/** What actually happened in a block. A skip is data, never a failure. */
@Serializable
data class SessionFeedbackDto(
    val outcome: String = "completed",
    @SerialName("actual_minutes") val actualMinutes: Int = 0,
)

@Serializable
data class SessionResultDto(
    val id: String,
    val outcome: String = "completed",
    @SerialName("planned_minutes") val plannedMinutes: Int = 0,
    @SerialName("actual_minutes") val actualMinutes: Int = 0,
)

// --- self-knowledge (Phase 7B) ----------------------------------------------
// `status` is deliberately separate from the capability merely existing: 7B
// split "registered" from "usable" so absence could not be read as
// impossibility, and the client must not collapse them again.

@Serializable
data class CapabilityStateDto(
    val status: String = "unknown",
    val reason: String? = null,
    @SerialName("observed_at") val observedAt: String? = null,
)

@Serializable
data class CapabilitiesDto(val states: Map<String, CapabilityStateDto> = emptyMap())

/** What the server actually serves, from its live tool registry. */
@Serializable
data class SelfStateDto(
    @SerialName("app_version") val appVersion: String = "",
    @SerialName("served_tools") val servedTools: List<String> = emptyList(),
)

// --- Ambient pivot ------------------------------------------------------------------

@Serializable
data class ReminderCreate(
    val text: String,
    /** ISO 8601; a naive value is read in [tz]. */
    @SerialName("fire_at") val fireAt: String,
    val rrule: String? = null,
    val tz: String = "Africa/Nairobi",
    /** The outbox event id: a retry of the same capture is the same reminder. */
    @SerialName("event_id") val eventId: String? = null,
)

@Serializable
data class ReminderUpdate(
    val text: String? = null,
    @SerialName("fire_at") val fireAt: String? = null,
    val rrule: String? = null,
    val active: Boolean? = null,
)

@Serializable
data class ReminderDto(
    val id: String,
    val text: String,
    val rrule: String? = null,
    val tz: String = "Africa/Nairobi",
    val dtstart: String,
    @SerialName("next_fire_at") val nextFireAt: String? = null,
    val active: Boolean = true,
    @SerialName("client_event_id") val clientEventId: String? = null,
)

/**
 * One observation for the context bus. [features] holds derived values only —
 * a battery percentage, a place category — never coordinates, names or text.
 */
@Serializable
data class ContextEventIn(
    @SerialName("event_id") val eventId: String,
    val source: String,
    val type: String = "observation",
    @SerialName("occurred_at") val occurredAt: String,
    @SerialName("privacy_class") val privacyClass: String = "behavioural",
    val features: JsonObject,
    /** Which app, for notification-shaped sources. `package` is a Kotlin keyword. */
    @SerialName("package") val packageName: String? = null,
    @SerialName("schema_version") val schemaVersion: Int = 1,
)

@Serializable
data class ContextBatchIn(
    @SerialName("device_id") val deviceId: String = "phone",
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val events: List<ContextEventIn>,
)

@Serializable
data class ContextIngestDto(
    val accepted: Int = 0,
    val duplicates: Int = 0,
    val rejected: Int = 0,
)

@Serializable
data class ConsentIn(
    val source: String,
    val enabled: Boolean,
    val purpose: String = "",
    @SerialName("server_retention_days") val serverRetentionDays: Int = 90,
    @SerialName("on_device_retention_hours") val onDeviceRetentionHours: Int = 24,
    @SerialName("package_allowlist") val packageAllowlist: List<String> = emptyList(),
)

@Serializable
data class ConsentRowDto(
    val source: String,
    val enabled: Boolean,
    @SerialName("upload_mode") val uploadMode: String = "features_only",
)

@Serializable
data class ConsentGrantDto(
    val enabled: Boolean = false,
    val purpose: String = "",
    @SerialName("revoked_at") val revokedAt: String? = null,
)

@Serializable
data class ConsentStateDto(
    val sources: List<String> = emptyList(),
    val granted: Map<String, ConsentGrantDto> = emptyMap(),
)

/** One decision from the day's log — silences included, with the gate that made them. */
@Serializable
data class LearningLogDto(
    val id: String,
    val at: String,
    val action: String,
    @SerialName("withheld_action") val withheldAction: String? = null,
    val spoke: Boolean = false,
    @SerialName("suppressed_by") val suppressedBy: String? = null,
    val reasons: List<String> = emptyList(),
    val response: String? = null,
    val reward: Double? = null,
    val predicted: Double? = null,
)

@Serializable
data class BriefDto(
    val date: String,
    val text: String,
    val model: String = "deterministic",
    val error: String? = null,
    @SerialName("generated_at") val generatedAt: String? = null,
    val stale: Boolean = false,
)

@Serializable
data class NudgeFeedbackIn(
    /** accepted | dismissed | ignored | stop_this */
    val response: String,
)

@Serializable
data class NudgeFeedbackDto(val id: String, val response: String? = null, val reward: Double? = null)
