package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.di.AppContainer
import com.jarvis.app.data.remote.DeckQuestionDto
import com.jarvis.app.data.remote.QuestionCorrection
import com.jarvis.app.ui.theme.JarvisColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The verification deck (ambient pivot, phase 4).
 *
 * One question per card. Swipe right — or tap Keep — and it is confirmed;
 * swipe left — or tap Fix — and the text is editable, saved with the
 * correction, and confirmed. Every card was read off the print of a past
 * paper at ingest, so nothing here waits on a model: the deck is a list the
 * Dell already has, and each swipe is a queued write that survives a dead
 * link. Twenty cards is a couple of minutes. Until these are done, nothing
 * downstream is allowed to count them — which is the whole point of doing it.
 */
data class VerifyUiState(
    val loading: Boolean = true,
    val cards: List<DeckQuestionDto> = emptyList(),
    val index: Int = 0,
    val kept: Int = 0,
    val fixed: Int = 0,
    val dropped: Int = 0,
    /** Unverified questions on the Dell before this session started; null until known. */
    val backlog: Int? = null,
    val editing: Boolean = false,
    val draftText: String = "",
    val draftMarks: String = "",
    val error: String? = null,
) {
    val current: DeckQuestionDto?
        get() = cards.getOrNull(index)

    val done: Int
        get() = kept + fixed + dropped
}

class VerifyViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(VerifyUiState())
    val state: StateFlow<VerifyUiState> = _state

    init {
        load()
    }

    private suspend fun auth(): String {
        val token = container.settings.token.first()
        check(token.isNotBlank()) { "Set your token in Settings first." }
        return "Bearer $token"
    }

    private suspend fun api() = container.api(container.settings.baseUrl.first())

    fun load() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val api = api()
                val auth = auth()
                // Anything swiped on a dead link goes first, so the deck the
                // Dell hands back does not contain cards already dealt with.
                runCatching { container.outbox.drain(api, auth) }
                val cards = api.unverifiedQuestions(auth, DECK_SIZE)
                val units = runCatching { api.units(auth) }.getOrNull()
                val backlog = units?.sumOf { it.questionsCount - it.verifiedQuestions }
                _state.value =
                    VerifyUiState(
                        loading = false,
                        cards = cards,
                        backlog = backlog ?: cards.size,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(loading = false, error = e.message ?: "Could not reach the Dell.")
            }
        }
    }

    /** Swipe right. Queued, then sent if the Dell is there. */
    fun keep() {
        val card = _state.value.current ?: return
        _state.value = _state.value.copy(kept = _state.value.kept + 1, editing = false)
        advance()
        viewModelScope.launch {
            container.outbox.queueVerify(card.id)
            runCatching { container.outbox.drain(api(), auth()) }
        }
    }

    /** Swipe left: open the text for correction. */
    fun startFix() {
        val card = _state.value.current ?: return
        _state.value =
            _state.value.copy(
                editing = true,
                draftText = card.text,
                draftMarks = card.marks?.toString().orEmpty(),
                error = null,
            )
    }

    fun updateDraft(text: String? = null, marks: String? = null) {
        _state.value =
            _state.value.copy(
                draftText = text ?: _state.value.draftText,
                draftMarks = marks ?: _state.value.draftMarks,
            )
    }

    fun cancelFix() {
        _state.value = _state.value.copy(editing = false)
    }

    /** A correction is a verification: the server flips the flag on PATCH. */
    fun saveFix() {
        val card = _state.value.current ?: return
        val text = _state.value.draftText.trim()
        if (text.isEmpty()) {
            _state.value = _state.value.copy(error = "A question needs some text.")
            return
        }
        val marks = _state.value.draftMarks.trim().toIntOrNull()
        viewModelScope.launch {
            try {
                api().correctQuestion(
                    auth(),
                    card.id,
                    QuestionCorrection(text = text, marks = marks),
                )
                _state.value = _state.value.copy(fixed = _state.value.fixed + 1, editing = false)
                advance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(error = e.message ?: "Could not save — is the Dell reachable?")
            }
        }
    }

    /** Not a question at all (a heading the reader took for one). Deleted on the Dell. */
    fun drop() {
        val card = _state.value.current ?: return
        viewModelScope.launch {
            try {
                api().deleteQuestion(auth(), card.id)
                _state.value = _state.value.copy(dropped = _state.value.dropped + 1, editing = false)
                advance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(error = e.message ?: "Could not delete — is the Dell reachable?")
            }
        }
    }

    private fun advance() {
        val next = _state.value.index + 1
        _state.value = _state.value.copy(index = next, error = null)
        // The deck is dealt sixty at a time; when it runs out and the Dell
        // still holds more, ask for the next hand.
        if (next >= _state.value.cards.size && (_state.value.backlog ?: 0) > _state.value.done) load()
    }

    fun dismissError() {
        _state.value = _state.value.copy(error = null)
    }

    private companion object {
        const val DECK_SIZE = 60
    }
}

