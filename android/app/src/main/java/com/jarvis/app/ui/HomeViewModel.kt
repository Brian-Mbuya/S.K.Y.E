package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.SyncDomain
import com.jarvis.app.data.remote.FinanceSummaryDto
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.remote.LearningLogDto
import com.jarvis.app.data.remote.NudgeFeedbackIn
import com.jarvis.app.data.remote.ProfileUpdate
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderSyncWorker
import com.jarvis.app.sensors.Sensor
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One line in the list: a task that ticks, or a commitment that does not. */
data class Row(
    val id: String,
    /** "11:00", "Mon", or "" when there is nothing to say. */
    val time: String,
    val title: String,
    /** "SRP R403 · 13:00–16:00" */
    val meta: String,
    /** "reminder" / "due" / "", the pill after the title. */
    val pill: String,
    /** A commitment renders with a diamond and cannot be ticked. */
    val fixed: Boolean,
    val at: ZonedDateTime?,
)

/** A signal-derived alert Jarvis chose to say today. Dismissible. */
data class Alert(
    val id: String,
    val action: String,
    val title: String,
    val detail: String,
    val warn: Boolean,
)

data class HomeUiState(
    val kicker: String = "",
    val headline: Headline? = null,
    val alerts: List<Alert> = emptyList(),
    val rows: List<Row> = emptyList(),
    val jarvisLine: String = "",
    /** The M-Pesa position, when that signal is on and the Dell has answered. */
    val money: FinanceSummaryDto? = null,
    /** Today's messages a rule found worth a line. */
    val messages: List<ImportantMessageDto> = emptyList(),
    /** What Jarvis can currently do, and how stale what it is showing is. */
    val status: ConnectionStatus =
        ConnectionStatus(Reachability.OFFLINE, staleForMillis = null, pendingWrites = 0),
    /** Expected server routes this Dell does not serve. Empty is healthy. */
    val serverMissing: List<String> = emptyList(),
    val needsToken: Boolean = false,
    /** A short line to show for a moment — "Dismissed. Three of those and it stops." */
    val toast: String? = null,
)

/**
 * The one screen, served from Room first and the Dell second (v5 phase 4).
 *
 * Everything the headline and the list need is read out of Room, so the
 * screen paints with the Dell switched off, Tailscale down, or no signal at
 * all. The network then updates that store — a refresh source, never a
 * precondition for rendering. The only thing that needs the Dell is the
 * alerts and the one line under JARVIS, and their absence is said plainly.
 *
 * No model call is on this path. Every sentence is arithmetic in [Headlines].
 */
