package com.jarvis.app.ui

import android.net.Uri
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.ui.jarvis.JarvisContext
import com.jarvis.app.ui.jarvis.JarvisOverlayViewModel
import com.jarvis.app.ui.jarvis.PublishJarvisContext
import com.jarvis.app.data.remote.DocumentListItem
import com.jarvis.app.data.remote.QuestionDto
import com.jarvis.app.data.remote.UnitCardDto
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StudyScreen(overlay: JarvisOverlayViewModel) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: StudyViewModel =
        viewModel(factory = viewModelFactory { initializer { StudyViewModel(app.container) } })
    val state by vm.state.collectAsState()

    // Where the user is inside Study, so the orb asks about the unit or question
    // on screen rather than about "Study" in the abstract.
    PublishJarvisContext(
        overlay,
        when (state.tab) {
            StudyTab.UNIT ->
                JarvisContext(
                    screen = "unit_detail",
                    unitId = state.selectedUnit?.id,
                    unitCode = state.selectedUnit?.code,
                )
            StudyTab.QUESTIONS ->
                JarvisContext(
                    screen = "question",
                    unitId = state.selectedUnit?.id,
                    unitCode = state.selectedUnit?.code,
                    documentId = state.currentDocId.ifBlank { null },
                )
            else -> JarvisContext(screen = "study")
        },
    )

    LaunchedEffect(Unit) { vm.loadHub() }
    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(2000)
            vm.clearToast()
        }
    }

    Column(Modifier.fillMaxSize()) {
        state.toast?.let { Banner(it) }
        state.error?.let { Banner("⚠️ $it") }
        if (state.loading) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        when (state.tab) {
            StudyTab.HUB -> HubView(state, vm)
            StudyTab.UNIT -> UnitView(state, vm)
            StudyTab.QUESTIONS -> QuestionsView(state, vm)
            StudyTab.REVIEW -> ReviewView(state, vm)
            StudyTab.PENDING -> PendingView(state, vm)
        }
    }
}

