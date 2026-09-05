package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.TaskCreate
import com.jarvis.app.data.remote.TaskDto
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class TasksUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val tasks: List<TaskDto> = emptyList(),
)

class TasksViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TasksUiState())
    val state: StateFlow<TasksUiState> = _state

    private suspend fun auth() = "Bearer ${container.settings.token.first()}"

    private suspend fun api() = container.api(container.settings.baseUrl.first())

    fun load() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                _state.value = _state.value.copy(loading = false, tasks = api().listTasks(auth()))
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = e.message ?: "Failed to load")
            }
        }
    }

    fun add(title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                val created = api().createTask(auth(), TaskCreate(title = trimmed))
                _state.value = _state.value.copy(tasks = listOf(created) + _state.value.tasks)
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "Couldn't add task")
            }
        }
    }

    fun complete(id: String) {
        viewModelScope.launch {
            try {
                api().completeTask(auth(), id)
                _state.value = _state.value.copy(tasks = _state.value.tasks.filterNot { it.id == id })
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "Couldn't complete task")
            }
        }
    }
}
