package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.DocumentListItem
import com.jarvis.app.data.remote.IngestJobDto
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.PageCorrection
import com.jarvis.app.data.remote.PageDto
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class LibraryUiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val documents: List<DocumentListItem> = emptyList(),
    /** The document whose pages are open, if any. */
    val openDocumentId: String? = null,
    val pages: List<PageDto> = emptyList(),
    val job: IngestJobDto? = null,
    val reviewOnly: Boolean = false,
) {
    val openDocument: DocumentListItem?
        get() = documents.firstOrNull { it.id == openDocumentId }
}

/**
 * The library and its correction queue.
 *
 * OCR is probabilistic, so what matters here is not the upload list but the
 * path from "Jarvis read this badly" to "I fixed it": open the document, see
 * which pages it was unsure about, and edit them.
 */
class LibraryViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state

    init {
        refresh()
    }

    private suspend fun api(): Pair<JarvisApi, String> {
        val token = container.settings.token.first()
        check(token.isNotBlank()) { "Set your token in Settings first." }
        return container.api(container.settings.baseUrl.first()) to "Bearer $token"
    }

    private fun describe(e: Exception): String =
        when ((e as? retrofit2.HttpException)?.code()) {
            401, 403 -> "Your token was rejected. Check it in Settings."
            404 -> "That document is no longer there."
            503 -> "Storage is unavailable right now."
            else -> e.message ?: "Something went wrong."
        }

    fun refresh() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                _state.value =
                    _state.value.copy(loading = false, documents = api.listDocuments(auth))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = describe(e))
            }
        }
    }

    fun open(documentId: String) {
        _state.value = _state.value.copy(openDocumentId = documentId, busy = true, error = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                val pages = api.documentPages(auth, documentId, _state.value.reviewOnly)
                // The job explains a stuck upload; a missing one is not an error.
                val job = runCatching { api.ingestJob(auth, documentId) }.getOrNull()
                _state.value = _state.value.copy(busy = false, pages = pages, job = job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = describe(e))
            }
        }
    }

    fun close() {
        _state.value =
            _state.value.copy(openDocumentId = null, pages = emptyList(), job = null)
    }

    fun toggleReviewOnly() {
        val next = !_state.value.reviewOnly
        _state.value = _state.value.copy(reviewOnly = next)
        _state.value.openDocumentId?.let(::open)
    }

    /** Replace a page's text with the human reading of it. */
    fun correct(pageNo: Int, text: String) {
        val documentId = _state.value.openDocumentId ?: return
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, error = null, notice = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                api.correctPage(auth, documentId, pageNo, PageCorrection(text))
                val pages = api.documentPages(auth, documentId, _state.value.reviewOnly)
                _state.value =
                    _state.value.copy(
                        busy = false,
                        pages = pages,
                        notice = "Page $pageNo corrected.",
                        documents = api.listDocuments(auth),
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = describe(e))
            }
        }
    }

    fun delete(documentId: String) {
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                api.deleteDocument(auth, documentId)
                _state.value =
                    _state.value.copy(
                        busy = false,
                        openDocumentId = null,
                        pages = emptyList(),
                        notice = "Document deleted, with everything read from it.",
                        documents = api.listDocuments(auth),
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = describe(e))
            }
        }
    }

    fun dismissMessages() {
        _state.value = _state.value.copy(error = null, notice = null)
    }
}
