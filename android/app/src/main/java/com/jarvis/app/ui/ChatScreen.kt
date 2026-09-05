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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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

private fun readUri(context: Context, uri: Uri): Triple<ByteArray, String, String?>? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri)
    var name = "upload"
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) {
            cursor.getString(index)?.let { name = it }
        }
    }
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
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

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                readUri(context, uri)?.let { vm.attachDocument(it.first, it.second, it.third) }
            }
        }
    val onAttach = { picker.launch("*/*") }

    val busy = state.sending || state.uploading
    val rowCount = state.messages.size + if (state.sending) 1 else 0
    LaunchedEffect(rowCount) {
        if (rowCount > 0) listState.animateScrollToItem(rowCount - 1)
    }

    Column(Modifier.fillMaxSize()) {
        if (state.messages.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = vm::newConversation) { Text("＋ New chat") }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.messages.isEmpty()) {
                item { EmptyState(onSuggestion = vm::sendPrompt, onAttach = { onAttach() }) }
            } else {
                items(state.messages) { message -> MessageBubble(message) }
            }
            if (state.sending) {
                item { ThinkingBubble() }
            }
        }
        state.error?.let { error ->
            Text(
                error,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onAttach() }, enabled = !busy) {
                Text("📎", fontSize = 20.sp)
            }
            OutlinedTextField(
                value = state.input,
                onValueChange = vm::onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message Jarvis…") },
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = vm::send, enabled = !busy) {
                Text(if (state.sending) "…" else "Send")
            }
        }
    }
}

@Composable
private fun EmptyState(onSuggestion: (String) -> Unit, onAttach: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Hi, I'm Jarvis 👋", style = MaterialTheme.typography.titleLarge)
        Text(
            "Tap something to get started, or type your own:",
            style = MaterialTheme.typography.bodyMedium,
        )
        SUGGESTIONS.forEach { suggestion ->
            SuggestionRow(suggestion.icon, suggestion.label) { onSuggestion(suggestion.prompt) }
        }
        SuggestionRow("📄", "Upload a past paper or notes", onAttach)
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
            Text(icon, fontSize = 20.sp)
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ThinkingBubble() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
        ) {
            Row(
                Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Jarvis is thinking…", style = MaterialTheme.typography.bodyMedium)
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
            Text(message.text, Modifier.padding(10.dp))
        }
    }
}
