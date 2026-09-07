package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.di.AppContainer
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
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
)

/**
 * Today, served from Room.
 *
 * The screen renders from the cache first and refreshes in the background, so
 * it paints instantly, works in airplane mode, and never blocks on the network
 * — let alone on a model call.
 */
class TodayViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state

    fun load(now: ZonedDateTime = ZonedDateTime.now()) {
        _state.value = _state.value.copy(loading = _state.value.courses.isEmpty())
        viewModelScope.launch {
            renderFromCache(now)
            refresh(now)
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

    fun setNotificationsBlocked(blocked: Boolean) {
        _state.value = _state.value.copy(notificationsBlocked = blocked)
    }

    /** Re-read the cache after a background sync has landed. */
    fun reread(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch { renderFromCache(now) }
    }

    private fun withinSevenDays(assessment: CachedAssessment, today: LocalDate): Boolean {
        val due = runCatching { LocalDate.parse(assessment.assessmentDate) }.getOrNull() ?: return false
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
                val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull()
                    ?: return@mapNotNull null
                val local = now.withZoneSameInstant(zone)
                val daysAhead = Math.floorMod(slot.weekday - (local.dayOfWeek.value - 1), 7)
                var candidate = local.toLocalDate().plusDays(daysAhead.toLong()).atTime(start).atZone(zone)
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
