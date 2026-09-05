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
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
)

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

    fun back() {
        _state.value = _state.value.copy(tab = StudyTab.HUB, error = null)
        loadHub()
    }

    fun loadHub() {
        _state.value = _state.value.copy(loading = true, error = null, tab = StudyTab.HUB)
        viewModelScope.launch {
            try {
                val a = auth()
                val api = api()
                _state.value =
                    _state.value.copy(
                        loading = false,
                        summary = api.analyticsSummary(a),
                        ratings = api.topicRatings(a),
                        dueCount = api.dueReviews(a).size,
                        pendingCount = api.pendingActions(a).size,
                        units = api.units(a),
                        documents = api.listDocuments(a),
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
                error = null,
            )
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