@Composable
fun VerifyScreen(onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: VerifyViewModel =
        viewModel(factory = viewModelFactory { initializer { VerifyViewModel(app.container) } })
    val state by vm.state.collectAsState()
    val card = state.current

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
    ) {
        Spacer(Modifier.height(8.dp))
        Progress(state)
        Spacer(Modifier.height(14.dp))

        when {
            state.loading && state.cards.isEmpty() -> {
                Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = JarvisColors.Accent)
                }
            }
            card == null -> Finished(state, onDone = onDone, onRetry = vm::load)
            state.editing -> FixCard(card, state, vm)
            else -> {
                // Swipe right keeps, swipe left opens the fix. The box never
                // actually dismisses: confirmValueChange returns false so it
                // springs back while the view model advances to the next card.
                key(card.id) {
                    val swipe =
                        rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                when (value) {
                                    SwipeToDismissBoxValue.StartToEnd -> vm.keep()
                                    SwipeToDismissBoxValue.EndToStart -> vm.startFix()
                                    SwipeToDismissBoxValue.Settled -> Unit
                                }
                                false
                            },
                            positionalThreshold = { distance -> distance * 0.4f },
                        )
                    SwipeToDismissBox(
                        state = swipe,
                        backgroundContent = { SwipeHint(swipe.dismissDirection) },
                    ) {
                        QuestionCard(card)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = vm::startFix,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Fix", color = JarvisColors.TextMuted)
                    }
                    Button(
                        onClick = vm::keep,
                        modifier = Modifier.weight(1.6f),
                        shape = RoundedCornerShape(10.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = JarvisColors.Accent,
                                contentColor = JarvisColors.OnAccent,
                            ),
                    ) {
                        Text("Keep — it's right", fontWeight = FontWeight.Medium)
                    }
                }
                TextButton(onClick = vm::drop, modifier = Modifier.padding(top = 2.dp)) {
                    Text("Not a question — drop it", color = JarvisColors.TextFaint, fontSize = 12.sp)
                }
                Text(
                    "Swipe right to keep, left to fix. Twenty takes a couple of minutes.",
                    fontSize = 11.sp,
                    color = JarvisColors.TextFaint,
                )
            }
        }

        state.error?.let { message ->
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f), fontSize = 12.sp, color = JarvisColors.Danger)
                TextButton(onClick = vm::dismissError) { Text("OK", color = JarvisColors.TextMuted) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Progress(state: VerifyUiState) {
    val backlog = state.backlog
    val left = if (backlog == null) null else (backlog - state.done).coerceAtLeast(0)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                left == null -> "Verification"
                left == 0 -> "All verified"
                else -> "$left to go"
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = JarvisColors.Text,
        )
        Text(
            "${state.done} done",
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = JarvisColors.Accent,
        )
    }
    if (backlog != null && backlog > 0) {
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(JarvisColors.Surface3)
        ) {
            val fraction = (state.done.toFloat() / backlog).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(JarvisColors.Accent))
        }
    }
}

@Composable
private fun QuestionCard(card: DeckQuestionDto) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(16.dp))
            .padding(18.dp)
    ) {
        Text(
            listOfNotNull(card.courseCode, card.documentName, "Q${card.number}")
                .joinToString(" · ")
                .uppercase(),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.5.sp,
            color = JarvisColors.Accent,
        )
        Spacer(Modifier.height(12.dp))
        Text(card.text, fontSize = 16.sp, lineHeight = 23.sp, color = JarvisColors.Text)
        Spacer(Modifier.height(12.dp))
        Row {
            card.marks?.let {
                Text("$it marks", fontSize = 12.sp, color = JarvisColors.TextMuted)
                Spacer(Modifier.padding(horizontal = 6.dp))
            }
            card.pageNo?.let { Text("page $it", fontSize = 12.sp, color = JarvisColors.TextFaint) }
        }
    }
}

@Composable
private fun SwipeHint(direction: SwipeToDismissBoxValue) {
    val (label, colour, align) =
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> Triple("KEEP", JarvisColors.Ok, Alignment.CenterStart)
            SwipeToDismissBoxValue.EndToStart -> Triple("FIX", JarvisColors.Warn, Alignment.CenterEnd)
            SwipeToDismissBoxValue.Settled -> Triple("", JarvisColors.Background, Alignment.Center)
        }
    Box(
        Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(colour.copy(alpha = 0.12f)),
        contentAlignment = align,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 22.dp),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            color = colour,
        )
    }
}

@Composable
private fun FixCard(card: DeckQuestionDto, state: VerifyUiState, vm: VerifyViewModel) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Warn.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Text(
            listOfNotNull(card.courseCode, "Q${card.number}").joinToString(" · ").uppercase(),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.5.sp,
            color = JarvisColors.Warn,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = state.draftText,
            onValueChange = { vm.updateDraft(text = it) },
            label = { Text("Question") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.draftMarks,
            onValueChange = { vm.updateDraft(marks = it.filter { c -> c.isDigit() }.take(3)) },
            label = { Text("Marks") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = vm::cancelFix,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Back", color = JarvisColors.TextMuted)
            }
            Button(
                onClick = vm::saveFix,
                modifier = Modifier.weight(1.6f),
                shape = RoundedCornerShape(10.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = JarvisColors.Accent,
                        contentColor = JarvisColors.OnAccent,
                    ),
            ) {
                Text("Save & keep", fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun Finished(state: VerifyUiState, onDone: () -> Unit, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(16.dp))
            .padding(18.dp)
    ) {
        Text(
            if (state.done == 0 && state.error != null) "Couldn't load the deck"
            else if ((state.backlog ?: 0) <= state.done) "That's every question"
            else "Deck finished",
            style = MaterialTheme.typography.titleMedium,
            color = JarvisColors.Text,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                state.done == 0 && state.error != null -> "The Dell did not answer. Try again in a moment."
                state.done == 0 -> "Nothing is waiting. Every question the papers hold is confirmed."
                else ->
                    "${state.kept} kept, ${state.fixed} fixed, ${state.dropped} dropped. " +
                        "The planner and the analytics can use these now."
            },
            fontSize = 13.sp,
            color = JarvisColors.TextMuted,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.error != null) {
                OutlinedButton(onClick = onRetry, shape = RoundedCornerShape(10.dp)) { Text("Retry") }
            }
            Button(
                onClick = onDone,
                shape = RoundedCornerShape(10.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = JarvisColors.Accent,
                        contentColor = JarvisColors.OnAccent,
                    ),
            ) {
                Text("Done")
            }
        }
    }
}
