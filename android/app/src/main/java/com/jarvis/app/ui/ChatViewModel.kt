package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatFailureDto
import com.jarvis.app.data.remote.ChatFailureEnvelope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.data.remote.DeviceContext
import com.jarvis.app.data.remote.UndoRequest
import com.jarvis.app.data.remote.followJob
import com.jarvis.app.data.remote.followTurn
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderSyncWorker
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

data class ChatMessage(val role: String, val text: String)
data class ConversationEntry(
    val id: String,
    val title: String,
    val messageCount: Int,
    val hasActiveTask: Boolean,
)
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
    /**
     * Set when a turn failed. The message stays on screen and this is what
     * Retry re-sends, so the server reuses that row instead of storing a
     * second copy of what the user typed.
     */
    val retryOf: String? = null,
    val retryText: String? = null,
    /** Past conversations, for the history sheet. */
    val history: List<ConversationEntry> = emptyList(),
    val loadingHistory: Boolean = false,
    /** True while a saved conversation is being reopened. */
    val restoring: Boolean = false,
    /**
     * What the in-flight turn is doing, newest last. Empty when nothing is in
     * flight, or when the server is too old to say.
     */
    val progress: List<String> = emptyList(),
    /**
     * A durable job this conversation is waiting on.
     *
     * Set when a turn outgrew its request. The acknowledgement is already on
     * screen; this is what keeps the wait honest until the answer arrives.
     */
    val watchingJob: String? = null,
    val jobState: String? = null,
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var conversationId: String? = null
    private val busy get() = state.value.sending || state.value.uploading
    private var greeted = false
    private var restored = false

    /**
     * Reopen the conversation the user was last in.
     *
     * The transcript lives on the server, so a killed process, a reinstall or a
     * backend restart all come back to the same thread rather than a blank
     * screen. Called before onboarding, which must not greet someone who is
     * midway through something.
     */
    fun restoreLastConversation(onDone: () -> Unit = {}) {
        if (restored) { onDone(); return }
        restored = true
        viewModelScope.launch {
            val saved = container.settings.conversationId.first()
            if (saved.isBlank()) { onDone(); return@launch }
            _state.value = state.value.copy(restoring = true)
            try {
                openConversation(saved)
            } finally {
                _state.value = state.value.copy(restoring = false)
                onDone()
            }
        }
    }

    /** Load a stored conversation into the screen. */
    private suspend fun openConversation(id: String) {
        val token = container.settings.token.first()
        if (token.isBlank()) return
        try {
            val api = container.api(container.settings.baseUrl.first())
            val detail = api.conversation("Bearer $token", id)
            conversationId = detail.id
            container.settings.setConversationId(detail.id)
            greeted = true // there is already a conversation; do not greet over it
            _state.value =
                ChatUiState(
                    messages =
                        detail.messages
                            .filter { it.status != "failed" && it.role != "system" }
                            .map { ChatMessage(it.role, it.content) },
                    onboardingChecked = state.value.onboardingChecked,
                    onboarding = state.value.onboarding,
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A conversation that cannot be loaded must not wipe the pointer to
            // it: the network comes back, the thread should still be there.
            _state.value = state.value.copy(error = "Could not load that chat. Pull to try again.")
        }
    }

    fun reopen(id: String) {
        if (busy) return
        viewModelScope.launch { openConversation(id) }
    }

    /** Past chats, newest first. */
    fun loadHistory() {
        if (state.value.loadingHistory) return
        _state.value = state.value.copy(loadingHistory = true)
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                if (token.isBlank()) return@launch
                val api = container.api(container.settings.baseUrl.first())
                val rows = api.listConversations("Bearer $token")
                _state.value =
                    state.value.copy(
                        history =
                            rows.map {
                                ConversationEntry(
                                    id = it.id,
                                    title = it.title?.takeIf { t -> t.isNotBlank() } ?: "Untitled chat",
                                    messageCount = it.messageCount,
                                    hasActiveTask = it.hasActiveTask,
                                )
                            },
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = state.value.copy(error = "Could not load your chat history.")
            } finally {
                _state.value = state.value.copy(loadingHistory = false)
            }
        }
    }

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
    /**
     * Start fresh. The only normal way to lose context — a failure never does
     * it silently, because that is how a half-finished job disappears.
     */
    fun newConversation() {
        if (busy) return
        conversationId = null
        greeted = false
        viewModelScope.launch { container.settings.setConversationId("") }
        _state.value = ChatUiState(onboardingChecked = state.value.onboardingChecked)
    }
    fun removeAttachment(id: String) {
        if (!busy) _state.value = state.value.copy(attachments = state.value.attachments.filterNot { it.id == id })
    }
    /**
     * Send the failed turn again.
     *
     * The same conversation and the same stored message: a retry continues the
     * thread rather than starting a new one, and the server reuses the row so
     * the transcript does not end up holding the question twice.
     */
    fun retry() {
        val text = state.value.retryText ?: return
        if (busy) return
        send(text, retryOf = state.value.retryOf)
    }

    fun send(prompt: String = "", retryOf: String? = null) {
        if (prompt.isNotBlank()) {
            _state.value = state.value.copy(input = prompt)
        }
        val draft = state.value
        if (busy || (draft.input.isBlank() && draft.attachments.isEmpty())) return
        val message = draft.input.trim().ifEmpty { "Please describe the attached document or image." }
        // A retry re-sends something already on screen; don't echo it twice.
        val shown =
            if (retryOf != null) draft.messages
            else draft.messages + ChatMessage("user", message + draft.attachments.joinToString("") { "\nAttached: ${it.filename}" })
        _state.value = draft.copy(sending = true, error = null, input = "", messages = shown, retryOf = null, retryText = null, progress = emptyList())
        // Generated here so the app can start watching the turn before the
        // server has finished creating it.
        val turnId = UUID.randomUUID().toString()
        viewModelScope.launch {
            var watcher: Job? = null
            try {
                val token = container.settings.token.first()
                check(token.isNotBlank()) { "Set your token in Settings first." }
                val api = container.api(container.settings.baseUrl.first())
                val auth = "Bearer $token"
                watcher = launch {
                    followTurn(api, auth, turnId) { labels ->
                        _state.value = state.value.copy(progress = labels)
                    }
                }
                val response = api.chat(auth, ChatRequest(
                    message = message, conversationId = conversationId, retryOf = retryOf,
                    // The device reports its own zone; the server never assumes one.
                    attachmentIds = draft.attachments.map { it.id }, deviceContext = DeviceContext(ZoneId.systemDefault().id),
                    turnId = turnId,
                ))
                conversationId = response.conversationId
                container.settings.setConversationId(response.conversationId)
                _state.value = state.value.copy(sending = false, attachments = emptyList(), messages = state.value.messages + ChatMessage("assistant", response.reply))
                _state.value =
                    state.value.copy(
                        undoChangeId = response.undo?.changeId,
                        undoSummary = response.undo?.summary,
                    )
                response.job?.let { queued -> watchJob(queued.id, queued.state) }
                if (response.changed.isNotEmpty()) {
                    // The turn changed the semester, so the cached window and
                    // Today are now stale. Re-sync through the existing worker
                    // rather than waiting for the next periodic run.
                    ReminderSyncWorker.enqueue(container.appContext)
                    refreshOnboarding()
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                val http = e as? retrofit2.HttpException
                // A 502 means the server kept the message. Leave it on screen
                // and offer Retry rather than making them type it again. The
                // reference goes to the server log; the exception never reaches
                // the screen.
                val failure = if (http?.code() == 502) readFailure(http) else null
                failure?.conversationId?.let {
                    conversationId = it
                    container.settings.setConversationId(it)
                }
                val error = when (http?.code()) {
                    409 -> "Attachment still processing. Wait a moment, then send again."
                    422 -> "An attachment could not be read. Remove it and upload a clearer image or PDF."
                    502 -> failure?.message?.takeIf { it.isNotBlank() }
                        ?: "I couldn't reach the model for that one. Your message is saved."
                    else -> "Message could not be sent. Your draft and attachments are ready to retry."
                }
                _state.value =
                    state.value.copy(
                        sending = false,
                        // A retryable failure keeps the message on screen;
                        // anything else puts the draft back in the box.
                        input = if (failure != null) "" else draft.input,
                        messages = if (failure != null) state.value.messages else draft.messages,
                        error = error,
                        retryOf = failure?.retryOf ?: retryOf,
                        retryText = if (failure != null || retryOf != null) message else null,
                    )
            } finally {
                watcher?.cancel()
                _state.value = state.value.copy(progress = emptyList())
            }
        }
    }

    /**
     * Wait for a durable job, and post its answer here when it lands.
     *
     * The acknowledgement already said this would happen; this is what makes it
     * true without the user having to leave and come back. A job that fails says
     * which step failed, because that is the only part of a failure anyone can
     * act on.
     */
    private fun watchJob(jobId: String, initialState: String) {
        // Named `initialState`, not `state`: a parameter called `state` shadows
        // the ViewModel's own flow and every read below would silently mean the
        // wrong thing.
        _state.value = state.value.copy(watchingJob = jobId, jobState = initialState)
        viewModelScope.launch {
            try {
                val token = container.settings.token.first()
                if (token.isBlank()) return@launch
                val api = container.api(container.settings.baseUrl.first())
                val finished =
                    followJob(api, "Bearer $token", jobId) { job ->
                        _state.value =
                            state.value.copy(
                                jobState = job.state,
                                progress = job.progress.map { it.label },
                            )
                    }
                val text =
                    when {
                        finished == null -> null
                        finished.result != null -> finished.result
                        finished.state == "FAILED" ->
                            "That job stopped at ${finished.failureStep ?: "an unknown step"}. " +
                                (finished.failureReason ?: "No reason was recorded.")
                        finished.state == "CANCELLED" -> "That job was cancelled."
                        else -> null
                    }
                _state.value =
                    state.value.copy(
                        watchingJob = null,
                        jobState = finished?.state,
                        progress = emptyList(),
                        messages =
                            if (text == null) state.value.messages
                            else state.value.messages + ChatMessage("assistant", text),
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The job is still running on the Dell whatever happened here.
                // Losing sight of it is not the same as it failing, and must
                // not be reported as one.
                _state.value = state.value.copy(watchingJob = null)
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

    /**
     * Read the ids out of a 502 body.
     *
     * Best effort by design: if the body is not what we expect, the user still
     * gets a plain sentence and the turn is simply not retryable in place. A
     * parse problem here must never become an error report of its own.
     */
    private fun readFailure(error: retrofit2.HttpException): ChatFailureDto? =
        try {
            val body = error.response()?.errorBody()?.string().orEmpty()
            if (body.isBlank()) null
            else Json { ignoreUnknownKeys = true }
                .decodeFromString<ChatFailureEnvelope>(body)
                .detail
        } catch (e: Exception) {
            null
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
