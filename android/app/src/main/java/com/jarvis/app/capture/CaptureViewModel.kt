package com.jarvis.app.capture

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderSyncWorker
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CaptureUiState(
    val text: String = "",
    val parse: Capture? = null,
    /** "Deadline saved" — shown briefly, then cleared. */
    val saved: String? = null,
)

/**
 * One text field above every tab (ambient pivot, phase 2).
 *
 * Parses locally as the user types, commits through the outbox so it works
 * with the Dell unreachable, and drains the outbox at once so it lands now
 * when the Dell is up. A deadline needs a unit and a date; without either it
 * saves as a task rather than refusing — the line is never lost.
 */
class CaptureViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(CaptureUiState())
    val state: StateFlow<CaptureUiState> = _state
    private var units: Map<String, String> = emptyMap() // code -> course id
    private val zone: ZoneId = ZoneId.systemDefault()

    init {
        viewModelScope.launch {
            units =
                runCatching { container.database.academicDao().courses() }
                    .getOrDefault(emptyList())
                    .associate { it.code.uppercase(Locale.ROOT) to it.id }
            reparse()
        }
    }

    fun onTextChange(value: String) {
        _state.value = _state.value.copy(text = value, saved = null)
        reparse()
    }

    private fun reparse() {
        val text = _state.value.text
        _state.value =
            _state.value.copy(parse = CaptureParser.parse(text, LocalDate.now(zone), units.keys))
    }

    fun commit(context: Context) {
        val capture = _state.value.parse ?: return
        viewModelScope.launch {
            val label = withContext(Dispatchers.IO) { save(capture, context) }
            _state.value = CaptureUiState(saved = label)
        }
    }

    private suspend fun save(capture: Capture, context: Context): String {
        val outbox = container.outbox
        val courseId = capture.unitCode?.let { units[it] }
        val label =
            when {
                capture.kind == CaptureKind.DEADLINE && courseId != null && capture.date != null -> {
                    outbox.queueAssessment(
                        AssessmentCreate(
                            courseId = courseId,
                            kind = capture.deadlineKind ?: "Deadline",
                            title = capture.title.takeUnless { it == capture.deadlineKind },
                            assessmentDate = capture.date.toString(),
                            dueTime = capture.time?.let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) },
                        )
                    )
                    "Deadline saved — ${capture.unitCode}, ${capture.dayLabel ?: capture.date}"
                }
                capture.kind == CaptureKind.REMINDER -> {
                    val fireAt = fireAt(capture, ZonedDateTime.now(zone))
                    outbox.queueReminder(capture.title, fireAt.toOffsetDateTime().toString(), zone.id)
                    "Reminder set — " + fireAt.toLocalTime().let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) }
                }
                else -> {
                    // A deadline with no unit or no date is still worth keeping.
                    outbox.queueTask(capture.title.ifBlank { capture.text })
                    "Task saved"
                }
            }
        runCatching {
            val token = container.settings.token.first()
            if (token.isNotBlank()) {
                val api = container.api(container.settings.baseUrl.first())
                outbox.drain(api, "Bearer $token")
            }
        }
        // The phone fires reminders from its own store: fetch the window again
        // so a reminder set a minute ago is armed a minute from now.
        if (capture.kind == CaptureKind.REMINDER) ReminderSyncWorker.enqueue(context.applicationContext)
        return label
    }

    companion object {
        /** A reminder with no time is a morning one; one already past today is tomorrow's. */
        fun fireAt(capture: Capture, now: ZonedDateTime): ZonedDateTime {
            val date = capture.date ?: now.toLocalDate()
            val time = capture.time ?: LocalTime.of(9, 0)
            var at = LocalDateTime.of(date, time).atZone(now.zone)
            if (capture.date == null && !at.isAfter(now)) at = at.plusDays(1)
            return at
        }
    }
}
