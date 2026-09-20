package com.jarvis.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.border
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import com.jarvis.app.ui.theme.JarvisColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.CourseDto
import com.jarvis.app.data.remote.TimetableSlotDto

private val DAY_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val ASSESSMENT_KINDS = listOf("cat", "assignment", "exam", "project")

/**
 * Manual semester entry. Optimised for typing one real semester once: nothing
 * here is polished, and everything here remembers the last thing you typed.
 */
/**
 * @param onOpenVerify the verification deck — one question per card, swipe
 *   right to keep, left to fix (ambient pivot, phase 4). Study and Library
 *   are no longer reachable from here: the pivot removed them from the UI.
 */
@Composable
fun SetupScreen(onOpenVerify: () -> Unit = {}) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: SetupViewModel =
        viewModel(factory = viewModelFactory { initializer { SetupViewModel(app.container) } })
    val state by vm.state.collectAsState()

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Verification debt first: until questions are checked, nothing below
        // can say which topics are weak. Everything the planner and the
        // analytics do runs on verified rows only.
        item {
            VerificationCard(
                known = state.questionsKnown,
                unverified = state.unverifiedQuestions,
                verified = state.verifiedQuestions,
                onOpenVerify = onOpenVerify,
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Semester setup", style = MaterialTheme.typography.titleMedium)
                    val step = state.nextStep
                    Text(
                        if (step == null) "Ready — everything the reminders need is here."
                        else "Next: $step",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.loading || state.saving) CircularProgressIndicator(Modifier.width(20.dp))
                else TextButton(onClick = vm::refresh) { Text("Refresh") }
            }
        }

        state.error?.let { message ->
            item { Banner(message, MaterialTheme.colorScheme.errorContainer, vm::dismissMessages) }
        }
        state.notice?.let { message ->
            item {
                Banner(message, MaterialTheme.colorScheme.secondaryContainer, vm::dismissMessages)
            }
        }

        item { ProfileSection(state, vm) }
        item { SemesterSection(state, vm) }
        item { UnitsSection(state, vm) }
        item { TimetableSection(state, vm) }
        item { AssessmentSection(state, vm) }
        item { Text("", Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun Banner(message: String, colour: androidx.compose.ui.graphics.Color, onDismiss: () -> Unit) {
    Surface(color = colour, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun Section(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

// --- profile ---------------------------------------------------------------

@Composable
private fun ProfileSection(state: SetupUiState, vm: SetupViewModel) {
    var zone by remember(state.profile?.tz) {
        mutableStateOf(state.profile?.tz ?: state.detectedZone)
    }
    var name by remember(state.profile?.displayName) {
        mutableStateOf(state.profile?.displayName.orEmpty())
    }

    Section(
        "1 · You",
        if (state.profile?.exists == true) "Saved. Reminders are scheduled in this zone."
        else "This phone reports ${state.detectedZone}. Confirm it — every reminder " +
            "instant is built from it, so a wrong zone fires everything at the wrong time.",
    ) {
        OutlinedTextField(
            value = zone,
            onValueChange = { zone = it },
            label = { Text("Timezone (IANA)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Name (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.confirmTimezone(zone.trim(), name) }, enabled = !state.saving) {
                Text(if (state.profile?.exists == true) "Save" else "Confirm ${zone.trim()}")
            }
            if (zone.trim() != state.detectedZone) {
                OutlinedButton(onClick = { zone = state.detectedZone }) {
                    Text("Use ${state.detectedZone}")
                }
            }
        }
    }
}

// --- semester --------------------------------------------------------------

@Composable
private fun SemesterSection(state: SetupUiState, vm: SetupViewModel) {
    val current = state.currentSemester
    var label by remember(current?.label) { mutableStateOf(current?.label.orEmpty()) }
    var start by remember(current?.startsOn) { mutableStateOf(current?.startsOn.orEmpty()) }
    var end by remember(current?.endsOn) { mutableStateOf(current?.endsOn.orEmpty()) }

    Section(
        "2 · Current semester",
        current?.let { "Current: ${it.label}" } ?: "Units belong to a semester, so this comes first.",
    ) {
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text("Label, e.g. 2026 Sem 1") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = start,
                onValueChange = { start = it },
                label = { Text("Starts (YYYY-MM-DD)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = end,
                onValueChange = { end = it },
                label = { Text("Ends") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Button(
            onClick = { vm.saveSemester(label, start, end) },
            enabled = !state.saving && label.isNotBlank(),
        ) {
            Text("Save semester")
        }
    }
}

// --- units -----------------------------------------------------------------

@Composable
private fun UnitsSection(state: SetupUiState, vm: SetupViewModel) {
    var code by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var lecturer by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<CourseDto?>(null) }

    Section("3 · Units (${state.courses.size})", "Code and title. Everything else is optional.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Code") },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.weight(0.8f),
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title") },
                singleLine = true,
                modifier = Modifier.weight(1.2f),
            )
        }
        OutlinedTextField(
            value = lecturer,
            onValueChange = { lecturer = it },
            label = { Text("Lecturer (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                vm.addCourse(code, title, lecturer)
                code = ""
                title = ""
                lecturer = ""
            },
            enabled = !state.saving && code.isNotBlank() && state.currentSemester != null,
        ) {
            Text("Add unit")
        }

        state.courses.forEach { course ->
            if (editing?.id == course.id) {
                EditUnitRow(
                    course = course,
                    onCancel = { editing = null },
                    onSave = { newCode, newTitle ->
                        vm.renameCourse(course.id, newCode, newTitle)
                        editing = null
                    },
                )
            } else {
                Row(
                    Modifier.fillMaxWidth().clickable { editing = course },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(course.code, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            course.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { vm.deleteCourse(course.id) }) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun EditUnitRow(course: CourseDto, onCancel: () -> Unit, onSave: (String, String) -> Unit) {
    var code by remember { mutableStateOf(course.code) }
    var title by remember { mutableStateOf(course.title) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Code") },
                singleLine = true,
                modifier = Modifier.weight(0.8f),
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title") },
                singleLine = true,
                modifier = Modifier.weight(1.2f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSave(code, title) }) { Text("Save") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

// --- timetable -------------------------------------------------------------

@Composable
private fun TimetableSection(state: SetupUiState, vm: SetupViewModel) {
    val draft = state.slotDraft
    var editing by remember { mutableStateOf<TimetableSlotDto?>(null) }

    val context = LocalContext.current
    val pickPdf =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val read = runCatching { readUri(context, uri) }.getOrNull()
            if (read == null) vm.reportError("Could not read that file.")
            else vm.importTimetable(read.first, read.second)
        }

    Section(
        "4 · Timetable (${state.slots.size})",
        "Import the university's timetable PDF, or pick the days by hand.",
    ) {
        // The PDF is read on the Dell by geometry — no model, no typing.
        // Units it names that are not here yet are created in the semester.
        Button(
            onClick = { pickPdf.launch(arrayOf("application/pdf")) },
            enabled = !state.saving,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Import timetable PDF")
        }
        Text(
            "The \"Scheduled Timetable Report\" from the portal. Importing a newer version " +
                "adds only what changed; nothing already here is touched.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        UnitPicker(
            courses = state.courses,
            selectedId = draft.courseId,
            onSelect = { id -> vm.updateSlotDraft { it.copy(courseId = id) } },
        )

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DAY_LABELS.forEachIndexed { index, label ->
                FilterChip(
                    selected = index in draft.weekdays,
                    onClick = {
                        vm.updateSlotDraft {
                            val days = it.weekdays.toMutableSet()
                            if (!days.add(index)) days.remove(index)
                            it.copy(weekdays = days)
                        }
                    },
                    label = { Text(label.take(2)) },
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft.startTime,
                onValueChange = { value -> vm.updateSlotDraft { it.copy(startTime = value) } },
                label = { Text("Start") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = draft.endTime,
                onValueChange = { value -> vm.updateSlotDraft { it.copy(endTime = value) } },
                label = { Text("End") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = draft.venue,
            onValueChange = { value -> vm.updateSlotDraft { it.copy(venue = value) } },
            label = { Text("Venue") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = vm::addSlots, enabled = !state.saving) { Text("Add slot(s)") }

        DAY_LABELS.forEachIndexed { index, day ->
            val forDay = state.slots.filter { it.weekday == index }
            if (forDay.isNotEmpty()) {
                Text(
                    day,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 4.dp),
                )
                forDay.forEach { slot ->
                    if (editing?.id == slot.id) {
                        EditSlotRow(
                            slot = slot,
                            onCancel = { editing = null },
                            onSave = { start, end, venue ->
                                vm.editSlot(slot.id, start, end, venue)
                                editing = null
                            },
                        )
                    } else {
                        Row(
                            Modifier.fillMaxWidth().clickable { editing = slot },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${slot.startTime.take(5)}–${slot.endTime.take(5)}  " +
                                    "${slot.courseCode}${slot.venue?.let { " · $it" } ?: ""}",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { vm.copySlot(slot) }) { Text("Copy") }
                            TextButton(onClick = { vm.deleteSlot(slot.id) }) { Text("✕") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditSlotRow(
    slot: TimetableSlotDto,
    onCancel: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var start by remember { mutableStateOf(slot.startTime.take(5)) }
    var end by remember { mutableStateOf(slot.endTime.take(5)) }
    var venue by remember { mutableStateOf(slot.venue.orEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = start,
                onValueChange = { start = it },
                label = { Text("Start") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = end,
                onValueChange = { end = it },
                label = { Text("End") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = venue,
            onValueChange = { venue = it },
            label = { Text("Venue") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSave(start, end, venue) }) { Text("Save") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

// --- assessments -----------------------------------------------------------

@Composable
private fun AssessmentSection(state: SetupUiState, vm: SetupViewModel) {
    var courseId by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("cat") }
    var title by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    var dueTime by remember { mutableStateOf("") }
    var weight by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }

    Section(
        "5 · Deadlines (${state.assessments.size})",
        "Weight is optional — record the deadline now, add the weight when it is announced.",
    ) {
        UnitPicker(state.courses, courseId) { courseId = it }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ASSESSMENT_KINDS.forEach { option ->
                FilterChip(
                    selected = kind == option,
                    onClick = { kind = option },
                    label = { Text(option.replaceFirstChar { it.uppercase() }) },
                )
            }
        }
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Title (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = date,
                onValueChange = { date = it },
                label = { Text("Due (YYYY-MM-DD)") },
                singleLine = true,
                modifier = Modifier.weight(1.3f),
            )
            OutlinedTextField(
                value = dueTime,
                onValueChange = { dueTime = it },
                label = { Text("Time") },
                singleLine = true,
                modifier = Modifier.weight(0.8f),
            )
            OutlinedTextField(
                value = weight,
                onValueChange = { weight = it },
                label = { Text("Weight %") },
                singleLine = true,
                modifier = Modifier.weight(0.8f),
            )
        }
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("Notes (optional)") },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                vm.addAssessment(courseId, kind, title, date, dueTime, weight, notes)
                title = ""
                weight = ""
                notes = ""
            },
            enabled = !state.saving,
        ) {
            Text("Add deadline")
        }

        state.assessments.forEach { item ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${item.assessmentDate}  ${item.courseCode} · ${item.kind}" +
                        (item.title?.let { " · $it" } ?: "") +
                        (item.weight?.let { " · ${it.toInt()}%" } ?: ""),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { vm.deleteAssessment(item.id) }) { Text("✕") }
            }
        }
    }
}

// --- shared ----------------------------------------------------------------

/** Horizontal unit chips. A dropdown costs an extra tap for the same choice. */
@Composable
private fun UnitPicker(courses: List<CourseDto>, selectedId: String, onSelect: (String) -> Unit) {
    if (courses.isEmpty()) {
        Text(
            "Add a unit first.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    LazyRowOfChips(courses, selectedId, onSelect)
}

@Composable
private fun LazyRowOfChips(
    courses: List<CourseDto>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(courses) { course ->
            FilterChip(
                selected = course.id == selectedId,
                onClick = { onSelect(course.id) },
                label = { Text(course.code) },
            )
        }
    }
}


@Composable
private fun VerificationCard(
    known: Boolean,
    unverified: Int,
    verified: Int,
    onOpenVerify: () -> Unit,
) {
    val debt = known && unverified > 0
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 8.dp)
            .border(
                1.dp,
                if (debt) JarvisColors.Warn.copy(alpha = 0.3f) else JarvisColors.Hairline,
                RoundedCornerShape(13.dp),
            )
            .padding(14.dp)
    ) {
        Text(
            when {
                !known -> "Questions: not fetched yet"
                debt -> "$unverified questions unverified"
                else -> "Questions verified: $verified"
            },
            style = MaterialTheme.typography.titleSmall,
            color = if (debt) JarvisColors.Warn else JarvisColors.Text,
        )
        Text(
            when {
                !known -> "Connect to the Dell once and this fills in."
                debt ->
                    "Read off your past papers, no model involved. Until you swipe through " +
                        "them he can't tell which topics you're weak at. Twenty takes two minutes."
                else -> "Analytics and the planner run on every one of these."
            },
            style = MaterialTheme.typography.bodySmall,
            color = JarvisColors.TextFaint,
        )
        Spacer(Modifier.height(10.dp))
        if (known) {
            Button(onClick = onOpenVerify) { Text(if (debt) "Verify now" else "Review the deck") }
        }
    }
}
