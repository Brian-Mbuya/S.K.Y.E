package com.jarvis.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(val status: String, val version: String)

@Serializable
data class ChatRequest(
    val message: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("attachment_ids") val attachmentIds: List<String>,
    @SerialName("device_context") val deviceContext: DeviceContext,
)

@Serializable
data class ChatResponse(
    val reply: String,
    @SerialName("conversation_id") val conversationId: String,
    val model: String,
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

@Serializable
data class DeviceContext(
    val timezone: String,
    val location: DeviceLocation? = null,
)

@Serializable
data class DeviceLocation(
    val latitude: Double,
    val longitude: Double,
    @SerialName("accuracy_m") val accuracyM: Float,
    @SerialName("captured_at") val capturedAt: String,
)

@Serializable
data class DocumentListItem(
    val id: String,
    val filename: String,
    @SerialName("doc_type") val docType: String,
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
