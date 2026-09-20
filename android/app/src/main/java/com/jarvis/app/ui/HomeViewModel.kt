package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.SyncDomain
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.remote.NudgeFeedbackIn
import com.jarvis.app.data.remote.ProfileUpdate
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.NudgeNotifier
import com.jarvis.app.notifications.ReminderSyncWorker
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One line in a list: a task that ticks, or a commitment that does not. */
data class Row(
    val id: String,
    /** "11:00", or "" when there is nothing to say. */
    val time: String,
    /** "MONDAY" on the first row of a new day in UPCOMING; "" otherwise. */
    val dayHeader: String = "",
    val title: String,
    /** "SRP R403 · 13:00–16:00" */
    val meta: String,
    /** "reminder" / "due" / "", the pill after the title. */
    val pill: String,
    /** A commitment renders with a diamond and cannot be ticked. */
    val fixed: Boolean,
    val at: ZonedDateTime?,
    /** From the routine — a hollow diamond. */
    val routine: Boolean = false,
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
    val battery: BatteryReading? = null,
    val headline: Headline? = null,
    val alerts: List<Alert> = emptyList(),
    /** The next few commitments across the week, soonest first. */
    val upcoming: List<Row> = emptyList(),
    /** Today's remaining reminders and deadlines, and every pending task. */
    val today: List<Row> = emptyList(),
    val jarvisLine: String = "",
    /** The position and the pace, from the ledger on the phone. */
    val money: MoneySummary? = null,
    /** Today's messages a rule found worth a line. */
    val messages: List<ImportantMessageDto> = emptyList(),
    /** What Jarvis can currently do, and how stale what it is showing is. */
    val status: ConnectionStatus =
        ConnectionStatus(Reachability.OFFLINE, staleForMillis = null, pendingWrites = 0),
    /** Expected server routes this Dell does not serve. Empty is healthy. */
    val serverMissing: List<String> = emptyList(),
    val needsToken: Boolean = false,
    /** A short line to show for a moment — "Dismissed. Two more and it stops." */
    val toast: String? = null,
)

/**
 * The one screen, served from the phone first and the Dell second (v5).
 *
 * Everything on it — the headline, the lists, the alerts, the money, the
 * one line about Jarvis — is read from Room and the phone's own decision
 * log, so it is complete with the Dell switched off. The network is a
 * refresh source: tasks, the timetable and the reminder window are pulled
 * when it is there, and the messages section needs it. No model anywhere.
 */
