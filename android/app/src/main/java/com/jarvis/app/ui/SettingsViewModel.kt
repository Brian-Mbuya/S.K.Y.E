package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SettingsUiState(
    val baseUrl: String = "",
    val token: String = "",
    val status: String = "",
    val checking: Boolean = false,
    val saved: Boolean = false,
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state

    init {
        viewModelScope.launch {
            _state.value =
                _state.value.copy(
                    baseUrl = container.settings.baseUrl.first(),
                    token = container.settings.token.first(),
                )
        }
    }

    fun onBaseUrlChange(value: String) {
        _state.value = _state.value.copy(baseUrl = value, saved = false)
    }

    fun onTokenChange(value: String) {
        _state.value = _state.value.copy(token = value, saved = false)
    }

    fun save() {
        viewModelScope.launch {
            container.settings.setBaseUrl(_state.value.baseUrl.trim())
            container.settings.setToken(_state.value.token.trim())
            _state.value = _state.value.copy(saved = true)
        }
    }

    fun checkConnection() {
        viewModelScope.launch {
            val url = _state.value.baseUrl.trim()
            container.settings.setBaseUrl(url)
            _state.value = _state.value.copy(checking = true, status = "Checking…")
            _state.value =
                try {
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
