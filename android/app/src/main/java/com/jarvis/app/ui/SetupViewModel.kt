package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.remote.AssessmentCreate
import com.jarvis.app.data.remote.AssessmentDto
import com.jarvis.app.data.remote.CourseCreate
import com.jarvis.app.data.remote.CourseDto
import com.jarvis.app.data.remote.CoursePatch
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.data.remote.ProfileDto
import com.jarvis.app.data.remote.ProfileUpdate
import com.jarvis.app.data.remote.SemesterCreate
import com.jarvis.app.data.remote.SemesterDto
import com.jarvis.app.data.remote.TimetableCreate
import com.jarvis.app.data.remote.TimetablePatch
import com.jarvis.app.data.remote.TimetableSlotDto
import com.jarvis.app.di.AppContainer
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MultipartBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull

/** The last slot entered, so the next one is a two-tap variation of it. */
data class SlotDraft(
    val courseId: String = "",
    val weekdays: Set<Int> = emptySet(),
    val startTime: String = "08:00",
    val endTime: String = "10:00",
    val venue: String = "",
)

data class SetupUiState(
    val loading: Boolean = true,
    val saving: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val profile: ProfileDto? = null,
    /** The zone Android reports. Shown for confirmation, never saved silently. */
    val detectedZone: String = ZoneId.systemDefault().id,
    val semesters: List<SemesterDto> = emptyList(),
    val courses: List<CourseDto> = emptyList(),
    /** Extracted questions nobody has checked yet, across the semester. */
    val unverifiedQuestions: Int = 0,
    val verifiedQuestions: Int = 0,
    /** False until the unit summary has been fetched once; the card says so. */
    val questionsKnown: Boolean = false,
    val slots: List<TimetableSlotDto> = emptyList(),
    val assessments: List<AssessmentDto> = emptyList(),
    val slotDraft: SlotDraft = SlotDraft(),
) {
    val currentSemester: SemesterDto?
        get() = semesters.firstOrNull { it.isCurrent }

    /** What still blocks the Phase 2 exit gate, in the order it should be done. */
    val nextStep: String?
        get() =
            when {
                profile?.exists != true -> "Confirm your timezone"
                currentSemester == null -> "Add the current semester"
                courses.isEmpty() -> "Add your units"
                slots.isEmpty() -> "Add your timetable"
                else -> null
            }
}

class SetupViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state

    init {
        refresh()
    }

    private suspend fun api(): Pair<JarvisApi, String> {
        val token = container.settings.token.first()
        check(token.isNotBlank()) { "Set your token in Settings first." }
        return container.api(container.settings.baseUrl.first()) to "Bearer $token"
    }

    /** Run a network action, surfacing failures instead of silently doing nothing. */
    private fun work(notice: String? = null, block: suspend (JarvisApi, String) -> Unit) {
        if (_state.value.saving) return
        _state.value = _state.value.copy(saving = true, error = null, notice = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                block(api, auth)
                reload(api, auth)
                _state.value = _state.value.copy(saving = false, notice = notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(saving = false, error = describe(e))
            }
        }
    }

    private fun describe(e: Exception): String =
        when ((e as? retrofit2.HttpException)?.code()) {
            401, 403 -> "Your token was rejected. Check it in Settings."
            404 -> "That item no longer exists. Pull to refresh."
            409 -> "That already exists."
            422 -> "Check the values — the server rejected them."
            else -> e.message ?: "Something went wrong."
        }

    private suspend fun reload(api: JarvisApi, auth: String) {
        val profile = api.profile(auth)
        val semesters = api.semesters(auth)
        val courses = api.courses(auth)
        // Best-effort: the card is informative, and a unit summary that fails
        // must not take the setup form down with it.
        val unitsResult = runCatching { api.units(auth) }
        val units = unitsResult.getOrDefault(emptyList())
        val verifiedQuestions = units.sumOf { it.verifiedQuestions }
        val unverifiedQuestions = units.sumOf { it.questionsCount } - verifiedQuestions
        val slots = api.timetable(auth)
        val assessments = api.assessments(auth)
        _state.value =
            _state.value.copy(
                loading = false,
                profile = profile,
                semesters = semesters,
                courses = courses,
                unverifiedQuestions = unverifiedQuestions.coerceAtLeast(0),
                verifiedQuestions = verifiedQuestions,
                questionsKnown = unitsResult.isSuccess,
                slots = slots,
                assessments = assessments,
            )
    }

    fun refresh() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                reload(api, auth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = describe(e))
            }
        }
    }

    fun dismissMessages() {
        _state.value = _state.value.copy(error = null, notice = null)
    }

    // --- profile ---

    fun confirmTimezone(zone: String, displayName: String?) =
        work("Timezone saved: $zone") { api, auth ->
            api.saveProfile(auth, ProfileUpdate(zone, displayName?.ifBlank { null }))
        }

    // --- semester ---

    fun saveSemester(label: String, startsOn: String?, endsOn: String?) =
        work("Semester saved") { api, auth ->
            api.saveSemester(
                auth,
                SemesterCreate(label.trim(), startsOn?.ifBlank { null }, endsOn?.ifBlank { null }),
            )
        }

    // --- units ---

    fun addCourse(code: String, title: String, lecturer: String) =
        work("Added ${code.trim().uppercase()}") { api, auth ->
            api.createCourse(
                auth,
                CourseCreate(code.trim(), title.trim(), lecturer.trim().ifBlank { null }),
            )
        }

    fun renameCourse(id: String, code: String, title: String) =
        work("Unit updated") { api, auth ->
            api.updateCourse(auth, id, CoursePatch(code = code.trim(), title = title.trim()))
        }

    fun deleteCourse(id: String) =
        work("Unit removed with its slots and deadlines") { api, auth ->
            api.deleteCourse(auth, id)
        }

    // --- timetable ---

    fun updateSlotDraft(transform: (SlotDraft) -> SlotDraft) {
        _state.value = _state.value.copy(slotDraft = transform(_state.value.slotDraft))
    }

    /** Prefill the form from an existing slot — the "same again, different day" case. */
    fun copySlot(slot: TimetableSlotDto) {
        _state.value =
            _state.value.copy(
                slotDraft =
                    SlotDraft(
                        courseId = slot.courseId,
                        weekdays = emptySet(),
                        startTime = slot.startTime.take(5),
                        endTime = slot.endTime.take(5),
                        venue = slot.venue.orEmpty(),
                    )
            )
    }

    /**
     * The university's timetable PDF. Read on the Dell by geometry — the
     * grid's time header and day labels place every unit code — so nothing
     * is typed and no model runs. A repeat of the same file changes nothing.
     */
    fun importTimetable(bytes: ByteArray, name: String) {
        if (_state.value.saving) return
        _state.value = _state.value.copy(saving = true, error = null, notice = null)
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                val part =
                    MultipartBody.Part.createFormData(
                        "file",
                        name,
                        bytes.toRequestBody("application/pdf".toMediaTypeOrNull()),
                    )
                val result = api.importTimetablePdf(auth, part)
                reload(api, auth)
                val notice =
                    buildString {
                        when {
                            result.imported == 0 && result.alreadyThere == 0 ->
                                append("No classes found in $name — is it the timetable report?")
                            result.imported == 0 ->
                                append("Nothing new: all ${result.alreadyThere} classes were already here.")
                            else -> append("Imported ${result.imported} classes")
                        }
                        if (result.unitsCreated.isNotEmpty()) {
                            append(" · added ${result.unitsCreated.joinToString(", ")}")
                        }
                        if (result.unparsed.isNotEmpty()) {
                            append(" · could not place: ${result.unparsed.take(3).joinToString("; ")}")
                        }
                    }
                _state.value = _state.value.copy(saving = false, notice = notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(saving = false, error = describe(e))
            }
        }
    }

    fun reportError(message: String) {
        _state.value = _state.value.copy(error = message)
    }

    fun addSlots() {
        val draft = _state.value.slotDraft
        if (draft.courseId.isBlank() || draft.weekdays.isEmpty()) {
            _state.value = _state.value.copy(error = "Pick a unit and at least one day.")
            return
        }
        if (!isTime(draft.startTime) || !isTime(draft.endTime)) {
            _state.value = _state.value.copy(error = "Times must look like 08:00.")
            return
        }
        if (draft.endTime <= draft.startTime) {
            _state.value = _state.value.copy(error = "The class must end after it starts.")
            return
        }
        work("Added ${draft.weekdays.size} slot(s)") { api, auth ->
            api.createSlots(
                auth,
                TimetableCreate(
                    courseId = draft.courseId,
                    weekdays = draft.weekdays.sorted(),
                    startTime = draft.startTime,
                    endTime = draft.endTime,
                    venue = draft.venue.trim().ifBlank { null },
                ),
            )
            // Keep unit, times and venue for the next entry; clear only the days,
            // because the next slot is usually the same class somewhere else.
            _state.value = _state.value.copy(slotDraft = draft.copy(weekdays = emptySet()))
        }
    }

    fun editSlot(id: String, startTime: String, endTime: String, venue: String) {
        if (!isTime(startTime) || !isTime(endTime)) {
            _state.value = _state.value.copy(error = "Times must look like 08:00.")
            return
        }
        work("Slot updated") { api, auth ->
            api.updateSlot(
                auth,
                id,
                TimetablePatch(startTime = startTime, endTime = endTime, venue = venue.trim()),
            )
        }
    }

    fun deleteSlot(id: String) = work("Slot removed") { api, auth -> api.deleteSlot(auth, id) }

    // --- assessments ---

    fun addAssessment(
        courseId: String,
        kind: String,
        title: String,
        date: String,
        dueTime: String,
        weight: String,
        notes: String,
    ) {
        if (courseId.isBlank()) {
            _state.value = _state.value.copy(error = "Pick a unit.")
            return
        }
        if (!isDate(date)) {
            _state.value = _state.value.copy(error = "Date must look like 2026-10-03.")
            return
        }
        if (dueTime.isNotBlank() && !isTime(dueTime)) {
            _state.value = _state.value.copy(error = "Time must look like 23:59.")
            return
        }
        val parsedWeight = weight.trim().toDoubleOrNull()
        if (weight.isNotBlank() && (parsedWeight == null || parsedWeight <= 0 || parsedWeight > 100)) {
            _state.value = _state.value.copy(error = "Weight must be between 0 and 100, or blank.")
            return
        }
        work("Deadline added") { api, auth ->
            api.createAssessment(
                auth,
                AssessmentCreate(
                    courseId = courseId,
                    kind = kind,
                    title = title.trim().ifBlank { null },
                    assessmentDate = date,
                    dueTime = dueTime.trim().ifBlank { null },
                    weight = parsedWeight,
                    notes = notes.trim().ifBlank { null },
                ),
            )
        }
    }

    fun deleteAssessment(id: String) =
        work("Deadline removed") { api, auth -> api.deleteAssessment(auth, id) }

    private fun isTime(value: String) = Regex("""^([01]\d|2[0-3]):[0-5]\d$""").matches(value.trim())

    private fun isDate(value: String) =
        Regex("""^\d{4}-\d{2}-\d{2}$""").matches(value.trim()) &&
            runCatching { java.time.LocalDate.parse(value.trim()) }.isSuccess
}
