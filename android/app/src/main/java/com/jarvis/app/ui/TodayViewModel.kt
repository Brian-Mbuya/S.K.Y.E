package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.remote.PlanItemDto
import com.jarvis.app.data.remote.SessionFeedbackDto
import com.jarvis.app.data.remote.TaskCreate
import com.jarvis.app.data.remote.TaskDto
import com.jarvis.app.di.AppContainer
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The next occurrence of a timetable slot, resolved in that slot's own zone. */
data class NextClass(
    val courseCode: String,
    val courseTitle: String,
    val venue: String?,
    val startsAt: ZonedDateTime,
    val endTime: String,
)

/** One planned block, with its instants already parsed. */
data class Block(
    val id: String,
    val title: String,
    val kind: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val minutes: Int,
    val status: String,
    val locked: Boolean,
    /** The planner's own arithmetic. Rendered as given, never rewritten. */
    val reasons: List<String>,
) {
    fun isLive(now: ZonedDateTime): Boolean = !now.isBefore(start) && now.isBefore(end)

    fun isPlanned(): Boolean = status == "planned"

    /**
     * The hour has gone and nothing was reported about it.
     *
     * Deliberately its own state rather than an assumed completion. Silence is
     * not evidence the work happened, and recording it as a completion would
     * feed the planner a success it never observed — which is worse than
     * knowing nothing, because the planner acts on it.
     */
    fun isElapsedUnreported(now: ZonedDateTime): Boolean = isPlanned() && !now.isBefore(end)
}

/** How far through the semester today is. Pure arithmetic over two dates. */
data class SemesterProgress(
    val label: String,
    val weekOfTotal: Pair<Int, Int>,
    val fraction: Float,
    val daysLeft: Long,
)

data class TodayUiState(
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
    val courses: List<CachedCourse> = emptyList(),
    val nextClass: NextClass? = null,
    val todayClasses: List<CachedSlot> = emptyList(),
    val upcoming: List<CachedAssessment> = emptyList(),
    val armedReminders: Int = 0,
    val notificationsBlocked: Boolean = false,
    // --- planner ---
    val blocks: List<Block> = emptyList(),
    val reviewsDue: Int = 0,
    val freeMinutes: Int = 0,
    val planLoaded: Boolean = false,
    val building: Boolean = false,
    val tasks: List<TaskDto> = emptyList(),
    val semester: SemesterProgress? = null,
)

/**
 * Today, served from Room first and the planner second.
 *
 * The academic half renders from the cache, so the screen paints instantly and
 * works in airplane mode. The plan is fetched over the network because it is
 * not cached yet — a failure there leaves the rest of the screen intact rather
 * than blanking it, which is the whole reason the two are loaded separately.
 *
 * No model call is on this path. The reasons on each block are the planner's
 * arithmetic, resolved server-side and passed through untouched.
 */
class TodayViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state

    private suspend fun auth() = "Bearer ${container.settings.token.first()}"

    private suspend fun api() = container.api(container.settings.baseUrl.first())

    fun load(now: ZonedDateTime = ZonedDateTime.now()) {
        _state.value = _state.value.copy(loading = _state.value.courses.isEmpty())
        viewModelScope.launch {
            renderFromCache(now)
            refresh(now)
            loadPlan()
            loadTasks()
            loadSemester(now)
        }
    }

    private suspend fun renderFromCache(now: ZonedDateTime) {
        val academic = container.database.academicDao()
        val slots = academic.slots()
        val today = LocalDate.now(now.zone)
        _state.value =
            _state.value.copy(
                loading = false,
                courses = academic.courses(),
                nextClass = nextClass(slots, now),
                todayClasses =
                    slots
                        .filter { it.weekday == today.dayOfWeek.value - 1 }
                        .sortedBy { it.startTime },
                upcoming = academic.assessments().filter { withinSevenDays(it, today) },
                armedReminders =
                    container.database.reminderDao().upcoming(System.currentTimeMillis()).size,
            )
    }

    private suspend fun refresh(now: ZonedDateTime) {
        _state.value = _state.value.copy(refreshing = true)
        try {
            val token = container.settings.token.first()
            if (token.isBlank()) {
                _state.value =
                    _state.value.copy(refreshing = false, error = "Set your token in Settings.")
                return
            }
            // The worker owns the write path, so there is exactly one place
            // that decides what the cache contains.
            com.jarvis.app.notifications.ReminderSyncWorker.enqueue(container.appContext)
            _state.value = _state.value.copy(refreshing = false, offline = false, error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(refreshing = false, offline = true)
        }
    }

    /** Today's plan. Its absence is a real answer, not an error to hide. */
    fun loadPlan(zone: ZoneId = ZoneId.systemDefault()) {
        viewModelScope.launch {
            try {
                val focus = api().plannerToday(auth())
                _state.value =
                    _state.value.copy(
                        blocks = focus.items.mapNotNull { it.toBlock(zone) }.sortedBy { it.start },
                        reviewsDue = focus.reviewsDue,
                        freeMinutes = focus.freeMinutes,
                        planLoaded = true,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The plan is one section of the screen. Losing it must not
                // take the timetable and deadlines down with it.
                _state.value = _state.value.copy(offline = true, planLoaded = true)
            }
        }
    }

    /** Build (or rebuild) today's plan. Locked blocks survive it. */
    fun buildPlan(zone: ZoneId = ZoneId.systemDefault()) {
        if (_state.value.building) return
        _state.value = _state.value.copy(building = true)
        viewModelScope.launch {
            try {
                val plan = api().buildPlan(auth())
                _state.value =
                    _state.value.copy(
                        building = false,
                        blocks = plan.items.mapNotNull { it.toBlock(zone) }.sortedBy { it.start },
                        freeMinutes = plan.freeMinutes,
                        planLoaded = true,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(building = false, error = e.message ?: "Couldn't build a plan")
            }
        }
    }

    /**
     * Record what happened in a block.
     *
     * A skip is ordinary data: it goes to the same endpoint as a completion and
     * produces no reprimand here or anywhere else. The server raises that
     * topic's priority for tomorrow, which is the only response it gets.
     */
    fun recordBlock(id: String, outcome: String, actualMinutes: Int = 0) {
        viewModelScope.launch {
            val previous = _state.value.blocks
            // Mirror the server's own mapping rather than storing the outcome
            // verbatim: it records a completion as "done" and everything else
            // under its own name, and a local copy that disagrees would show
            // the wrong state until the next refresh corrected it.
            val settled = if (outcome == "completed") "done" else outcome
            // Optimistic: the row is the user's own report of their own hour,
            // so it should not wait on a round trip to look accepted.
            _state.value =
                _state.value.copy(
                    blocks = previous.map { if (it.id == id) it.copy(status = settled) else it }
                )
            try {
                api()
                    .recordBlock(
                        auth(),
                        id,
                        SessionFeedbackDto(outcome = outcome, actualMinutes = actualMinutes),
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value =
                    _state.value.copy(blocks = previous, error = "Couldn't record that block.")
            }
        }
    }

    /**
     * Where today sits in the semester.
     *
     * Asked for because a semester is the one deadline with no notification
     * attached to it: it simply runs out. Computed from the two dates already
     * on the record, so it is arithmetic rather than an estimate, and it is
     * absent rather than guessed when the dates were never entered.
     */
    fun loadSemester(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch {
            try {
                val today = LocalDate.now(now.zone)
                // Fetched once, not once per branch: the second call was both a
                // wasted round trip and a chance for the two to disagree.
                val semesters = api().semesters(auth())
                val current = semesters.firstOrNull { it.isCurrent } ?: semesters.firstOrNull()
                val start = current?.startsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val end = current?.endsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (current == null || start == null || end == null || !end.isAfter(start)) {
                    _state.value = _state.value.copy(semester = null)
                    return@launch
                }
                val span = ChronoUnit.DAYS.between(start, end).toFloat()
                val gone = ChronoUnit.DAYS.between(start, today).toFloat()
                val weeks = Math.ceil(span / 7.0).toInt().coerceAtLeast(1)
                val week = (Math.floor(gone / 7.0).toInt() + 1).coerceIn(1, weeks)
                _state.value =
                    _state.value.copy(
                        semester =
                            SemesterProgress(
                                label = current.label,
                                weekOfTotal = week to weeks,
                                fraction = (gone / span).coerceIn(0f, 1f),
                                daysLeft = ChronoUnit.DAYS.between(today, end).coerceAtLeast(0L),
                            )
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(semester = null)
            }
        }
    }

    fun loadTasks() {
        viewModelScope.launch {
            try {
                _state.value = _state.value.copy(tasks = api().listTasks(auth()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Tasks are the least important strip on the screen.
            }
        }
    }

    fun addTask(title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                val created = api().createTask(auth(), TaskCreate(title = trimmed))
                _state.value = _state.value.copy(tasks = listOf(created) + _state.value.tasks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "Couldn't add that task")
            }
        }
    }

    fun completeTask(id: String) {
        viewModelScope.launch {
            val previous = _state.value.tasks
            _state.value = _state.value.copy(tasks = previous.filterNot { it.id == id })
            try {
                api().completeTask(auth(), id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(tasks = previous)
            }
        }
    }

    fun dismissError() {
        _state.value = _state.value.copy(error = null)
    }

    fun setNotificationsBlocked(blocked: Boolean) {
        _state.value = _state.value.copy(notificationsBlocked = blocked)
    }

    /** Re-read the cache after a background sync has landed. */
    fun reread(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch { renderFromCache(now) }
    }

    private fun withinSevenDays(assessment: CachedAssessment, today: LocalDate): Boolean {
        val due =
            runCatching { LocalDate.parse(assessment.assessmentDate) }.getOrNull() ?: return false
        val days = Duration.between(today.atStartOfDay(), due.atStartOfDay()).toDays()
        return days in 0..7
    }

    /**
     * The next class, computed on the device.
     *
     * Each slot carries its own timezone, so this resolves each candidate in
     * that zone rather than assuming the phone's — the same rule the server's
     * reminder window follows.
     */
    private fun nextClass(slots: List<CachedSlot>, now: ZonedDateTime): NextClass? =
        slots
            .mapNotNull { slot ->
                val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: now.zone
                val start =
                    runCatching { LocalTime.parse(slot.startTime) }.getOrNull()
                        ?: return@mapNotNull null
                val local = now.withZoneSameInstant(zone)
                val daysAhead = Math.floorMod(slot.weekday - (local.dayOfWeek.value - 1), 7)
                var candidate =
                    local.toLocalDate().plusDays(daysAhead.toLong()).atTime(start).atZone(zone)
                if (!candidate.isAfter(local)) candidate = candidate.plusWeeks(1)
                slot to candidate
            }
            .minByOrNull { it.second }
            ?.let { (slot, startsAt) ->
                NextClass(
                    courseCode = slot.courseCode,
                    courseTitle = slot.courseTitle,
                    venue = slot.venue,
                    startsAt = startsAt,
                    endTime = slot.endTime,
                )
            }
}

/**
 * Parse one plan item into local time.
 *
 * The server sends UTC-aware instants, so these are converted rather than
 * reinterpreted — the Phase 7 bug where a 07:00+03:00 block was read back as
 * 07:00Z, and landed inside a 10:00 lecture, came from getting exactly this
 * wrong. An item whose timestamps will not parse is dropped rather than shown
 * at a made-up hour.
 */
private fun PlanItemDto.toBlock(zone: ZoneId): Block? {
    val start = parseInstant(startAt, zone) ?: return null
    val end = parseInstant(endAt, zone) ?: return null
    return Block(
        id = id,
        title = title,
        kind = kind,
        start = start,
        end = end,
        minutes = minutes,
        status = status,
        locked = locked,
        reasons = reasons,
    )
}

private fun parseInstant(raw: String, zone: ZoneId): ZonedDateTime? =
    runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(zone) }
        .recoverCatching { java.time.LocalDateTime.parse(raw).atZone(java.time.ZoneOffset.UTC)
            .withZoneSameInstant(zone) }
        .getOrNull()
