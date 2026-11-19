package com.jarvis.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.brain.Activity
import com.jarvis.app.brain.Assessment
import com.jarvis.app.brain.ClassState
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.ExerciseLine
import com.jarvis.app.brain.Guidance
import com.jarvis.app.brain.GymSession
import com.jarvis.app.brain.Intervention
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.InterventionEngine
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.PlaceResolver
import com.jarvis.app.brain.RoutineEngine
import com.jarvis.app.brain.ScheduleEngine
import com.jarvis.app.brain.Urgency
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.PlaceCandidateRow
import com.jarvis.app.data.local.SyncDomain
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.remote.NudgeFeedbackIn
import com.jarvis.app.data.remote.ProfileUpdate
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.InterventionReceiver
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.notifications.NudgeNotifier
import com.jarvis.app.notifications.ReminderSyncWorker
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** One line on a timeline: a task that ticks, or a commitment that does not. */
data class Row(
    val id: String,
    /** "11:00" today and tomorrow, "Wed" further out, "" for a task. */
    val time: String,
    val title: String,
    /** "SRP R403 · until 16:00" */
    val meta: String,
    /** "reminder" / "due" / "leave by 12:25" / "", the pill after the title. */
    val pill: String,
    /** A commitment renders with a dot and cannot be ticked; a task gets a box. */
    val fixed: Boolean,
    val at: ZonedDateTime?,
    /** From the routine — a hollow dot. */
    val routine: Boolean = false,
    /** Happening now — the coral dot. */
    val live: Boolean = false,
    /** The gym row carries the day's workout; the lines are the checklist. */
    val exercises: List<ExerciseLine> = emptyList(),
    /** "3/6" for the gym row. */
    val progress: String = "",
    /** A reminder's row id in Room — the one thing on the screen he can take back. */
    val reminderId: String? = null,
    /** A task's id — the thing he can tick, or skip with a reason. */
    val taskId: String? = null,
    /** A proposal (an event read off a group) — shown as "maybe" until he adds it. */
    val tentative: Boolean = false,
    /** A class's occurrence id ("class:COSC 434:2026-09-28"): a long press says skip, off, here, or was there. */
    val classId: String? = null,
    /** Its unit and day, for "it's cancelled". */
    val classUnit: String? = null,
    val classDate: String? = null,
    /** A CAT, an assignment, a project: ticked when handed in, held to set its due date. */
    val coursework: Boolean = false,
    /** Where a task happens, as its tag ("ONLINE", "IN TOWN"); blank for anywhere ([com.jarvis.app.brain.TaskWhere]). */
    val where: String = "",
    /** When it ends, for TODAY's day strip (the redesign, 2026-10-14). */
    val end: ZonedDateTime? = null,
    /** Coursework with no date but a day named in it ("Monday"): that day worked out in code, and the word, to confirm (roadmap M2). */
    val inferred: Pair<java.time.LocalDate, String>? = null,
    /** A task read off a message: the chat, who, when, and the words — shown when he taps it (2026-10-27). */
    val origin: String? = null,
    /** Its id in [com.jarvis.app.ui.Resolve] ("class:COSC 428:2026-10-28", "reminder:<row>", "routine:gym:2026-10-29"). */
    val rid: String? = null,
    /** Where it stands (step 4, Brian's spec §5): confirmed, predicted, unconfirmed, done, cancelled. */
    val status: com.jarvis.app.ui.CommitStatus? = null,
    /** A task's checklist (Checklists, by title): the steps its card ticks and adds to (Tasks redesign, 2026-10-29). */
    val steps: List<com.jarvis.app.capture.Checklists.Item> = emptyList(),
)

/** WEEK's classes (the redesign, 2026-10-14): a day of them, and each class with how often he made that unit. */
data class WeekClassDay(val label: String, val today: Boolean, val classes: List<WeekClass>, val note: String = "")

data class WeekClass(val time: String, val unit: String, val venue: String, val went: Int, val of: Int, val clash: Boolean = false, val status: String = "", /** A personal or club event from a chat, not a class: listed under EVENTS (2026-10-27). */ val event: Boolean = false)

/**
 * One message Jarvis read, as the HEARD section shows it. HEARD is the log, not a second
 * place to decide: [outcome] says what became of the word ("on your home", "accepted",
 * "replaced", "expired"), and the card itself is where he answers it.
 */
data class Heard(
    val id: String,
    val kind: String,
    val summary: String,
    val source: String,
    val time: String,
    val text: String,
    val via: String,
    val outcome: String = "",
    /** The kind a model read it as, while its reading waits for his answer or after he gave one (roadmap M1); "" for the rules'. */
    val readAs: String = "",
    /** What he said of that reading: "right", "not useful", "a question to me", "not a task"; "" while unanswered. */
    val answered: String = "",
)

/** When he last marked each person in INBOX done. */
private const val INBOX_PREFS = "skye_inbox"

/**
 * Someone waiting on him (the redesign's INBOX, 2026-10-14): their asks since he last marked them done, his reading of
 * them when a model made one ([reading], shown with ≈), and their own words, cut short.
 */
data class Person(
    val key: String,
    val name: String,
    val count: Int,
    /** "10:18", or "YESTERDAY". */
    val last: String,
    val yesterday: Boolean,
    val reading: String,
    val quotes: List<String>,
    /** The chat a reply goes to. */
    val chat: String,
    val lastAt: Long,
    /** The app the chat is in, so a tap opens it (redesign v2). */
    val pkg: String? = null,
)

/** The watch at a glance: chosen, linked, what it reads. */
data class WatchTile(val chosen: Boolean = false, val linked: Boolean = false, val battery: Int? = null, val hr: Int? = null, val canLink: Boolean = false)

/** Where Jarvis thinks he is, and how sure. */
data class PlaceTile(val place: String? = null, val accuracyM: Int? = null, val basis: String = "")

/** The countdown ring on the NOW panel: how much of the wait (or the class) is gone. */
data class Ring(val progress: Float, val value: String, val unit: String)

/** A card above the lists: a signal-derived nudge, or an intervention with its answers. */
data class Alert(
    val id: String,
    val action: String,
    val title: String,
    val detail: String,
    val warn: Boolean,
    /** Set on an intervention: the buttons under the card. */
    val actions: List<InterventionAction> = emptyList(),
    val intervention: Boolean = false,
    /** How loud: a change he must act on soon is shown open at the top of both pages, never folded. */
    val urgency: Urgency = Urgency.NORMAL,
    /** Why it is here and this loud ([com.jarvis.app.brain.Consequence]): for "why", never the message. */
    val why: List<String> = emptyList(),
) {
    /** A timetable change he must act on soon: open under the ring, on HOME and on the JARVIS page. */
    val pressing: Boolean
        get() = intervention && action == Intervention.TYPE_CHANGE && urgency >= Urgency.HIGH
}

/** A class or event that is off today: what, when it would have been, and the accepted change Undo takes back. */
data class Cancelled(val title: String, val time: String, val changeId: Long, val byHim: Boolean, val end: String = "", val venue: String = "")

/** A Wi-Fi the phone has dwelt on, waiting for one tap to be a place. */
data class NewPlace(val ssid: String, val minutes: Long, val hasFix: Boolean)

data class HomeUiState(
    /** "15:22" — the clock at the edge of the rail. */
    val clock: String = "",
    /** HOME's telemetry line: weather, rain, steps, money, last night (2026-10-08). */
    val telemetry: String = "",
    /** READINGS on the JARVIS page: weather, body, phone, money, now. */
    val readings: List<Reading> = emptyList(),
    /** PREDICTED: what the learning expects, with how sure. */
    val predictions: List<Reading> = emptyList(),
    /** THIS WEEK: the classes Jarvis expects, day by day. */
    val weekAhead: List<WeekDay> = emptyList(),
    /** "TUE 06 OCT · HOSTEL · GETTING READY" — the rail's line under it ([Headlines.kicker]). */
    val kicker: String = "",
    val battery: BatteryReading? = null,
    /** Live heart rate off the watch, for the top telemetry when it is reading. */
    val watchHr: Int? = null,
    /** The card at the top: what is happening or what is next. */
    val nextUp: NextUp? = null,
    val alerts: List<Alert> = emptyList(),
    val newPlace: NewPlace? = null,
    /** What is left of today, in order, then every pending task. */
    val today: List<Row> = emptyList(),
    /** Tasks read off a message he has kept: no longer asked about on HOME (2026-10-28). */
    val keptTasks: Set<String> = emptySet(),
    /** "Missed COSC 434 — it started at 13:00." The outcome, once there is one. */
    val todayNote: String = "",
    /** Tomorrow's classes, reminders, deadlines, gym and revision. */
    val tomorrow: List<Row> = emptyList(),
    /** "up at 05:45" — what tomorrow's first thing asks of tonight. */
    val tomorrowNote: String = "",
    /** The nearest few deadlines and reminders beyond tomorrow; the rest are counted. */
    val ahead: List<Row> = emptyList(),
    /** How many more there are past the few shown, so AHEAD never becomes a wall. */
    val aheadMore: Int = 0,
    val jarvisLine: String = "",
    /** What Jarvis reads you as doing right now — an inference, shown only when it is worth saying. */
    val readLine: String = "",
    /** The position and the pace, from the ledger on the phone. */
    val money: MoneySummary? = null,
    /** MONEY's four weeks: his usual day, when and where it goes, and tips with their numbers (2026-10-28). */
    val moneyInsight: com.jarvis.app.sensors.MoneyInsight? = null,
    /** Skye's recommendations, placed (spec §8): the critical ones for HOME, the rest per tab for its Comms Line. */
    val recs: com.jarvis.app.brain.Recommendations.Placed? = null,
    /** The one optimal day (2026-11-15): every task placed, the few things that matter for NEEDS YOU and the circle, and the skipped-slot questions. */
    val oneDay: OneDay = OneDay.EMPTY,
    /** What Skye did today, newest first, in her words ([com.jarvis.app.brain.SkyeLog]). */
    val skyeLog: List<com.jarvis.app.brain.SkyeLog.Entry> = emptyList(),
    /** The morning's headlines, for HOME's news line (2026-10-29). */
    val news: List<com.jarvis.app.ai.NewsBrief.Line> = emptyList(),
    /** The band line under each budget bar — the same words the notification used. */
    val moneyDayLine: String = "",
    val moneyWeekLine: String = "",
    /** How long what he has lasts at his own pace ([com.jarvis.app.sensors.Money.runway]) — a forecast. */
    val moneyRunwayLine: String = "",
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
    /** The calendar occurrence the toast can put back ("Undo"), while it shows (2026-10-19). */
    val undoDrop: String? = null,
    /** What Jarvis read in the groups today: confirmations, events, changes, tasks, questions for him. */
    val heard: List<Heard> = emptyList(),
    val watch: WatchTile = WatchTile(),
    val placeTile: PlaceTile = PlaceTile(),
    val ring: Ring? = null,
    /** Today's classes and events that are off, each with the change Undo takes back (roadmap M2). */
    val cancelledToday: List<Cancelled> = emptyList(),
    /** What the watchdog could not fix by itself, as (check, what is wrong) — for the SYSTEMS card. */
    val health: List<Pair<String, String>> = emptyList(),
    /** Sunday evening: the week just gone, as one line and the review under it ([com.jarvis.app.brain.WeeklyReview]). */
    val week: WeekCard? = null,
    /** The places he can say he is at: the usual ones and his own (2026-09-28: "adjust where I am"). */
    val knownPlaces: List<String> = emptyList(),
    /** What his choices are costing him this week, measured ([com.jarvis.app.brain.Costs]). */
    val costs: List<com.jarvis.app.brain.Costs.Line> = emptyList(),
    /** The CATs, assignments and projects open, dated or not (2026-09-29): nowhere else they sink. */
    val coursework: List<Row> = emptyList(),
    /** HOME's line for them: "2 CATS OPEN · COSC 435 · COSC 434". */
    val courseworkLine: String = "",
    /** Two things in his next three days that cannot both happen ([com.jarvis.app.brain.Collisions]): at most one, a card with no push. */
    val collision: com.jarvis.app.brain.Collisions.Collision? = null,
    /** What the map calls where he is, while none of his places does ([com.jarvis.app.places.PlaceNamer]): "where are you?"'s first answer. */
    val hereLabel: String = "",
    /** An hour or more somewhere none of his places is (2026-10-29, Brian: "if it can't get the precise place ask … if you
     *  are there for like an hour or more"): HOME asks once, naming what the map calls it. */
    val askWhere: Boolean = false,
    /** What the free time could be used for ([com.jarvis.app.brain.DayOptimizer]), as TODAY rows: "suggested", tap to take. */
    val suggestions: List<Row> = emptyList(),
    /** What Skye asks him now, one at a time (Questions, 2026-10-13: "should be asked by Jarvis"). */
    val question: com.jarvis.app.brain.Questions.Question? = null,
    /** The morning or weekly brief, shown as a sheet that opens by itself once (2026-10-22: "show it like the need you pop up"). */
    val brief: BriefCard? = null,
    /** Today's brief, opened on TODAY at any hour (null while folded). */
    val briefToday: BriefCard? = null,
    /** "Free till 17:40", while he is in a free stretch. */
    val freeLine: String = "",
    /** The BODY page: the watch and the phone, as numbers. */
    val body: Body = Body(),
    /** INBOX: the people waiting on him, newest first. */
    val waiting: List<Person> = emptyList(),
    /** WEEK: today to Saturday, class by class. */
    val weekClasses: List<WeekClassDay> = emptyList(),
    /** DUE THIS WEEK on WEEK (step 4): open tasks and coursework due by Saturday, as (day, title, source). */
    val weekDue: List<Triple<String, String, String>> = emptyList(),
    /** COMING UP on WEEK (2026-11-05): past Saturday, his calendar's events and dated coursework, as (date, title, detail). */
    val comingUp: List<Triple<String, String, String>> = emptyList(),
    /** MONEY (redesign 2026-11-19): this month's M-Pesa ledger, oldest first, and his labels for it. */
    val ledgerMonth: List<com.jarvis.app.data.local.LedgerRow> = emptyList(),
    val moneyBook: com.jarvis.app.sensors.MoneyLabels.Book = com.jarvis.app.sensors.MoneyLabels.Book(),
    /** TASKS' calendar (redesign 2026-11-19): this month and the next three weeks, day by day, from what Skye knows. */
    val calendar: Map<java.time.LocalDate, List<CalItem>> = emptyMap(),
    /** Today's free stretches from now to bed ([com.jarvis.app.ai.Advisor.freeWindows]): DAY's gaps and quick add's suggestion. */
    val freeGaps: List<Pair<java.time.ZonedDateTime, java.time.ZonedDateTime>> = emptyList(),
    /** HOME under the ring: "13:00 COSC 435" and its leave time, the thing after what is now. */
    val thenAt: String = "",
    val thenLeave: String = "",
    /** TASKS' progress strip: today's ring, the week's dots, his level ([com.jarvis.app.brain.TaskProgress], 2026-11-15). */
    val progress: com.jarvis.app.brain.TaskProgress.Ui? = null,
)

/** The body and the devices, at a glance (2026-10-08): the BODY page's tiles. */
data class Body(
    val steps: Int? = null,
    val stepsGoal: Int = 10_000,
    val heartRate: Int? = null,
    /** "4 min ago". */
    val heartAge: String = "",
    /** Today's pulse range from the watch's log, and his usual sitting pulse. */
    val pulseMin: Int? = null,
    val pulseMax: Int? = null,
    val sitting: Int? = null,
    /** Last night, structured for the sleep bar: bed and wake as minutes after 20:00 the evening before, its source. */
    val sleepFrom: Int? = null,
    val sleepTo: Int? = null,
    val sleepBed: String = "",
    val sleepWake: String = "",
    val sleepSource: String = "",
    /** "Late and short", "On time", "Still up at 03:47": last night against a healthy one ([com.jarvis.app.brain.SleepCard]). */
    val sleepVerdict: String = "",
    /** "LAST NIGHT", or "TONIGHT" while he has not slept yet. */
    val sleepTitle: String = "LAST NIGHT",
    /** What Skye recommends today, most pressing first ([com.jarvis.app.brain.Coach]). */
    val coach: List<String> = emptyList(),
    /** "08:30": the wake to set an alarm for, when he is still up and none is set for it. */
    val coachAlarm: String = "",
    /** "Asleep 2h59 after 23:00 · 5h40 of 7 h", or the newest night named by its day when last night has no reading. */
    val sleepNote: String = "",
    /** "today 77–108 · 8 readings", from the watch's own pulse log. */
    val heartDay: String = "",
    /** "6h10" last night. */
    val slept: String = "",
    /** "23:45 → 05:45" tonight. */
    val tonight: String = "",
    val watchLinked: Boolean = false,
    val watchBattery: Int? = null,
    val phoneBattery: Int? = null,
    val charging: Boolean = false,
    /** "2h41" screen today. */
    val screen: String = "",
    val place: String = "",
    /** "22° drizzle · rain 60%". */
    val weather: String = "",
    /** "watch 1,920 · phone 2,310": how each counter saw the day (2026-10-09). */
    val stepsSplit: String = "",
    /** "00:40 → 05:45 · watch": last night, and which sensor said so. */
    val sleptLine: String = "",
    /** "sitting ~74". */
    val resting: String = "",
    /** "seen 14:20" when the watch is not linked. */
    val watchSeen: String = "",
    /** "23°" and "drizzle · rain 84% · 3 h", for a tile that does not cut the word off. */
    val temp: String = "",
    val sky: String = "",
    /** What the sky is doing now, for the icon (2026-10-15, Brian: "make it actually show what's happening"). */
    val skyKind: String = "",
    /** How old the pulse is, in minutes (the UI brief §4b: "now" only under 10); null with no reading today. */
    val heartMinutes: Long? = null,
    /** With no pulse today: the last one there was, "Last 89 bpm · 10h ago". */
    val lastPulse: String = "",
    /** Steps the watch counted today: 0 or null with steps from the phone alone says "phone only". */
    val watchSteps: Int? = null,
    /** When the watch last sent anything, in minutes, for BODY's header ("SYNCED 5M"). */
    val watchSyncedMinutes: Long? = null,
    /** The chance of rain today, when it is worth a drop on the icon. */
    val rainToday: Int? = null,
    /** BODY's last seven days, oldest first, today last (redesign 2026-11-19): only what was read, never filled in. */
    val week: List<BodyDay> = emptyList(),
    /** Today's session when today is a gym day ([com.jarvis.app.sensors.Workout]), with his ticks. */
    val gym: GymToday? = null,
    /** Today's pulse readings from the watch's log, oldest first, for the HEART tile's line. */
    val pulseLine: List<Int> = emptyList(),
)

