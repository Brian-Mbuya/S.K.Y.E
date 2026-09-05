package com.jarvis.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.data.remote.DeviceContext
import com.jarvis.app.data.remote.DeviceLocation
import com.jarvis.app.di.AppContainer
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

data class ChatMessage(val role: String, val text: String)
data class PendingAttachment(val id: String, val filename: String)
data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val sending: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
    val attachments: List<PendingAttachment> = emptyList(),
    val locationEnabled: Boolean = true,
    val location: DeviceLocation? = null,
    val locating: Boolean = false,
    val locationStatus: String = "",
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var conversationId: String? = null
    // Location capture runs in the background and must never disable the UI, so
    // `locating` is deliberately excluded — the user can always type and send.
    private val busy get() = state.value.sending || state.value.uploading

    fun onInputChange(value: String) { _state.value = state.value.copy(input = value) }
    fun reportError(value: String) { _state.value = state.value.copy(error = value) }
    fun sendPrompt(text: String) { if (!busy) onInputChange(text) }
    fun newConversation() {
        if (busy) return
        conversationId = null
        _state.value = ChatUiState()
    }
    fun removeAttachment(id: String) {
        if (!busy) _state.value = state.value.copy(attachments = state.value.attachments.filterNot { it.id == id })
    }
    fun setLocationEnabled(enabled: Boolean, context: Context) {
        _state.value = state.value.copy(locationEnabled = enabled)
        if (enabled) captureLocation(context)
        else _state.value = state.value.copy(location = null, locationStatus = "Location off")
    }
    fun captureLocation(context: Context) {
        if (!state.value.locationEnabled || state.value.locating) return
        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            _state.value =
                state.value.copy(
                    location = null,
                    locationStatus = "📍 Off — allow location for real-time context",
                )
            return
        }
        // Keep the last fix visible while a fresh one is fetched (no flicker).
        _state.value = state.value.copy(locating = true, locationStatus = "📍 Updating…")
        viewModelScope.launch {
            try {
                val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { manager.isProviderEnabled(it) }
                val fix = if (provider == null) null else withTimeoutOrNull(15_000) {
                    suspendCancellableCoroutine<Location?> { continuation ->
                        val signal = CancellationSignal()
                        continuation.invokeOnCancellation { signal.cancel() }
                        LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) {
                            if (continuation.isActive) continuation.resume(it)
                        }
                    }
                }
                val fresh = fix?.takeIf { it.hasAccuracy() && (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) in 0..300_000_000_000L }
                _state.value =
                    if (fresh != null)
                        state.value.copy(
                            location =
                                DeviceLocation(
                                    fresh.latitude,
                                    fresh.longitude,
                                    fresh.accuracy,
                                    Instant.ofEpochMilli(fresh.time).toString(),
                                ),
                            locationStatus = "📍 Location on",
                        )
                    else
                        state.value.copy(
                            locationStatus =
                                if (state.value.location != null) "📍 Location on (last known)"
                                else "📍 Turn on phone location for real-time context"
                        )
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                _state.value =
                    state.value.copy(
                        locationStatus =
                            if (state.value.location != null) "📍 Location on (last known)"
                            else "📍 Location unavailable"
                    )
            } finally { _state.value = state.value.copy(locating = false) }
        }
    }

    fun send() {
        val draft = state.value
        if (busy || (draft.input.isBlank() && draft.attachments.isEmpty())) return
        val message = draft.input.trim().ifEmpty { "Please describe the attached document or image." }
        _state.value = draft.copy(sending = true, error = null, input = "", messages = draft.messages + ChatMessage("user", message + draft.attachments.joinToString("") { "\nAttached: ${it.filename}" }))
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                check(token.isNotBlank()) { "Set your token in Settings first." }
                val location = draft.location?.takeIf { java.time.Duration.between(Instant.parse(it.capturedAt), Instant.now()).seconds in 0..300 }
                val response = container.api(container.settings.baseUrl.first()).chat("Bearer $token", ChatRequest(
                    message = message, conversationId = conversationId,
                    attachmentIds = draft.attachments.map { it.id }, deviceContext = DeviceContext("Africa/Nairobi", location),
                ))
                conversationId = response.conversationId
                _state.value = state.value.copy(sending = false, attachments = emptyList(), messages = state.value.messages + ChatMessage("assistant", response.reply))
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                val error = when ((e as? retrofit2.HttpException)?.code()) {
                    409 -> "Attachment still processing. Wait a moment, then send again."
                    422 -> "An attachment could not be read. Remove it and upload a clearer image or PDF."
                    else -> "Message could not be sent. Your draft and attachments are ready to retry."
                }
                _state.value = state.value.copy(sending = false, input = draft.input, messages = draft.messages, error = error)
            }
        }
    }

    fun attachDocument(bytes: ByteArray, filename: String, mimeType: String?) {
        if (busy) return
        if (state.value.attachments.size >= 5) { reportError("Attach up to five files per message."); return }
        if (bytes.isEmpty() || bytes.size > 40 * 1024 * 1024) { reportError("Choose a non-empty file up to 40 MB."); return }
        _state.value = state.value.copy(uploading = true, error = null)
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                check(token.isNotBlank()) { "Set your token in Settings first." }
                val api = container.api(container.settings.baseUrl.first())
                val part = MultipartBody.Part.createFormData("file", filename, bytes.toRequestBody((mimeType ?: "application/octet-stream").toMediaTypeOrNull()))
                val ingest = api.ingestDocument("Bearer $token", part)
                _state.value = state.value.copy(attachments = (state.value.attachments + PendingAttachment(ingest.documentId, filename)).distinctBy { it.id })
                var status = ingest.status
                var attempts = 0
                while (status != "done" && status != "error" && attempts++ < 40) {
                    delay(1000)
                    status = api.documentStatus("Bearer $token", ingest.documentId).ocrStatus
                }
                val summary = when (status) {
                    "done" -> "$filename is ready. Add a question or tap Send."
                    "error" -> "Could not read $filename. Remove it and upload a clearer image or PDF."
                    else -> "$filename is still processing. Its reference is saved; try sending shortly."
                }
                _state.value = state.value.copy(messages = state.value.messages + ChatMessage("system", summary))
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { reportError("Upload or processing check failed. Any uploaded attachment reference is retained.")
            } finally { _state.value = state.value.copy(uploading = false) }
        }
    }
}