class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state

    private var slots: List<CachedSlot> = emptyList()
    private var deadlines: List<CachedAssessment> = emptyList()
    private var reminders: List<ReminderEventEntity> = emptyList()
    private var tasks: List<CachedTask> = emptyList()
    private var log: List<LearningLogDto>? = null
    private var money: FinanceSummaryDto? = null
    private var messages: List<ImportantMessageDto> = emptyList()
    private var logHeardAt: Long? = null
    private var dismissed: Set<String> = emptySet()
    private var place: String? = null

    private suspend fun auth() = "Bearer ${container.settings.token.first()}"

    private suspend fun api() = container.api(container.settings.baseUrl.first())

    /** Render from what is on the phone, then go and refresh it. */
    fun load(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch {
            readCache(now)
            render(now)
            refresh(now)
        }
    }

    /** The clock moved: recompute the sentences from what is already here. */
    fun tick(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch {
            readCache(now)
            render(now)
        }
    }

    private suspend fun readCache(now: ZonedDateTime) {
        val academic = container.database.academicDao()
        slots = runCatching { academic.slots() }.getOrDefault(emptyList())
        deadlines = runCatching { academic.assessments() }.getOrDefault(emptyList())
        reminders =
            runCatching { container.database.reminderDao().upcoming(now.toInstant().toEpochMilli()) }
                .getOrDefault(emptyList())
                .distinctBy { it.title to it.fireAt }
        tasks = runCatching { container.database.taskDao().pending() }.getOrDefault(emptyList())
        val seen = runCatching { container.sensors.lastPlace.first() }.getOrNull()
        // A place older than the sensor interval twice over is not where he is.
        place = seen?.takeIf { now.toInstant().toEpochMilli() - it.second < 45 * 60_000L }?.first
    }

    private suspend fun refresh(now: ZonedDateTime) {
        val token = container.settings.token.first()
        if (token.isBlank()) {
            _state.value = _state.value.copy(needsToken = true)
            return
        }
        _state.value = _state.value.copy(needsToken = false)
        // The worker owns the reminder and timetable caches, so there is
        // exactly one place that decides what they contain.
        ReminderSyncWorker.enqueue(container.appContext)
        ensureTimezone()
        drainOutbox()
        syncTasks()
        syncLog()
        syncMoneyAndMessages()
        runCatching { container.survival.refresh(api(), auth()) }
        runCatching { container.recovery.write(container.database) }
        checkServer()
        readCache(now)
        render(now)
    }

    /** The profile's timezone is the phone's, set once and never asked about. */
    private suspend fun ensureTimezone() {
        runCatching {
            val profile = api().profile(auth())
            val zone = ZoneId.systemDefault().id
            if (profile.tz.isNullOrBlank()) api().saveProfile(auth(), ProfileUpdate(tz = zone))
        }
    }

    private suspend fun syncTasks() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            val rows =
                api().listTasks(auth()).map {
                    CachedTask(id = it.id, title = it.title, detail = it.detail, status = it.status, seenAt = at)
                }
            container.database.taskDao().replaceAll(rows)
            sync.recordSuccess(SyncDomain.TASKS, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.TASKS, at, e.message)
        }
    }

    private suspend fun syncLog() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            log = api().learningLog(auth(), 60)
            logHeardAt = at
            sync.recordSuccess(SyncDomain.LEARNING, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.LEARNING, at, e.message)
            if (logHeardAt == null) {
                logHeardAt = runCatching { sync.get(SyncDomain.LEARNING)?.lastSuccessAt?.takeIf { it > 0 } }.getOrNull()
            }
        }
    }

    /** Both best-effort, both only when their signal is on. */
    private suspend fun syncMoneyAndMessages() {
        money =
            if (container.sensors.isEnabled(Sensor.MPESA)) runCatching { api().financeSummary(auth()) }.getOrNull() ?: money
            else null
        messages =
            if (container.sensors.isEnabled(Sensor.MESSAGES)) runCatching { api().importantMessages(auth()) }.getOrDefault(messages)
            else emptyList()
    }

    private suspend fun drainOutbox() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            container.outbox.drain(api(), auth())
            sync.recordSuccess(SyncDomain.OUTBOX, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.OUTBOX, at, e.message)
        }
    }

    /** Is the Dell running a build this app can actually use? */
    private suspend fun checkServer() {
        val missing =
            runCatching { ServerFeatures.missing(api().selfState(auth()).servedRoutes) }.getOrDefault(emptyList())
        _state.value = _state.value.copy(serverMissing = missing)
    }

    private suspend fun render(now: ZonedDateTime) {
        val commitments = Headlines.upcoming(slots, reminders, deadlines, now)
        val rows = buildRows(commitments, now)
        val alerts = buildAlerts(now)
        val statusRows = runCatching { container.database.syncStateDao().all() }.getOrDefault(emptyList())
        val pending = runCatching { container.outbox.pendingCount() }.getOrDefault(0)
        _state.value =
            _state.value.copy(
                kicker = Headlines.kicker(now, place),
                headline = Headlines.compose(commitments, now, place),
                alerts = alerts,
                rows = rows,
                jarvisLine = Headlines.jarvisLine(log, now, logHeardAt),
                money = money,
                messages = messages,
                status =
                    ConnectionStatus.from(
                        rows = statusRows,
                        domains = listOf(SyncDomain.TASKS, SyncDomain.LEARNING),
                        hasLocalData = slots.isNotEmpty() || tasks.isNotEmpty() || reminders.isNotEmpty(),
                        pendingWrites = pending,
                    ),
            )
    }

    /**
     * Today: reminders and deadlines inside the day, every pending task, and
     * the next fixed commitment even when it is not today — "Mon · COSC 434"
     * on a Sunday is the answer to "what's next", not clutter.
     */
    private fun buildRows(commitments: List<Commitment>, now: ZonedDateTime): List<Row> {
        val endOfDay = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        val today = commitments.filter { it.start.isBefore(endOfDay) && it.kind != Commitment.Kind.CLASS }
        val todaysClasses = commitments.filter { it.kind == Commitment.Kind.CLASS && it.start.isBefore(endOfDay) }
        val nextClass = commitments.firstOrNull { it.kind == Commitment.Kind.CLASS }
        val nextDeadline = commitments.firstOrNull { it.kind == Commitment.Kind.DEADLINE && !it.start.isBefore(endOfDay) }
        val fixed = (today + todaysClasses + listOfNotNull(nextClass, nextDeadline)).distinct()
        val rows = mutableListOf<Row>()
        for (c in fixed.sortedBy { it.start }) {
            val chip = Headlines.dayChip(c.start, now)
            rows +=
                Row(
                    id = "${c.kind}:${c.title}:${c.start.toEpochSecond()}",
                    time = chip.ifEmpty { Headlines.clock(c.start, now) },
                    title = c.title,
                    meta =
                        when (c.kind) {
                            Commitment.Kind.CLASS ->
                                listOfNotNull(c.venue, c.end?.let { "${Headlines.clock(c.start, now)}–${Headlines.clock(it, now)}" })
                                    .joinToString(" · ")
                            Commitment.Kind.DEADLINE -> if (chip.isEmpty()) "" else Headlines.clock(c.start, now)
                            Commitment.Kind.REMINDER -> if (chip.isEmpty()) "" else Headlines.clock(c.start, now)
                        },
                    pill =
                        when (c.kind) {
                            Commitment.Kind.REMINDER -> "reminder"
                            Commitment.Kind.DEADLINE -> "due"
                            Commitment.Kind.CLASS -> ""
                        },
                    fixed = true,
                    at = c.start,
                )
        }
        for (t in tasks) {
            rows += Row(id = t.id, time = "", title = t.title, meta = t.detail.orEmpty(), pill = "", fixed = false, at = null)
        }
        // Timed things first in clock order; untimed tasks after them.
        return rows.sortedWith(compareBy<Row> { it.at == null }.thenBy { it.at })
    }

    private fun buildAlerts(now: ZonedDateTime): List<Alert> {
        val entries = log ?: return emptyList()
        return entries
            .filter { it.spoke && it.response == null && it.id !in dismissed }
            .filter { entry ->
                runCatching { java.time.OffsetDateTime.parse(entry.at).atZoneSameInstant(now.zone).toLocalDate() == now.toLocalDate() }
                    .getOrDefault(false)
            }
            .map { entry ->
                Alert(
                    id = entry.id,
                    action = entry.action,
                    title = ALERT_TITLES[entry.action] ?: entry.action.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() },
                    detail = entry.reasons.joinToString("; ").replaceFirstChar { it.uppercase() },
                    warn = entry.action in WARN_ACTIONS,
                )
            }
    }

    /**
     * Dismiss an alert. Three dismissals of the same rule disable it: the
     * third is sent as `stop_this`, which the gates honour for a month.
     */
    fun dismiss(alert: Alert) {
        dismissed = dismissed + alert.id
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id })
        viewModelScope.launch {
            val count = container.sensors.recordDismissal(alert.action)
            val response = if (count >= DISMISSALS_TO_STOP) "stop_this" else "dismissed"
            runCatching { api().nudgeFeedback(auth(), alert.id, NudgeFeedbackIn(response)) }
            _state.value =
                _state.value.copy(
                    toast =
                        if (response == "stop_this") "Stopped. Jarvis won't say that again for a month."
                        else "Dismissed. ${words(DISMISSALS_TO_STOP - count)} more and it stops."
                )
        }
    }

    /** Tick a task off. Written to Room first, sent through the outbox second. */
    fun completeTask(id: String) {
        tasks = tasks.filterNot { it.id == id }
        _state.value = _state.value.copy(rows = _state.value.rows.filterNot { it.id == id })
        viewModelScope.launch {
            runCatching { container.database.taskDao().setStatus(id, "done") }
            container.outbox.queueTaskComplete(id)
            drainOutbox()
            render(ZonedDateTime.now())
        }
    }

    fun clearToast() {
        _state.value = _state.value.copy(toast = null)
    }

    private fun words(n: Int): String = when (n) { 1 -> "One"; 2 -> "Two"; else -> n.toString() }

    private companion object {
        const val DISMISSALS_TO_STOP = 3

        /** One fixed line per action — the same wording the server pushes. */
        val ALERT_TITLES =
            mapOf(
                "LEAVE_FOR_CLASS" to "Time to leave",
                "SURFACE_COMMITMENT" to "You said you'd do this",
                "CHARGE_NOW" to "Charge before you leave",
                "UNUSUAL_DRAIN" to "Battery draining faster than usual",
                "UNPLUG" to "Unplug",
                "TAKE_A_BREAK" to "Two hours on the screen",
                "FINANCIAL_WARNING" to "Money",
            )
        val WARN_ACTIONS = setOf("CHARGE_NOW", "UNUSUAL_DRAIN", "FINANCIAL_WARNING", "LEAVE_FOR_CLASS")
    }
}