/** One day on BODY's week strip: the night that ended that morning, the day's steps, whether he trained. */
data class BodyDay(
    val date: java.time.LocalDate,
    /** "T". */
    val letter: String,
    /** "THU 19 NOV", "THU 19 NOV · TODAY". */
    val full: String,
    /** Bed and wake as minutes after 20:00 the evening before; null with no night read. */
    val bedMin: Int? = null,
    val wakeMin: Int? = null,
    val sleptMin: Int? = null,
    /** "02:34 → 09:48". */
    val range: String = "",
    /** Steps both counters saw; null when neither kept that day. */
    val steps: Int? = null,
    /** "done", "planned" (today, not yet) or "" (no session). */
    val gym: String = "",
    val today: Boolean = false,
)

/** Today's gym session as BODY's card shows it. */
data class GymToday(
    val name: String,
    /** "16:45", or "" when the plan has no block for it today. */
    val at: String,
    val moves: List<GymMove>,
) {
    val done: Int get() = moves.count { it.done }
}

/**
 * One thing on a day of TASKS' calendar. [kind]: "school" (a class), "event" (his calendar, a chat's event), "health"
 * (the gym), "task" (a due date), "holiday". [time] is "" for a due date or an all-day thing.
 */
data class CalItem(
    val time: String,
    val end: String,
    val title: String,
    val kind: String,
    val detail: String = "",
    val cancelled: Boolean = false,
)

data class GymMove(val name: String, val target: String, val done: Boolean, val skipped: Boolean)

/** The week in one line ("Classes 9/10 · Gym 2/3 · …"), the review a tap under it, and the week ahead. */
data class WeekCard(val headline: String, val lines: List<String>, val ahead: List<String> = emptyList())

/**
 * A brief to read (2026-10-22): the morning one from waking till noon, the weekly one from Saturday evening through
 * Sunday. [by] is who wrote it — "p4", "gemma", or "skye" for the phone's own lines; [popped] once it has opened by itself.
 */
data class BriefCard(val id: String, val title: String, val text: String, val by: String, val popped: Boolean)

/**
 * The one screen, rendered from [JarvisContext] (pre-LLM upgrade §1, §7).
 *
 * The view model reads the same context the worker decides from, so the
 * card at the top, the class row's pill and the notification in the shade
 * all say the same thing. The network is a refresh source: tasks, the
 * timetable and the reminder window are pulled when it is there, and the
 * messages section needs it. No model anywhere.
 */