@Composable
private fun Banner(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun HubView(state: StudyUiState, vm: StudyViewModel) {
    LazyColumn(
        Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Your progress", style = MaterialTheme.typography.titleMedium)
                    val s = state.summary
                    if (s == null) {
                        Text("No attempts yet.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text("Accuracy: ${(s.accuracy * 100).toInt()}%  ·  ${s.correct}/${s.totalAttempts} correct")
                        Text(
                            "${s.verifiedQuestions} verified questions · ${s.attemptedQuestions} attempted",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val r = state.ratings
                    if (r != null) {
                        if (r.locked) {
                            Text(
                                "Topic ratings unlock at ${r.needed} attempts (${r.verifiedAttempts}/${r.needed}).",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            r.ratings.take(3).forEach {
                                Text("${it.topicName}: ${it.rating.toInt()}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::startReview, modifier = Modifier.weight(1f)) {
                    Text("Review (${state.dueCount})")
                }
                OutlinedButton(onClick = vm::openPending, modifier = Modifier.weight(1f)) {
                    Text("To approve (${state.pendingCount})")
                }
            }
        }
        item {
            Text(
                "Your units · ${state.units.size} units",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        items(state.units) { unit -> UnitCardRow(unit) { vm.openUnit(unit) } }
        item { Text("Documents", style = MaterialTheme.typography.titleMedium) }
        if (state.documents.isEmpty()) {
            item {
                Text(
                    "No documents yet. Upload a past paper from the Chat tab (📎), then open it here.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            items(state.documents) { doc ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().clickable { vm.openDocument(doc) },
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(doc.filename, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${docTypeLabel(doc.docType)} · ${doc.pageCount} pages · " +
                                ocrStatusLabel(doc.ocrStatus),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionsView(state: StudyUiState, vm: StudyViewModel) {
    var editing by remember { mutableStateOf<QuestionDto?>(null) }

    Column(Modifier.fillMaxSize()) {
        TopBar(state.docTitle, vm::back)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Button(onClick = vm::extractQuestions, enabled = !state.extracting) {
                Text(if (state.extracting) "Extracting…" else "Extract questions")
            }
        }
        if (state.questions.isEmpty() && !state.loading) {
            Text(
                "No questions yet — tap Extract questions.",
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.questions) { q ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            (if (q.number.isNotBlank()) "${q.number}. " else "") + q.text,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            (q.marks?.let { "$it marks · " } ?: "") +
                                if (q.verifiedByUser) "verified" else "unverified",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editing = q }) { Text("Correct") }
                            TextButton(onClick = { vm.attempt(q.id, true) }) { Text("Got it") }
                            TextButton(onClick = { vm.attempt(q.id, false) }) { Text("Missed") }
                        }
                    }
                }
            }
        }
    }

    editing?.let { q ->
        CorrectionDialog(
            question = q,
            onDismiss = { editing = null },
            onSave = { text, marks ->
                vm.correctQuestion(q.id, text, marks)
                editing = null
            },
        )
    }
}

@Composable
private fun CorrectionDialog(
    question: QuestionDto,
    onDismiss: () -> Unit,
    onSave: (String, Int?) -> Unit,
) {
    var text by remember { mutableStateOf(question.text) }
    var marks by remember { mutableStateOf(question.marks?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Correct question") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Question text") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = marks,
                    onValueChange = { marks = it.filter(Char::isDigit) },
                    label = { Text("Marks (optional)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(text.trim(), marks.toIntOrNull()) }) { Text("Save & verify") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ReviewView(state: StudyUiState, vm: StudyViewModel) {
    Column(Modifier.fillMaxSize()) {
        TopBar("Review", vm::back)
        val current = state.reviewQueue.getOrNull(state.reviewIndex)
        if (current == null) {
            Text(
                if (state.reviewQueue.isEmpty()) "Nothing is due right now. 🎉" else "Review complete. 🎉",
                Modifier.padding(24.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        } else {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    "Card ${state.reviewIndex + 1} of ${state.reviewQueue.size}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Card(Modifier.fillMaxWidth()) {
                    Text(current.text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.answerReview(false) }, modifier = Modifier.weight(1f)) {
                        Text("Missed")
                    }
                    Button(onClick = { vm.answerReview(true) }, modifier = Modifier.weight(1f)) {
                        Text("Got it")
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingView(state: StudyUiState, vm: StudyViewModel) {
    Column(Modifier.fillMaxSize()) {
        TopBar("Approvals", vm::back)
        if (state.pending.isEmpty() && !state.loading) {
            Text("Nothing awaiting approval.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.pending) { action ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(action.summary, style = MaterialTheme.typography.bodyLarge)
                        Text(action.tool, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.approve(action.id) }) { Text("Approve") }
                            OutlinedButton(onClick = { vm.reject(action.id) }) { Text("Reject") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitCardRow(unit: UnitCardDto, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable { onClick() }) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                unit.code,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.tertiary,
            )
            Text(unit.title, style = MaterialTheme.typography.bodyMedium)
            if (unit.materialsCount == 0) {
                Text(
                    "No materials yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "${unit.materialsCount} materials · ${unit.questionsCount} questions" +
                        (unit.accuracy?.let { " · ${(it * 100).toInt()}% accuracy" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun docTypeLabel(docType: String): String =
    when (docType) {
        "course_outline" -> "Course outline"
        "lecture_notes" -> "Lecture notes"
        "past_paper" -> "Past paper"
        "cat" -> "CAT"
        "assignment" -> "Assignment"
        "timetable" -> "Timetable"
        else -> "Material"
    }

private fun ocrStatusLabel(status: String): String =
    when (status) {
        "done" -> "ready"
        "pending" -> "processing…"
        "error" -> "couldn't read"
        else -> status
    }

@Composable
private fun MaterialRow(doc: DocumentListItem, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(doc.filename, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
            Text(
                "${docTypeLabel(doc.docType)} · ${doc.pageCount} pages · ${ocrStatusLabel(doc.ocrStatus)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UnitView(state: StudyUiState, vm: StudyViewModel) {
    val unit = state.selectedUnit
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var readingFile by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                readingFile = true
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) { readUri(context, uri) }
                        if (file == null) vm.reportError("Could not open this file. Please choose it again.")
                        else vm.addMaterialToSelectedUnit(file.first, file.second, file.third)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        vm.reportError(e.message ?: "Could not read this file.")
                    } finally {
                        readingFile = false
                    }
                }
            }
        }
    val uploading = state.uploadingMaterial || readingFile

    Column(Modifier.fillMaxSize()) {
        TopBar(unit?.code ?: "Unit", vm::back)
        if (unit == null) {
            Text("No unit selected.", Modifier.padding(16.dp))
            return
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Text(unit.title, style = MaterialTheme.typography.titleLarge) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Overview", style = MaterialTheme.typography.titleMedium)
                        val nc = unit.nextClass
                        Text(
                            if (nc == null) "Next class: not in your timetable"
                            else "Next class: ${nc.startsAt.take(16).replace('T', ' ')}" +
                                if (nc.venue.isNotBlank()) " · ${nc.venue}" else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "${unit.materialsCount} materials · ${unit.questionsCount} practice questions",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Performance", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (unit.attempts < 5) "Not enough attempts yet — practice more to see your mastery."
                            else "Accuracy ${((unit.accuracy ?: 0.0) * 100).toInt()}% over ${unit.attempts} attempts",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Materials", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { picker.launch("*/*") }, enabled = !uploading) {
                        Text(if (uploading) "Adding…" else "＋ Add material")
                    }
                }
            }
            if (uploading) {
                item {
                    Text(
                        if (readingFile) "Opening file…" else "Uploading and reading…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.unitDocuments.isEmpty()) {
                item {
                    Text(
                        "No materials yet. Tap ＋ Add material to bring in this unit's notes, past " +
                            "papers, CATs, or the course outline — Jarvis reads and sorts them for you.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.unitDocuments) { doc -> MaterialRow(doc) { vm.openDocument(doc) } }
            }
            item {
                Button(
                    onClick = { vm.generatePractice(unit.id) },
                    enabled = !state.generating,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (state.generating) "Generating…" else "Create a practice paper")
                }
            }
            item {
                OutlinedButton(onClick = vm::startReview, modifier = Modifier.fillMaxWidth()) {
                    Text("Practice due questions")
                }
            }
            state.practicePaper?.let { paper ->
                item {
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        ),
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("✦ Practice paper (AI generated)", style = MaterialTheme.typography.titleMedium)
                            Text("${paper.generated} questions · ${paper.totalMarks} marks")
                            Text(paper.note, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(paper.questions) { q ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                (if (q.number.isNotBlank()) "${q.number}. " else "") + q.text,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                (q.marks?.let { "$it marks" } ?: "") +
                                    (q.difficulty?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) { Text("← Back") }
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}
