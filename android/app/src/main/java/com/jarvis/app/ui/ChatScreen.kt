package com.jarvis.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Suggestion(val icon: String, val label: String, val prompt: String)

private val SUGGESTIONS =
    listOf(
        Suggestion("📅", "What's my next class?", "What's my next class?"),
        Suggestion("⏰", "Set a reminder", "Remind me to submit the lab at 5pm today"),
        Suggestion(
            "🎓",
            "Grade check",
            "What do I need on the final to hit 70 in CS101?",
        ),
        Suggestion("🗒️", "Remember something", "Remember my admission number is "),
        Suggestion("✅", "Add a task", "Add finish the lab report to my to-do list"),
    )

internal fun readUri(context: Context, uri: Uri): Triple<ByteArray, String, String?>? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri)
    var name = "upload"
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) {
            cursor.getString(index)?.let { name = it }
        }
    }
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var count = stream.read(buffer)
        while (count != -1) {
            require(output.size() + count <= 40 * 1024 * 1024) { "Choose a file up to 40 MB." }
            output.write(buffer, 0, count)
            count = stream.read(buffer)
        }
        output.toByteArray()
    } ?: return null
    return Triple(bytes, name, mime)
}

@Composable
fun ChatScreen() {
    val app = LocalContext.current.applicationContext as JarvisApp
    val context = LocalContext.current
    val vm: ChatViewModel =
        viewModel(factory = viewModelFactory { initializer { ChatViewModel(app.container) } })
    val state by vm.state.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var readingFile by remember { mutableStateOf(false) }
    var clockLabel by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            clockLabel = ZonedDateTime.now(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm zzz"))
            delay(1000)
        }
    }
    var showHistory by remember { mutableStateOf(false) }
    // Reopen whatever they were last in, then — only if that left the screen
    // empty — greet them. Somebody halfway through setting up their semester
    // should not be greeted as though they had just arrived.
    LaunchedEffect(Unit) { vm.restoreLastConversation { vm.startOnboardingIfNeeded() } }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                readingFile = true
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) { readUri(context, uri) }
                        if (file == null) vm.reportError("Could not open this file. Please choose it again.")
                        else vm.attachDocument(file.first, file.second, file.third)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) { vm.reportError(e.message ?: "Could not read this file.")
                    } finally { readingFile = false }
                }
            }
        }
    val onAttach = { picker.launch("*/*") }

    val busy = state.sending || state.uploading || readingFile
    val rowCount = state.messages.size + if (state.sending) 1 else 0
    LaunchedEffect(rowCount) {
        if (rowCount > 0) listState.animateScrollToItem(rowCount - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Text(clockLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (state.onboarding) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            ) {
                Text(
                    "Setting up your semester. You can also edit anything by hand in Setup.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        // "Done — COSC 473 removed. [Undo]" rather than having asked first.
        state.undoSummary?.let { summary ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = vm::undoLastChange, enabled = !state.undoing) {
                        Text(if (state.undoing) "Undoing…" else "Undo")
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = { showHistory = true; vm.loadHistory() },
                enabled = !busy,
            ) { Text("Chats") }
            if (state.messages.isNotEmpty()) {
                TextButton(onClick = vm::newConversation, enabled = !busy) { Text("＋ New chat") }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.messages.isEmpty()) {
                item { EmptyState(onSuggestion = { if (!busy) vm.sendPrompt(it) }, onAttach = { if (!busy) onAttach() }) }
            } else {
                items(state.messages) { message -> MessageBubble(message) }
            }
            if (state.sending) {
                item { ThinkingBubble(state.progress) }
            } else if (state.watchingJob != null) {
                // The turn is over; the work is not. The acknowledgement is
                // already above this, so what is owed here is the wait.
                item {
                    ThinkingBubble(
                        state.progress.ifEmpty {
                            listOf(
                                if (state.jobState == "QUEUED") "Queued — waiting for a worker"
                                else "Working on it in the background"
                            )
                        }
                    )
                }
            }
        }
        if (state.uploading || readingFile) Text(if (readingFile) "Opening file…" else "Uploading and reading attachment…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
        state.attachments.forEach { attachment ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(attachment.filename, modifier = Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { vm.removeAttachment(attachment.id) }, enabled = !busy) { Text("Remove") }
            }
        }
        state.error?.let { error ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                // Only offered when the server actually kept the message, so
                // Retry means "send that one again", not "type it again".
                if (state.retryText != null) {
                    TextButton(onClick = vm::retry, enabled = !busy) { Text("Retry") }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { onAttach() }, enabled = !busy) {
                Text("Attach")
            }
            OutlinedTextField(
                value = state.input,
                onValueChange = vm::onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message Jarvis…") },
                label = { Text("Message") },
                enabled = !busy,
                maxLines = 5,
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { vm.send() }, enabled = !busy && (state.input.isNotBlank() || state.attachments.isNotEmpty())) {
                Text(if (state.sending) "…" else "Send")
            }
        }
    }

    if (showHistory) {
        ConversationHistorySheet(
            entries = state.history,
            loading = state.loadingHistory,
            onOpen = { id -> showHistory = false; vm.reopen(id) },
            onDismiss = { showHistory = false },
        )
    }
}

/**
 * Past conversations.
 *
 * A chat with unfinished work is marked, because the reason to come back to one
 * is usually that it was left in the middle of something.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationHistorySheet(
    entries: List<ConversationEntry>,
    loading: Boolean,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Your chats", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            when {
                loading && entries.isEmpty() -> Text("Loading…", style = MaterialTheme.typography.bodySmall)
                entries.isEmpty() -> Text(
                    "No earlier chats yet.",
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(entries) { entry ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().clickable { onOpen(entry.id) },
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(entry.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    buildString {
                                        append("${entry.messageCount} messages")
                                        if (entry.hasActiveTask) append(" · unfinished")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun EmptyState(onSuggestion: (String) -> Unit, onAttach: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("How can I help?", style = MaterialTheme.typography.titleLarge)
        Text(
            "Ask a question, share a document, or start with a draft below.",
            style = MaterialTheme.typography.bodyMedium,
        )
        SUGGESTIONS.forEach { suggestion ->
            SuggestionRow(suggestion.icon, suggestion.label) { onSuggestion(suggestion.prompt) }
        }
        SuggestionRow("", "Upload a past paper, notes, or a screenshot", onAttach)
    }
}

@Composable
private fun SuggestionRow(icon: String, label: String, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * The wait, shown honestly.
 *
 * "Jarvis is thinking…" said the same thing about a one-row lookup and about a
 * turn running six tools across four model rounds, which left the user unable
 * to tell working from hung. The lines here are the stages the server reports
 * as it enters them: the current one in full, the ones already done above it,
 * faded. Nothing is predicted — an empty list stays honest and says only that
 * the turn has started.
 */
@Composable
private fun ThinkingBubble(steps: List<String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Only the last few: a long turn should not push the
                // conversation off the screen with its own bookkeeping.
                steps.dropLast(1).takeLast(3).forEach { done ->
                    Text(
                        done,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        steps.lastOrNull() ?: "Working on it…",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    if (message.role == "system") {
        Text(
            message.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        return
    }
    val isUser = message.role == "user"
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color =
                if (isUser) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            SelectionContainer { Text(if (isUser) androidx.compose.ui.text.AnnotatedString(message.text) else formatMessage(message.text), Modifier.widthIn(max = 320.dp).padding(14.dp), style = MaterialTheme.typography.bodyLarge) }
        }
    }
}
