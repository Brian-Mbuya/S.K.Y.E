package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

data class ChatMessage(val role: String, val text: String)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val sending: Boolean = false,
    val uploading: Boolean = false,
    val error: String? = null,
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var conversationId: String? = null

    fun onInputChange(value: String) {
        _state.value = _state.value.copy(input = value)
    }

    /** Send a canned suggestion (from a tapped chip). */
    fun sendPrompt(text: String) {
        if (_state.value.sending || _state.value.uploading) return
        _state.value = _state.value.copy(input = text)
        send()
    }

    fun newConversation() {
        conversationId = null
        _state.value = ChatUiState()
    }

    fun send() {
        val text = _state.value.input.trim()
        if (text.isEmpty() || _state.value.sending) return
        _state.value =
            _state.value.copy(
                messages = _state.value.messages + ChatMessage("user", text),
                input = "",
                sending = true,
                error = null,
            )
        viewModelScope.launch {
            val token = container.settings.token.first()
            if (token.isBlank()) {
                _state.value =
                    _state.value.copy(sending = false, error = "Set your token in Settings first.")
                return@launch
            }
            _state.value =
                try {
                    val baseUrl = container.settings.baseUrl.first()
                    val response =
                        container
                            .api(baseUrl)
                            .chat(
                                "Bearer $token",
                                ChatRequest(message = text, conversationId = conversationId),
                            )
                    conversationId = response.conversationId
                    _state.value.copy(
                        messages = _state.value.messages + ChatMessage("assistant", response.reply),
                        sending = false,
                    )
                } catch (e: Exception) {
                    _state.value.copy(sending = false, error = e.message ?: "Request failed")
                }
        }
    }

    /** Upload a picked document/photo, wait for OCR, and report the result inline. */
    fun attachDocument(bytes: ByteArray, filename: String, mimeType: String?) {
        if (_state.value.uploading || _state.value.sending) return
        _state.value =
            _state.value.copy(
                messages = _state.value.messages + ChatMessage("system", "📎 Uploading $filename…"),
                uploading = true,
                error = null,
            )
        viewModelScope.launch {
            val token = container.settings.token.first()
            if (token.isBlank()) {
                _state.value =
                    _state.value.copy(uploading = false, error = "Set your token in Settings first.")
                return@launch
            }
            try {
                val baseUrl = container.settings.baseUrl.first()
                val api = container.api(baseUrl)
                val media = (mimeType ?: "application/octet-stream").toMediaTypeOrNull()
                val part =
                    MultipartBody.Part.createFormData("file", filename, bytes.toRequestBody(media))
                val ingest = api.ingestDocument("Bearer $token", part)

                var status = ingest.status
                var engine: String? = null
                var pages = 0
                var attempts = 0
                while (status != "done" && status != "error" && attempts < 40) {
                    delay(1000)
                    val s = api.documentStatus("Bearer $token", ingest.documentId)
                    status = s.ocrStatus
                    engine = s.ocrEngine
                    pages = s.pageCount
                    attempts++
                }

                val summary =
                    when {
                        ingest.duplicate ->
                            "📄 $filename was already uploaded — you can ask me about it."
                        status == "done" ->
                            "📄 Read $filename — $pages page${if (pages == 1) "" else "s"}" +
                                (engine?.let { " ($it)" } ?: "") +
                                ". Ask me anything about it."
                        status == "error" -> "⚠️ Couldn't read $filename. Try a clearer scan or a PDF."
                        else -> "📄 $filename is still processing — check back in a moment."
                    }
                _state.value =
                    _state.value.copy(
                        messages = _state.value.messages + ChatMessage("system", summary),
                        uploading = false,
                    )
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(
                        uploading = false,
                        error = e.message ?: "Upload failed",
                    )
            }
        }
    }
}
