package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.ReadingRow
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.HealthConnect
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.Sensors
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * What a caller already read this tick, so the engine does not read it twice.
 * The sensor worker fills this in; the screen leaves it empty and the engine
 * reads what the store and the OS have.
 */
data class FreshSignals(
    val battery: BatteryReading? = null,
    val drainPctPerHour: Double? = null,
    val place: String? = null,
    val screenOn: Boolean? = null,
    val screenOnMinutes: Int? = null,
    val device: DeviceSignals? = null,
)

/**
 * Builds [JarvisContext] (§1): one read of Room, the sensor store and the
 * OS, then the derived facts — the place by [PlaceResolver], the class by
 * [ScheduleEngine], the interventions by [InterventionEngine]. Cheap enough
 * to run on every screen refresh and every worker tick.
 */
class ContextEngine(private val container: AppContainer, private val appContext: Context) {

    suspend fun build(now: ZonedDateTime = ZonedDateTime.now(), fresh: FreshSignals = FreshSignals()): JarvisContext {
        val db = container.database
        val store = container.sensors
        val nowMs = now.toInstant().toEpochMilli()

        // --- signals ---------------------------------------------------------------------
        val battery = fresh.battery ?: runCatching { store.lastReading.first() }.getOrNull()?.takeIf { nowMs - it.atMillis < 60 * 60_000L }
        val drain = fresh.drainPctPerHour ?: runCatching { store.lastDrainPctPerHour.first() }.getOrNull()
        val placeOn = store.isEnabled(Sensor.PLACE)
        val wifi = if (placeOn) runCatching { Sensors.currentSsid(appContext) }.getOrNull() else null
        val fix = if (placeOn || store.isEnabled(Sensor.LOCATION)) runCatching { Sensors.lastLocation(appContext) }.getOrNull() else null
        val lastPlace = runCatching { store.lastPlace.first() }.getOrNull()
        val saidPlace = runCatching { store.manualPlace.first() }.getOrNull()
        val resolved =
            fresh.place?.let { ResolvedPlace(it, "fresh", nowMs) }
                ?: if (placeOn) PlaceResolver.resolve(nowMs, wifi, store.places.first(), fix, store.spots.first(), lastPlace, saidPlace)
                else saidPlace?.takeIf { nowMs - it.second in 0..PlaceResolver.SAID_HOLD_MINUTES * 60_000L }?.let { ResolvedPlace(it.first, "you said", it.second) }
        val screen = if (fresh.screenOn == null) Sensors.readScreen(appContext, nowMs) else null
        val screenOn = fresh.screenOn ?: (screen?.get("screen_on") as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val screenOnMinutes = fresh.screenOnMinutes ?: (screen?.get("screen_on_minutes") as? JsonPrimitive)?.content?.toIntOrNull()
        val lastInteractive = if (store.isEnabled(Sensor.SCREEN)) Sensors.lastInteractiveAt(appContext, nowMs) else null

        // --- commitments -----------------------------------------------------------------
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val deadlines = runCatching { db.academicDao().assessments() }.getOrDefault(emptyList())
        val reminders = runCatching { db.reminderDao().upcoming(nowMs) }.getOrDefault(emptyList()).distinctBy { it.title to it.fireAt }
        // A task he skipped with a reason stays skipped even after the Dell's list comes back.
        val skippedTasks = runCatching { db.eventDao().ofType(EventType.TASK_SKIPPED, nowMs - 7L * 86_400_000L) }.getOrDefault(emptyList()).mapNotNull { it.refId }.toSet()
        val tasks = runCatching { db.taskDao().pending() }.getOrDefault(emptyList()).filterNot { it.id in skippedTasks }

        // --- derived, first: the changes he accepted bend the timetable everywhere ---------
        val changes = runCatching { db.scheduleChangeDao().accepted(now.toLocalDate().toString()) }.getOrDefault(emptyList())
        // The weekly review looks back two weeks: the changes that bent those.
        val pastChanges = runCatching { db.scheduleChangeDao().accepted(now.toLocalDate().minusDays(21).toString()) }.getOrDefault(changes)
        // Open proposals about today on; one about a day gone is history (the worker expires it).
        val proposed = runCatching { db.scheduleChangeDao().proposed() }.getOrDefault(emptyList()).filter { it.date >= now.toLocalDate().toString() }
        // Every word about those days, in any state: what each card replaced or contradicts.
        val words = runCatching { db.scheduleChangeDao().from(now.toLocalDate().toString()) }.getOrDefault(emptyList())
        val todaySlots = ClassChanges.apply(slots, now.toLocalDate(), changes)

        // --- routine ---------------------------------------------------------------------
        val routine = store.routine.first()
        val night = if (now.toLocalTime() < LocalTime.of(4, 0)) now.toLocalDate().minusDays(1) else now.toLocalDate()
        // Revision is for the nearest assessment; a chore done lately is not planned again.
        val focus =
            deadlines
                .mapNotNull { d -> runCatching { java.time.LocalDate.parse(d.assessmentDate) }.getOrNull()?.let { it to d } }
                .filter { (date, _) -> !date.isBefore(now.toLocalDate()) && date.isBefore(now.toLocalDate().plusDays(22)) }
                .minByOrNull { it.first }
                ?.let { (date, d) ->
                    val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), date)
                    "${d.courseCode} (${d.kind} ${if (days == 0L) "today" else if (days == 1L) "tomorrow" else "in $days days"})"
                }
        val choreDoneOn =
            runCatching { db.eventDao().ofType(EventType.CHORE_DONE, nowMs - 60L * 86_400_000L) }
                .getOrDefault(emptyList())
                .mapNotNull { e -> e.refId?.let { it to java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).toLocalDate() } }
                .toMap()
        val gymDoneDates =
            runCatching { db.workoutDao().recent(30) }
                .getOrDefault(emptyList())
                .filter { it.completed.split(',').any { c -> c.isNotBlank() } }
                .mapNotNull { runCatching { java.time.LocalDate.parse(it.date) }.getOrNull() }
                .toSet()
        // Every assessment ahead, for revision to aim at per day; and the timed
        // things that are not classes (an online class, a form closing), so no
        // block is planned on top of them (2026-09-23: revision sat on the 09:00
        // "online class" and read "(cat tomorrow)" on the CAT's own day).
        val assessmentsAhead =
            deadlines.mapNotNull { d ->
                val date = runCatching { java.time.LocalDate.parse(d.assessmentDate) }.getOrNull() ?: return@mapNotNull null
                val time = d.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() } ?: LocalTime.of(9, 0)
                val kind = if (d.kind.equals("cat", ignoreCase = true)) "CAT" else d.kind.replaceFirstChar { it.uppercase() }
                date.atTime(time) to "${d.courseCode} $kind"
            }.filter { !it.first.toLocalDate().isBefore(now.toLocalDate()) }
        // His calendars (Google, synced to the phone): what someone else put in his day. Read here,
        // kept here — the planner keeps revision and chores off the busy ones.
        val calendar =
            runCatching { CalendarEvents.relevant(com.jarvis.app.sensors.Calendars.read(appContext, nowMs - 12L * 60 * 60_000L, nowMs + 15L * 86_400_000L, now.zone), slots, now) }
                .getOrDefault(emptyList())
        val calendarBusy = CalendarEvents.busyByDay(calendar, now.zone)
        val reminderBusy =
            reminders
                .filter { it.kind == "reminder" }
                .groupBy { java.time.Instant.ofEpochMilli(it.fireAt).atZone(now.zone).toLocalDate() }
                .mapValues { (_, rows) ->
                    rows.map { r ->
                        val start = java.time.Instant.ofEpochMilli(r.fireAt).atZone(now.zone).toLocalTime()
                        val online = r.title.contains("online class", ignoreCase = true) || Links.find(r.title, r.body) != null
                        start to minOf(start.plusMinutes(if (online) 70 else 15), LocalTime.of(23, 59))
                    }
                }
        val busyByDay = (reminderBusy.keys + calendarBusy.keys).associateWith { d -> reminderBusy[d].orEmpty() + calendarBusy[d].orEmpty() }
        // How revision really goes, from the days already judged (§5.5): when he actually
        // revises is where the planner puts it, when that time is free.
        val judged = runCatching { db.eventDao().ofType(EventType.BLOCK_JUDGED, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val revisionHabit = runCatching { Recurring.habit(judged, now.zone) }.getOrNull()
        val plan = PlanInputs(focus, choreDoneOn, gymDoneDates, assessmentsAhead, busyByDay, revisionAt = revisionHabit?.usualWindow?.first)
        val plannedToday =
            RoutinePlanner.day(
                routine, todaySlots, now.toLocalDate(), now.zone, focus, choreDoneOn, gymDoneDates, now.toLocalDate(),
                assessments = assessmentsAhead, busyExtra = busyByDay[now.toLocalDate()].orEmpty(), revisionAt = plan.revisionAt,
            )
        // Recovery (§8): a flexible block that slipped past reschedules around the
        // fixed classes, and the move explains itself. Gym keeps its own cycle.
        // Fixed for the replan: the classes, and today's calendar events that show him busy.
        val classesToday =
            runCatching { ScheduleEngine.today(todaySlots, now).map { it.start to it.end } }.getOrDefault(emptyList()) +
                calendar.filter { it.busy && !it.allDay && it.start.toLocalDate() == now.toLocalDate() }.map { it.start to it.end }
        val choreDoneKeys = choreDoneOn.filterValues { it == now.toLocalDate() }.keys.map { "chore:$it" }.toSet()
        // A moved block must be over by wind-down (else tonight's bedtime), not the latest bedtime.
        val dayEnd = routine.windDown ?: RoutinePlanner.bedtime(routine, slots, now.toLocalDate(), now.zone) ?: routine.bedtimeLatest ?: java.time.LocalTime.of(22, 0)
        // Receding horizon (§23): what is visibly running over right now pushes the flexible
        // blocks it overlaps at once — a class still in its room after its end, a gym session
        // not yet finished — instead of waiting for their windows to pass.
        val sessionToday = runCatching { db.workoutDao().byDate(now.toLocalDate().toString()) }.getOrNull()
        val occupied =
            buildList {
                ScheduleEngine.today(todaySlots, now).lastOrNull { !it.end.isAfter(now) && now.isBefore(it.end.plusMinutes(60)) }?.let { ended ->
                    val room = ended.venue?.let { v -> runCatching { store.learnedVenues() }.getOrDefault(emptyMap())[VenueBook.key(v)] }
                    val inRoom = VenueBook.inRoom(room, fix, nowMs) ?: (resolved?.place?.uppercase() == "LECTURE_HALL")
                    if (inRoom) add(AdaptivePlan.Occupied(ended.start, now.plusMinutes(10), "${ended.code} ran over"))
                }
                sessionToday?.takeIf { it.startedAt != null && it.endedAt == null }?.let { w ->
                    add(AdaptivePlan.Occupied(java.time.Instant.ofEpochMilli(w.startedAt!!).atZone(now.zone), now.plusMinutes(15), "the gym session is still going"))
                }
            }
        // Today's sittings, observed (study apps, a long library stay): a revision block
        // that was sat is done — the replan stops chasing it round the evening.
        val dayStartMs = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
        val studyMinutesToday =
            runCatching { db.readingDao().since("screen", dayStartMs) }.getOrDefault(emptyList())
                .mapNotNull { row -> runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.let { row.at to it } }
                .let { studyMinutes(it) }
        val studyToday =
            runCatching { Sessions.study(SessionInputs(nowMs, now.zone, db.eventDao().ofType(EventType.PLACE_CHANGED, dayStartMs), emptyList(), emptyList(), study = studyMinutesToday)) }
                .getOrDefault(emptyList())
        // No usage readings today (no access, the screen sensor off): nothing could be seen, so nothing is judged.
        val revision =
            Recurring.today(
                plannedToday.firstOrNull { it.key == Recurring.KEY_REVISION }, studyToday, now.toLocalDate().atTime(dayEnd).atZone(now.zone), nowMs,
                measurable = studyMinutesToday.isNotEmpty(),
            )
        val doneKeys = choreDoneKeys + setOfNotNull(Recurring.KEY_REVISION.takeIf { revision?.seen != null })
        val routineToday = AdaptivePlan.replan(plannedToday, classesToday, now, doneKeys, dayEnd, occupied).first
        val workout = RoutinePlanner.workoutOn(routine, now.toLocalDate(), gymDoneDates, now.toLocalDate())?.first
        val session = runCatching { db.workoutDao().byDate(now.toLocalDate().toString()) }.getOrNull()
        val ticks = session?.let { csv(it.completed) } ?: runCatching { store.gymDone(now.toLocalDate()).first() }.getOrDefault(emptySet())
        val skips = session?.let { csv(it.skipped) } ?: emptySet()

        // --- money -----------------------------------------------------------------------
        val budgets = store.budgets.first()
        val ledger = if (store.isEnabled(Sensor.MPESA)) runCatching { db.ledgerDao().since(nowMs - 60L * 24 * 60 * 60_000L) }.getOrDefault(emptyList()) else null
        val money = ledger?.takeIf { it.isNotEmpty() }?.let { Money.summary(it, now, budgets) }

        // --- derived ---------------------------------------------------------------------
        val travel = runCatching { db.travelDao().recent() }.getOrDefault(emptyList())
        // Walking minutes between his named spots, off the map — the ceiling a
        // learned "trip" may not exceed (home→campus once learned 47 min).
        val spots = runCatching { store.spots.first() }.getOrDefault(emptyList())
        val priors = runCatching { PlaceAreas.priors(spots + store.learnedPlaces()) }.getOrDefault(emptyMap())
        val venues = runCatching { store.learnedVenues() }.getOrDefault(emptyMap())
        val placeLog = placeLog(db, nowMs)
        // What he said about each class: on its card, or from its row before it had one (2026-09-28:
        // a skip for a class not yet under way was written to a card that did not exist, and lost).
        val said =
            runCatching { db.eventDao().ofType(EventType.INTERVENTION_RESPONSE, nowMs - 36L * 60 * 60_000L) }.getOrDefault(emptyList())
                .filter { it.refId?.startsWith("class:") == true && it.outcome != null && it.outcome != InterventionAction.DISMISS.response }
                .sortedBy { it.at }
                .associate { it.refId!! to it.outcome!! }
        val responses =
            said + runCatching { db.interventionDao().open() }.getOrDefault(emptyList()).mapNotNull { row -> row.response?.let { row.id to it } }.toMap()
        // The class log, for his habits: when he really sets off, and how each unit goes.
        val classLog = runCatching { db.eventDao().ofType(EventType.CLASS_STATE, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val departures = Forecasts.departures(classLog) { row -> Forecasts.startOf(row, slots, now.zone) }
        val nextClass =
            ScheduleEngine.current(
                slots = todaySlots,
                now = now,
                place = resolved?.place,
                placeAt = resolved?.at,
                travelHistory = travel,
                responses = responses,
                departurePlaceOf = { slot -> placeAround(placeLog, slot.start.minusMinutes(60).toInstant().toEpochMilli()) },
                prepareMinutes = BehaviorAnalytics.prepareMinutes(classLog.filter { it.at >= nowMs - 60L * 86_400_000L }),
                priors = priors,
                venues = venues,
                fix = fix,
                spots = spots,
                habitOf = { slot -> Forecasts.habit(departures, slot.code, slot.start) },
                departedAtOf = { id -> classLog.filter { it.refId == id && EventFields.string(it, "state") == ClassState.TRAVELLING.name }.minByOrNull { it.at }?.let { Forecasts.departedAt(it) } },
                attendanceOf = { code -> Forecasts.attendance(Forecasts.record(classLog, code)) },
            )
        val partial =
            JarvisContext(
                now = now, place = resolved?.place, placeAt = resolved?.at, wifi = wifi, fix = fix, battery = battery, drainPctPerHour = drain,
                drainHistory = emptyList(), knownSockets = emptyList(), screenOn = screenOn, screenOnMinutes = screenOnMinutes, lastInteractiveAt = lastInteractive,
                slots = slots, deadlines = deadlines, reminders = reminders, tasks = tasks, routine = routine, plan = plan,
                wake = RoutinePlanner.wakeTime(routine, todaySlots, now.toLocalDate(), now.zone), bedtime = RoutinePlanner.bedtime(routine, slots, night, now.zone),
                routineToday = routineToday, workout = workout, gymTicks = ticks, gymSkips = skips, gymSession = session, money = money, budgets = budgets,
                changes = changes, travelHistory = travel, nextClass = nextClass, interventions = emptyList(), watch = com.jarvis.app.watch.WatchState(), nagsEnabled = true,
            )
        // The screen readings the phone already keeps become Jarvis's read on
        // his real rhythm; a drift he has not just waved off becomes a proposal.
        val screenReadings =
            runCatching { db.readingDao().since("screen", nowMs - 14L * 86_400_000L) }
                .getOrDefault(emptyList())
                .mapNotNull { row ->
                    val on = runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("screen_on")?.jsonPrimitive?.content?.toBooleanStrictOrNull()
                    on?.let { row.at to it }
                }
        // The watch's real sleep, if it is syncing, is the better witness than the screen.
        val snapshot = runCatching { store.healthSnapshot.first() }.getOrNull()
        val watchNights = snapshot?.nights.orEmpty()
        val placeHistory = runCatching { db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - (WeeklyHabits.WEEKS * 7L + 1) * 86_400_000L) }.getOrDefault(emptyList())
        val rhythmAll = RhythmAnalytics.proposals(routine, screenReadings, now, watchNights) + WeeklyHabits.proposals(routine, placeHistory, now)
        val keptAt = rhythmAll.associate { it.setting to runCatching { store.adjustKeptAt(it.setting) }.getOrNull() }
        val rhythm = rhythmAll.filter { keptAt[it.setting].let { k -> k == null || nowMs - k > 7L * 86_400_000L } }

        // The gym block is "under way" if he ticked it — or if the phone and
        // watch already say so: at a gym, heart rate up, or moving since it
        // began. Then Jarvis stops nagging without a tap (GymConfirm).
        val gymItem = routineToday.firstOrNull { it.key == "gym" }
        // Started by a tick, a skip — or by saying so ("start gym"), which stamps the session.
        val gymTapped = ticks.isNotEmpty() || skips.isNotEmpty() || session?.startedAt != null
        val gymStepsWindow =
            if (gymItem != null && !gymTapped && !now.isBefore(gymItem.start)) {
                runCatching { HealthConnect.stepsBetween(appContext, gymItem.start.toInstant(), now.toInstant()) }.getOrNull()
            } else null
        // Either witness's newest pulse: the link's own reading was never consulted here.
        val watchState = runCatching { container.watch.state() }.getOrDefault(com.jarvis.app.watch.WatchState())
        val gymStarted = gymTapped || GymConfirm.active(resolved?.place, watchState.heartRate, watchState.heartRateAt, gymStepsWindow, nowMs)

        // Who said today's classes are on ("Silvia confirmed it at 15:22"), and whose room or
        // time is not settled yet ("Venue not settled — Kelvin at 12:10"): both ride on the class card.
        val since = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli() - 86_400_000L
        fun said(e: com.jarvis.app.data.local.EventRow, key: String) = runCatching { Json.parseToJsonElement(e.context ?: "{}") as JsonObject }.getOrNull()?.get(key)?.jsonPrimitive?.content
        val confirmedAt =
            runCatching { db.eventDao().ofType(EventType.CLASS_CONFIRMED, since) }
                .getOrDefault(emptyList())
                .mapNotNull { e -> e.refId?.let { it to (e.at to "${said(e, "by") ?: "The group"} confirmed it at ${java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).format(CLOCK)}") } }
                .toMap()
        val unsettled =
            runCatching { db.eventDao().ofType(EventType.CLASS_UNSETTLED, since) }
                .getOrDefault(emptyList())
                .mapNotNull { e ->
                    val what = said(e, "what") ?: "venue"
                    e.refId?.let { it to (e.at to "${what.replaceFirstChar { c -> c.uppercase() }} not settled — ${said(e, "by") ?: "the group"} at ${java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).format(CLOCK)}; check before you go.") }
                }
                .toMap()
        val classWord = { id: String ->
            listOfNotNull(confirmedAt[id], unsettled[id]).sortedBy { it.first }.joinToString(" ") { it.second }.ifBlank { null }
        }
        val leaveFor = { start: ZonedDateTime -> ScheduleEngine.leaveAt(start, resolved?.place, travel, priors) }
        val interventions =
            rhythm.map { InterventionEngine.forAdjustment(it) } +
            // A change is as loud as its consequence is near (Consequence): his leave time for the
            // class it touches, whether the word is sure, and what else was said about that class.
            proposed.map { row ->
                InterventionEngine.forChange(
                    row, now, slots, changes,
                    siblings = words.filter { it.id != row.id && Consequence.sameUnit(it.unit, row.unit) && it.date == row.date },
                    confirmed = confirmedAt["class:${row.unit}:${row.date}"],
                    leaveAt = leaveFor,
                )
            } +
            // Errands: here where it can be done, or its window closing.
            runCatching { db.errandDao().open() }.getOrDefault(emptyList()).let { open -> Errands.due(open, resolved?.place, nowMs).map { (e, why) -> InterventionEngine.forErrand(e, why, now) } } +
            listOfNotNull(
                InterventionEngine.forBrief(partial),
                nextClass?.let { InterventionEngine.forClass(it, resolved?.place, now, classWord(it.id)) },
                gymItem?.let {
                    InterventionEngine.forRoutine(it, resolved?.place, now, started = gymStarted)
                },
                money?.let { InterventionEngine.forBudget("day", it.today, now.toLocalDate().toString()) },
                money?.let { InterventionEngine.forBudget("week", it.week, "from-${Money.weekStart(now).toLocalDate()}") },
            )

        val wake = RoutinePlanner.wakeTime(routine, todaySlots, now.toLocalDate(), now.zone)
        val bedtime = RoutinePlanner.bedtime(routine, slots, night, now.zone)
        val observedMotion = runCatching { store.motion.first() }.getOrNull()
        val observedMovement = observedMotion?.let { m -> runCatching { Movement.valueOf(m.first) }.getOrNull() }
        // The "understand" step: fuse the signals into one read, with confidence and provenance.
        val assessment =
            Assessor.assess(
                Perception(
                    now = now,
                    place = resolved?.place,
                    placeAt = resolved?.at,
                    screenOn = screenOn,
                    lastInteractiveAt = lastInteractive,
                    screenOnMinutes = screenOnMinutes,
                    charging = battery?.charging,
                    watchConnected = watchState.heartRate != null,
                    heartRate = watchState.heartRate,
                    heartRateAt = watchState.heartRateAt,
                    classState = nextClass?.state,
                    gymActive = partial.gymLive,
                    gymConfirmed = gymStarted,
                    revisionLive = partial.revisionLive,
                    wake = wake,
                    bedtime = bedtime,
                    windDown = routine.windDown,
                    observedMotion = observedMovement,
                    observedMotionAt = observedMotion?.second,
                ),
            )

        // Whether now is a useful time to speak: the fused read, the device, the watch,
        // and how he has been answering Jarvis this last hour.
        val device = fresh.device ?: runCatching { Sensors.device(appContext, screenOn, nowMs) }.getOrDefault(DeviceSignals())
        val lastTouch =
            listOf(EventType.APP_OPENED, EventType.INTERVENTION_RESPONSE, EventType.NOTIFICATION_OPENED)
                .mapNotNull { type -> runCatching { db.eventDao().ofType(type, nowMs - 10 * 60_000L) }.getOrNull()?.lastOrNull()?.at }
                .maxOrNull()
        val recentDismissals =
            runCatching { db.eventDao().ofType(EventType.NOTIFICATION_DISMISSED, nowMs - 60 * 60_000L).size }.getOrDefault(0) +
                runCatching { db.eventDao().ofType(EventType.INTERVENTION_RESPONSE, nowMs - 60 * 60_000L).count { it.outcome == "dismissed" } }.getOrDefault(0)
        val leftBehind = WatchFusion.phoneLeftBehind(watchState, nowMs, lastInteractive, assessment.movement.value == Movement.STATIONARY || assessment.movement.value == Movement.UNKNOWN)
        val attention = AttentionModel.read(AttentionInputs(nowMs, assessment, screenOn, lastInteractive, device, lastTouch, recentDismissals, leftBehind))

        // --- predicted: where next, how the gym goes, how the forecasts have fared ------
        val moves = runCatching { Predictor.transitionsFromEvents(db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 60L * 86_400_000L)) }.getOrDefault(emptyList())
        val nextPlace =
            resolved?.place?.let { here ->
                // A class soon, from somewhere off campus: the timetable votes for campus (a tie-breaker only).
                val due = nextClass?.takeIf { !PlaceAreas.onCampus(here) && it.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) && it.start.isBefore(now.plusHours(3)) }
                Predictor.nextPlace(
                    moves, here, now,
                    previous = moves.lastOrNull { it.to == here }?.from,
                    expected = due?.let { "CAMPUS" to "${it.code} at ${it.start.format(CLOCK)}" },
                )
            }
        val stateLog = runCatching { db.eventDao().ofType(EventType.INTERVENTION_STATE, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val workouts = runCatching { db.workoutDao().recent(120) }.getOrDefault(emptyList())
        val gymHabit = runCatching { Forecasts.routine(classLog + stateLog, workouts, now.zone) }.getOrNull()
        // --- sessions: the day as stretches (§10), and what usually comes next ---------------
        val (sessions, nextActivity) =
            runCatching {
                val since = nowMs - 14L * 86_400_000L
                val sessionEvents =
                    classLog.filter { it.at >= since } + stateLog.filter { it.at >= since } +
                        listOf(EventType.GYM_EXERCISE, EventType.ARRIVED_PLACE, EventType.LEFT_PLACE, EventType.PLACE_CHANGED).flatMap { db.eventDao().ofType(it, since) }
                val screenRows = db.readingDao().since("screen", since)
                val parsed = screenRows.mapNotNull { row -> runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.let { row.at to it } }
                val all =
                    Sessions.detect(
                        SessionInputs(
                            nowMs = nowMs,
                            zone = now.zone,
                            events = sessionEvents,
                            travel = travel.filter { it.departedAt >= since },
                            workouts = db.workoutDao().recent(30),
                            nights = watchNights,
                            screen = parsed.mapNotNull { (at, o) -> o["screen_on"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()?.let { at to it } },
                            study = studyMinutes(parsed),
                            slots = slots,
                        ),
                    )
                val lastNight = now.toLocalDate().minusDays(1).atTime(18, 0).atZone(now.zone).toInstant().toEpochMilli()
                all.filter { (it.end ?: nowMs) >= lastNight && it.start <= nowMs } to NextActivity.predict(all, now)
            }.getOrDefault(emptyList<Session>() to null)
        val accuracy =
            runCatching {
                PredictionLedger.accuracy(
                    db.eventDao().ofType(EventType.PREDICTION_CONFIRMED, nowMs - 60L * 86_400_000L) + db.eventDao().ofType(EventType.PREDICTION_WRONG, nowMs - 60L * 86_400_000L),
                )
            }.getOrDefault(emptyList())

        val ctx = JarvisContext(
            now = now,
            place = resolved?.place,
            placeAt = resolved?.at,
            wifi = wifi,
            fix = fix,
            battery = battery,
            drainPctPerHour = drain,
            drainHistory = drainHistory(db, nowMs),
            knownSockets = knownSockets(db, nowMs),
            screenOn = screenOn,
            screenOnMinutes = screenOnMinutes,
            lastInteractiveAt = lastInteractive,
            slots = slots,
            deadlines = deadlines,
            reminders = reminders,
            tasks = tasks,
            routine = routine,
            plan = plan,
            wake = wake,
            bedtime = bedtime,
            routineToday = routineToday,
            workout = workout,
            gymTicks = ticks,
            gymSkips = skips,
            gymSession = session,
            money = money,
            budgets = budgets,
            changes = changes,
            travelHistory = travel,
            nextClass = nextClass,
            interventions = interventions,
            watch = watchState,
            nagsEnabled = store.nagsEnabled.first(),
            assessment = assessment,
            travelPriors = priors,
            device = device,
            attention = attention,
            nextPlace = nextPlace,
            gymHabit = gymHabit,
            revision = revision,
            revisionHabit = revisionHabit,
            revisionDays = Recurring.days(judged).filter { it.first.isAfter(now.toLocalDate().minusDays(15)) },
            calendar = calendar,
            predictionAccuracy = accuracy,
            sessions = sessions,
            nextActivity = nextActivity,
        )
        // --- the week: the one just gone against its plan, and this one so far ---------------
        val week = WeekInputs(now.zone, now.toLocalDate(), slots, pastChanges, classLog, stateLog + judged, workouts, routine, ledger, budgets, watchNights)
        return ctx.copy(
            lastWeek = runCatching { WeeklyReview.lastWeek(week, com.jarvis.app.ui.Headlines.upcoming(ctx), now) }.getOrNull()?.takeIf { !it.empty },
            thisWeek = runCatching { WeeklyReview.thisWeek(week) }.getOrNull()?.takeIf { !it.empty },
            sleepNights = watchNights,
            attendanceByUnit = slots.map { it.courseCode }.distinct().associateWith { code -> Forecasts.record(classLog, code).let { it.attended to it.decided } },
        )
    }

    /** Today's place readings as (at, place), oldest first. */
    private suspend fun placeLog(db: com.jarvis.app.data.local.JarvisDatabase, nowMs: Long): List<Pair<Long, String>> =
        runCatching { db.readingDao().since("place", nowMs - 24L * 60 * 60_000L) }
            .getOrDefault(emptyList())
            .mapNotNull { row -> placeOf(row)?.let { row.at to it } }

    /** The place on record nearest [atMs], within an hour either side. */
    private fun placeAround(log: List<Pair<Long, String>>, atMs: Long): String? =
        log.filter { kotlin.math.abs(it.first - atMs) <= 60 * 60_000L }.minByOrNull { kotlin.math.abs(it.first - atMs) }?.second

    private fun placeOf(row: ReadingRow): String? =
        runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("place")?.jsonPrimitive?.content?.takeIf { it != "UNKNOWN" }

    private fun csv(raw: String): Set<Int> = raw.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()

    /** Drain readings from the last week, today excluded — a baseline that includes today judges nothing. */
    /**
     * Minutes in study apps per screen reading — only readings cut from the usage
     * events (`usage_basis = events`). Older ones held the day's whole bucket, not
     * the half hour, and would read a whole afternoon as studying.
     */
    private fun studyMinutes(readings: List<Pair<Long, JsonObject>>): List<Pair<Long, Int>> =
        readings.mapNotNull { (at, o) ->
            if (o["usage_basis"]?.jsonPrimitive?.content != com.jarvis.app.sensors.Sensors.USAGE_BASIS_EVENTS) return@mapNotNull null
            o["study_screen_minutes_30m"]?.jsonPrimitive?.content?.toIntOrNull()?.let { at to it }
        }

    private suspend fun drainHistory(db: com.jarvis.app.data.local.JarvisDatabase, nowMs: Long): List<Double> =
        runCatching { db.readingDao().since("device", nowMs - 7L * 24 * 60 * 60_000L) }
            .getOrDefault(emptyList())
            .filter { it.at < nowMs - 24L * 60 * 60_000L }
            .mapNotNull { row ->
                runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("drain_pct_per_hour")?.jsonPrimitive?.doubleOrNull
            }
            .filter { it > 0 }

    /** Places the phone was charging at, by a place reading in the half hour before. */
    private suspend fun knownSockets(db: com.jarvis.app.data.local.JarvisDatabase, nowMs: Long): List<String> {
        val since = nowMs - 30L * 24 * 60 * 60_000L
        val places = runCatching { db.readingDao().since("place", since) }.getOrDefault(emptyList())
        val devices = runCatching { db.readingDao().since("device", since) }.getOrDefault(emptyList())
        val counts = mutableMapOf<String, Int>()
        for (d in devices) {
            val charging = runCatching { Json.parseToJsonElement(d.json) as JsonObject }.getOrNull()?.get("charging")?.jsonPrimitive?.content == "true"
            if (!charging) continue
            val place = places.lastOrNull { it.at <= d.at && d.at - it.at <= 30 * 60_000L }?.let { placeOf(it) } ?: continue
            counts[place] = (counts[place] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }
    }

    companion object {
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
