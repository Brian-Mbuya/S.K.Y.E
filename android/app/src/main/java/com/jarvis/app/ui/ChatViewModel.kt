package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.data.remote.DeviceContext
import com.jarvis.app.data.remote.UndoRequest
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderSyncWorker
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    /** True until the semester is set up; drives the guided first run. */
    val onboarding: Boolean = false,
    val onboardingChecked: Boolean = false,
    /** The last reversible change, offered as "Done — X. [Undo]". */
    val undoChangeId: String? = null,
    val undoSummary: String? = null,
    val undoing: Boolean = false,
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var conversationId: String? = null
    private val busy get() = state.value.sending || state.value.uploading
    private var greeted = false

    /**
     * Open the conversation for a student who has not set up their semester.
     *
     * The first thing a new user should meet is Jarvis offering to do the
     * setup with them, not an empty chat box or a form. The server decides
     * what is still missing, so this is a single opening line either way.
     */
    fun startOnboardingIfNeeded() {
        if (greeted || busy) return
        greeted = true
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                if (token.isBlank()) return@launch
                val api = container.api(container.settings.baseUrl.first())
                val state = api.onboarding("Bearer $token")
                _state.value =
                    _state.value.copy(onboarding = !state.complete, onboardingChecked = true)
                if (!state.complete && _state.value.messages.isEmpty()) {
                    send("Help me set up my semester.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(onboardingChecked = true)
            }
        }
    }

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
    fun send(prompt: String = "") {
        if (prompt.isNotBlank()) {
            _state.value = state.value.copy(input = prompt)
        }
        val draft = state.value
        if (busy || (draft.input.isBlank() && draft.attachments.isEmpty())) return
        val message = draft.input.trim().ifEmpty { "Please describe the attached document or image." }
        _state.value = draft.copy(sending = true, error = null, input = "", messages = draft.messages + ChatMessage("user", message + draft.attachments.joinToString("") { "\nAttached: ${it.filename}" }))
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                check(token.isNotBlank()) { "Set your token in Settings first." }
                val response = container.api(container.settings.baseUrl.first()).chat("Bearer $token", ChatRequest(
                    message = message, conversationId = conversationId,
                    // The device reports its own zone; the server never assumes one.
                    attachmentIds = draft.attachments.map { it.id }, deviceContext = DeviceContext(ZoneId.systemDefault().id),
                ))
                conversationId = response.conversationId
                _state.value = state.value.copy(sending = false, attachments = emptyList(), messages = state.value.messages + ChatMessage("assistant", response.reply))
                _state.value =
                    state.value.copy(
                        undoChangeId = response.undo?.changeId,
                        undoSummary = response.undo?.summary,
                    )
                if (response.changed.isNotEmpty()) {
                    // The turn changed the semester, so the cached window and
                    // Today are now stale. Re-sync through the existing worker
                    // rather than waiting for the next periodic run.
                    ReminderSyncWorker.enqueue(container.appContext)
                    refreshOnboarding()
                }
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

    /** Setup may have just been completed by the conversation itself. */
    private fun refreshOnboarding() {
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                if (token.isBlank()) return@launch
                val api = container.api(container.settings.baseUrl.first())
                val state = api.onboarding("Bearer $token")
                _state.value = _state.value.copy(onboarding = !state.complete)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Non-fatal: the banner is a hint, not a gate.
            }
        }
    }

    /**
     * Reverse the change Jarvis just made.
     *
     * The point of offering this is that the change already happened: routine
     * edits apply immediately and are undone if wrong, rather than every one of
     * them asking permission first.
     */
    fun undoLastChange() {
        val changeId = state.value.undoChangeId ?: return
        if (state.value.undoing) return
        _state.value = state.value.copy(undoing = true)
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                check(token.isNotBlank()) { "Set your token in Settings first." }
                val api = container.api(container.settings.baseUrl.first())
                val change = api.undo("Bearer $token", UndoRequest(changeId))
                _state.value =
                    state.value.copy(
                        undoing = false,
                        undoChangeId = null,
                        undoSummary = null,
                        messages =
                            state.value.messages +
                                ChatMessage("assistant", "Undone — ${change.summary}."),
                    )
                // The database moved, so the cached window and Today must too.
                ReminderSyncWorker.enqueue(container.appContext)
                refreshOnboarding()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    state.value.copy(undoing = false, error = "Could not undo that change.")
            }
        }
    }
}
