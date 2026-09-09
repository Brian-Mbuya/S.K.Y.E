package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.AnalyticsSummaryDto
import com.jarvis.app.data.remote.AttemptRequest
import com.jarvis.app.data.remote.DocumentListItem
import com.jarvis.app.data.remote.DueReviewDto
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.PendingActionDto
import com.jarvis.app.data.remote.QuestionCorrection
import com.jarvis.app.data.remote.PracticePaperDto
import com.jarvis.app.data.remote.QuestionDto
import com.jarvis.app.data.remote.TopicRatingsDto
import com.jarvis.app.data.remote.UnitCardDto
import com.jarvis.app.data.remote.WeakQuestionDto
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

enum class StudyTab { HUB, UNIT, QUESTIONS, REVIEW, PENDING }

data class StudyUiState(
    val tab: StudyTab = StudyTab.HUB,
    val loading: Boolean = false,
    val error: String? = null,
    val summary: AnalyticsSummaryDto? = null,
    val ratings: TopicRatingsDto? = null,
    val dueCount: Int = 0,
    val pendingCount: Int = 0,
    val units: List<UnitCardDto> = emptyList(),
    val selectedUnit: UnitCardDto? = null,
    val unitDocuments: List<DocumentListItem> = emptyList(),
    val uploadingMaterial: Boolean = false,
    val generating: Boolean = false,
    val practicePaper: PracticePaperDto? = null,
    val documents: List<DocumentListItem> = emptyList(),
    val currentDocId: String = "",
    val docTitle: String = "",
    val questions: List<QuestionDto> = emptyList(),
    val extracting: Boolean = false,
    val reviewQueue: List<DueReviewDto> = emptyList(),
    val reviewIndex: Int = 0,
    val pending: List<PendingActionDto> = emptyList(),
    val toast: String? = null,
    /** Rendered from Room before any request goes out. */
    val fromCache: Boolean = false,
    val weakQuestions: List<WeakQuestionDto> = emptyList(),
)

/**
 * How much of this unit's extracted work has actually been checked by a human.
 *
 * Analytics and the planner run only on `verified_by_user = true` rows, so a
 * unit with nine unverified questions is a unit whose "22% of the paper" claims
 * rest on the one that was verified. That is not a detail to bury: an empty
 * analysis and an unverified one look identical on screen, and only one of them
 * is the user's to fix.
 */
data class VerificationDebt(val verified: Int, val total: Int) {
    val outstanding: Int
        get() = (total - verified).coerceAtLeast(0)

    val blocking: Boolean
        get() = outstanding > 0 && verified == 0

    fun label(): String =
        when {
            total == 0 -> "no questions extracted yet"
            outstanding == 0 -> "all $total verified"
            verified == 0 -> "none of $total verified — no analytics yet"
            else -> "analytics use $verified of $total"
        }
}

class StudyViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(StudyUiState())
    val state: StateFlow<StudyUiState> = _state

    private suspend fun auth(): String = "Bearer ${container.settings.token.first()}"

    private suspend fun api(): JarvisApi = container.api(container.settings.baseUrl.first())

    private fun fail(e: Exception) {
        _state.value = _state.value.copy(loading = false, extracting = false, error = e.message ?: "Request failed")
    }

    fun clearToast() {
        _state.value = _state.value.copy(toast = null)
    }

    fun reportError(message: String) {
        _state.value = _state.value.copy(error = message)
    }

    /**
     * Up one level, not out.
     *
     * Questions are opened from a unit, so leaving them lands on that unit —
     * going all the way to the hub meant re-finding the unit you were already
     * standing in every time you closed a paper.
     */
    fun back() {
        val current = _state.value
        if (current.tab == StudyTab.QUESTIONS && current.selectedUnit != null) {
            // The unit's documents are already loaded; this is a step back, not
            // a fresh visit, so it costs no request.
            _state.value = current.copy(tab = StudyTab.UNIT, error = null)
            return
        }
        _state.value = current.copy(tab = StudyTab.HUB, error = null)
        loadHub()
    }

    /**
     * Units from Room first, then the network.
     *
     * Offline Survival Mode already caches unit summaries, so Study opens with
     * the semester on screen whether or not the Dell is up. The network then
     * refreshes it; a failure leaves the cached units in place and says so
     * rather than blanking a screen that was perfectly readable a moment ago.
     */
    fun loadHub() {
        _state.value = _state.value.copy(loading = _state.value.units.isEmpty(), tab = StudyTab.HUB)
        viewModelScope.launch {
            renderUnitsFromCache()
            try {
                val a = auth()
                val api = api()
                _state.value =
                    _state.value.copy(
                        loading = false,
                        error = null,
                        fromCache = false,
                        summary = api.analyticsSummary(a),
                        ratings = api.topicRatings(a),
                        dueCount = api.dueReviews(a).size,
                        pendingCount = api.pendingActions(a).size,
                        units = api.units(a),
                        documents = api.listDocuments(a),
                        weakQuestions = runCatching { api.weakQuestions(a) }.getOrDefault(emptyList()),
                    )
            } catch (e: Exception) {
                // Cached units are still on screen and still true as of the last
                // sync. Losing the network is not a reason to lose the semester.
                _state.value = _state.value.copy(loading = false, fromCache = true)
                if (_state.value.units.isEmpty()) fail(e)
            }
        }
    }

    private suspend fun renderUnitsFromCache() {
        val cached =
            runCatching { container.database.survivalDao().units() }.getOrDefault(emptyList())
        if (cached.isEmpty() || _state.value.units.isNotEmpty()) return
        _state.value =
            _state.value.copy(
                loading = false,
                fromCache = true,
                units =
                    cached.map {
                        UnitCardDto(
                            id = it.id,
                            code = it.code,
                            title = it.title,
                            semester = it.semester,
                            materialsCount = it.materialsCount,
                            questionsCount = it.questionsCount,
                            verifiedQuestions = it.verifiedQuestions,
                            attempts = it.attempts,
                            accuracy = it.accuracy,
                        )
                    },
            )
    }

    /** Mark an extracted question as checked. This is what feeds the analytics. */
    fun verifyQuestion(questionId: String) {
        viewModelScope.launch {
            try {
                val updated = api().verifyQuestion(auth(), questionId)
                _state.value =
                    _state.value.copy(
                        questions =
                            _state.value.questions.map { if (it.id == updated.id) updated else it },
                        toast = "Verified.",
                    )
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun openUnit(unit: UnitCardDto) {
        _state.value =
            _state.value.copy(
                tab = StudyTab.UNIT,
                selectedUnit = unit,
                practicePaper = null,
                unitDocuments = emptyList(),
                error = null,
            )
        loadUnitDocuments(unit.id)
    }

    private fun loadUnitDocuments(courseId: String) {
        viewModelScope.launch {
            try {
                _state.value =
                    _state.value.copy(unitDocuments = api().listDocuments(auth(), courseId))
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /**
     * Upload a file straight into this unit. The unit id is sent as course_id, so
     * the document is linked to the unit immediately — an explicit link the §8
     * classifier won't override, while doc_type is still auto-detected. Honest
     * status per §1: only report "added" once OCR actually reports done.
     */
    fun addMaterialToSelectedUnit(bytes: ByteArray, filename: String, mimeType: String?) {
        val courseId = _state.value.selectedUnit?.id ?: return
        addMaterial(courseId, bytes, filename, mimeType)
    }

    fun addMaterial(courseId: String, bytes: ByteArray, filename: String, mimeType: String?) {
        if (_state.value.uploadingMaterial) return
        if (bytes.isEmpty() || bytes.size > 40 * 1024 * 1024) {
            _state.value = _state.value.copy(error = "Choose a non-empty file up to 40 MB.")
            return
        }
        _state.value = _state.value.copy(uploadingMaterial = true, error = null)
        viewModelScope.launch {
            try {
                val a = auth()
                val api = api()
                val filePart =
                    MultipartBody.Part.createFormData(
                        "file",
                        filename,
                        bytes.toRequestBody((mimeType ?: "application/octet-stream").toMediaTypeOrNull()),
                    )
                val courseBody = courseId.toRequestBody("text/plain".toMediaTypeOrNull())
                val ingest = api.ingestDocument(a, filePart, courseBody)
                var status = ingest.status
                var attempts = 0
                while (status != "done" && status != "error" && attempts++ < 40) {
                    delay(1000)
                    status = api.documentStatus(a, ingest.documentId).ocrStatus
                }
                val toast =
                    when (status) {
                        "done" -> "Added $filename to this unit"
                        "error" -> "Couldn't read $filename — try a clearer PDF or photo"
                        else -> "$filename is still processing; it'll appear here shortly"
                    }
                val units = api.units(a)
                _state.value =
                    _state.value.copy(
                        uploadingMaterial = false,
                        toast = toast,
                        unitDocuments = api.listDocuments(a, courseId),
                        units = units,
                        selectedUnit = units.firstOrNull { it.id == courseId }
                            ?: _state.value.selectedUnit,
                    )
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(uploadingMaterial = false, error = e.message ?: "Upload failed")
            }
        }
    }

    fun generatePractice(courseId: String) {
        if (_state.value.generating) return
        _state.value = _state.value.copy(generating = true, error = null, practicePaper = null)
        viewModelScope.launch {
            try {
                val paper = api().generatePractice(auth(), courseId, 5)
                _state.value = _state.value.copy(generating = false, practicePaper = paper)
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(generating = false, error = e.message ?: "Couldn't generate")
            }
        }
    }

    fun openDocument(doc: DocumentListItem) {
        _state.value =
            _state.value.copy(
                tab = StudyTab.QUESTIONS,
                loading = true,
                error = null,
                currentDocId = doc.id,
                docTitle = doc.filename,
                questions = emptyList(),
            )
        viewModelScope.launch {
            try {
                _state.value =
                    _state.value.copy(loading = false, questions = api().listQuestions(auth(), doc.id))
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun extractQuestions() {
        val docId = _state.value.currentDocId
        if (docId.isEmpty() || _state.value.extracting) return
        _state.value = _state.value.copy(extracting = true, error = null)
        viewModelScope.launch {
            try {
                val result = api().extractQuestions(auth(), docId)
                _state.value =
                    _state.value.copy(
                        extracting = false,
                        questions = result.questions,
                        toast = "Extracted ${result.extracted} questions",
                    )
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun correctQuestion(questionId: String, text: String, marks: Int?) {
        viewModelScope.launch {
            try {
                api().correctQuestion(auth(), questionId, QuestionCorrection(text = text, marks = marks))
                _state.value =
                    _state.value.copy(
                        questions = api().listQuestions(auth(), _state.value.currentDocId),
                        toast = "Saved",
                    )
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun attempt(questionId: String, isCorrect: Boolean) {
        viewModelScope.launch {
            try {
                api().recordAttempt(auth(), questionId, AttemptRequest(isCorrect = isCorrect))
                _state.value = _state.value.copy(toast = if (isCorrect) "Marked correct" else "Marked missed")
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun startReview() {
        _state.value = _state.value.copy(loading = true, error = null, tab = StudyTab.REVIEW)
        viewModelScope.launch {
            try {
                val due = api().dueReviews(auth())
                _state.value = _state.value.copy(loading = false, reviewQueue = due, reviewIndex = 0)
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun answerReview(isCorrect: Boolean) {
        val state = _state.value
        val current = state.reviewQueue.getOrNull(state.reviewIndex) ?: return
        _state.value = state.copy(reviewIndex = state.reviewIndex + 1)
        viewModelScope.launch {
            try {
                api().recordAttempt(auth(), current.questionId, AttemptRequest(isCorrect = isCorrect))
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun openPending() {
        _state.value = _state.value.copy(loading = true, error = null, tab = StudyTab.PENDING)
        viewModelScope.launch {
            try {
                _state.value = _state.value.copy(loading = false, pending = api().pendingActions(auth()))
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun approve(id: String) = resolvePending(id, approve = true)

    fun reject(id: String) = resolvePending(id, approve = false)

    private fun resolvePending(id: String, approve: Boolean) {
        viewModelScope.launch {
            try {
                if (approve) api().approveAction(auth(), id) else api().rejectAction(auth(), id)
                _state.value =
                    _state.value.copy(
                        pending = _state.value.pending.filterNot { it.id == id },
                        toast = if (approve) "Approved" else "Rejected",
                    )
            } catch (e: Exception) {
                fail(e)
            }
        }
    }
}
