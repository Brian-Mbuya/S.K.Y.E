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
