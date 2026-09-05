package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.AnalyticsSummaryDto
import com.jarvis.app.data.remote.TodayOverviewDto
import com.jarvis.app.data.remote.UnitCardDto
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class TodayUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val overview: TodayOverviewDto? = null,
    val summary: AnalyticsSummaryDto? = null,
    val dueCount: Int = 0,
    val units: List<UnitCardDto> = emptyList(),
)

class TodayViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state

    fun load() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val auth = "Bearer ${container.settings.token.first()}"
                val api = container.api(container.settings.baseUrl.first())
                _state.value =
                    _state.value.copy(
                        loading = false,
                        overview = api.overview(auth),
                        summary = api.analyticsSummary(auth),
                        dueCount = api.dueReviews(auth).size,
                        units = api.units(auth),
                    )
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = e.message ?: "Failed to load")
            }
        }
    }

    /** The single most useful nudge, priority-ordered (grades > project > general). */
    fun suggestion(): String {
        val state = _state.value
        if (state.dueCount > 0) {
            return "You have ${state.dueCount} question${if (state.dueCount == 1) "" else "s"} ready to review."
        }
        val emptyUnits = state.units.count { it.materialsCount == 0 }
        if (emptyUnits > 0) {
            return "Upload course outlines and past papers for $emptyUnits of your units to unlock study plans and practice."
        }
        val project = state.units.firstOrNull { it.code.endsWith("482") }
        if (project != null && project.questionsCount == 0) {
            return "Add materials for ${project.code} (${project.title}) to start planning your project."
        }
        return "You're set up. Open a unit and create some practice questions."
    }
}
