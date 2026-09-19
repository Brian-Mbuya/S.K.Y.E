package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ConnectionDiagnosis
import com.jarvis.app.data.remote.ConnectionReport
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SettingsUiState(
    val baseUrl: String = "",
    val token: String = "",
    val report: ConnectionReport? = null,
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
            val url = ConnectionDiagnosis.normalise(_state.value.baseUrl)
            container.settings.setBaseUrl(url)
            container.settings.setToken(_state.value.token.trim())
            _state.value = _state.value.copy(baseUrl = url, saved = true)
        }
    }

    /**
     * Reach the server, then prove the token. The old check only asked
     * /healthz, which is public — so "OK" was reported for a phone whose token
     * the server would refuse on its very next request.
     */
    fun checkConnection() {
        viewModelScope.launch {
            val url = ConnectionDiagnosis.normalise(_state.value.baseUrl)
            container.settings.setBaseUrl(url)
            _state.value = _state.value.copy(baseUrl = url, checking = true, report = null)
            val token = _state.value.token.trim()
            _state.value =
                try {
                    val api = container.api(url)
                    val health = api.health()
                    val tokenAccepted =
                        if (token.isBlank()) {
                            null
                        } else {
                            try {
                                api.selfState("Bearer $token")
                                true
                            } catch (e: retrofit2.HttpException) {
                                if (e.code() == 401 || e.code() == 403) false else null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                    _state.value.copy(
                        checking = false,
                        report = ConnectionDiagnosis.success(health.version, tokenAccepted),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.value.copy(
                        checking = false,
                        report = ConnectionDiagnosis.failure(url, e),
                    )
                }
        }
    }
}
