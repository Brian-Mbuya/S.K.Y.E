package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.ChatRequest
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class ChatMessage(val role: String, val text: String)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val sending: Boolean = false,
    val error: String? = null,
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var conversationId: String? = null

    fun onInputChange(value: String) {
        _state.value = _state.value.copy(input = value)
    }

    fun send() {
        val text = _state.value.input.trim()
        if (text.isEmpty() || _state.value.sending) return
        _state.value =
            _state.value.copy(
                messages = _state.value.messages + ChatMessage("user", text),
                input = "",
                sending = true,
                error = null,
            )
        viewModelScope.launch {
            val token = container.settings.token.first()
            if (token.isBlank()) {
                _state.value =
                    _state.value.copy(sending = false, error = "Set your token in Settings first.")
                return@launch
            }
            _state.value =
                try {
                    val baseUrl = container.settings.baseUrl.first()
                    val response =
                        container
                            .api(baseUrl)
                            .chat(
                                "Bearer $token",
                                ChatRequest(message = text, conversationId = conversationId),
                            )
                    conversationId = response.conversationId
                    _state.value.copy(
                        messages = _state.value.messages + ChatMessage("assistant", response.reply),
                        sending = false,
                    )
                } catch (e: Exception) {
                    _state.value.copy(sending = false, error = e.message ?: "Request failed")
                }
        }
    }
}