class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state

    private var ctx: JarvisContext? = null
    private var decisions: List<DecisionRow> = emptyList()
    private var messages: List<ImportantMessageDto> = emptyList()
    /**
     * What he waved off, kept across restarts (repair notes M3, 2026-10-08: an in-memory set, so a
     * dismissed alert came back the next time the process started). Ids carry their day; two days on
     * they are let go.
     */
    private var dismissed: Set<String> = DismissedBook.load(container.appContext)
    private var candidates: List<PlaceCandidateRow> = emptyList()
    private var answered: Map<String, String> = emptyMap()
    private var eventsToday: List<com.jarvis.app.data.local.EventRow> = emptyList()
    private var workouts: List<com.jarvis.app.data.local.WorkoutRow> = emptyList()
    private var heardRows: List<com.jarvis.app.data.local.HeardMessage> = emptyList()

    /** The readings he can answer by message id (roadmap M1, [com.jarvis.app.ai.LabelBook.status]). */
    private var labelStatus: Map<String, com.jarvis.app.ai.LabelBook.Status> = emptyMap()
    private var maybes: List<com.jarvis.app.data.local.ScheduleChangeRow> = emptyList()

    /** Tasks Skye made from a message that the P4 reads as just information (2026-10-19, the teacher). */
    private var doubts: List<com.jarvis.app.ai.TeacherDoubts.Doubt> = emptyList()
    /** The places he named himself (church, a friend's), for "where are you". */
    private var ownPlaces: List<String> = emptyList()
    /** Errands still to do (a place or a window), from the phone. */
    private var errands: List<com.jarvis.app.data.local.ErrandRow> = emptyList()
    /** Every word about a class from yesterday on, by id: what became of each, for HEARD. */
    private var words: Map<Long, com.jarvis.app.data.local.ScheduleChangeRow> = emptyMap()
    private var health: List<Pair<String, String>> = emptyList()

    private suspend fun auth() = "Bearer ${container.settings.token.first()}"

    private suspend fun api() = container.api(container.settings.baseUrl.first())

    /** Render from what is on the phone, then go and refresh it. */
    /** When the last return home looked over the machinery and synced, and whether one is running (audit 2 N20). */
    @Volatile private var loadedAt = 0L

    @Volatile private var loading = false

    fun load(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch {
            readAndRender(now)
            // Every press of Home used to start a full sync with 30 s timeouts, stacked (audit 2 N20): one at a time now,
            // and at most once a minute; the screen above is drawn from Room either way.
            val nowMs = now.toInstant().toEpochMilli()
            if (loading || nowMs - loadedAt < LOAD_EVERY_MS) return@launch
            loading = true
            try {
                // Opening the app is a moment to look over the machinery too (§20).
                com.jarvis.app.sensors.SelfHealing.run(container.appContext, container, com.jarvis.app.sensors.SelfHealing.FROM_APP)
                refresh(now)
                healthWhileSeen(now)
                loadedAt = System.currentTimeMillis()
            } finally {
                loading = false
            }
        }
    }

    /**
     * Health Connect, read while he is looking (2026-10-08). On his Tecno the "AutoStart limit" refuses to start
     * Health Connect's service for an app in the background, so the worker's half-hourly read failed all day and
     * steps and sleep went missing; with the launcher in front the bind is allowed.
     */
    private suspend fun healthWhileSeen(now: ZonedDateTime) {
        // The phone's step counter too, each time the launcher is looked at (2026-10-09).
        withContext(Dispatchers.IO) { runCatching { com.jarvis.app.sensors.PhoneSteps.sample(container.appContext) } }
        val store = container.sensors
        val last = runCatching { store.healthSnapshot.first()?.at }.getOrNull()
        if (last != null && System.currentTimeMillis() - last < 15 * 60_000L) return
        val snap = withContext(Dispatchers.IO) { runCatching { com.jarvis.app.sensors.HealthConnect.read(container.appContext, now.zone, now.toInstant()) }.getOrNull() } ?: return
        store.setHealthSnapshot(snap)
        readAndRender(ZonedDateTime.now())
    }

    /** A tap on a SYSTEMS line the watchdog raised: look again, and try what can be tried. */
    /** Fix on "The Dell" (2026-10-29): find out why it is unreachable, do what can be done, say the rest plainly. */
    fun fixDell() {
        viewModelScope.launch {
            val v = com.jarvis.app.sensors.DellReach.diagnose(container.appContext, container)
            if (v.opensTailscale) com.jarvis.app.sensors.DellReach.openTailscale(container.appContext)
            _state.value = _state.value.copy(toast = v.say)
            com.jarvis.app.sensors.SelfHealing.run(container.appContext, container, com.jarvis.app.sensors.SelfHealing.FROM_APP)
            readAndRender(ZonedDateTime.now())
        }
    }

    fun heal() {
        viewModelScope.launch {
            com.jarvis.app.sensors.SelfHealing.run(container.appContext, container, com.jarvis.app.sensors.SelfHealing.FROM_APP)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** The clock moved: recompute from what is already here. */
    fun tick(now: ZonedDateTime = ZonedDateTime.now()) {
        viewModelScope.launch { readAndRender(now) }
    }

    /** One render at a time; a call while one runs asks for exactly one more after it (audit 2 N22). */
    private val rendering = kotlinx.coroutines.sync.Mutex()

    @Volatile private var renderAgain = false

    init {
        // The worker decided something while the screen is open: re-render now,
        // not at the next half-minute. Below [rendering] on purpose (crashes 2026-11-01 and 11-02): viewModelScope
        // is Main.immediate, so when ticks already holds a value this collect runs inside the constructor, and a
        // Mutex declared after this block was still null.
        viewModelScope.launch { container.ticks.collect { at -> if (at > 0) readAndRender(ZonedDateTime.now()) } }
    }

    /**
     * Read the day and draw it, off the main thread (2026-10-27, audit 2 N22 / device audit D12): four triggers (the
     * half-minute tick, the worker, a resume, every action) each started a full build and render on Main, overlapping, so an
     * older build could overwrite a newer one and the pages ran at ~70 Hz. Now they fold into one run plus one more.
     */
    private suspend fun readAndRender(now: ZonedDateTime) {
        if (!rendering.tryLock()) {
            renderAgain = true
            return
        }
        try {
            var at = now
            while (true) {
                renderAgain = false
                withContext(Dispatchers.Default) { readAndRenderOnce(at) }
                if (!renderAgain) break
                at = ZonedDateTime.now()
            }
        } finally {
            rendering.unlock()
        }
    }

    private suspend fun readAndRenderOnce(now: ZonedDateTime) {
        val db = container.database
        val nowMs = now.toInstant().toEpochMilli()
        val built = container.context.build(now)
        ctx = built
        decisions = runCatching { db.decisionDao().since(now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        candidates = runCatching { db.placeCandidateDao().pending() }.getOrDefault(emptyList()).filter { PlaceResolver.worthAsking(it, nowMs) }
        answered = runCatching { db.interventionDao().open() }.getOrDefault(emptyList()).mapNotNull { r -> r.response?.let { r.id to it } }.toMap()
        eventsToday = runCatching { db.eventDao().since(now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        workouts = runCatching { db.workoutDao().recent(30) }.getOrDefault(emptyList())
        heardRows = runCatching { container.messages.since(nowMs - 24 * 60 * 60_000L) }.getOrDefault(emptyList())
        labelStatus = runCatching { container.labels.status() }.getOrDefault(emptyMap())
        doubts =
            runCatching {
                com.jarvis.app.ai.TeacherDoubts.doubts(container.appContext, container.lessons.all(), db.taskDao().pending().map { it.title }.toSet())
            }.getOrDefault(emptyList())
        maybes =
            com.jarvis.app.brain.Consequence.oneCardPerEvent(
                runCatching { db.scheduleChangeDao().proposed() }.getOrDefault(emptyList()).filter {
                    it.kind == com.jarvis.app.brain.ScheduleChange.Kind.EVENT.name && it.time != null && it.date >= now.toLocalDate().toString()
                },
            )
        words = runCatching { db.scheduleChangeDao().from(now.toLocalDate().minusDays(1).toString()) }.getOrDefault(emptyList()).associateBy { it.id }
        errands = runCatching { db.errandDao().open() }.getOrDefault(emptyList())
        ownPlaces = runCatching { container.sensors.spots.first() }.getOrDefault(emptyList()).map { it.place }.filter { it !in com.jarvis.app.brain.Errands.CATEGORIES }.distinct()
        val recoveryLog =
            listOf(EventType.RECOVERY_ESCALATED, EventType.RECOVERY_VERIFIED, EventType.RECOVERY_CLEARED).flatMap { t ->
                runCatching { db.eventDao().ofType(t, nowMs - 24L * 60 * 60_000L) }.getOrDefault(emptyList())
            }
        // The watchdog's own file too: a self-check that failed or stopped is said even when the event log can't be read.
        health = com.jarvis.app.brain.Watchdog.open(recoveryLog, nowMs).map { it.check.name to it.problem } + com.jarvis.app.sensors.HealthRecord.problems(com.jarvis.app.sensors.HealthRecord.read(container.appContext), nowMs)
        render(built)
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
        readAndRender(now)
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
            // A reset Dell answers with no tasks at all: his list stays (EmptyDell).
            if (com.jarvis.app.data.sync.EmptyDell.keepLocal(rows.size, container.database.taskDao().pending().size)) {
                sync.recordFailure(SyncDomain.TASKS, at, "the Dell has no tasks; kept the phone's")
                return
            }
            // His unsent work stays as he left it (audit 2 N4): a queued create, tick or delete is not undone by the Dell's copy.
            val dao = container.database.taskDao()
            val queued = runCatching { container.outbox.queued() }.getOrDefault(emptyList())
            dao.replaceAll(com.jarvis.app.data.sync.TaskMerge.merge(rows, dao.all(), queued))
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

    // --- rendering, from the context only ---------------------------------------------

    private fun body(ctx: JarvisContext, weather: com.jarvis.app.ai.Weather?): Body {
        fun hm(m: Int) = "${m / 60}h${"%02d".format(m % 60)}"
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        // Only the night that ended this morning (2026-11-03): an older one was shown as last night while he was still up.
        val card = com.jarvis.app.brain.SleepCard.of(ctx.sleepNights, ctx.now, ctx.upNow)
        val lastNight = card.night
        // The live pulse, else the newest in the watch's own log (kept across restarts, 2026-10-09).
        val logged = runCatching { com.jarvis.app.sensors.BodyLog.pulse(container.appContext, ctx.now.toLocalDate()) }.getOrDefault(emptyList())
        val fromLog = logged.lastOrNull()?.let { (minute, bpm) -> ctx.now.toLocalDate().atStartOfDay(ctx.now.zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli() to bpm }
        val live = ctx.watch.heartRateAt?.let { at -> ctx.watch.heartRate?.let { at to it } }
        val dayStart = ctx.now.toLocalDate().atStartOfDay(ctx.now.zone).toInstant().toEpochMilli()
        val newest = listOfNotNull(live, fromLog).maxByOrNull { it.first }
        // Only today's pulse is today's (the UI brief §4b): an older one is "the last there was", never "now".
        val pulse = newest?.takeIf { it.first >= dayStart }
        val hrAt = pulse?.first
        val nowMs = ctx.now.toInstant().toEpochMilli()
        val before = newest?.takeIf { it.first < dayStart } ?: runCatching { com.jarvis.app.sensors.BodyLog.pulse(container.appContext, ctx.now.toLocalDate().minusDays(1)) }.getOrDefault(emptyList()).lastOrNull()?.let { (minute, bpm) -> ctx.now.toLocalDate().minusDays(1).atStartOfDay(ctx.now.zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli() to bpm }
        fun ago(at: Long): String = ((nowMs - at) / 60_000L).let { m -> if (m < 60) "${m}m ago" else "${m / 60}h ago" }
        val sleep = ctx.routineToday.firstOrNull { it.key == "sleep" }
        return Body(
            steps = ctx.watch.stepsToday,
            heartRate = pulse?.second,
            heartAge = hrAt?.let { val m = (nowMs - it) / 60_000L; if (m < 1) "now" else if (m < 60) "$m min ago" else "${m / 60} h ago" }.orEmpty(),
            heartDay = logged.map { it.second }.takeIf { it.isNotEmpty() }?.let { "today ${it.min()}–${it.max()}" }.orEmpty(),
            pulseMin = logged.minOfOrNull { it.second },
            pulseMax = logged.maxOfOrNull { it.second },
            sitting = ctx.usualResting ?: ctx.restingPulse,
            sleepFrom = lastNight?.let { sinceEight(it.bed) },
            sleepTo = lastNight?.let { sinceEight(it.wake) },
            sleepBed = lastNight?.bed?.format(clock).orEmpty(),
            sleepWake = lastNight?.wake?.format(clock).orEmpty(),
            sleepSource = lastNight?.let { sleptFrom(it) }.orEmpty(),
            sleepVerdict = card.verdict,
            sleepTitle = card.title,
            coach = ctx.coach,
            // Only when no wake alarm of his rings within ten minutes of it already (Skye's or the Clock app's).
            coachAlarm =
                ctx.coachWake?.takeIf { w ->
                    ctx.reminders.none { r -> (r.kind == "reminder" || r.kind == "clock") && kotlin.math.abs(r.fireAt - w.toInstant().toEpochMilli()) <= 10 * 60_000L }
                }?.format(DateTimeFormatter.ofPattern("HH:mm")).orEmpty(),
            sleepNote = card.note,
            slept = lastNight?.let { hm(it.minutes) }.orEmpty(),
            sleptLine = lastNight?.let { n -> "${n.bed.format(clock)} → ${n.wake.format(clock)}" + (sleptFrom(n)?.let { " · $it" } ?: "") }.orEmpty(),
            // Each counter that has spoken today, so "of 10,000" never hides which one counted (2026-10-09).
            stepsSplit = ctx.bodySteps?.split.orEmpty(),
            resting = ctx.restingPulse?.let { "sitting ~$it" }.orEmpty(),
            watchSeen = ctx.watch.lastSeenAt?.takeIf { !container.watch.linked }?.let { "seen " + java.time.Instant.ofEpochMilli(it).atZone(ctx.now.zone).format(clock) }.orEmpty(),
            temp = weather?.nowC?.let { "${it.toInt()}°" }.orEmpty(),
            // When, not just how likely (2026-10-29): "rain likely 15:00–17:00, peak 92% at 16:00"; the old 3-hour figure without hours.
            sky = listOfNotNull(weather?.now, weather?.rainWhen(System.currentTimeMillis(), java.time.ZoneId.systemDefault()) ?: weather?.rainNext3h?.takeIf { it >= 30 }?.let { "rain $it% · 3 h" }).joinToString(" · "),
            skyKind = com.jarvis.app.ai.WeatherBook.kind(weather?.now),
            heartMinutes = hrAt?.let { (nowMs - it) / 60_000L },
            lastPulse = if (pulse == null) before?.let { (at, bpm) -> "Last $bpm bpm · ${ago(at)}" }.orEmpty() else "",
            watchSteps = ctx.bodySteps?.watch,
            watchSyncedMinutes = listOfNotNull(ctx.watch.lastSeenAt, hrAt).maxOrNull()?.let { (nowMs - it) / 60_000L },
            rainToday = listOfNotNull(weather?.rainToday, weather?.rainNext3h).maxOrNull()?.takeIf { it >= 40 },
            tonight = sleep?.let { s -> s.start.format(DateTimeFormatter.ofPattern("HH:mm")) + (s.end?.let { " → " + it.format(DateTimeFormatter.ofPattern("HH:mm")) } ?: "") }.orEmpty(),
            watchLinked = container.watch.linked,
            watchBattery = ctx.watch.batteryPct,
            phoneBattery = ctx.battery?.pct,
            charging = ctx.battery?.charging == true,
            screen = ctx.device.screenTodayMinutes?.let { hm(it) }.orEmpty(),
            place = ctx.place?.lowercase()?.replace('_', ' ')?.replaceFirstChar { it.uppercase() }.orEmpty(),
            weather = weather?.line().orEmpty(),
            week = runCatching { bodyWeek(ctx) }.getOrDefault(emptyList()),
            gym = ctx.workout?.takeIf { w -> w.exercises.isNotEmpty() && (ctx.routineToday.any { it.key == "gym" } || ctx.gymSession != null) }?.let { w ->
                GymToday(
                    name = w.name,
                    at = ctx.routineToday.firstOrNull { it.key == "gym" }?.start?.format(clock).orEmpty(),
                    moves = w.exercises.mapIndexed { i, e -> GymMove(e, w.targets[e].orEmpty(), i in ctx.gymTicks, i in ctx.gymSkips) },
                )
            },
            pulseLine = logged.map { it.second },
        )
    }

    /**
     * BODY's week (redesign 2026-11-19): for each of the last seven days, the night that ended that morning (the watch's or
     * the phone's, as [JarvisContext.sleepNights] keeps them), the steps both counters kept ([com.jarvis.app.sensors.BodyLog],
     * 14 days), and whether he trained. A day with nothing read stays empty.
     */
    private fun bodyWeek(ctx: JarvisContext): List<BodyDay> {
        val app = container.appContext
        val zone = ctx.now.zone
        val today = ctx.now.toLocalDate()
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val phone = runCatching { com.jarvis.app.sensors.BodyLog.phoneSamples(app) }.getOrDefault(emptyList())
        val gymToday = ctx.routineToday.any { it.key == "gym" }
        return (6 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            val night = ctx.sleepNights.lastOrNull { it.date == d }
            val steps =
                if (back == 0) ctx.bodySteps?.total ?: ctx.watch.stepsToday
                else runCatching { com.jarvis.app.brain.BodySense.steps(com.jarvis.app.sensors.BodyLog.watchSteps(app, d), com.jarvis.app.brain.BodySense.phoneHourly(phone, d, zone))?.total }.getOrNull()
            val dow = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase()
            BodyDay(
                date = d,
                letter = dow.take(1),
                full = "$dow ${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase()}" + if (back == 0) " · TODAY" else "",
                bedMin = night?.let { sinceEight(it.bed) },
                wakeMin = night?.let { sinceEight(it.wake) },
                sleptMin = night?.minutes,
                range = night?.let { "${it.bed.format(clock)} – ${it.wake.format(clock)}" }.orEmpty(),
                steps = steps?.takeIf { it > 0 },
                gym = when {
                    d in ctx.gymDoneDates -> "done"
                    back == 0 && gymToday -> "planned"
                    else -> ""
                },
                today = back == 0,
            )
        }
    }

    /** Minutes after 20:00 the evening before: the sleep bar runs 20:00 → 12:00. */
    private fun sinceEight(t: java.time.LocalTime): Int = ((t.hour * 60 + t.minute) - 20 * 60).let { if (it < 0) it + 24 * 60 else it }

    /** Which sensor a night came from: the watch's staging, else the screen's dark stretch, else Health Connect. */
    private fun sleptFrom(n: com.jarvis.app.sensors.SleepNight): String? {
        val app = container.appContext
        return when {
            com.jarvis.app.sensors.BodyLog.nights(app, "watch").any { it == n } -> "watch"
            com.jarvis.app.sensors.BodyLog.nights(app, "phone").any { it == n } -> "phone"
            else -> null
        }
    }

    /** He took a suggestion: in his day, with a ring at its start. */
    fun takeSuggestion(row: Row) {
        val id = row.id.removePrefix("suggest:")
        _state.value = _state.value.copy(suggestions = _state.value.suggestions.filterNot { it.id == row.id }, toast = "Added — ${row.title} at ${row.time}.")
        viewModelScope.launch {
            val snapshot = ctx?.suggestions?.firstOrNull { it.id == id }
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, "suggest:$id", InterventionAction.ACCEPT.response, snapshot) }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** BODY: buzz the watch so he can find it. */
    fun findWatch() {
        val linked = container.watch.linked
        _state.value = _state.value.copy(toast = if (linked) "Buzzing the watch." else "The watch isn't linked right now — redialling.")
        viewModelScope.launch { runCatching { if (linked) container.watch.buzz() else container.watch.relink() } }
    }

    /** BODY: take a pulse now; the reading lands on the page in a few seconds. */
    fun pulse() {
        _state.value = _state.value.copy(toast = "Measuring — keep the watch on.")
        viewModelScope.launch {
            runCatching { container.watch.requestHeartRate() }
            kotlinx.coroutines.delay(25_000)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Not this one, today. */
    fun declineSuggestion(row: Row) {
        val id = row.id.removePrefix("suggest:")
        _state.value = _state.value.copy(suggestions = _state.value.suggestions.filterNot { it.id == row.id })
        viewModelScope.launch {
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, "suggest:$id", InterventionAction.DISMISS.response) }
            readAndRender(ZonedDateTime.now())
        }
    }

    private suspend fun render(ctx: JarvisContext) {
        val now = ctx.now
        // His timed tasks stand in the day with everything else (2026-11-13): the timeline, the ring and NEXT read this.
        val timedTasks =
            runCatching { TaskTimes.commitments(ctx.tasks, com.jarvis.app.brain.CheckIns.dueTasks(container.appContext), now) { com.jarvis.app.brain.CourseworkBook.isCoursework(it) } }.getOrDefault(emptyList())
        // One row per thing (2026-11-17): Skye's rings left behind by a moved slot, and his "going to the gym" beside
        // today's session, are not rows of their own.
        val stray = runCatching { com.jarvis.app.brain.DayPins.strayRings(container.appContext, Headlines.upcoming(ctx), now.toLocalDate()) }.getOrDefault(emptySet())
        val commitments =
            (Headlines.upcoming(ctx).filterNot { it.key in stray } + timedTasks.filterNot { Headlines.gymSaid(ctx, it.title, it.start.toInstant().toEpochMilli()) })
                .sortedBy { it.start }
        val insight = if (ctx.money == null) null else runCatching { com.jarvis.app.sensors.MoneyInsights.of(container.database.ledgerDao().since(now.toInstant().toEpochMilli() - com.jarvis.app.sensors.MoneyInsights.LOOKBACK_DAYS * 86_400_000L), now, ctx.budgets) }.getOrNull()
        // One status per thing on TODAY and tomorrow, from the resolver WEEK and every surface read (step 4, spec §5).
        val statuses = runCatching { com.jarvis.app.ui.Resolve.range(ctx, now.toLocalDate(), now.toLocalDate().plusDays(1), eventsToday).associateBy { it.id } }.getOrDefault(emptyMap())
        val statusRows = runCatching { container.database.syncStateDao().all() }.getOrDefault(emptyList())
        val pending = runCatching { container.outbox.pendingCount() }.getOrDefault(0)
        val wake = RoutinePlanner.wakeTime(ctx.routine, ctx.slots, now.toLocalDate().plusDays(1), now.zone)
        val candidate = candidates.firstOrNull()
        val weather = runCatching { com.jarvis.app.ai.WeatherBook.cached(container.appContext) }.getOrNull()
        val rumours = runCatching { container.database.scheduleChangeDao().proposed() }.getOrDefault(emptyList())
        // The same day the worker pins and rings (DayTick), so HOME never shows a time the alarm does not.
        val oneDay = runCatching { com.jarvis.app.brain.DayTick.build(container.appContext, ctx) }.getOrDefault(OneDay.EMPTY)
        val skyeLog =
            runCatching {
                val since = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
                val rows = container.database.eventDao().ofType(com.jarvis.app.brain.EventType.SKYE_ACTED, since) + container.database.eventDao().ofType(com.jarvis.app.brain.EventType.SKYE_UNDONE, since)
                com.jarvis.app.brain.SkyeLog.of(rows, now.toLocalDate(), now.zone)
            }.getOrDefault(emptyList())
        _state.value =
            _state.value.copy(
                clock = now.format(DateTimeFormatter.ofPattern("HH:mm")),
                telemetry = runCatching { Telemetry.line(ctx, weather) }.getOrDefault(""),
                readings = runCatching { Telemetry.readings(ctx, weather) }.getOrDefault(emptyList()),
                predictions = runCatching { Telemetry.predictions(ctx) }.getOrDefault(emptyList()),
                weekAhead = runCatching { Telemetry.week(ctx, rumours) }.getOrDefault(emptyList()),
                kicker = Headlines.kicker(now, ctx.place, RoutineEngine.label(ctx.state)),
                battery = ctx.battery,
                // Telemetry shows a pulse only while it still describes him (≤20 min old).
                watchHr = ctx.freshHeartRate,
                nextUp = hero(ctx, commitments.filterNot { it.kind == Commitment.Kind.DEADLINE && it.start.toLocalTime() == java.time.LocalTime.of(23, 59) }).let { card ->
                    // Nothing timed ahead but something due today: the deadline takes the ring (2026-11-13, Brian:
                    // a task due today shows on the HOME circle, not only in a list).
                    val due = commitments.firstOrNull { it.kind == Commitment.Kind.DEADLINE && it.start.withZoneSameInstant(now.zone).toLocalDate() == now.toLocalDate() && it.start.isAfter(now) }
                    if (card.title == "Nothing planned" && due != null) {
                        val at = due.start.withZoneSameInstant(now.zone)
                        card.copy(label = "DUE TODAY", title = due.title, whenText = "by %02d:%02d".format(at.hour, at.minute), meta = "", consequence = "Tick it on TODAY when it's done.", kind = Commitment.Kind.DEADLINE)
                    } else {
                        card
                    }
                },
                alerts = buildAlerts(ctx),
                newPlace = candidate?.let { NewPlace(it.ssid, (it.lastSeenAt - it.firstSeenAt) / 60_000L, it.lat != null) },
                // Every task says where Skye put it today ("PLANNED 14:15–14:45"), on every page that lists it.
                today = oneDay.planned(withStatus(withSources(todayRows(ctx, commitments)), statuses)),

                keptTasks = com.jarvis.app.notifications.KeptTasks.ids(container.appContext),
                coursework = oneDay.planned(withSources(courseworkRows(ctx)), sort = true),
                oneDay = oneDay,
                skyeLog = skyeLog,
                courseworkLine = com.jarvis.app.brain.CourseworkBook.homeLine(ctx.coursework, now.toLocalDateTime()).orEmpty(),
                collision = runCatching { com.jarvis.app.brain.Collisions.worst(commitments, now, com.jarvis.app.brain.CollisionsNoted.ids(container.appContext)) }.getOrNull(),
                hereLabel = if (ctx.place == null) com.jarvis.app.places.PlaceNamer.lastHere(container.appContext).orEmpty() else "",
                askWhere = ctx.place == null && ctx.fix?.let { it.accuracyM <= 150 } == true && ctx.state != com.jarvis.app.brain.RoutineState.SLEEP_WINDOW &&
                    (ctx.placeAt?.let { now.toInstant().toEpochMilli() - it >= 60 * 60_000L } ?: false) && !com.jarvis.app.brain.RecFeedback.hidden(container.appContext, now.toInstant().toEpochMilli()).contains("ask-where"),
                question =
                    runCatching {
                        com.jarvis.app.brain.Questions.next(
                            container.appContext, com.jarvis.app.brain.StudyPlan.unitsOf(ctx.slots), now,
                            awake = ctx.state != com.jarvis.app.brain.RoutineState.SLEEP_WINDOW || ctx.upNow, inClass = ctx.state == com.jarvis.app.brain.RoutineState.IN_CLASS,
                            placeChanges = eventsToday,
                        ) ?: com.jarvis.app.ai.HeadAsks.next(container.appContext, now)
                    }.getOrNull(),
                brief = runCatching { briefCard(ctx) }.getOrNull(),
                suggestions = ctx.suggestions.map { s -> Row(id = "suggest:${s.id}", time = s.start.format(DateTimeFormatter.ofPattern("HH:mm")), title = s.title, meta = listOfNotNull(s.place?.lowercase()?.replace('_', ' '), s.why).joinToString(" · "), pill = "suggested", fixed = true, at = s.start, tentative = true) },
                freeLine = runCatching { com.jarvis.app.brain.DayOptimizer.freeLine(com.jarvis.app.ai.Advisor.freeWindows(ctx), now)?.takeIf { ctx.state != com.jarvis.app.brain.RoutineState.SLEEP_WINDOW } }.getOrNull().orEmpty(),
                body = body(ctx, weather),
                todayNote = ctx.classIntervention?.takeIf { it.outcome == "missed" || it.outcome == "skipped" }?.let { "${it.title} — ${it.body.replaceFirstChar { c -> c.lowercase() }}" } ?: "",
                tomorrow = withStatus(Headlines.tomorrow(commitments, now).map { row(ctx, it) }, statuses),
                tomorrowNote = wake?.let { "up at ${it.format(DateTimeFormatter.ofPattern("HH:mm"))}" } ?: "",
                ahead = Headlines.ahead(commitments, now).take(AHEAD_SHOWN).map { row(ctx, it, dated = true) },
                aheadMore = (Headlines.ahead(commitments, now).size - AHEAD_SHOWN).coerceAtLeast(0),
                jarvisLine = Guidance.dayLine(ctx, eventsToday, decisions),
                readLine = readLine(ctx),
                money = ctx.money,
                moneyInsight = insight,
                news = runCatching { com.jarvis.app.ai.NewsBrief.today(container.appContext, now.toLocalDate())?.let { b -> b.lines + listOfNotNull(b.fact?.let { com.jarvis.app.ai.NewsBrief.Line("Did you know? $it", "Wikipedia, on this day") }) }.orEmpty() }.getOrDefault(emptyList()),
                recs = runCatching { com.jarvis.app.brain.Recommendations.place(com.jarvis.app.brain.Recommendations.of(ctx.interventions, insight, now.toInstant().toEpochMilli()), com.jarvis.app.brain.RecFeedback.hidden(container.appContext, now.toInstant().toEpochMilli()), now.toInstant().toEpochMilli()) }.getOrNull(),
                moneyDayLine = ctx.money?.let { InterventionEngine.budgetLine("day", it.today) } ?: "",
                moneyWeekLine = ctx.money?.let { InterventionEngine.budgetLine("week", it.week) } ?: "",
                moneyRunwayLine = ctx.money?.runway?.let { com.jarvis.app.sensors.Money.runwayLine(it, now.toLocalDate()) } ?: "",
                messages = messages,
                heard = heardLines(now),
                waiting = runCatching { waitingPeople(now, com.jarvis.app.brain.StudyPlan.unitsOf(ctx.slots)) }.getOrDefault(emptyList()),
                weekClasses = runCatching { weekClasses(ctx) }.getOrDefault(emptyList()),
                weekDue = runCatching { weekDue(ctx) }.getOrDefault(emptyList()),
                comingUp = runCatching { comingUp(ctx) }.getOrDefault(emptyList()),
                calendar = runCatching { calendar(ctx) }.getOrDefault(emptyMap()),
                ledgerMonth = runCatching { container.database.ledgerDao().since(now.toLocalDate().withDayOfMonth(1).atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList()),
                moneyBook = runCatching { com.jarvis.app.sensors.MoneyLabels.load(container.appContext) }.getOrDefault(com.jarvis.app.sensors.MoneyLabels.Book()),
                freeGaps = runCatching { com.jarvis.app.ai.Advisor.freeWindows(ctx).filter { it.minutes >= 30 }.map { it.start to it.end } }.getOrDefault(emptyList()),
                thenAt = runCatching { thenOf(ctx, commitments)?.first }.getOrNull().orEmpty(),
                thenLeave = runCatching { thenOf(ctx, commitments)?.second }.getOrNull().orEmpty(),
                watch =
                    WatchTile(
                        chosen = container.watch.configured(),
                        linked = container.watch.linked,
                        battery = ctx.watch.batteryPct,
                        hr = ctx.freshHeartRate,
                        canLink = container.watch.canLink(),
                    ),
                placeTile = PlaceTile(ctx.place, ctx.fix?.accuracyM, if (ctx.place == null) com.jarvis.app.places.PlaceNamer.lastHere(container.appContext)?.let { "near $it" } ?: "unknown" else ""),
                knownPlaces = (com.jarvis.app.brain.Errands.CATEGORIES.toList() + ownPlaces).distinct(),
                costs = costs(ctx),
                ring = ring(ctx, commitments),
                cancelledToday = cancelledToday(ctx),
                health = health,
                week =
                    ctx.lastWeek
                        ?.takeIf { com.jarvis.app.brain.WeeklyReview.isReviewTime(now) }
                        ?.let { WeekCard(com.jarvis.app.brain.WeeklyReview.headline(it), com.jarvis.app.brain.WeeklyReview.lines(it), it.ahead) },
                status =
                    ConnectionStatus.from(
                        rows = statusRows,
                        domains = listOf(SyncDomain.TASKS, SyncDomain.OUTBOX),
                        hasLocalData = ctx.slots.isNotEmpty() || ctx.tasks.isNotEmpty() || ctx.reminders.isNotEmpty(),
                        pendingWrites = pending,
                    ),
            )
        _state.value = _state.value.copy(progress = runCatching { progress(now, _state.value) }.getOrNull())
    }

    /**
     * Wins only (2026-11-15, Brian: "something that shows progress … reward system"): the last seven days of events, what
     * TODAY still lists open, and the lifetime bank. A day that ends cleared is written down so its bonus is banked.
     */
    private suspend fun progress(now: ZonedDateTime, s: HomeUiState): com.jarvis.app.brain.TaskProgress.Ui {
        val day = now.toLocalDate()
        val week = runCatching { container.database.eventDao().since(day.minusDays(6).atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        val all = runCatching { container.database.eventDao().since(day.minusDays(120).atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(week)
        val open = s.today.count { it.at == null && !it.fixed } + s.coursework.size
        val banked = com.jarvis.app.brain.TaskProgress.bank(container.appContext, all, day, now.zone)
        val ui = com.jarvis.app.brain.TaskProgress.compute(week, day, now.zone, open, banked)
        com.jarvis.app.brain.TaskProgress.markCleared(container.appContext, day, ui.cleared)
        return ui
    }

    /**
     * The card: while a class is live in the schedule engine's sense — get
     * ready, leave, on the way, arrived, in it — it is that, in the
     * intervention's words. Otherwise the next commitment, with the leave
     * time from the same engine, so nothing is computed twice.
     */
    private fun hero(ctx: JarvisContext, commitments: List<Commitment>): NextUp {
        val cls = ctx.nextClass
        val iv = ctx.classIntervention
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        if (cls != null && iv != null && cls.state in HERO_STATES) {
            val label =
                when (cls.state) {
                    ClassState.PREPARE -> "GET READY"
                    ClassState.LEAVE_NOW -> "TIME TO LEAVE"
                    ClassState.RUNNING_LATE -> "RUNNING LATE"
                    ClassState.TRAVELLING -> "ON THE WAY"
                    ClassState.ARRIVED -> "AT DESTINATION"
                    ClassState.IN_CLASS -> "NOW"
                    else -> "NEXT UP"
                }
            val live = cls.state == ClassState.IN_CLASS || cls.state == ClassState.LEAVE_NOW || cls.state == ClassState.RUNNING_LATE
            val whenText = if (cls.state == ClassState.IN_CLASS) "until ${cls.end.format(clock)}" else Headlines.countdown(cls.start, ctx.now)
            val meta = listOfNotNull(cls.venue, "${cls.start.format(clock)}–${cls.end.format(clock)}").joinToString(" · ")
            return NextUp(label, cls.code, whenText, meta, iv.body, live, Commitment.Kind.CLASS, iv.actions.filter { it != InterventionAction.DISMISS })
        }
        val next = commitments.firstOrNull { it.start.isAfter(ctx.now) }
        // The leave time is the schedule engine's — his travel medians and the
        // margin — for any class, today's or tomorrow's; never a flat lead.
        val leaveAt =
            when {
                next == null || next.kind != Commitment.Kind.CLASS -> null
                cls != null && next.title == cls.code && next.start.toLocalDate() == cls.start.toLocalDate() -> cls.leaveAt
                else -> ScheduleEngine.leaveAt(next.start, ctx.place, ctx.travelHistory, ctx.travelPriors)
            }
        val card = Headlines.nextUp(commitments, ctx.now, ctx.place, leaveAt)
        // A routine item's note ("up at 05:45") gives way to what the data says
        // about it: why that wake, how much sleep, whether the phone lasts.
        val guidance = if (next?.kind == Commitment.Kind.ROUTINE) Guidance.forRoutine(ctx, next.key, workouts) else null
        if (guidance == null) return card
        val then = card.consequence.let { c -> if (c.startsWith("Then ")) c else c.substringAfter(". Then ", "").let { if (it.isBlank()) "" else "Then $it" } }
        return card.copy(consequence = listOf(guidance, then).filter { it.isNotBlank() }.joinToString(" "))
    }

    /**
     * One commitment as a row. Today and tomorrow carry the clock; a dated
     * row ("Wed") is one of the things ahead and says how far off it is.
     */
    private fun row(ctx: JarvisContext, c: Commitment, dated: Boolean = false, today: Boolean = false): Row {
        val now = ctx.now
        val local = c.start.withZoneSameInstant(now.zone)
        val when_ = "${local.dayOfMonth} ${local.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}" + if (c.allDay) "" else " ${Headlines.clock(c.start, now)}"
        val cls = ctx.nextClass?.takeIf { today && c.kind == Commitment.Kind.CLASS && it.code == c.title && it.start.toLocalDate() == local.toLocalDate() }
        val meta =
            if (dated) "$when_ · ${Headlines.inDays(c.start, now)}"
            else
                when (c.kind) {
                    Commitment.Kind.CLASS ->
                        listOfNotNull(c.venue, c.end?.let { "until ${Headlines.clock(it, now)}" }).joinToString(" · ")
                    Commitment.Kind.ROUTINE ->
                        listOfNotNull(
                                c.end?.let { "until ${Headlines.clock(it, now)}" },
                                c.venue?.lowercase()?.replace('_', ' '),
                                c.note,
                                c.exercises.takeIf { it.isNotEmpty() && !today }?.let { "${it.size} exercises" },
                            )
                            .joinToString(" · ")
                    // From his calendar: where, until when, and which calendar it came from.
                    Commitment.Kind.EVENT ->
                        listOfNotNull(c.venue, c.end?.let { "until ${Headlines.clock(it, now)}" }, c.note).joinToString(" · ")
                    else -> ""
                }
        // A gym he took from the offers is a gym session too (2026-10-29, at the gym: "where are the stuff am supposed to do").
        val gym = today && (c.key == "gym" || c.key?.startsWith("pick:gym") == true) && ctx.workout != null
        val lines = if (gym) GymSession.lines(ctx.workout!!, ctx.gymTicks, ctx.gymSkips) else emptyList()
        return Row(
            id = "${c.kind}:${c.key ?: c.title}:${c.start.toEpochSecond()}",
            time =
                when {
                    dated -> local.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                    c.allDay -> "all day"
                    else -> Headlines.clock(c.start, now)
                },
            title = c.title,
            meta = meta,
            pill =
                when {
                    cls != null && cls.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) -> "leave by ${cls.leaveAt.format(DateTimeFormatter.ofPattern("HH:mm"))}"
                    cls != null && cls.state == ClassState.RUNNING_LATE -> "running late"
                    cls != null && cls.state == ClassState.TRAVELLING -> "on the way"
                    c.kind == Commitment.Kind.REMINDER && c.key?.startsWith("task:") == true -> "task"
                    c.kind == Commitment.Kind.REMINDER -> "reminder"
                    c.kind == Commitment.Kind.DEADLINE -> "due"
                    else -> ""
                },
            // A chore is his to tick, like a task; everything else is a fact.
            fixed = !(today && c.kind == Commitment.Kind.ROUTINE && c.key?.startsWith("chore:") == true),
            at = c.start,
            routine = c.kind == Commitment.Kind.ROUTINE,
            live = c.isLive(now),
            exercises = lines,
            progress = if (gym) GymSession.progress(ctx.workout!!, ctx.gymTicks) else "",
            // A timed task standing in the day ([TaskTimes]) is still a task: its tick and its sheet are the task's.
            reminderId = if (c.kind == Commitment.Kind.REMINDER && c.key?.startsWith("task:") != true) c.key else null,
            taskId = c.key?.takeIf { c.kind == Commitment.Kind.REMINDER && it.startsWith("task:") }?.removePrefix("task:"),
            classId = if (c.kind == Commitment.Kind.CLASS) "class:${c.title}:${local.toLocalDate()}" else null,
            classUnit = if (c.kind == Commitment.Kind.CLASS) c.title else null,
            classDate = if (c.kind == Commitment.Kind.CLASS) local.toLocalDate().toString() else null,
            end = c.end,
            rid =
                when (c.kind) {
                    Commitment.Kind.CLASS -> "class:${c.title}:${local.toLocalDate()}"
                    Commitment.Kind.REMINDER -> c.key?.let { "reminder:$it" }
                    Commitment.Kind.ROUTINE -> c.key?.let { "routine:$it:${local.toLocalDate()}" }
                    else -> null
                },
        )
    }

    /**
     * WEEK's classes, structured (the redesign): today to Saturday, each class with the times he made that unit
     * ([JarvisContext.attendanceByUnit]); a day with none says so.
     */
    /** Open tasks and coursework due between now and Saturday night, soonest first (spec §5, WEEK's "DUE THIS WEEK"). */
    private suspend fun weekDue(ctx: JarvisContext): List<Triple<String, String, String>> {
        val today = ctx.now.toLocalDate()
        val saturday = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))
        fun day(d: java.time.LocalDate) = if (d == today) "TODAY" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase()
        val open = ctx.tasks.map { it.title }.toSet()
        val tasks =
            com.jarvis.app.brain.CheckIns.dueTasks(container.appContext).filterKeys { it in open }.mapNotNull { (title, ms) ->
                val d = java.time.Instant.ofEpochMilli(ms).atZone(ctx.now.zone).toLocalDate()
                if (d.isAfter(saturday)) null else Triple(d, title, if (container.taskSources.latest(title) != null) "MESSAGE" else "YOU")
            }
        val work =
            ctx.coursework.mapNotNull { cw ->
                val d = cw.due?.toLocalDate() ?: return@mapNotNull null
                if (d.isAfter(saturday) || d.isBefore(today)) null else Triple(d, "${cw.unit} — ${cw.label}", "SCHOOL")
            }
        return (tasks + work).sortedBy { it.first }.map { (d, t, s) -> Triple(day(d), t, s) }
    }

    /**
     * Past this week (2026-11-05, Brian: "stuff past the current week"): what his own calendar holds over the next eight
     * weeks and the coursework with a date, soonest first, at most six. Skye's own copies are not read twice.
     */
    private suspend fun comingUp(ctx: JarvisContext): List<Triple<String, String, String>> {
        val today = ctx.now.toLocalDate()
        val saturday = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))
        val from = saturday.plusDays(1).atStartOfDay(ctx.now.zone)
        val to = from.plusWeeks(8)
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val events =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.jarvis.app.sensors.Calendars.read(container.appContext, from.toInstant().toEpochMilli(), to.toInstant().toEpochMilli(), ctx.now.zone)
            }.map { e ->
                val detail = listOfNotNull(if (e.allDay) null else e.start.format(clock), e.location?.substringBefore(',')?.takeIf { it.isNotBlank() }).joinToString(" · ")
                Triple(e.start, e.title, detail)
            }
        val work =
            ctx.coursework.mapNotNull { cw ->
                val due = cw.due ?: return@mapNotNull null
                val at = due.atZone(ctx.now.zone)
                if (at.isBefore(from) || !at.isBefore(to)) null else Triple(at, cw.title, if (cw.isCat) "CAT" else "due")
            }
        return (events + work).sortedBy { it.first }.take(6).map { (at, title, detail) -> Triple(at.format(fmt).uppercase(), title, detail) }
    }

    /**
     * TASKS' calendar (redesign 2026-11-19): from the 1st of this month to the later of its end and three weeks ahead, each
     * day's classes as the changes leave them (a cancelled one kept, struck), his calendar's events (Skye's own copies are
     * not read, as [comingUp]), dated coursework and tasks, gym days (done on the record, planned from his routine), and
     * Kenya's holidays. Nothing is guessed: a day with nothing known is empty.
     */
    private suspend fun calendar(ctx: JarvisContext): Map<java.time.LocalDate, List<CalItem>> {
        val zone = ctx.now.zone
        val today = ctx.now.toLocalDate()
        val first = today.withDayOfMonth(1)
        val last = maxOf(today.withDayOfMonth(today.lengthOfMonth()), today.plusDays(21))
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val out = HashMap<java.time.LocalDate, MutableList<CalItem>>()
        fun add(d: java.time.LocalDate, item: CalItem) { out.getOrPut(d) { mutableListOf() } += item }
        var d = first
        while (!d.isAfter(last)) {
            val day = d
            val resolved = runCatching { com.jarvis.app.brain.ClassChanges.resolveDay(ctx.slots, day, ctx.changes) }.getOrDefault(emptyList())
            val planned = runCatching { com.jarvis.app.brain.ScheduleEngine.today(resolved.filterNot { it.cancelled }.map { it.slot }, day.atTime(12, 0).atZone(zone)) }.getOrDefault(emptyList())
            planned.forEach { s -> add(day, CalItem(s.start.format(clock), s.end.format(clock), s.code, if (s.optional) "event" else "school", s.venue.orEmpty())) }
            resolved.filter { it.cancelled && !it.slot.id.startsWith("event:") }.forEach { r -> add(day, CalItem(r.slot.startTime.take(5), r.slot.endTime.take(5), r.slot.courseCode, "school", r.slot.venue.orEmpty(), cancelled = true)) }
            com.jarvis.app.brain.KenyaHolidays.on(day)?.let { h -> add(day, CalItem("", "", h.name, "holiday")) }
            val gymPlanned = day.dayOfWeek in ctx.routine.gymDays
            when {
                day in ctx.gymDoneDates -> add(day, CalItem("", "", "Gym", "health", "done"))
                day == today -> ctx.routineToday.firstOrNull { it.key == "gym" }?.let { g -> add(day, CalItem(g.start.format(clock), g.end?.format(clock).orEmpty(), g.title.ifBlank { "Gym" }, "health", ctx.workout?.name.orEmpty())) }
                day.isAfter(today) && gymPlanned -> add(day, CalItem(ctx.routine.gymStart?.format(clock).orEmpty(), "", "Gym", "health", "planned"))
            }
            d = d.plusDays(1)
        }
        val events =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.jarvis.app.sensors.Calendars.read(container.appContext, first.atStartOfDay(zone).toInstant().toEpochMilli(), last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)
            }
        events.forEach { e ->
            val at = e.start.withZoneSameInstant(zone)
            add(at.toLocalDate(), CalItem(if (e.allDay) "" else at.format(clock), if (e.allDay) "" else e.end.withZoneSameInstant(zone).format(clock), e.title, "event", e.location?.substringBefore(',').orEmpty()))
        }
        ctx.coursework.forEach { cw ->
            val due = cw.due ?: return@forEach
            val dd = due.toLocalDate()
            if (!dd.isBefore(first) && !dd.isAfter(last)) add(dd, CalItem("", "", "${cw.unit} — ${cw.label}", "task", if (cw.isCat) "CAT" else "DUE"))
        }
        val open = ctx.tasks.map { it.title }.toSet()
        runCatching { com.jarvis.app.brain.CheckIns.dueTasks(container.appContext) }.getOrDefault(emptyMap()).filterKeys { it in open }.forEach { (title, ms) ->
            val dd = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            if (!dd.isBefore(first) && !dd.isAfter(last)) add(dd, CalItem("", "", title, "task", if (container.taskSources.latest(title) != null) "MSG" else "YOU"))
        }
        return out.mapValues { (_, v) -> v.sortedWith(compareBy<CalItem> { it.time.isBlank() }.thenBy { it.time }) }
    }

    /**
     * Quick add (TASKS' +, redesign 2026-11-19), the same writes the bar makes: a TASK goes to the outbox and his list at
     * once with its due date and a check-in; a REMINDER is armed on the phone; an EVENT goes into his phone's calendar
     * (Skye's own), which TASKS reads back. Nothing here waits on the Dell.
     */
    fun quickAdd(kind: String, title: String, date: java.time.LocalDate, time: java.time.LocalTime?, minutes: Int) {
        val words = title.trim()
        if (words.isBlank()) return
        val zone = ZoneId.systemDefault()
        val app = container.appContext
        viewModelScope.launch {
            val now = ZonedDateTime.now(zone)
            val at = date.atTime(time ?: java.time.LocalTime.of(9, 0)).atZone(zone)
            val said =
                runCatching {
                    when (kind) {
                        "EVENT" -> {
                            if (!com.jarvis.app.control.CalendarWriter.allowed(app)) {
                                "Calendar access is off: allow it in Settings to add events."
                            } else {
                                val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.jarvis.app.control.CalendarWriter.add(app, words, at, at.plusMinutes(minutes.toLong().coerceAtLeast(15))) }
                                if (id != null) "Event added — ${at.format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm", java.util.Locale.ENGLISH))}" else "Couldn't add it to your calendar."
                            }
                        }
                        "REMINDER" -> {
                            if (!at.isAfter(now)) {
                                "That time has passed."
                            } else {
                                LocalReminders.add(container, app, words, at)
                                com.jarvis.app.notifications.ReminderSyncWorker.enqueue(app)
                                "Reminder set — ${at.format(DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH))}"
                            }
                        }
                        else -> {
                            val due = date.atTime(time ?: java.time.LocalTime.of(23, 59)).atZone(zone)
                            val dueLabel = "due " + due.format(DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)) + (time?.let { " " + it.format(DateTimeFormatter.ofPattern("HH:mm")) } ?: "")
                            val queued = container.outbox.queueTask(words, dueLabel, due.toOffsetDateTime().toString())
                            com.jarvis.app.brain.CheckIns.setDue(app, words, due.toInstant().toEpochMilli())
                            container.database.taskDao().put(listOf(com.jarvis.app.data.local.CachedTask(com.jarvis.app.data.sync.Outbox.localId(queued), words, dueLabel, "pending", System.currentTimeMillis())))
                            EventLog.record(container.database, EventType.TASK_CREATED, null, mapOf("title" to words, "due" to due.toString(), "via" to "quick add"))
                            "Task saved — $dueLabel"
                        }
                    }
                }.getOrElse { "Couldn't save that: ${it.message ?: "error"}" }
            _state.value = _state.value.copy(toast = said)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** MONEY's "Help Skye learn": what a payment was for, once or for every payment to that payee. */
    fun labelTx(code: String, counterparty: String?, category: String, always: Boolean) {
        val app = container.appContext
        com.jarvis.app.sensors.MoneyLabels.put(app, code, counterparty, category, always)
        _state.value = _state.value.copy(moneyBook = com.jarvis.app.sensors.MoneyLabels.load(app), toast = if (always && counterparty != null) "${counterparty.trim()} is $category from now on." else "Labelled $category.")
        viewModelScope.launch { runCatching { EventLog.record(container.database, EventType.RHYTHM_ADJUST, "money:label", mapOf("category" to category, "always" to always), outcome = "labelled") } }
    }

    private fun weekClasses(ctx: JarvisContext): List<WeekClassDay> {
        val today = ctx.now.toLocalDate()
        val saturday = today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        // The one class that is NEXT, across the week: the first that has not started.
        val next =
            generateSequence(today) { it.plusDays(1) }.takeWhile { !it.isAfter(saturday) }
                .flatMap { d -> runCatching { com.jarvis.app.brain.ScheduleEngine.today(com.jarvis.app.brain.ClassChanges.apply(ctx.slots, d, ctx.changes), d.atTime(12, 0).atZone(ctx.now.zone)) }.getOrDefault(emptyList()).asSequence() }
                .firstOrNull { !it.optional && it.start.isAfter(ctx.now) }
        return generateSequence(today) { it.plusDays(1) }.takeWhile { !it.isAfter(saturday) }.map { day ->
            val noon = day.atTime(12, 0).atZone(ctx.now.zone)
            val resolved = runCatching { com.jarvis.app.brain.ClassChanges.resolveDay(ctx.slots, day, ctx.changes) }.getOrDefault(emptyList())
            val planned = runCatching { com.jarvis.app.brain.ScheduleEngine.today(resolved.filterNot { it.cancelled }.map { it.slot }, noon) }.getOrDefault(emptyList())
            val off =
                resolved.filter { it.cancelled && !it.slot.id.startsWith("event:") }.map { r ->
                    WeekClass(r.slot.startTime.take(5), r.slot.courseCode, r.slot.venue.orEmpty(), 0, 0, status = "CANCELLED")
                }
            val classes =
                (
                    planned.map { s ->
                        val (went, of) = ctx.attendanceByUnit[s.code] ?: (0 to 0)
                        WeekClass(s.start.format(clock), s.code, s.venue.orEmpty(), went, of, clash = planned.any { o -> o !== s && o.start.isBefore(s.end) && s.start.isBefore(o.end) }, status = weekStatus(ctx, s, next), event = s.optional)
                    } + off
                ).sortedBy { it.time }
            val label =
                when (day) {
                    today -> "TODAY · " + day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase() + " " + day.dayOfMonth
                    else -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).uppercase() + " " + day.dayOfMonth
                }
            WeekClassDay(label, day == today, classes, if (classes.isEmpty()) "No classes" else "")
        }.toList()
    }

    /**
     * A class's word on WEEK (the canvas): WENT / MISSED / SKIPPED once it is over, as the day's log says; NEXT for the
     * one class that is next; EARLY for a start before 08:00; LATER for the rest of today; nothing for a later day.
     */
    private fun weekStatus(ctx: JarvisContext, s: com.jarvis.app.brain.ScheduleEngine.Slot, next: com.jarvis.app.brain.ScheduleEngine.Slot?): String {
        val id = "class:${s.code}:${s.start.toLocalDate()}"
        val rows = eventsToday.filter { it.type == EventType.CLASS_STATE && it.refId == id }
        val outcomes = rows.mapNotNull { it.outcome }.toSet()
        // MISSED only on evidence (2026-10-27, ChatGPT's review: "If it only knows the timetable time passed, it should
        // say Attendance not confirmed"): the phone placed him somewhere else while it ran. No place known is no evidence.
        val elsewhere = rows.any { it.outcome == "missed" && com.jarvis.app.brain.EventFields.string(it, "place").let { p -> p != null && p != "CAMPUS" && p != "LECTURE_HALL" } }
        return when {
            s.optional -> ""
            "in_class" in outcomes || "completed" in outcomes -> "WENT"
            "skipped" in outcomes -> "SKIPPED"
            "missed" in outcomes -> if (elsewhere) "MISSED" else "NOT CONFIRMED"
            next != null && s.code == next.code && s.start == next.start -> "NEXT"
            !s.start.isAfter(ctx.now) && s.end.isAfter(ctx.now) -> "NOW"
            s.start.toLocalTime().isBefore(java.time.LocalTime.of(8, 0)) -> "EARLY"
            s.start.toLocalDate() == ctx.now.toLocalDate() && s.start.isAfter(ctx.now) -> "LATER"
            else -> ""
        }
    }

    /**
     * A reminder read off a message says where it came from on the list too (repair notes P,
     * 2026-10-08): "from Isaac Kahura · GDG Core Team 26/27", and how many other groups said it.
     */
    /** "Peggy in WhatsApp · Tue 21:22\n“Nice, then I'll pass by at around 9am for breakfast”". */
    private fun originLine(s: com.jarvis.app.notifications.Source): String {
        val at = java.time.Instant.ofEpochMilli(s.at).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH))
        val who = s.sender?.takeIf { !it.equals(s.chat, ignoreCase = true) }?.let { "$it in ${s.chat}" } ?: s.chat
        return "$who · $at\n“${s.excerpt.take(300)}”"
    }

    private suspend fun withSources(rows: List<Row>): List<Row> =
        rows.map { r ->
            // A task read off a message: where it came from, for the sheet a tap opens (2026-10-27).
            if (r.taskId != null) {
                val p = runCatching { container.taskSources.latest(r.title) }.getOrNull() ?: return@map r
                return@map r.copy(origin = originLine(p.sources.first()))
            }
            val at = r.at
            if (r.reminderId == null || at == null) return@map r
            val p = runCatching { container.provenance.of(r.title, at.toInstant().toEpochMilli()) }.getOrNull() ?: return@map r
            val s = p.sources.first()
            val more = p.sources.map { it.chat }.distinct().size - 1
            val from = "from " + (s.sender?.let { "$it · ${s.chat}" } ?: s.chat) + if (more > 0) " +$more" else ""
            r.copy(meta = listOf(r.meta, from).filter { it.isNotBlank() }.joinToString(" · "))
        }

    /** What is left of today, in order — the gym row with its workout — then every pending task. */
    /** [rows] with each one's status from the resolver, matched by its id. */
    private fun withStatus(rows: List<Row>, statuses: Map<String, com.jarvis.app.ui.ResolvedCommitment>): List<Row> =
        rows.map { r ->
            val s = r.rid?.let { statuses[it] } ?: return@map r
            // What the place says replaces "you took this" on a gym block (2026-10-29): "you are at the gym", "you went".
            val placeSaid = s.why == "you are at the gym" || s.why == "you went"
            val meta =
                if (!placeSaid) r.meta
                else if ("you took this" in r.meta) r.meta.replace("you took this", s.why)
                else listOf(r.meta, s.why).filter { it.isNotBlank() }.joinToString(" · ")
            r.copy(status = s.status, meta = meta)
        }

    private fun todayRows(ctx: JarvisContext, commitments: List<Commitment>): List<Row> {
        // A deadline with no hour is due that day, not an appointment at 23:59 (2026-11-13, "some stupid cat at midnight"):
        // it is on TASKS with its day; only a deadline with a real time stands on the timeline.
        val day = Headlines.today(commitments, ctx.now).filterNot { it.kind == Commitment.Kind.DEADLINE && it.start.toLocalTime() == java.time.LocalTime.of(23, 59) }
        val clashes = Headlines.clashes(day)
        val rows = day.map { c -> row(ctx, c, today = true).let { r -> clashes[c]?.let { r.copy(meta = listOf(r.meta, "clashes with $it").filter { m -> m.isNotBlank() }.joinToString(" · "), pill = "clash") } ?: r } }.toMutableList()
        // An event read off a group and not yet added: "maybe", on the day it is.
        for (m in maybes.filter { it.date == ctx.now.toLocalDate().toString() }) {
            val start = runCatching { ctx.now.toLocalDate().atTime(java.time.LocalTime.parse(m.time)).atZone(ctx.now.zone) }.getOrNull() ?: continue
            if (start.plusHours(2).isBefore(ctx.now)) continue
            rows += Row(id = "maybe:${m.id}", time = Headlines.clock(start, ctx.now), title = m.unit, meta = listOfNotNull(m.venue, m.source.substringBefore(" · ")).joinToString(" · "), pill = "maybe", fixed = true, at = start, tentative = true)
        }
        // Coursework has its own section; the rest of his tasks close the day.
        for (t in ctx.tasks.filterNot { com.jarvis.app.brain.CourseworkBook.isCoursework(it.title) }) {
            // "2/3" when it has a checklist.
            val items = com.jarvis.app.capture.Checklists.of(container.appContext, t.title)
            val ticks = com.jarvis.app.capture.Checklists.progress(items)
            rows += Row(id = t.id, time = "", title = t.title, meta = listOfNotNull(t.detail?.takeIf { it.isNotBlank() }, ticks?.let { "$it ticked" }).joinToString(" · "), pill = "", fixed = false, at = null, taskId = t.id, where = com.jarvis.app.brain.TaskWhere.of(container.appContext, t.id, t.title, t.detail).tag, steps = items)
        }
        // Errands: open today, or waiting for a place — ticked like a task (2026-09-28).
        for (e in com.jarvis.app.brain.Errands.onToday(errands, ctx.now)) {
            rows += Row(id = "errand:${e.id}", time = "", title = e.title, meta = com.jarvis.app.brain.Errands.meta(e, ctx.now), pill = if (com.jarvis.app.brain.Errands.at(e, ctx.place)) "here" else "", fixed = false, at = null)
        }
        return rows.sortedWith(compareBy<Row> { it.at == null }.thenBy { it.at })
    }

    /** The coursework open, due first: the day shown when there is one, "open" when there is none yet. */
    private fun courseworkRows(ctx: JarvisContext): List<Row> {
        val now = ctx.now.toLocalDateTime()
        return ctx.coursework.map { c ->
            val due = c.due
            val soon = due != null && !due.isBefore(now) && java.time.temporal.ChronoUnit.HOURS.between(now, due) <= 48
            Row(
                id = c.taskId ?: "coursework:${c.assessmentId}",
                time = due?.dayOfWeek?.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) ?: "open",
                title = c.title,
                meta = com.jarvis.app.brain.CourseworkBook.meta(c, now),
                pill =
                    when {
                        due == null -> "no date"
                        due.isBefore(now) -> "overdue"
                        soon -> "due"
                        else -> ""
                    },
                fixed = c.taskId == null,
                at = due?.atZone(ctx.now.zone),
                taskId = c.taskId,
                coursework = true,
                inferred = if (due == null && c.taskId != null) com.jarvis.app.brain.CourseworkBook.inferredDay(c, ctx.now.toLocalDate()) else null,
            )
        }
    }

    /**
     * "When is it due?": the date he gives becomes a dated assessment (queued for the Dell, and
     * kept here at once so it shows with the Dell down), and the evening before and the day
     * itself ring ([com.jarvis.app.brain.CourseworkBook.reminderMoments]).
     */
    fun setCourseworkDue(row: Row, date: java.time.LocalDate) {
        val c = ctx?.coursework?.firstOrNull { it.taskId != null && it.taskId == row.taskId } ?: return
        val dayName = "${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${date.dayOfMonth} ${date.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
        _state.value = _state.value.copy(toast = "${c.unit} ${c.label}: due $dayName. Skye will remind you.")
        viewModelScope.launch {
            // The same path a message's due date takes ([com.jarvis.app.brain.CourseworkDue]).
            runCatching { com.jarvis.app.brain.CourseworkDue.attach(container.appContext as com.jarvis.app.JarvisApp, c, date.atTime(23, 59), "set on the home screen") }
            drainOutbox()
            readAndRender(ZonedDateTime.now())
        }
    }

    /** What became of a word that raised a card, in two words. */
    /** His answer on a reading, as the line under it says it. */
    private fun saidOf(s: com.jarvis.app.ai.LabelBook.Status): String =
        when (s.verdict) {
            null -> ""
            com.jarvis.app.ai.LabelBook.RIGHT -> "right"
            com.jarvis.app.ai.LabelBook.NOT_USEFUL -> "not useful"
            else -> s.correct?.let { KIND_WORDS[it]?.lowercase() } ?: s.notKind?.let { "not a $it" } ?: "wrong"
        }

    /** His answer on a line Skye read (roadmap M1): right, not useful, or wrong and what it really was. Kept on the phone. */
    fun label(h: Heard, outcome: String, correct: String?) {
        viewModelScope.launch {
            val kept = runCatching { container.labels.answer(h.id, outcome, correct) }.getOrDefault(false)
            val said = saidOf(com.jarvis.app.ai.LabelBook.Status(h.readAs, outcome, correct))
            _state.value = _state.value.copy(toast = if (kept) "Noted — $said." else "Skye has no reading of that line to correct.")
            readAndRender(ZonedDateTime.now())
        }
    }

    private fun outcomeOf(ref: String?): String {
        val id = ref?.takeIf { it.startsWith("change:") }?.removePrefix("change:")?.toLongOrNull() ?: return ""
        return when (words[id]?.status) {
            com.jarvis.app.data.local.ScheduleChangeRow.PROPOSED -> "waiting on you"
            com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED -> "accepted"
            com.jarvis.app.data.local.ScheduleChangeRow.IGNORED -> "ignored"
            com.jarvis.app.data.local.ScheduleChangeRow.SUPERSEDED -> "replaced by a later word"
            com.jarvis.app.data.local.ScheduleChangeRow.EXPIRED -> "expired unanswered"
            else -> ""
        }
    }

    /** What Jarvis read, newest first — only what needed or said something. */
    /**
     * INBOX (the redesign, 2026-10-14): the people with an ask waiting on him, since he last marked them done — one card
     * each, a group's asks by the person who asked. Only those [com.jarvis.app.brain.PeopleWaiting] says need him: a
     * chat he is in, or a question he answered there, is not a card (2026-10-22, Brian: "not every message should be
     * plastered there").
     */
    private fun waitingPeople(now: ZonedDateTime, units: Collection<String> = emptyList()): List<Person> {
        val prefs = container.appContext.getSharedPreferences(INBOX_PREFS, android.content.Context.MODE_PRIVATE)
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        fun keyOf(h: com.jarvis.app.data.local.HeardMessage) = if (h.group) "${h.convo}|${h.sender.orEmpty().lowercase()}" else h.convo
        val asks = heardRows.filter { it.kind == "ASK" && !com.jarvis.app.brain.PeopleWaiting.mine(it) }.groupBy(::keyOf)
        val nowMs = now.toInstant().toEpochMilli()
        return asks.mapNotNull { (key, list) ->
            val since = prefs.getLong(key, 0L)
            val open = list.filter { it.at > since }.sortedBy { it.at }
            val last = open.lastOrNull() ?: return@mapNotNull null
            val convo = heardRows.filter { it.convo == last.convo }
            // Answered in the chat while no card was opened: a miss for this person's urgency, counted once per ask.
            if (com.jarvis.app.brain.PeopleWaiting.answeredInChat(convo, last.at) && prefs.getLong("answered:$key", 0L) < last.at) {
                prefs.edit().putLong("answered:$key", last.at).putInt("inchat:$key", prefs.getInt("inchat:$key", 0) + 1).apply()
            }
            if (!com.jarvis.app.brain.PeopleWaiting.needsHim(open, convo, seenOf(key), nowMs, units)) return@mapNotNull null
            val all = heardRows.filter { keyOf(it) == key && it.at > since }
            val at = java.time.Instant.ofEpochMilli(last.at).atZone(now.zone)
            val yesterday = at.toLocalDate().isBefore(now.toLocalDate())
            Person(
                key = key,
                name = (if (last.group) last.sender else last.convoTitle)?.takeIf { it.isNotBlank() } ?: last.convoTitle,
                count = all.size.coerceAtLeast(open.size),
                last = if (yesterday) "YESTERDAY" else at.format(clock),
                yesterday = yesterday,
                reading = last.summary.takeIf { last.via != "rules" && it.isNotBlank() && it != last.text }.orEmpty(),
                quotes = open.takeLast(2).map { m -> m.text.trim().replace(Regex("""\s+"""), " ").let { if (it.length > 60) "…" + it.takeLast(58) else it } },
                chat = last.convoTitle,
                lastAt = last.at,
                pkg = list.lastOrNull { it.pkg != null }?.pkg,
            )
        }.sortedByDescending { it.lastAt }
    }

    /**
     * TODAY's clash card (the redesign): he keeps one; the other goes — a block off today, a reminder taken back, a
     * suggestion declined. Anything else opens its own sheet, where he says what happens to it.
     */
    fun drop(row: Row, open: (Row) -> Unit) {
        val calendar = com.jarvis.app.brain.EventDrops.keyOfRow(row.id)
        when {
            // An event from his calendar (2026-10-19: "keep one" did nothing for it): off his day, by its key, with Undo.
            calendar != null -> {
                com.jarvis.app.brain.EventDrops.drop(container.appContext, calendar)
                viewModelScope.launch { runCatching { com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.EVENT_DROPPED, calendar, mapOf("via" to "clash")) } }
                _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == row.id }, toast = "${row.title} is off your day. Tap Undo to put it back.", undoDrop = calendar)
            }
            row.id.startsWith("suggest:") -> declineSuggestion(row)
            row.routine -> blockNotToday(row)
            row.reminderId != null -> removeReminder(row)
            else -> open(row)
        }
    }

    /** What he has done with this person's cards: what [com.jarvis.app.brain.PeopleWaiting.urgency] learns from. */
    private fun seenOf(key: String): com.jarvis.app.brain.PeopleWaiting.Seen {
        val p = container.appContext.getSharedPreferences(INBOX_PREFS, android.content.Context.MODE_PRIVATE)
        return com.jarvis.app.brain.PeopleWaiting.Seen(p.getInt("opens:$key", 0), p.getInt("dones:$key", 0), p.getInt("inchat:$key", 0))
    }

    private fun countFor(key: String, what: String) {
        val p = container.appContext.getSharedPreferences(INBOX_PREFS, android.content.Context.MODE_PRIVATE)
        p.edit().putInt("$what:$key", p.getInt("$what:$key", 0) + 1).apply()
    }

    /** A person waiting on him, opened where they wrote (redesign v2: "easier to just open" the app). Opening is a hit. */
    fun openChat(person: Person) {
        countFor(person.key, "opens")
        if (!com.jarvis.app.control.OpenChat.open(container.appContext, person.pkg, person.chat)) _state.value = _state.value.copy(toast = "Couldn't open ${person.name}'s chat.")
    }

    /** INBOX: done with someone — their asks so far leave the list; a new one brings them back. */
    fun inboxDone(person: Person, sent: Boolean = false) {
        // "Done" without opening is a miss; a reply sent from Skye is a hit.
        countFor(person.key, if (sent) "opens" else "dones")
        container.appContext.getSharedPreferences(INBOX_PREFS, android.content.Context.MODE_PRIVATE).edit().putLong(person.key, person.lastAt).apply()
        _state.value = _state.value.copy(waiting = _state.value.waiting.filterNot { it.key == person.key }, toast = "Done — ${person.name}.")
    }

    /** INBOX: his reply, sent through the chat's own notification reply box on his tap of Send. */
    fun reply(person: Person, text: String) {
        val words = text.trim().takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            val sent =
                runCatching {
                    val (chat, said) = com.jarvis.app.control.Replies.resolve(person.name, words) ?: com.jarvis.app.control.Replies.resolve(person.chat, words) ?: return@runCatching false
                    com.jarvis.app.control.Replies.send(container.appContext, chat, said)
                }.getOrDefault(false)
            if (sent) inboxDone(person, sent = true) else _state.value = _state.value.copy(toast = "That chat's reply box has gone — open ${person.chat} to answer.")
            if (sent) _state.value = _state.value.copy(toast = "Sent to ${person.name}.")
        }
    }

    /** HOME under the ring: what comes after the thing on the ring today, and when to leave for it if it is a class. */
    private fun thenOf(ctx: JarvisContext, commitments: List<Commitment>): Pair<String, String>? {
        val now = ctx.now
        val hero = hero(ctx, commitments)
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val next =
            todayRows(ctx, commitments)
                .filter { it.at != null && it.at.isAfter(now) && it.title.trim('“', '”', '"') != hero?.title?.trim('“', '”', '"') && !it.tentative }
                .minByOrNull { it.at!! } ?: return null
        val cls = ctx.nextClass?.takeIf { it.code == next.title || next.title.startsWith(it.code) }
        val leave = cls?.leaveAt?.takeIf { it.isAfter(now) }?.format(clock).orEmpty()
        return "${next.at!!.format(clock)} ${next.title}" to leave
    }

    private fun heardLines(now: ZonedDateTime): List<Heard> {
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        val shown = setOf("CONFIRM", "EVENT", "CHANGE", "TASK", "REMINDER", "ASK", "LISTING")
        // Every line a model read is here too, fyi and noise included, so he can say whether it was right (roadmap M1).
        val rows = heardRows.filter { (it.kind in shown && it.summary.isNotBlank()) || (it.via == "model" && it.id in labelStatus) }
        // One line per summary: the copy a reading waits under, when the same words came twice.
        val one = rows.groupBy { it.summary.ifBlank { it.text.take(100) } }.values.map { same -> same.filter { it.id in labelStatus }.maxByOrNull { it.at } ?: same.maxBy { it.at } }
        return one
            .sortedByDescending { it.at }
            .take(12)
            .map { h ->
                val status = labelStatus[h.id]
                Heard(
                    id = h.id,
                    kind = h.kind,
                    summary = h.summary.ifBlank { listOfNotNull(h.sender, h.text.replace('\n', ' ').take(100)).joinToString(": ") },
                    source = listOfNotNull(h.convoTitle.takeIf { h.group }, h.sender).joinToString(" · "),
                    time = java.time.Instant.ofEpochMilli(h.at).atZone(now.zone).format(clock),
                    text = h.text,
                    via = h.via,
                    outcome = outcomeOf(h.ref),
                    readAs = status?.kind.orEmpty(),
                    answered = status?.let(::saidOf).orEmpty(),
                )
            }
    }

    /** Today's classes and events that are off ([com.jarvis.app.brain.ClassChanges.resolveDay]), earliest first. */
    private fun cancelledToday(ctx: JarvisContext): List<Cancelled> =
        runCatching { com.jarvis.app.brain.ClassChanges.resolveDay(ctx.slots, ctx.now.toLocalDate(), ctx.changes) }
            .getOrDefault(emptyList())
            .filter { it.cancelled && it.changeId != null }
            .map { Cancelled(it.slot.courseCode, it.slot.startTime.take(5), it.changeId!!, it.source == "You", it.slot.endTime.take(5), it.slot.venue.orEmpty()) }

    /**
     * Undo on a class or event that is off (roadmap M2): the change is taken back, and the ring, TODAY, WEEK and the
     * alarms read the timetable again at once (the worker re-arms what it rings).
     */
    /** Undo on a line of what Skye did: the slot she gave a task, or a class change she applied by herself. */
    fun undoAct(entry: com.jarvis.app.brain.SkyeLog.Entry) {
        val undo = entry.undo ?: return
        _state.value = _state.value.copy(skyeLog = _state.value.skyeLog.filterNot { it.id == entry.id }, toast = "Undone.")
        when {
            undo.startsWith("change:") -> undo.removePrefix("change:").toLongOrNull()?.let { id ->
                viewModelScope.launch {
                    runCatching { com.jarvis.app.brain.ClassChangeIntake.undo(container.database, id, System.currentTimeMillis()) }
                    EventLog.record(container.database, EventType.SKYE_UNDONE, entry.id, mapOf("what" to "change"), outcome = "undone")
                    SensorWorker.enqueue(container.appContext)
                    readAndRender(ZonedDateTime.now())
                }
            }
            undo.startsWith("plan:") ->
                viewModelScope.launch {
                    runCatching { com.jarvis.app.brain.DayTick.unplan(container, container.appContext, undo.removePrefix("plan:")) }
                    readAndRender(ZonedDateTime.now())
                }
        }
    }

    fun undoChange(changeId: Long, title: String) {
        _state.value = _state.value.copy(cancelledToday = _state.value.cancelledToday.filterNot { it.changeId == changeId }, toast = "$title is back on.")
        viewModelScope.launch {
            val undone = runCatching { com.jarvis.app.brain.ClassChangeIntake.undo(container.database, changeId, System.currentTimeMillis()) }.getOrDefault(false)
            if (!undone) _state.value = _state.value.copy(toast = "$title was already on.")
            SensorWorker.enqueue(container.appContext)
            readAndRender(ZonedDateTime.now())
        }
    }

    /**
     * The NOW ring: in a class, how much of it is gone; before the next thing
     * (within three hours), how much of the wait is gone — and the minutes left.
     */
    private fun ring(ctx: JarvisContext, commitments: List<Commitment>): Ring? {
        val now = ctx.now
        val cls = ctx.nextClass
        // The hero is the engine's class while it is live in its sense: ring that class.
        if (cls != null && cls.state in HERO_STATES) {
            if (cls.state == ClassState.IN_CLASS) {
                val total = java.time.Duration.between(cls.start, cls.end).toMinutes().coerceAtLeast(1)
                val left = java.time.Duration.between(now, cls.end).toMinutes().coerceAtLeast(0)
                return Ring(1f - left.toFloat() / total, left.toString(), "MIN LEFT")
            }
            val leave = cls.leaveAt.takeIf { it.isAfter(now) }
            val target = leave ?: cls.start
            val mins = java.time.Duration.between(now, target).toMinutes().coerceAtLeast(0)
            return Ring((1f - mins / 90f).coerceIn(0f, 1f), mins.toString(), if (leave != null) "MIN TO LEAVE" else "MIN TO START")
        }
        val live = commitments.firstOrNull { it.isLive(now) && it.kind == Commitment.Kind.CLASS }
        if (live != null && live.end != null) {
            val total = java.time.Duration.between(live.start, live.end).toMinutes().coerceAtLeast(1)
            val left = java.time.Duration.between(now, live.end).toMinutes().coerceAtLeast(0)
            return Ring(1f - left.toFloat() / total, left.toString(), "MIN LEFT")
        }
        val target = commitments.firstOrNull { it.start.isAfter(now) }?.start ?: return null
        val mins = java.time.Duration.between(now, target).toMinutes()
        if (mins > 180) return null
        return Ring((1f - mins / 180f).coerceIn(0f, 1f), mins.toString(), "MIN")
    }

    /**
     * What Jarvis reads you as doing — shown only for a confident *inference*,
     * never for what the kicker already states plainly (in class, at gym), and
     * never as fact. Its own honesty about provenance keeps the home from
     * narrating the obvious.
     */
    private fun readLine(ctx: JarvisContext): String {
        val a = ctx.assessment
        val pct = (a.activity.confidence * 100).toInt()
        // A stretch under way says more than a read of the moment: "Gym session · 24 min".
        val nowMs = ctx.now.toInstant().toEpochMilli()
        // A stay read off the place log is open only while the phone still reads that place: a
        // stale fix must not keep "Studying · 340 min" on the home after he has gone.
        ctx.sessions.lastOrNull { it.end == null && it.kind != com.jarvis.app.brain.SessionKind.SLEEP && nowMs - it.start in 0..(6 * 60 * 60_000L) && (it.place == null || it.place == ctx.place) }?.let { open ->
            val minutes = (nowMs - open.start) / 60_000L
            val name = when (open.kind) {
                com.jarvis.app.brain.SessionKind.GYM -> "Gym session"
                com.jarvis.app.brain.SessionKind.STUDY -> "Studying"
                com.jarvis.app.brain.SessionKind.CLASS -> "In class"
                com.jarvis.app.brain.SessionKind.TRAVEL -> "On the way"
                com.jarvis.app.brain.SessionKind.SLEEP -> "Asleep"
            }
            return "$name · $minutes min" + if (open.basis == com.jarvis.app.brain.Provenance.INFERRED) " (inferred)" else ""
        }
        return when {
            a.sleep.value == com.jarvis.app.brain.SleepState.ASLEEP -> "You look asleep — holding everything but alarms."
            a.sleep.value == com.jarvis.app.brain.SleepState.SLEEP_CANDIDATE -> "Looks like you're winding down."
            a.activity.value == Activity.UNKNOWN -> ""
            a.activity.basis == com.jarvis.app.brain.Provenance.OBSERVED -> "" // the kicker already says it
            a.activity.confidence < 0.55 -> ""
            else -> "Reading you as ${a.activity.value.name.lowercase().replace('_', ' ')} · $pct%"
        }
    }

    /** The interventions that speak, then the nudges from the phone's own rules. */
    private fun buildAlerts(ctx: JarvisContext): List<Alert> {
        // An event read off a group for today is its "maybe" row in TODAY, with Add / Ignore
        // there: the same question as a card as well would be asked twice.
        val today = ctx.now.toLocalDate().toString()
        val maybeToday = maybes.filter { it.date == today }.map { "change:${it.id}" }.toSet()
        val interventions =
            ctx.interventions
                .filter { it.speaks && it.type != Intervention.TYPE_BRIEF && it.id !in dismissed && answered[it.id] == null && !(it.type == Intervention.TYPE_CLASS && it.status in HERO_STATES.map { s -> s.name }) && !(it.type == Intervention.TYPE_ROUTINE && it.level < 3) }
                .filter { it.id !in maybeToday }
                // An errand here is its TODAY row, marked HERE: the push said it; a card would say it twice.
                .filter { it.type != Intervention.TYPE_ERRAND }
                .map {
                    Alert(
                        id = it.id,
                        action = it.type,
                        title = it.title,
                        detail = it.body,
                        warn = it.urgency == Urgency.HIGH || it.urgency == Urgency.URGENT,
                        actions = it.actions.filter { a -> a != InterventionAction.DISMISS },
                        intervention = true,
                        urgency = it.urgency,
                        why = it.why,
                    )
                }
                // The change he must act on soonest first, then the other changes, then the rest.
                .sortedWith(compareBy<Alert>({ if (it.action == Intervention.TYPE_CHANGE) 0 else 1 }, { -it.urgency.ordinal }))
        // A nag repeats every half hour; the screen shows it once, the latest —
        // and only while it is still true (a 01:28 bedtime nag is not news at 09:06).
        val nowMs = ctx.now.toInstant().toEpochMilli()
        val nudges =
            decisions
                // Said, or held by the attention policy: a held nudge is still true, it
                // just was not pushed — the card is the pull, and it stays.
                .filter { (it.spoke || it.suppressedBy?.startsWith("held:") == true) && it.response == null && it.id !in dismissed && com.jarvis.app.sensors.LocalJarvis.alertFresh(it.action, it.at, nowMs) }
                .sortedByDescending { it.at }
                .distinctBy { it.action }
                .map { d ->
                    Alert(
                        id = d.id,
                        action = d.action,
                        title = NudgeNotifier.TITLES[d.action] ?: d.action.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() },
                        detail = d.reasons.split('\n').filter { it.isNotBlank() }.joinToString("; ").replaceFirstChar { it.uppercase() },
                        warn = d.action in WARN_ACTIONS || d.urgent,
                    )
                }
        // A class on a public holiday on his calendar: asked, never assumed (2026-10-19, Mashujaa Day).
        val holidayCards =
            runCatching {
                com.jarvis.app.brain.Holidays.asks(ctx.now.toLocalDate(), ctx.calendar, ctx.slots, ctx.changes) { id -> com.jarvis.app.brain.Holidays.answered(container.appContext, id) || id in dismissed }
            }.getOrDefault(emptyList()).map { a ->
                Alert(
                    id = a.id,
                    action = "holiday",
                    title = com.jarvis.app.brain.Holidays.title(a, ctx.now.toLocalDate()),
                    detail = "${a.holiday} is a public holiday on your calendar; classes are often off. Skye plans your wake and the trip for it until you say.",
                    warn = false,
                    actions = listOf(InterventionAction.CLASS_OFF, InterventionAction.CLASS_ON),
                    why = listOf("an all-day event on your holidays calendar on a class day"),
                )
            }
        // The P4's doubts about tasks Skye made from messages: keep it, or undo it (2026-10-19).
        val doubtCards =
            doubts.filter { "doubt:${it.lineId}" !in dismissed }.take(2).map { d ->
                Alert(
                    id = "doubt:${d.lineId}",
                    action = "doubt",
                    title = "The P4 doubts a task Skye made: “${d.tasks.first()}”",
                    detail = "It came from ${d.chat}: “${d.text.replace('\n', ' ').take(180)}”. The P4 reads that message as ${if (d.teacherKind == "noise") "chatter" else "just information"}, not something for you to do.",
                    warn = false,
                    actions = listOf(InterventionAction.KEEP, InterventionAction.UNDO),
                    why = listOf("checked on the Dell's P4 against the message's own words"),
                )
            }
        return interventions + holidayCards + doubtCards + nudges
    }

    // --- his answers ------------------------------------------------------------------

    /** The class card's buttons: I'm going / Skip, written where the notification writes them. */
    fun answer(alert: Alert, action: InterventionAction) {
        if (alert.id.startsWith("doubt:")) return answerDoubt(alert, action)
        if (alert.id.startsWith("holiday:")) return answerHoliday(alert, action)
        if (alert.id.startsWith("class:") && action == InterventionAction.CLASS_OFF) return classOff(alert)
        dismissed = dismissed + alert.id
        DismissedBook.add(container.appContext, alert.id)
        answered = answered + (alert.id to action.response)
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id }, toast = when (action) {
            InterventionAction.GOING -> "On your way. Skye will stop nagging."
            InterventionAction.SKIP -> "Skipped."
            InterventionAction.ACCEPT -> if (alert.title.startsWith("Add ")) "Added — Skye will tell you when to leave." else "Timetable changed for that day."
            InterventionAction.IGNORE -> "Ignored."
            InterventionAction.ADJUST -> "Done — your plan matches how you actually live now."
            InterventionAction.KEEP -> if (alert.id.startsWith("applied:")) "Kept." else "Kept. Skye won't ask again this week."
            InterventionAction.UNDO -> "Undone — their next word comes as a card again."
            else -> com.jarvis.app.brain.HomeWhy.Reason.of(action.response)?.said
        })
        viewModelScope.launch {
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, alert.id, action.response) }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** "No class" on "Is COSC 428 on today?" (roadmap M2): his own cancellation, shown struck through with Undo. */
    private fun classOff(alert: Alert) {
        val unit = alert.id.removePrefix("class:").substringBefore(':')
        dismissed = dismissed + alert.id
        DismissedBook.add(container.appContext, alert.id)
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id }, toast = "$unit is off today. Undo is under the ring.")
        viewModelScope.launch {
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, alert.id, InterventionAction.CLASS_OFF.response) }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** His word on a class on a public holiday: on as planned, or off (his own CANCELLED, as from the class sheet). */
    private fun answerHoliday(alert: Alert, action: InterventionAction) {
        val parts = alert.id.removePrefix("holiday:").split(':')
        val unit = parts.getOrNull(0) ?: return
        val date = parts.getOrNull(1) ?: return
        dismissed = dismissed + alert.id
        com.jarvis.app.brain.Holidays.answer(container.appContext, alert.id)
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id }, toast = if (action == InterventionAction.CLASS_OFF) "$unit is off — your wake and the trip move with it." else "Kept — $unit stays on your day.")
        if (action != InterventionAction.CLASS_OFF) return
        viewModelScope.launch {
            val db = container.database
            val nowMs = System.currentTimeMillis()
            val rowId =
                db.scheduleChangeDao().put(
                    com.jarvis.app.data.local.ScheduleChangeRow(
                        unit = unit, kind = com.jarvis.app.brain.ScheduleChange.Kind.CANCELLED.name, date = date, time = null, venue = null,
                        source = "You", excerpt = "You said it is off (public holiday).", confidence = 1.0, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED,
                        createdAt = nowMs, decidedAt = nowMs,
                    ),
                )
            EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$rowId", mapOf("unit" to unit, "kind" to "CANCELLED", "date" to date, "via" to "him", "why" to "holiday"), outcome = "accepted", at = nowMs)
            com.jarvis.app.sensors.SensorWorker.enqueue(container.appContext)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** His word on a task the P4 doubts: kept, or taken back here and on the Dell. The P4 never deletes it itself. */
    private fun answerDoubt(alert: Alert, action: InterventionAction) {
        val lineId = alert.id.removePrefix("doubt:")
        val d = doubts.firstOrNull { it.lineId == lineId }
        dismissed = dismissed + alert.id
        com.jarvis.app.ai.TeacherDoubts.answered(container.appContext, lineId)
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id }, toast = if (action == InterventionAction.UNDO) "Undone — that task is gone." else "Kept.")
        viewModelScope.launch {
            if (action == InterventionAction.UNDO && d != null) {
                val db = container.database
                for (t in runCatching { db.taskDao().pending() }.getOrDefault(emptyList()).filter { p -> d.tasks.any { it.equals(p.title, ignoreCase = true) } }) {
                    runCatching { db.taskDao().setStatus(t.id, "deleted") }
                    runCatching { container.outbox.queueTaskDelete(t.id, t.title) }
                    EventLog.record(db, EventType.TASK_SKIPPED, t.id, mapOf("reason" to "the P4 read its message as information"), outcome = "deleted")
                }
                drainOutbox()
            }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** The hero's own answer buttons — the same path as the card and the notification. */
    fun answerClass(action: InterventionAction) {
        val iv = ctx?.classIntervention ?: return
        answer(Alert(iv.id, iv.type, iv.title, iv.body, false, iv.actions, true), action)
    }

    /**
     * Dismiss an alert. Three dismissals of the same rule disable it: the
     * third is recorded as `stop_this`, which the gates honour for a month.
     * An intervention's dismissal is just that: it is over for this event.
     */
    fun dismiss(alert: Alert) {
        dismissed = dismissed + alert.id
        DismissedBook.add(container.appContext, alert.id)
        _state.value = _state.value.copy(alerts = _state.value.alerts.filterNot { it.id == alert.id })
        if (alert.intervention) {
            viewModelScope.launch { runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, alert.id, InterventionAction.DISMISS.response) } }
            return
        }
        viewModelScope.launch {
            val count = container.sensors.recordDismissal(alert.action)
            val nag = alert.action in com.jarvis.app.sensors.LocalJarvis.NAG_ACTIONS
            val response = if (count >= DISMISSALS_TO_STOP && !nag) "stop_this" else "dismissed"
            runCatching { container.database.decisionDao().respond(alert.id, response) }
            EventLog.record(container.database, EventType.NOTIFICATION_DISMISSED, alert.id, mapOf("action" to alert.action), outcome = response)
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
                            response == "stop_this" -> "Stopped. Skye won't say that again for a month."
                            nag -> "Not now. It comes back while it still holds — turn nags off behind the gear."
                            else -> "Dismissed. ${words(DISMISSALS_TO_STOP - count)} more and it stops."
                        }
                )
        }
    }

    /** The week's costs from the one context, the watch's nights and the phone's own screen time. */
    private fun costs(ctx: JarvisContext): List<com.jarvis.app.brain.Costs.Line> =
        runCatching {
            val now = ctx.now
            val tomorrow = now.toLocalDate().plusDays(1)
            val wake = com.jarvis.app.sensors.RoutinePlanner.wakeTime(ctx.routine, com.jarvis.app.brain.ClassChanges.apply(ctx.slots, tomorrow, ctx.changes), tomorrow, now.zone)
            val screen = runCatching { com.jarvis.app.sensors.Sensors.dailyScreen(container.appContext) }.getOrNull().orEmpty()
            val nextTest =
                ctx.deadlines
                    .filter { com.jarvis.app.brain.WatchFace.isTest(it.kind) }
                    .mapNotNull { d -> runCatching { java.time.LocalDate.parse(d.assessmentDate) }.getOrNull()?.takeIf { !it.isBefore(now.toLocalDate()) }?.let { Headlines.deadlineTitle(d) to it } }
                    .minByOrNull { it.second }
            com.jarvis.app.brain.Costs.lines(
                com.jarvis.app.brain.Costs.Inputs(
                    now = now,
                    sleepHours = ctx.routine.sleepHours,
                    nights = ctx.sleepNights.filter { it.date.isAfter(now.toLocalDate().minusDays(8)) }.map { it.date to it.minutes },
                    bedtime = ctx.bedtime,
                    wake = wake,
                    week = ctx.thisWeek,
                    attendance = ctx.attendanceByUnit,
                    screenToday = screen[now.toLocalDate()]?.first,
                    screenDays = screen.filterKeys { it != now.toLocalDate() }.values.map { it.first },
                    socialToday = screen[now.toLocalDate()]?.second,
                    nextTest = nextTest,
                ),
            )
        }.getOrDefault(emptyList())

    /** "I'm at …": his word about where he is, which outranks the phone's guess for a while (2026-09-28). */
    fun setPlace(place: String) {
        _state.value = _state.value.copy(toast = "You're at ${place.lowercase().replace('_', ' ')}. Skye will go by that.")
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            container.sensors.setManualPlace(place, nowMs)
            EventLog.record(container.database, EventType.PLACE_CHANGED, place, mapOf("via" to "him"), at = nowMs)
            // His word with a sharp fix teaches where that place is, so next time the phone knows it untold
            // (2026-10-10: "tried adding gym to places but it remained at campus").
            runCatching {
                val fix = com.jarvis.app.sensors.Sensors.freshLocation(container.appContext) ?: ctx?.fix
                val spots = container.sensors.spots.first()
                if (fix != null && fix.accuracyM in 1..60 && nowMs - fix.atMillis <= 10 * 60_000L &&
                    spots.none { it.place.equals(place, ignoreCase = true) && com.jarvis.app.sensors.Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) <= it.radiusM + 50 }
                ) {
                    container.sensors.addSpot(NamedSpot(label = "${place.lowercase().replace('_', ' ')} · you said", lat = fix.lat, lon = fix.lon, radiusM = 80, place = place))
                }
            }
            SensorWorker.enqueue(container.appContext)
            readAndRender(ZonedDateTime.now())
        }
    }

    /**
     * "Where are you?" → the map's name for here (2026-09-29): saved as his place, under its kind
     * when the map says one, and Jarvis goes by it now — no Maps link, no typing.
     */
    /** "Not now" on HOME's where-are-you: asked again in three hours. */
    fun laterWhere() {
        com.jarvis.app.brain.RecFeedback.snooze(container.appContext, "ask-where", System.currentTimeMillis())
        _state.value = _state.value.copy(askWhere = false)
    }

    /**
     * "Not sure" on HOME's place or on "Are you at …?" (2026-10-29): Skye drops the place it was going by, says so,
     * and asks again later; a network or a sharp fix brings it back.
     */
    fun notSureWhere() {
        com.jarvis.app.brain.RecFeedback.snooze(container.appContext, "ask-where", System.currentTimeMillis())
        _state.value = _state.value.copy(askWhere = false, toast = "Okay. Skye won't assume where you are until it knows.")
        viewModelScope.launch {
            runCatching { container.sensors.forgetPlace() }
            EventLog.record(container.database, EventType.PLACE_CHANGED, "UNKNOWN", mapOf("via" to "not sure"), at = System.currentTimeMillis())
            SensorWorker.enqueue(container.appContext)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** "Alarm 08:30" on the coach line (2026-11-03): the plan's wake set as a reminder Skye rings, exact, on his tap. */
    fun setCoachAlarm() {
        val at = ctx?.coachWake ?: return
        viewModelScope.launch {
            runCatching { com.jarvis.app.notifications.LocalReminders.add(container, container.appContext, "Wake up", at) }
            _state.value = _state.value.copy(toast = "Alarm set for ${at.format(DateTimeFormatter.ofPattern("HH:mm"))}. Sleep well.")
            readAndRender(ZonedDateTime.now())
        }
    }

    fun saveHere() {
        viewModelScope.launch {
            val context = container.appContext
            val fix = runCatching { com.jarvis.app.sensors.Sensors.freshLocation(context) }.getOrNull() ?: ctx?.fix
            val guess = com.jarvis.app.places.PlaceNamer.here(context, fix)
            if (fix == null || guess == null) {
                _state.value = _state.value.copy(toast = "The map can't name this spot right now — pick a place or add one in Settings.")
                return@launch
            }
            val place = com.jarvis.app.brain.PlaceKinds.placeOf(guess)
            container.sensors.addSpot(NamedSpot(label = guess.label, lat = fix.lat, lon = fix.lon, radiusM = 150, place = place))
            val nowMs = System.currentTimeMillis()
            container.sensors.setManualPlace(place, nowMs)
            EventLog.record(container.database, EventType.PLACE_NAMED, place, mapOf("label" to guess.label, "via" to "map+him"), at = nowMs)
            _state.value = _state.value.copy(toast = "Saved ${guess.label}. Skye will know it next time.", hereLabel = "")
            SensorWorker.enqueue(context)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** What he can say about one class from its row (2026-09-28: "unable to skip"). */
    enum class ClassWord(val label: String) {
        SKIP("Skipping it"),
        CANCELLED("It's cancelled"),
        HERE("I'm here"),
        WAS_THERE("I was there"),
        DID_NOT_HAPPEN("It didn't happen"),
    }

    /**
     * His word about a class, from its TODAY row. A skip or an arrival is his answer to that
     * class, as from the card. "It's cancelled" is a change he accepts himself. "I was there"
     * and "It didn't happen" correct a class Jarvis marked missed, so it does not count
     * against him when attendance is learned.
     */
    fun classWord(row: Row, word: ClassWord) {
        val id = row.classId ?: return
        _state.value = _state.value.copy(toast = when (word) {
            ClassWord.SKIP -> "Skipped ${row.title}. Skye won't send you to it."
            ClassWord.CANCELLED -> "${row.title} is off for that day."
            ClassWord.HERE -> "Noted — you're at ${row.title}."
            ClassWord.WAS_THERE -> "Counted as attended."
            ClassWord.DID_NOT_HAPPEN -> "Taken out of your record."
        })
        viewModelScope.launch {
            val app = container.appContext as com.jarvis.app.JarvisApp
            val db = container.database
            val nowMs = System.currentTimeMillis()
            when (word) {
                // His skip is kept as a skip (attendance learns from it) and takes the class or event off his day: crossed
                // off on TODAY with Undo, gone from HOME's NEXT, no "leave by" (2026-10-27, Brian: "skipping … should cancel
                // it and show it's crossed off, coz am not going, why is my home screen still showing it").
                ClassWord.SKIP -> {
                    runCatching { InterventionReceiver.respond(app, id, InterventionAction.SKIP.response) }
                    val unit = row.classUnit
                    val date = row.classDate
                    if (unit != null && date != null) {
                        com.jarvis.app.brain.crossOff(db, unit, date, nowMs)
                    }
                }
                ClassWord.HERE -> {
                    EventLog.record(db, EventType.CLASS_STATE, id, mapOf("state" to com.jarvis.app.brain.ClassState.ARRIVED.name, "via" to "him"), at = nowMs)
                    container.sensors.setManualPlace("LECTURE_HALL", nowMs)
                }
                ClassWord.WAS_THERE -> EventLog.record(db, EventType.CLASS_STATE, id, mapOf("state" to com.jarvis.app.brain.ClassState.DONE.name, "via" to "correction"), outcome = "completed", at = nowMs)
                ClassWord.DID_NOT_HAPPEN -> EventLog.record(db, EventType.CLASS_STATE, id, mapOf("via" to "correction"), outcome = "cancelled", at = nowMs)
                ClassWord.CANCELLED -> {
                    val unit = row.classUnit ?: return@launch
                    val date = row.classDate ?: return@launch
                    val rowId =
                        db.scheduleChangeDao().put(
                            com.jarvis.app.data.local.ScheduleChangeRow(
                                unit = unit, kind = com.jarvis.app.brain.ScheduleChange.Kind.CANCELLED.name, date = date, time = null, venue = null,
                                source = "You", excerpt = "You said it is off.", confidence = 1.0, status = com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED,
                                createdAt = nowMs, decidedAt = nowMs,
                            ),
                        )
                    com.jarvis.app.brain.ClassChangeIntake.settle(db, rowId, nowMs)
                    EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:$rowId", mapOf("unit" to unit, "kind" to "CANCELLED", "date" to date, "via" to "him"), outcome = "accepted", at = nowMs)
                }
            }
            SensorWorker.enqueue(app)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Add or ignore an event proposal straight from its "maybe" row. */
    fun decideMaybe(row: Row, add: Boolean) {
        val id = row.id.removePrefix("maybe:").toLongOrNull() ?: return
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == row.id }, toast = if (add) "Added ${row.title}." else "Ignored ${row.title}.")
        viewModelScope.launch {
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, "change:$id", if (add) InterventionAction.ACCEPT.response else InterventionAction.IGNORE.response) }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A chore ticked: recorded as done today, so the planner leaves it out until it is due again. */
    fun choreDone(name: String) {
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id.contains(":chore:$name:") }, toast = "$name — done.")
        viewModelScope.launch {
            EventLog.record(container.database, EventType.CHORE_DONE, name, mapOf("place" to ctx?.place), outcome = "done")
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Tick a task off. Written to Room first, sent through the outbox second. */
    fun completeTask(id: String) {
        if (":chore:" in id) return choreDone(id.substringAfter(":chore:").substringBeforeLast(":"))
        if (id.startsWith("errand:")) {
            _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == id }, toast = "Done.")
            viewModelScope.launch {
                val nowMs = System.currentTimeMillis()
                runCatching { container.database.errandDao().done(id.removePrefix("errand:"), nowMs) }
                EventLog.record(container.database, EventType.TASK_COMPLETED, id, mapOf("place" to ctx?.place), outcome = "completed", at = nowMs)
                readAndRender(ZonedDateTime.now())
            }
            return
        }
        // A CAT or assignment with no task behind it (2026-11-13: its tick did nothing and the card came back). Done is
        // kept by the work itself, every filing of it at once, and what was set to ring for it is taken down.
        if (id.startsWith("coursework:")) {
            _state.value = _state.value.copy(coursework = _state.value.coursework.filterNot { it.id == id }, toast = "Done.")
            viewModelScope.launch {
                val all = runCatching { container.database.academicDao().assessments() }.getOrDefault(emptyList())
                val ticked = all.firstOrNull { it.id == id.removePrefix("coursework:") }
                if (ticked != null) {
                    val key = com.jarvis.app.brain.CourseworkDone.key(ticked)
                    val same = all.filter { com.jarvis.app.brain.CourseworkDone.key(it) == key }
                    com.jarvis.app.brain.CourseworkDone.mark(container.appContext, ticked)
                    val title = ticked.title?.trim().orEmpty()
                    val ringing = runCatching { container.database.reminderDao().upcoming(System.currentTimeMillis()) }.getOrDefault(emptyList())
                    for (r in ringing.filter { r -> (title.isNotEmpty() && r.title.startsWith(title)) || same.any { r.id.startsWith("deadline:${it.id}") } }) {
                        runCatching { LocalReminders.remove(container, container.appContext, r) }
                    }
                    EventLog.record(container.database, EventType.TASK_COMPLETED, id, mapOf("what" to "coursework", "unit" to ticked.courseCode, "filings" to same.size), outcome = "completed")
                    drainOutbox()
                }
                readAndRender(ZonedDateTime.now())
            }
            return
        }
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == id }, coursework = _state.value.coursework.filterNot { it.id == id })
        viewModelScope.launch {
            runCatching { container.database.taskDao().setStatus(id, "done") }
            EventLog.record(container.database, EventType.TASK_COMPLETED, id, mapOf("place" to ctx?.place, "state" to ctx?.state?.name), outcome = "completed")
            container.outbox.queueTaskComplete(id)
            drainOutbox()
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A task he is not doing, and why — structured, for the record. */
    fun skipTask(id: String, reason: String) {
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == id }, coursework = _state.value.coursework.filterNot { it.id == id }, toast = "Skipped — $reason.")
        viewModelScope.launch {
            runCatching { container.database.taskDao().setStatus(id, "skipped") }
            // Told to the Dell too: the next sync used to restore it as pending, and day 8 it was back.
            container.outbox.queueTaskSkip(id)
            drainOutbox()
            EventLog.record(container.database, EventType.TASK_SKIPPED, id, mapOf("reason" to reason, "place" to ctx?.place, "state" to ctx?.state?.name), outcome = reason)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Take a reminder back: silenced here now, the Dell told when it can be. */
    fun removeReminder(row: Row) {
        val id = row.reminderId ?: return
        _state.value =
            _state.value.copy(
                today = _state.value.today.filterNot { it.id == row.id },
                tomorrow = _state.value.tomorrow.filterNot { it.id == row.id },
                ahead = _state.value.ahead.filterNot { it.id == row.id },
                toast = "Removed “${row.title}”.",
            )
        viewModelScope.launch {
            val entity = runCatching { container.database.reminderDao().byId(id) }.getOrNull()
            if (entity != null) runCatching { LocalReminders.remove(container, container.appContext, entity) }
            drainOutbox()
            readAndRender(ZonedDateTime.now())
        }
    }

    // --- the edit sheet (2026-10-09) -----------------------------------------------------

    /** A reminder renamed and moved in one go: the old one is gone, here and on the Dell; where it came from moves with it. */
    fun editReminder(row: Row, title: String, date: java.time.LocalDate, time: java.time.LocalTime) {
        val id = row.reminderId ?: return
        viewModelScope.launch {
            val entity = runCatching { container.database.reminderDao().byId(id) }.getOrNull() ?: return@launch
            val at = date.atTime(time).atZone(ZonedDateTime.now().zone)
            val words = title.trim().ifBlank { entity.title }
            runCatching {
                LocalReminders.remove(container, container.appContext, entity)
                LocalReminders.add(container, container.appContext, words, at)
                com.jarvis.app.brain.TakenMoves.followReminder(container.appContext, entity.title, entity.fireAt, at)
                container.provenance.of(entity.title, entity.fireAt)?.sources?.forEach { container.provenance.add(words, at.toInstant().toEpochMilli(), it) }
            }
            drainOutbox()
            _state.value = _state.value.copy(toast = "Moved — ${LocalReminders.displayTitle(words)} · ${at.format(DateTimeFormatter.ofPattern("EEE HH:mm"))}")
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A plan block moved by hand: it keeps its length and starts where he put it. */
    fun moveBlock(row: Row, time: java.time.LocalTime) {
        val key = row.blockKey() ?: return
        val day = row.at?.toLocalDate() ?: java.time.LocalDate.now()
        _state.value = _state.value.copy(toast = "${row.title} → %02d:%02d".format(time.hour, time.minute))
        viewModelScope.launch {
            // A taken offer moves with its reminder (device audit D1/D2); a routine block keeps the overlay.
            val at = day.atTime(time).atZone(java.time.ZoneId.systemDefault())
            val taken = key.startsWith("pick:") && com.jarvis.app.brain.TakenMoves.move(container, container.appContext, day, key, at)
            if (!taken) {
                com.jarvis.app.brain.PlanMoves.move(container.appContext, day, key, time)
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "move:$key", mapOf("to" to time.toString(), "via" to "edit sheet"), outcome = "moved")
            }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** His answer to what Skye asked: kept, and the day re-read with it. */
    fun answerQuestion(id: String, values: List<String>) {
        // Where Skye's two readers disagreed (roadmap M4): his answer is a label on that line.
        if (id.startsWith(com.jarvis.app.ai.HeadAsks.PREFIX)) {
            val a = com.jarvis.app.ai.HeadAsks.answered(container.appContext, id, values.firstOrNull().orEmpty(), ZonedDateTime.now())
            val toast =
                when {
                    a?.again == true -> "Which was it? Every kind is there now."
                    a?.outcome != null -> "Thanks — both readers learn from that."
                    else -> "Left unanswered — nothing learned from it."
                }
            _state.value = _state.value.copy(question = null, toast = toast)
            val outcome = a?.outcome
            viewModelScope.launch {
                if (outcome != null) runCatching { container.labels.answer(id.removePrefix(com.jarvis.app.ai.HeadAsks.PREFIX), outcome, a.correct) }
                readAndRender(ZonedDateTime.now())
            }
            return
        }
        com.jarvis.app.brain.Questions.answer(container.appContext, id, values)
        _state.value = _state.value.copy(question = null, toast = "Got it — Skye plans with that.")
        viewModelScope.launch {
            // A question the P4 may have guessed on: his answer confirms or rejects its records on the Dell (milestone 3).
            val key = com.jarvis.app.ai.Nightly.keyOf(id)
            if (key != null && values.isNotEmpty()) runCatching { container.outbox.queueRecordAnswer(com.jarvis.app.data.remote.RecordAnswer(key, values.first())) }
            EventLog.record(container.database, EventType.RHYTHM_ADJUST, "question:$id", mapOf("answer" to values.joinToString(", ")), outcome = "answered")
            readAndRender(ZonedDateTime.now())
        }
    }

    private val briefPrefs get() = container.appContext.getSharedPreferences("skye_brief_card", android.content.Context.MODE_PRIVATE)

    /**
     * The brief for now, or null: the weekly one on Saturday evening and Sunday, else the morning one from when he is up
     * until noon — the P4's words when it wrote them, Gemma's when it did, the phone's own lines when neither could.
     * Gone once he says "Got it".
     */
    private fun briefCard(ctx: com.jarvis.app.brain.JarvisContext): BriefCard? {
        val now = ctx.now
        val awake = ctx.state != com.jarvis.app.brain.RoutineState.SLEEP_WINDOW || ctx.upNow
        // The robot's test copy may show the morning brief at any hour (debug op brief_show); the release never.
        val forced = com.jarvis.app.BuildConfig.DEBUG && briefPrefs.getBoolean("force", false)
        if (!forced && com.jarvis.app.ai.WeeklyBrief.due(now)) {
            val week = com.jarvis.app.ai.WeeklyBrief.weekOf(now)
            val facts = com.jarvis.app.ai.WeeklyBrief.facts(ctx)
            val id = "week:$week"
            if (facts.isNotEmpty() && !briefPrefs.getBoolean("read:$id", false)) {
                val written = com.jarvis.app.ai.WeeklyBrief.written(container.appContext, week, facts)
                return BriefCard(id, "Your week", written ?: facts.joinToString("\n\n"), if (written != null) "p4" else "skye", briefPrefs.getBoolean("popped:$id", false))
            }
        }
        if (!forced && (!awake || now.hour !in 5..11)) return null
        val day = now.toLocalDate()
        val id = "morning:$day"
        if (briefPrefs.getBoolean("read:$id", false)) return null
        val b = com.jarvis.app.ai.TodayBrief.morning(container.appContext, ctx)
        return BriefCard(id, "Good morning", b.text, b.by, briefPrefs.getBoolean("popped:$id", false))
    }

    /** Today's brief at any hour, read or not, for TODAY's "Today's brief" line (Brian, 2026-10-27); worked out on open. */
    fun todayBrief(open: Boolean) {
        if (!open) {
            _state.value = _state.value.copy(briefToday = null)
            return
        }
        viewModelScope.launch {
            val card =
                withContext(Dispatchers.Default) {
                    runCatching {
                        val ctx = this@HomeViewModel.ctx ?: container.context.build()
                        val b = com.jarvis.app.ai.TodayBrief.morning(container.appContext, ctx)
                        BriefCard("today:${ctx.now.toLocalDate()}", b.title, b.text, b.by, popped = true)
                    }.getOrNull()
                }
            _state.value = _state.value.copy(briefToday = card ?: BriefCard("today", "Today's brief", "No brief could be made just now.", "skye", popped = true))
        }
    }

    /** The brief opened by itself: once is enough. */
    fun briefPopped(id: String) {
        briefPrefs.edit().putBoolean("popped:$id", true).apply()
        _state.value.brief?.takeIf { it.id == id }?.let { _state.value = _state.value.copy(brief = it.copy(popped = true)) }
    }

    /** "Got it": the brief leaves HOME for the day (or the week). */
    fun briefRead(id: String) {
        briefPrefs.edit().putBoolean("read:$id", true).putBoolean("popped:$id", true).apply()
        val by = _state.value.brief?.by.orEmpty()
        _state.value = _state.value.copy(brief = null)
        viewModelScope.launch { runCatching { EventLog.record(container.database, EventType.RHYTHM_ADJUST, "brief:$id", mapOf("by" to by), outcome = "read") } }
    }

    /** "Later": the question comes back tomorrow. */
    fun laterQuestion(id: String) {
        com.jarvis.app.brain.Questions.later(container.appContext, id, java.time.LocalDate.now())
        _state.value = _state.value.copy(question = null)
        viewModelScope.launch { readAndRender(ZonedDateTime.now()) }
    }

    /** A task's checklist, by its title (Checklists). */
    fun checklist(row: Row): List<com.jarvis.app.capture.Checklists.Item> = com.jarvis.app.capture.Checklists.of(container.appContext, row.title)

    fun tickItem(row: Row, index: Int) {
        com.jarvis.app.capture.Checklists.toggle(container.appContext, row.title, index)
        val items = checklist(row)
        // The last item ticked: the task asks to be ticked too, in words, not by itself.
        if (items.isNotEmpty() && items.all { it.done }) _state.value = _state.value.copy(toast = "All ${items.size} done — tick ${row.title} off?")
        viewModelScope.launch { readAndRender(ZonedDateTime.now()) }
    }

    fun addItem(row: Row, text: String) {
        com.jarvis.app.capture.Checklists.add(container.appContext, row.title, text)
        viewModelScope.launch { readAndRender(ZonedDateTime.now()) }
    }

    /** A plan block off today; the routine itself is untouched. */
    fun blockNotToday(row: Row) {
        val key = row.blockKey() ?: return
        val day = row.at?.toLocalDate() ?: java.time.LocalDate.now()
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == row.id }, toast = "Off today — ${row.title}.")
        viewModelScope.launch {
            com.jarvis.app.capture.NotToday.add(container.appContext, day, key)
            // An offer he had taken rang at its start: that ring goes with it, now, not at the worker's next tick.
            if (key.startsWith("pick:")) {
                val nowMs = System.currentTimeMillis()
                runCatching {
                    val taken = com.jarvis.app.brain.DayOptimizer.picks(container.appContext, day).filter { "pick:${it.kind}:${it.title.lowercase().replace(' ', '_')}" == key }
                    container.database.reminderDao().upcoming(nowMs)
                        .filter { r -> taken.any { p -> com.jarvis.app.brain.DayOptimizer.madeFor(r, p.title, p.startMs) } }
                        .forEach { LocalReminders.remove(container, container.appContext, it) }
                }
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, key, mapOf("dropped" to row.title, "via" to "not today"), outcome = "not_today")
            }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A ring for a task, today at [time] (tomorrow when that has passed). */
    fun remindTask(row: Row, time: java.time.LocalTime) {
        viewModelScope.launch {
            val now = ZonedDateTime.now()
            var at = now.toLocalDate().atTime(time).atZone(now.zone)
            if (!at.isAfter(now)) at = at.plusDays(1)
            runCatching { LocalReminders.add(container, container.appContext, row.title, at) }
            drainOutbox()
            _state.value = _state.value.copy(toast = "Reminder — ${row.title} · ${at.format(DateTimeFormatter.ofPattern("EEE HH:mm"))}")
            readAndRender(ZonedDateTime.now())
        }
    }

    /** What the sheet shows for a task: its date, when it has one, and its notes without the "due …" label. */
    fun taskDue(row: Row): Long? = com.jarvis.app.brain.CheckIns.dueTasks(container.appContext)[row.title]

    fun taskWhere(row: Row): com.jarvis.app.brain.TaskWhere.Where =
        com.jarvis.app.brain.TaskWhere.of(container.appContext, row.taskId ?: row.id, row.title, taskNotes(row))

    /**
     * Where a task happens, as he set it: a place makes it an errand there (said when he arrives), online or anywhere
     * takes that away. The row's tag changes at once.
     */
    fun setTaskWhere(row: Row, where: com.jarvis.app.brain.TaskWhere.Where) {
        val id = row.taskId ?: row.id
        com.jarvis.app.brain.TaskWhere.set(container.appContext, id, where)
        viewModelScope.launch {
            val errands = container.database.errandDao()
            runCatching {
                if (where.place == null) errands.delete("task:$id")
                else errands.put(com.jarvis.app.data.local.ErrandRow("task:$id", row.title, where.place, null, null, System.currentTimeMillis(), null, null))
            }
            readAndRender(ZonedDateTime.now())
        }
    }

    fun taskNotes(row: Row): String =
        row.meta.split(" · ").filterNot { it.startsWith("due ") || Regex("""^\d+/\d+ ticked$""").matches(it) }.joinToString(" · ")

    /**
     * The task as he edited it on the sheet (2026-10-13, Brian: "why can't i just tap on the task and modify or edit
     * however i want"): a new name, a day and time or none, notes. Here at once, on the Dell through the outbox; its
     * checklist and its "done?" check-in follow the new name.
     */
    fun editTask(row: Row, title: String, date: java.time.LocalDate?, time: java.time.LocalTime?, notes: String) {
        val id = row.taskId ?: row.id
        val old = row.title
        val name = title.trim().ifBlank { old }
        val now = ZonedDateTime.now()
        val due = date?.atTime(time ?: java.time.LocalTime.of(9, 0))?.atZone(now.zone)
        val label = due?.let { "due " + com.jarvis.app.capture.CaptureViewModel.whenLabel(it, now) }
        val detail = listOfNotNull(label, notes.trim().takeIf { it.isNotBlank() }).joinToString(" · ")
        val ticks = row.meta.split(" · ").firstOrNull { Regex("""^\d+/\d+ ticked$""").matches(it) }
        val meta = listOfNotNull(detail.takeIf { it.isNotBlank() }, ticks).joinToString(" · ")
        fun Row.edited() = if (this.id == row.id) copy(title = name, meta = meta) else this
        _state.value =
            _state.value.copy(
                today = _state.value.today.map { it.edited() },
                tomorrow = _state.value.tomorrow.map { it.edited() },
                ahead = _state.value.ahead.map { it.edited() },
                toast = "Saved — $name" + (label?.let { ", $it" } ?: ""),
            )
        viewModelScope.launch {
            val app = container.appContext
            runCatching { container.database.taskDao().put(listOf(CachedTask(id, name, detail.ifBlank { null }, "pending", System.currentTimeMillis()))) }
            if (name != old) {
                // His name for a task a message made is how the P4 learns to name them (2026-11-04).
                if (fromMessage(row)) EventLog.record(container.database, EventType.TASK_RENAMED, id, mapOf("from" to old, "to" to name))
                com.jarvis.app.capture.Checklists.rename(app, old, name)
                com.jarvis.app.brain.CheckIns.clearDue(app, old)
            }
            if (due != null) com.jarvis.app.brain.CheckIns.setDue(app, name, due.toInstant().toEpochMilli()) else com.jarvis.app.brain.CheckIns.clearDue(app, name)
            container.outbox.queueTaskEdit(
                id, old,
                com.jarvis.app.data.remote.TaskEdit(title = name, detail = detail, dueAt = due?.toOffsetDateTime()?.toString(), clearDue = due == null),
            )
            EventLog.record(container.database, EventType.TASK_CREATED, id, mapOf("edited" to true, "title" to name, "due" to due?.toString()))
            drainOutbox()
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A recommendation's answer (spec §8): its intervention's own action, then it leaves the line. */
    fun recAct(rec: com.jarvis.app.brain.Recommendation, action: com.jarvis.app.brain.InterventionAction) {
        val id = rec.interventionId ?: return
        viewModelScope.launch {
            runCatching { InterventionReceiver.respond(container.appContext as com.jarvis.app.JarvisApp, id, action.response) }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Snooze (3 h) or "Not useful" (7 days, logged) on a recommendation. */
    fun recHide(rec: com.jarvis.app.brain.Recommendation, notUseful: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (notUseful) com.jarvis.app.brain.RecFeedback.notUseful(container.appContext, rec.id, nowMs) else com.jarvis.app.brain.RecFeedback.snooze(container.appContext, rec.id, nowMs)
        viewModelScope.launch {
            EventLog.record(container.database, EventType.REC_FEEDBACK, rec.id, mapOf("scope" to rec.scope.name, "action" to if (notUseful) "not_useful" else "snooze", "certainty" to rec.certainty.name), outcome = if (notUseful) "not_useful" else "snoozed", at = nowMs)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** A task a message made, kept as his (2026-10-28): it leaves NEEDS YOU and stays on his list. */
    fun keepTask(row: Row) {
        val id = row.taskId ?: row.id
        com.jarvis.app.notifications.KeptTasks.keep(container.appContext, id)
        _state.value = _state.value.copy(keptTasks = _state.value.keptTasks + id, toast = "Kept — ${row.title}.")
    }

    /** A task gone for good, here and on the Dell. */
    /** "Not a task" (roadmap M1): deleted, and the reading that made it is kept as wrong, not a task. */
    fun notATask(row: Row) {
        deleteTask(row)
        viewModelScope.launch {
            val kept = runCatching { container.labels.notATask(row.title) }.getOrDefault(false)
            _state.value = _state.value.copy(toast = if (kept) "Deleted — noted it wasn't a task." else "Deleted — ${row.title}.")
        }
    }

    /** A task a message made (its notes say where it was asked), so "Not a task" can say so. */
    fun fromMessage(row: Row): Boolean = taskNotes(row).contains("Asked in ")

    fun deleteTask(row: Row) {
        val id = row.taskId ?: row.id
        _state.value = _state.value.copy(today = _state.value.today.filterNot { it.id == row.id }, toast = "Deleted — ${row.title}.")
        viewModelScope.launch {
            runCatching { container.database.taskDao().setStatus(id, "skipped") }
            runCatching { container.outbox.queueTaskDelete(id, row.title) }
            EventLog.record(container.database, EventType.TASK_SKIPPED, id, mapOf("reason" to "deleted"), outcome = "deleted")
            // Deleting a task a message made says what "Not a task" says, with no extra tap (2026-11-04).
            if (fromMessage(row)) runCatching { container.labels.notATask(row.title) }
            drainOutbox()
            readAndRender(ZonedDateTime.now())
        }
    }

    // --- the gym ----------------------------------------------------------------------

    /** Done / Skip on one exercise; Next is Done on the current one. Recorded per day, nobody told. */
    fun gymMark(index: Int, done: Boolean) {
        val c = ctx ?: return
        val workout = c.workout ?: return
        val ticks = if (done) c.gymTicks + index else c.gymTicks - index
        val skips = if (done) c.gymSkips - index else c.gymSkips + index
        viewModelScope.launch {
            val db = container.database
            val now = System.currentTimeMillis()
            val date = c.now.toLocalDate()
            val before = c.gymSession
            val row = GymSession.record(before, date, workout, ticks, skips, now)
            runCatching { db.workoutDao().put(row) }
            if (before?.startedAt == null) EventLog.record(db, EventType.GYM_STARTED, row.date, mapOf("workout" to workout.name), at = now)
            EventLog.record(db, EventType.GYM_EXERCISE, row.date, mapOf("exercise" to workout.exercises.getOrNull(index), "done" to done), outcome = if (done) "done" else "skipped", at = now)
            if (row.endedAt != null && before?.endedAt == null) {
                EventLog.record(
                    db,
                    EventType.GYM_COMPLETED,
                    row.date,
                    mapOf("workout" to workout.name, "completed" to ticks.size, "skipped" to skips.size, "minutes" to ((row.endedAt - (row.startedAt ?: row.endedAt)) / 60_000L)),
                    outcome = if (skips.isEmpty()) "completed" else "partial",
                    at = now,
                )
            }
            readAndRender(ZonedDateTime.now())
        }
    }

    /** Untick: he tapped a done exercise again. */
    fun gymUndo(index: Int) {
        val c = ctx ?: return
        val workout = c.workout ?: return
        viewModelScope.launch {
            val row = GymSession.record(c.gymSession, c.now.toLocalDate(), workout, c.gymTicks - index, c.gymSkips - index, System.currentTimeMillis()).copy(endedAt = null)
            runCatching { container.database.workoutDao().put(row) }
            readAndRender(ZonedDateTime.now())
        }
    }

    // --- places -----------------------------------------------------------------------

    /** One tap: this Wi-Fi (and the spot it was seen at) is HOME / CAMPUS / …. */
    fun namePlace(ssid: String, place: String) {
        _state.value = _state.value.copy(newPlace = null, toast = "$ssid is ${place.lowercase().replace('_', ' ')} now.")
        viewModelScope.launch {
            val db = container.database
            val row = runCatching { db.placeCandidateDao().byName(ssid) }.getOrNull()
            container.sensors.setPlace(ssid, place)
            if (row?.lat != null && row.lon != null) {
                runCatching { container.sensors.addSpot(NamedSpot(label = "$place @ $ssid", lat = row.lat, lon = row.lon, radiusM = 150, place = place)) }
            }
            runCatching { db.placeCandidateDao().delete(ssid) }
            EventLog.record(db, EventType.PLACE_NAMED, place, mapOf("wifi" to true, "spot" to (row?.lat != null)))
            SensorWorker.enqueue(container.appContext)
            readAndRender(ZonedDateTime.now())
        }
    }

    /** "Not a place": never ask about this network again. */
    fun declinePlace(ssid: String) {
        _state.value = _state.value.copy(newPlace = null)
        viewModelScope.launch {
            val db = container.database
            runCatching { db.placeCandidateDao().byName(ssid)?.let { db.placeCandidateDao().put(it.copy(declined = true)) } }
            readAndRender(ZonedDateTime.now())
        }
    }

    fun clearToast() {
        _state.value = _state.value.copy(toast = null, undoDrop = null)
    }

    /** The dropped calendar occurrence back on his day. */
    fun undoDrop() {
        val key = _state.value.undoDrop ?: return
        com.jarvis.app.brain.EventDrops.undo(container.appContext, key)
        _state.value = _state.value.copy(toast = "Back on your day.", undoDrop = null)
        viewModelScope.launch { runCatching { com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.EVENT_DROPPED, key, mapOf("undone" to true)) } }
        com.jarvis.app.sensors.SensorWorker.enqueue(container.appContext)
    }

    private fun words(n: Int): String = when (n) { 1 -> "One"; 2 -> "Two"; else -> n.toString() }

    private companion object {
        /** A return home syncs at most this often (audit 2 N20). */
        const val LOAD_EVERY_MS = 60_000L

        /** The most AHEAD rows shown at once; the rest are a quiet "+N more". */
        const val AHEAD_SHOWN = 4
        const val DISMISSALS_TO_STOP = 3
        val WARN_ACTIONS = setOf("CHARGE_NOW", "UNUSUAL_DRAIN", "FINANCIAL_WARNING")
        val HERO_STATES = setOf(ClassState.PREPARE, ClassState.LEAVE_NOW, ClassState.RUNNING_LATE, ClassState.TRAVELLING, ClassState.ARRIVED, ClassState.IN_CLASS)
    }
}

/** The alerts he dismissed or answered, by id, for two days: they stay gone after the app restarts. */
object DismissedBook {
    private const val PREFS = "jarvis_dismissed"
    private const val KEEP_MS = 2L * 24 * 60 * 60_000L

    fun load(context: android.content.Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        val p = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val all = p.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }
        val stale = all.filter { nowMs - it.second > KEEP_MS }.map { it.first }
        if (stale.isNotEmpty()) p.edit().apply { stale.forEach { remove(it) } }.apply()
        return all.filter { nowMs - it.second <= KEEP_MS }.map { it.first }.toSet()
    }

    fun add(context: android.content.Context, id: String, nowMs: Long = System.currentTimeMillis()) =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putLong(id, nowMs).apply()
}