class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state

    private var slots: List<CachedSlot> = emptyList()
    private var deadlines: List<CachedAssessment> = emptyList()
    private var reminders: List<ReminderEventEntity> = emptyList()
    private var tasks: List<CachedTask> = emptyList()
    private var decisions: List<DecisionRow> = emptyList()
    private var money: MoneySummary? = null
    private var messages: List<ImportantMessageDto> = emptyList()
    private var dismissed: Set<String> = emptySet()
    private var place: String? = null
    private var battery: BatteryReading? = null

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
        val db = container.database
        val nowMs = now.toInstant().toEpochMilli()
        slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        deadlines = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())
        reminders =
            runCatching { db.reminderDao().upcoming(nowMs) }.getOrDefault(emptyList()).distinctBy { it.title to it.fireAt }
        tasks = runCatching { db.taskDao().pending() }.getOrDefault(emptyList())
        decisions = runCatching { db.decisionDao().since(now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        val seen = runCatching { container.sensors.lastPlace.first() }.getOrNull()
        place = seen?.takeIf { nowMs - it.second < 45 * 60_000L }?.first
        battery = runCatching { container.sensors.lastReading.first() }.getOrNull()?.takeIf { nowMs - it.atMillis < 60 * 60_000L }
        money =
            if (runCatching { container.sensors.isEnabled(Sensor.MPESA) }.getOrDefault(false)) {
                val ledger = runCatching { db.ledgerDao().since(nowMs - 60L * 24 * 60 * 60_000L) }.getOrDefault(emptyList())
                if (ledger.isEmpty()) null else Money.summary(ledger, now, container.sensors.budgets.first())
            } else null
    }

    private suspend fun refresh(now: ZonedDateTime) {
        val token = container.settings.token.first()
        if (token.isBlank()) {
            _state.value = _state.value.copy(needsToken = true)
            return
        }
        _state.value = _state.value.copy(needsToken = false)
        ReminderSyncWorker.enqueue(container.appContext)
        ensureTimezone()
        drainOutbox()
        syncTasks()
        syncMessages()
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
            if (profile.tz.isNullOrBlank()) api().saveProfile(auth(), ProfileUpdate(tz = ZoneId.systemDefault().id))
        }
    }

    private suspend fun syncTasks() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            val rows = api().listTasks(auth()).map { CachedTask(id = it.id, title = it.title, detail = it.detail, status = it.status, seenAt = at) }
            container.database.taskDao().replaceAll(rows)
            sync.recordSuccess(SyncDomain.TASKS, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.TASKS, at, e.message)
        }
    }

    private suspend fun syncMessages() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            messages = if (container.sensors.isEnabled(Sensor.MESSAGES)) api().importantMessages(auth()) else emptyList()
            sync.recordSuccess(SyncDomain.LEARNING, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.LEARNING, at, e.message)
        }
    }

    private suspend fun drainOutbox() {
        val sync = container.database.syncStateDao()
        val at = System.currentTimeMillis()
        try {
            val api = api()
            val auth = auth()
            container.outbox.drain(api, auth)
            SensorWorker.syncDecisions(container, api, auth)
            sync.recordSuccess(SyncDomain.OUTBOX, at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sync.recordFailure(SyncDomain.OUTBOX, at, e.message)
        }
    }

    /** Is the Dell running a build this app can actually use? */
    private suspend fun checkServer() {
        val missing = runCatching { ServerFeatures.missing(api().selfState(auth()).servedRoutes) }.getOrDefault(emptyList())
        _state.value = _state.value.copy(serverMissing = missing)
    }

    private suspend fun render(now: ZonedDateTime) {
        val routine = container.sensors.routine.first()
        val commitments = Headlines.upcoming(slots, reminders, deadlines, now, routine)
        val statusRows = runCatching { container.database.syncStateDao().all() }.getOrDefault(emptyList())
        val pending = runCatching { container.outbox.pendingCount() }.getOrDefault(0)
        _state.value =
            _state.value.copy(
                kicker = Headlines.kicker(now, place),
                battery = battery,
                headline = Headlines.compose(commitments, now, place),
                alerts = buildAlerts(),
                upcoming = upcomingRows(commitments, now),
                today = todayRows(commitments, now),
                jarvisLine = Headlines.jarvisLineLocal(decisions, now),
                money = money,
                messages = messages,
                status =
                    ConnectionStatus.from(
                        rows = statusRows,
                        domains = listOf(SyncDomain.TASKS, SyncDomain.OUTBOX),
                        hasLocalData = slots.isNotEmpty() || tasks.isNotEmpty() || reminders.isNotEmpty(),
                        pendingWrites = pending,
                    ),
            )
    }

    private fun row(c: Commitment, now: ZonedDateTime, withDay: Boolean): Row {
        return Row(
            id = "${c.kind}:${c.title}:${c.start.toEpochSecond()}",
            time = Headlines.clock(c.start, now),
            title = c.title,
            meta =
                when (c.kind) {
                    Commitment.Kind.CLASS ->
                        listOfNotNull(c.venue, c.end?.let { "until ${Headlines.clock(it, now)}" }).joinToString(" · ")
                    Commitment.Kind.ROUTINE ->
                        listOfNotNull(
                                c.end?.let { "until ${Headlines.clock(it, now)}" },
                                c.venue?.lowercase()?.replace('_', ' '),
                                c.note,
                            )
                            .joinToString(" · ")
                    else -> ""
                },
            pill =
                when (c.kind) {
                    Commitment.Kind.REMINDER -> "reminder"
                    Commitment.Kind.DEADLINE -> "due"
                    Commitment.Kind.CLASS, Commitment.Kind.ROUTINE -> ""
                },
            fixed = true,
            at = c.start,
            routine = c.kind == Commitment.Kind.ROUTINE,
        )
    }

    /**
     * Tomorrow and the days after, grouped under a day header: tomorrow in
     * full (classes, reminders, deadlines and the routine), the rest of the
     * week's classes, reminders and deadlines. Routine repeats daily and would
     * drown the week, so it is shown for tomorrow only.
     */
    private fun upcomingRows(commitments: List<Commitment>, now: ZonedDateTime): List<Row> {
        val tomorrow = now.toLocalDate().plusDays(1)
        val weekOut = now.plusDays(7)
        val ahead =
            commitments.filter { c ->
                val day = c.start.withZoneSameInstant(now.zone).toLocalDate()
                !day.isBefore(tomorrow) && c.start.isBefore(weekOut) && (c.kind != Commitment.Kind.ROUTINE || day == tomorrow)
            }
        val out = mutableListOf<Row>()
        var lastDay: java.time.LocalDate? = null
        for (c in ahead.take(14)) {
            val day = c.start.withZoneSameInstant(now.zone).toLocalDate()
            val header =
                if (day != lastDay) {
                    if (day == tomorrow) "TOMORROW" else day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH).uppercase()
                } else ""
            lastDay = day
            out += row(c, now, withDay = true).copy(dayHeader = header)
        }
        return out
    }

    /** What is left of today: reminders, deadlines and classes still to come, then every pending task. */
    private fun todayRows(commitments: List<Commitment>, now: ZonedDateTime): List<Row> {
        val endOfDay = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        val rows = commitments.filter { it.start.isBefore(endOfDay) }.map { row(it, now, withDay = false) }.toMutableList()
        for (t in tasks) rows += Row(id = t.id, time = "", title = t.title, meta = t.detail.orEmpty(), pill = "", fixed = false, at = null)
        return rows.sortedWith(compareBy<Row> { it.at == null }.thenBy { it.at })
    }

    private fun buildAlerts(): List<Alert> =
        decisions
            .filter { it.spoke && it.response == null && it.id !in dismissed }
            .map { d ->
                Alert(
                    id = d.id,
                    action = d.action,
                    title = NudgeNotifier.TITLES[d.action] ?: d.action.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() },
                    detail = d.reasons.split('\n').filter { it.isNotBlank() }.joinToString("; ").replaceFirstChar { it.uppercase() },
                    warn = d.action in WARN_ACTIONS || d.urgent,
                )
            }

    /**
     * Dismiss an alert. Three dismissals of the same rule disable it: the
     * third is recorded as `stop_this`, which the gates honour for a month.
     */
    fun dismiss(alert: Alert) {
        dismissed = dismissed + alert.id
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id })
        viewModelScope.launch {
            val count = container.sensors.recordDismissal(alert.action)
            val nag = alert.action in com.jarvis.app.sensors.LocalJarvis.NAG_ACTIONS
            val response = if (count >= DISMISSALS_TO_STOP && !nag) "stop_this" else "dismissed"
            runCatching { container.database.decisionDao().respond(alert.id, response) }
            runCatching {
                val api = api()
                val auth = auth()
                SensorWorker.syncDecisions(container, api, auth)
                api.nudgeFeedback(auth, alert.id, NudgeFeedbackIn(response))
            }
            _state.value =
                _state.value.copy(
                    toast =
                        when {
                            response == "stop_this" -> "Stopped. Jarvis won't say that again for a month."
                            nag -> "Not now. It comes back while it still holds — turn nags off behind the gear."
                            else -> "Dismissed. ${words(DISMISSALS_TO_STOP - count)} more and it stops."
                        }
                )
        }
    }

    /** Tick a task off. Written to Room first, sent through the outbox second. */
    fun completeTask(id: String) {
        tasks = tasks.filterNot { it.id == id }
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == id })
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
        val WARN_ACTIONS = setOf("CHARGE_NOW", "UNUSUAL_DRAIN", "FINANCIAL_WARNING", "LEAVE_FOR_CLASS")
    }
}
