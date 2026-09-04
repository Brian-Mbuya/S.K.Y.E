package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class HomeState(
    val status: String = "",
    val checking: Boolean = false,
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state

    fun checkConnection() {
        viewModelScope.launch {
            _state.value = _state.value.copy(checking = true, status = "Checking…")
            _state.value =
                try {
                    val url = container.settings.baseUrl.first()
                    val health = container.api(url).health()
                    _state.value.copy(
                        checking = false,
                        status = "OK — ${health.status}, v${health.version}",
                    )
                } catch (e: Exception) {
                    _state.value.copy(checking = false, status = "Failed: ${e.message}")
                }
        }
    }
}
