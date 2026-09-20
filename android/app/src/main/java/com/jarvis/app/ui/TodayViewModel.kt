package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.remote.BriefDto
import com.jarvis.app.data.remote.LearningLogDto
import com.jarvis.app.data.remote.NudgeFeedbackIn
import com.jarvis.app.data.local.CachedPlanItem
import com.jarvis.app.data.local.CachedSemester
import com.jarvis.app.data.local.SyncDomain
import com.jarvis.app.data.remote.PlanItemDto
import com.jarvis.app.data.remote.SessionFeedbackDto
import com.jarvis.app.data.remote.TaskCreate
import com.jarvis.app.data.remote.TaskDto
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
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

/** A task just ticked off, and where it sat, so Undo restores the order too. */
data class UndoneTask(val task: TaskDto, val index: Int)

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
    /** A completion that can still be taken back. Null once the offer lapses. */
    val undo: UndoneTask? = null,
    val semester: SemesterProgress? = null,
    /** Expected server features this Dell does not serve. Empty is healthy. */
    val serverMissing: List<String> = emptyList(),
    // Ambient pivot (phase 4): the morning brief, the day's decisions, and
    // how far setup has got — all read, none waited on.
    val brief: BriefDto? = null,
    val log: List<LearningLogDto> = emptyList(),
    val dismissedAlerts: Set<String> = emptySet(),
    val wake: List<WakeStep> = emptyList(),
    val remindersToday: List<ReminderEventEntity> = emptyList(),
    /** What Jarvis can currently do, and how stale what it is showing is. */
    val status: ConnectionStatus =
        ConnectionStatus(Reachability.OFFLINE, staleForMillis = null, pendingWrites = 0),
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

    /**
     * Render from what is already on the phone, then go and refresh it.
     *
     * The order is the whole architecture. Everything the screen needs is read
     * out of Room first, so Today draws with the Dell switched off, Tailscale
     * down, or no signal at all. The network then updates that store — it is a
     * refresh source, never a precondition for rendering. Nothing below awaits
     * a response before the user sees their day.
     */
    fun load(now: ZonedDateTime = ZonedDateTime.now()) {
        _state.value = _state.value.copy(loading = _state.value.courses.isEmpty())
        viewModelScope.launch {
            renderFromCache(now)
            renderPlanFromCache(now)
            updateStatus()
            refresh(now)
            syncPlanNow(now)
            syncSemesterNow(now)
            // Not awaited for anything on this screen: units, conversations and
            // capabilities are topped up so *other* screens survive the Dell
            // going away, and a failure in any of them must not delay Today.
            runCatching { container.survival.refresh(api(), auth()) }
            // Rewritten after a successful sync rather than on a timer: the
            // snapshot should capture a state the server agreed with, and there
            // is no point re-encrypting the same rows on every screen open.
            runCatching { container.recovery.write(container.database) }
            checkServerFeatures()
            drainOutboxNow()
            loadTasks()
            loadAmbient(now)
            updateStatus()
        }
    }

    /**
     * The brief, the day's log and the wake meter. Each is best-effort and
     * independent: a Dell that is down leaves yesterday's brief and an empty
     * log on screen, and the wake meter is computed from what the phone has.
     */
    private suspend fun loadAmbient(now: ZonedDateTime) {
        // Still to fire, from now through the week: a reminder set for Tuesday
        // is worth a line on Sunday, and a count that says "2 reminders" with
        // nothing under it is exactly the kind of thing that erodes trust.
        val dao = container.database.reminderDao()
        val horizon = now.plusDays(7).toInstant().toEpochMilli()
        val reminders =
            runCatching { dao.upcoming(now.toInstant().toEpochMilli()) }
                .getOrDefault(emptyList())
                .filter { it.fireAt < horizon }
                .distinctBy { it.title to it.fireAt }
                .take(6)
        _state.value = _state.value.copy(remindersToday = reminders)

        runCatching {
            val token = container.settings.token.first()
            if (token.isBlank()) return@runCatching
            val api = api()
            val auth = "Bearer $token"
            val brief = runCatching { api.briefToday(auth) }.getOrNull()
            val log = runCatching { api.learningLog(auth, 40) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(brief = brief ?: _state.value.brief, log = log)
        }
        _state.value = _state.value.copy(wake = wakeSteps())
    }

    private suspend fun wakeSteps(): List<WakeStep> {
        val academic = container.database.academicDao()
        val units = runCatching { academic.courses() }.getOrDefault(emptyList())
        val slots = runCatching { academic.slots() }.getOrDefault(emptyList())
        val signalsOn = container.sensors.batteryEnabled.first()
        val verified =
            runCatching {
                    api().units(auth()).sumOf { it.verifiedQuestions }
                }
                .getOrDefault(-1)
        return listOf(
            WakeStep("units", "Add your units", units.isNotEmpty()),
            WakeStep("timetable", "Enter your timetable", slots.isNotEmpty()),
            WakeStep("signals", "Turn on signals", signalsOn),
            WakeStep("verify", "Verify 20 questions", verified >= 20),
        )
    }

    /** A dismissal is logged as a signal — the gates back an action off after two. */
    fun dismissAlert(id: String) {
        _state.value = _state.value.copy(dismissedAlerts = _state.value.dismissedAlerts + id)
        viewModelScope.launch {
            runCatching { api().nudgeFeedback(auth(), id, NudgeFeedbackIn("dismissed")) }
        }
    }

    /** The plan and semester as last synced. No network, no waiting. */
    private suspend fun renderPlanFromCache(now: ZonedDateTime) {
        val dao = container.database.planDao()
        val today = LocalDate.now(now.zone).toString()
        val cached = runCatching { dao.itemsFor(today) }.getOrDefault(emptyList())
        _state.value =
            _state.value.copy(
                blocks = cached.map { it.toBlock(now.zone) }.sortedBy { b -> b.start },
                planLoaded = cached.isNotEmpty(),
                semester = semesterProgress(
                    runCatching { dao.semesters() }.getOrDefault(emptyList()),
                    now,
                ),
            )
    }

    /**
     * Recompute the status line from what actually synced.
     *
     * Derived from sync rows rather than from a connectivity check: a live wifi
     * with a dead Dell is not "online", and reporting it as such is the exact
     * lie this whole pass exists to remove.
     */
    private suspend fun updateStatus() {
        val rows = runCatching { container.database.syncStateDao().all() }.getOrDefault(emptyList())
        val pending = runCatching { container.outbox.pendingCount() }.getOrDefault(0)
        val current = _state.value
        _state.value =
            current.copy(
                status =
                    ConnectionStatus.from(
                        rows = rows,
                        domains = listOf(SyncDomain.PLAN, SyncDomain.ACADEMIC),
                        // A screen with nothing to draw is offline whatever the
                        // timestamps say.
                        hasLocalData =
                            current.blocks.isNotEmpty() ||
                                current.todayClasses.isNotEmpty() ||
                                current.courses.isNotEmpty(),
                        pendingWrites = pending,
                    )
            )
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
                    container.database
                        .reminderDao()
                        .pendingToday(
                            now.toInstant().toEpochMilli(),
                            now.toLocalDate()
                                .plusDays(1)
                                .atStartOfDay(now.zone)
                                .toInstant()
                                .toEpochMilli(),
                        ),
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

    /**
     * Refresh the plan from the server and write it through to Room.
     *
     * The cache is updated before the UI, so what the screen shows and what
     * survives the next Dell outage are the same thing. A failure records
     * itself against [SyncDomain.PLAN] and changes nothing on screen — what is
     * already there is the last plan that was real, and blanking it would be
     * strictly less useful than showing it with its age.
     */
    fun syncPlan(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch { syncPlanNow(now) }
    }

    private suspend fun syncPlanNow(now: ZonedDateTime) {
        val zone = now.zone
        val today = LocalDate.now(zone).toString()
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            val focus = api().plannerToday(auth())
            container.database.planDao().replaceDay(today, focus.items.mapNotNull { it.toCached(today) })
            container.database.planDao().prune(LocalDate.now(zone).minusDays(14).toString())
            sync.recordSuccess(SyncDomain.PLAN, at)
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
            sync.recordFailure(SyncDomain.PLAN, at, e.message)
        }
        updateStatus()
    }

    /** Build (or rebuild) today's plan. Locked blocks survive it. */
    fun buildPlan(zone: ZoneId = ZoneId.systemDefault()) {
        if (_state.value.building) return
        _state.value = _state.value.copy(building = true)
        viewModelScope.launch {
            try {
                val plan = api().buildPlan(auth())
                val day = LocalDate.now(zone).toString()
                container.database.planDao()
                    .replaceDay(day, plan.items.mapNotNull { it.toCached(day) })
                container.database.syncStateDao()
                    .recordSuccess(SyncDomain.PLAN, System.currentTimeMillis())
                _state.value =
                    _state.value.copy(
                        building = false,
                        blocks = plan.items.mapNotNull { it.toBlock(zone) }.sortedBy { it.start },
                        freeMinutes = plan.freeMinutes,
                        planLoaded = true,
                    )
                updateStatus()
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
     * Queued first, sent second. Tapping "Did it" on a lecture-hall wifi drop
     * has to count: if it silently evaporates, the planner never learns from
     * that hour and the user learns not to trust the button. The queue is
     * idempotent on a client-generated id (non-negotiable 6), so a drain that
     * runs twice over a flaky link cannot record the hour twice.
     *
     * A skip is ordinary data. It takes the same path as a completion and
     * produces no reprimand here or anywhere else — the server raises that
     * topic's priority tomorrow, which is the only response it gets.
     */
    fun recordBlock(id: String, outcome: String, actualMinutes: Int = 0) {
        viewModelScope.launch {
            // Mirror the server's own mapping rather than storing the outcome
            // verbatim: it records a completion as "done" and everything else
            // under its own name, and a local copy that disagrees would show
            // the wrong state until the next refresh corrected it.
            val settled = if (outcome == "completed") "done" else outcome
            // Optimistic, and now also durable: the row is the user's own
            // report of their own hour, so it should neither wait on a round
            // trip to look accepted nor be lost when there is no round trip to
            // wait on.
            _state.value =
                _state.value.copy(
                    blocks =
                        _state.value.blocks.map {
                            if (it.id == id) it.copy(status = settled) else it
                        }
                )
            runCatching {
                container.database.planDao().putItems(
                    container.database.planDao()
                        .itemsFor(LocalDate.now(ZoneId.systemDefault()).toString())
                        .filter { it.id == id }
                        .map { it.copy(status = settled) }
                )
            }
            container.outbox.queueBlockFeedback(id, outcome, actualMinutes)
            drainOutboxNow()
            updateStatus()
        }
    }

    /** Send anything queued while the server was away. */
    fun drainOutbox() {
        viewModelScope.launch { drainOutboxNow() }
    }

    private suspend fun drainOutboxNow() {
        val at = System.currentTimeMillis()
        val sync = container.database.syncStateDao()
        try {
            container.outbox.drain(api(), auth())
            sync.recordSuccess(SyncDomain.OUTBOX, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.OUTBOX, at, e.message)
        }
    }

    fun syncSemester(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch { syncSemesterNow(now) }
    }

    /**
     * Where today sits in the semester.
     *
     * A semester is the one deadline with no notification attached: it does not
     * arrive, it runs out. Cached like everything else, so "week 5 of 15" is
     * still true with the server down — the two dates it needs have not changed
     * just because the Dell is off.
     */
    private suspend fun syncSemesterNow(now: ZonedDateTime) {
        val at = System.currentTimeMillis()
        val sync = container.database.syncStateDao()
        try {
            val rows =
                api().semesters(auth()).map {
                    CachedSemester(
                        id = it.id,
                        label = it.label,
                        startsOn = it.startsOn,
                        endsOn = it.endsOn,
                        isCurrent = it.isCurrent,
                    )
                }
            container.database.planDao().replaceSemesters(rows)
            sync.recordSuccess(SyncDomain.SEMESTER, at)
            _state.value = _state.value.copy(semester = semesterProgress(rows, now))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.SEMESTER, at, e.message)
        }
    }

    /**
     * Is the Dell running a build this app can actually use?
     *
     * The phone updates over the air and the server does not, so the app can
     * run months ahead of the backend it talks to. Left undetected that shows
     * up as scattered network errors and an assistant confidently describing
     * an outdated toolset — so it is checked once per load and named.
     */
    private suspend fun checkServerFeatures() {
        val missing =
            runCatching { ServerFeatures.missing(api().selfState(auth()).servedTools) }
                .getOrDefault(emptyList())
        _state.value = _state.value.copy(serverMissing = missing)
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

    /**
     * Tick a task off.
     *
     * Optimistic, and reversible. The row leaves the list immediately because
     * waiting on a round trip to acknowledge a checkbox feels broken, but the
     * task is kept with the position it came from so Undo can put it back
     * exactly where it was rather than at the top of the list.
     */
    fun completeTask(id: String) {
        val previous = _state.value.tasks
        val index = previous.indexOfFirst { it.id == id }
        if (index < 0) return
        _state.value =
            _state.value.copy(
                tasks = previous.filterIndexed { position, _ -> position != index },
                undo = UndoneTask(previous[index], index),
            )
        viewModelScope.launch {
            try {
                api().completeTask(auth(), id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The completion never landed, so there is nothing to undo and
                // the offer has to go away with it — an Undo button for a
                // completion that did not happen undoes the wrong thing.
                _state.value =
                    _state.value.copy(
                        tasks = previous,
                        undo = null,
                        error = e.message ?: "Couldn't complete that task",
                    )
            }
        }
    }

    /**
     * Take it back.
     *
     * This reaches the server. A local-only undo would be corrected into a lie
     * by the next sync, which is worse than not offering one.
     */
    fun undoComplete() {
        val pending = _state.value.undo ?: return
        val restored = _state.value.tasks.toMutableList()
        restored.add(pending.index.coerceIn(0, restored.size), pending.task)
        _state.value = _state.value.copy(tasks = restored, undo = null)
        viewModelScope.launch {
            try {
                api().reopenTask(auth(), pending.task.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Say so rather than leaving a task on screen that the server
                // still considers done.
                _state.value =
                    _state.value.copy(
                        tasks = _state.value.tasks.filterNot { it.id == pending.task.id },
                        error = e.message ?: "Couldn't restore that task",
                    )
            }
        }
    }

    /** The offer has expired or been ignored. The completion stands. */
    fun clearUndo() {
        _state.value = _state.value.copy(undo = null)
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

/**
 * One plan item as it is stored on the phone.
 *
 * Instants become epoch millis here. Storing them as text is how a
 * 07:00+03:00 block once came back as 07:00Z and landed inside a 10:00
 * lecture — an instant cannot carry that ambiguity, so the bug cannot recur
 * through this door.
 */
private fun PlanItemDto.toCached(day: String): CachedPlanItem? {
    val start = parseInstant(startAt, ZoneId.of("UTC")) ?: return null
    val end = parseInstant(endAt, ZoneId.of("UTC")) ?: return null
    return CachedPlanItem(
        id = id,
        planDate = day,
        title = title,
        kind = kind,
        startAt = start.toInstant().toEpochMilli(),
        endAt = end.toInstant().toEpochMilli(),
        minutes = minutes,
        status = status,
        locked = locked,
        // Newline-joined rather than JSON: a reason is a line of prose, and a
        // reason containing a newline would be a bug worth seeing rather than
        // one worth escaping around.
        reasons = reasons.joinToString("\n"),
        courseId = courseId,
    )
}

private fun CachedPlanItem.toBlock(zone: ZoneId): Block =
    Block(
        id = id,
        title = title,
        kind = kind,
        start = java.time.Instant.ofEpochMilli(startAt).atZone(zone),
        end = java.time.Instant.ofEpochMilli(endAt).atZone(zone),
        minutes = minutes,
        status = status,
        locked = locked,
        reasons = if (reasons.isBlank()) emptyList() else reasons.split("\n"),
    )

/**
 * Weeks elapsed over weeks total, from the two dates already on the record.
 *
 * Absent rather than estimated when those dates were never entered: a progress
 * bar guessing at a semester length would be a confident number nobody can
 * check, which is worse than no bar at all.
 */
private fun semesterProgress(
    rows: List<CachedSemester>,
    now: ZonedDateTime,
): SemesterProgress? {
    val today = LocalDate.now(now.zone)
    val current = rows.firstOrNull { it.isCurrent } ?: rows.firstOrNull() ?: return null
    val start = current.startsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    val end = current.endsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    if (!end.isAfter(start)) return null

    val span = ChronoUnit.DAYS.between(start, end).toFloat()
    val gone = ChronoUnit.DAYS.between(start, today).toFloat()
    val weeks = Math.ceil(span / 7.0).toInt().coerceAtLeast(1)
    val week = (Math.floor(gone / 7.0).toInt() + 1).coerceIn(1, weeks)
    return SemesterProgress(
        label = current.label,
        weekOfTotal = week to weeks,
        fraction = (gone / span).coerceIn(0f, 1f),
        daysLeft = ChronoUnit.DAYS.between(today, end).coerceAtLeast(0L),
    )
}
