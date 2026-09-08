package com.jarvis.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.PageDto

/**
 * Uploaded material, and the queue of pages Jarvis was unsure about.
 *
 * The list is not the point — the correction path is. A pipeline that produces
 * text with no way to fix it is a machine for studying the wrong formula.
 */
@Composable
fun LibraryScreen() {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: LibraryViewModel =
        viewModel(factory = viewModelFactory { initializer { LibraryViewModel(app.container) } })
    val state by vm.state.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Library", style = MaterialTheme.typography.titleMedium)
                val needing = state.documents.count { it.ocrStatus == "error" }
                Text(
                    if (needing > 0) "$needing upload(s) could not be read"
                    else "${state.documents.size} document(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.loading || state.busy) CircularProgressIndicator(Modifier.width(20.dp))
            else TextButton(onClick = vm::refresh) { Text("Refresh") }
        }

        state.error?.let {
            Banner(it, MaterialTheme.colorScheme.errorContainer, vm::dismissMessages)
        }
        state.notice?.let {
            Banner(it, MaterialTheme.colorScheme.secondaryContainer, vm::dismissMessages)
        }

        if (state.openDocumentId == null) {
            DocumentList(state, vm)
        } else {
            PageReview(state, vm)
        }
    }
}

@Composable
private fun Banner(
    message: String,
    colour: androidx.compose.ui.graphics.Color,
    onDismiss: () -> Unit,
) {
    Surface(color = colour, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun DocumentList(state: LibraryUiState, vm: LibraryViewModel) {
    if (state.documents.isEmpty() && !state.loading) {
        Text(
            "No material yet. Upload notes or a past paper from a unit, or attach one in chat.",
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.documents) { document ->
            Card(Modifier.fillMaxWidth().clickable { vm.open(document.id) }) {
                Column(Modifier.padding(12.dp)) {
                    Text(document.filename, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        buildString {
                            append(document.docType.replace('_', ' '))
                            append(" · ")
                            append(
                                when (document.ocrStatus) {
                                    "done" -> "${document.pageCount} page(s) read"
                                    "pending" -> "Waiting to be read"
                                    "processing" -> "Reading…"
                                    "error" -> "Could not be read"
                                    else -> document.ocrStatus
                                }
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PageReview(state: LibraryUiState, vm: LibraryViewModel) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = vm::close) { Text("‹ Back") }
                Text(
                    state.openDocument?.filename ?: "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = { state.openDocumentId?.let(vm::delete) }) { Text("Delete") }
            }
            state.job?.let { job ->
                Text(
                    "Ingestion: ${job.status} at ${job.stage}" +
                        (if (job.pagesTotal > 0) " (${job.pagesDone}/${job.pagesTotal} pages)" else "") +
                        (job.error?.let { " — $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.padding(vertical = 4.dp)) {
                FilterChip(
                    selected = state.reviewOnly,
                    onClick = vm::toggleReviewOnly,
                    label = { Text("Needs review only") },
                )
            }
        }

        if (state.pages.isEmpty()) {
            item {
                Text(
                    if (state.reviewOnly) "Nothing on this document needs review."
                    else "No pages were read from this document.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        items(state.pages) { page -> PageCard(page, vm) }
    }
}

@Composable
private fun PageCard(page: PageDto, vm: LibraryViewModel) {
    var editing by remember(page.id) { mutableStateOf(false) }
    var draft by remember(page.id) { mutableStateOf(page.text) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Page ${page.pageNo}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    buildString {
                        append(
                            when (page.ocrEngine) {
                                "native" -> "text layer"
                                "tesseract" -> "scanned"
                                "gemini" -> "read by AI"
                                "human" -> "corrected by you"
                                "skipped" -> "not read"
                                "error" -> "failed"
                                else -> page.ocrEngine
                            }
                        )
                        page.ocrConfidence?.let {
                            if (page.ocrEngine != "native" && page.ocrEngine != "human") {
                                append(" · ${(it * 100).toInt()}%")
                            }
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (page.needsReview) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (page.needsReview) {
                Text(
                    "Jarvis was unsure about this page — check it against the original.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (editing) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Page text") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            vm.correct(page.pageNo, draft)
                            editing = false
                        }
                    ) {
                        Text("Save")
                    }
                    TextButton(
                        onClick = {
                            draft = page.text
                            editing = false
                        }
                    ) {
                        Text("Cancel")
                    }
                }
            } else {
                Text(
                    page.text.ifBlank { "(nothing was read from this page)" },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 12,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = true }) { Text("Correct") }
                    if (page.corrected) {
                        Text(
                            "corrected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 14.dp),
                        )
                    }
                }
            }
        }
    }
}
