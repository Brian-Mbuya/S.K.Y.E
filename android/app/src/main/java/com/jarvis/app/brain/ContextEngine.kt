package com.jarvis.app.brain

import com.jarvis.app.places.RouteBook
import com.jarvis.app.ai.NewsBrief
import com.jarvis.app.ai.WeatherBook
import com.jarvis.app.capture.NotToday
import android.content.Context
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.data.local.ReadingRow
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.BodyLog
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Calendars
import com.jarvis.app.sensors.HealthConnect
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.sensors.SleepNight
import com.jarvis.app.sensors.Workout
import com.jarvis.app.ui.Headlines
import com.jarvis.app.watch.WatchState
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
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
 *
 * In phases, each its own small function (2026-09-29). As one function it was
 * 122,114 dex code units — a suspend state machine that saved every one of its
 * hundred-odd locals at each of its seventy suspension points — and Android
 * refuses to compile a method that size ("Method exceeds compiler instruction
 * limit" on his phone), so the hottest code in Jarvis ran in the slowest
 * interpreter, a minute at a time, all night. That interpreter is also where a
 * cancelled tick aborted the process (00:23). Keep every phase well under
 * 10,000 code units: new reads go in the phase they belong to, not in [build].
 */
class ContextEngine(private val container: AppContainer, private val appContext: Context) {

    /**
     * Main-safe (2026-09-29): the screen called this from the main thread, and the parsing and
     * planning ran where his taps and the drawing run — 26 minutes of main-thread CPU a day.
     */
    suspend fun build(now: ZonedDateTime = ZonedDateTime.now(), fresh: FreshSignals = FreshSignals()): JarvisContext =
        withContext(Dispatchers.Default) { buildHere(now, fresh) }

    private suspend fun buildHere(now: ZonedDateTime, fresh: FreshSignals): JarvisContext {
        val nowMs = now.toInstant().toEpochMilli()
        // What Skye has learned about his places, read first: a place he studies at is a study place everywhere below.
        runCatching { Learner.facts(appContext) }
        val sig = signals(now, nowMs, fresh)
        val com = commitments(now, nowMs)
        currentCoroutineContext().ensureActive()
        val inputs = dayInputs(now, nowMs, com)
        // Situation before plan (2026-10-07, Milestone 1): where he is, what holds him and what
        // just ended are read first, and the day is planned from them — not the other way round.
        val cls = classes(now, nowMs, sig, com, inputs)
        val situation = situation(now, nowMs, sig, com, inputs, cls)
        currentCoroutineContext().ensureActive()
        val day = planDay(now, nowMs, sig, com, inputs, situation)
        currentCoroutineContext().ensureActive()
        val money = money(now, nowMs)
        val partial = partial(now, sig, com, inputs, day, money, cls)
        val said = interventions(now, nowMs, sig, com, inputs, day, money, cls, partial)
        currentCoroutineContext().ensureActive()
        val read = understand(now, nowMs, sig, inputs, cls, partial, said, fresh, situation)
        val ahead = predictions(now, nowMs, sig, com, inputs, cls, said)
        currentCoroutineContext().ensureActive()
        return assemble(now, nowMs, sig, com, inputs, day, money, cls, said, read, ahead, situation).let { ctx ->
            val coached = runCatching { coachInputs(ctx, inputs, com, nowMs) }.getOrNull()
            ctx.copy(
                coach = coached?.let { runCatching { Coach.tips(it) }.getOrNull() }.orEmpty(),
                coachWake = coached?.let { runCatching { Coach.wakeAlarm(it) }.getOrNull() },
            )
        }
    }

    /** [Coach]'s facts: his nights, his gym days, yesterday's steps and the tasks carried from before today. */
    private suspend fun coachInputs(ctx: JarvisContext, inputs: DayInputs, com: Commitments, nowMs: Long): Coach.Inputs {
        val yesterday = ctx.now.toLocalDate().minusDays(1)
        val watch = runCatching { BodyLog.watchSteps(appContext, yesterday)?.sum() }.getOrNull()
        // A day the counter saw almost nothing is a day it was off, not a day he sat (the watch logs zeros when unworn).
        val steps = watch?.takeIf { it >= 300 }
        val created = runCatching { container.database.eventDao().ofType(EventType.TASK_CREATED, nowMs - 30L * 86_400_000L) }.getOrDefault(emptyList())
        val carried = TaskAges.firstSeen(appContext, com.tasks, created, ctx.now)
        return Coach.Inputs(ctx.now, ctx.sleepNights, ctx.upNow, inputs.gymDoneDates, inputs.routine.gymDays, ctx.routineToday, steps, carried, wake = ctx.wake)
    }

    // --- phase 1: the signals ------------------------------------------------------------

    private class Signals(
        val battery: BatteryReading?,
        val drain: Double?,
        val wifi: String?,
        val fix: Sensors.Fix?,
        val resolved: ResolvedPlace?,
        val screenOn: Boolean?,
        val screenOnMinutes: Int?,
        val lastInteractive: Long?,
    )

    /** Where the screen says he is: the resolver, then the access points around him, held for the dwell the worker holds it. */
    private suspend fun placeShown(nowMs: Long, wifi: String?, fix: Sensors.Fix?, lastPlace: Pair<String, Long>?, said: Pair<String, Long>?, pending: Pair<String, Long>?): ResolvedPlace? {
        val store = container.sensors
        val seen = runCatching { Sensors.wifiSeen(appContext) }.getOrNull()
        val printed = seen?.let { WifiPrints.match(WifiPrints.read(appContext), it.connected, it.around) }
        val resolved = WifiPrints.over(PlaceResolver.resolve(nowMs, wifi, store.places.first(), fix, PlaceResolver.withLearned(store.spots.first(), store.learnedPlaces()), lastPlace, said), printed, nowMs)
        val motion = runCatching { store.motion.first() }.getOrNull()
        return PlaceDwell.shown(resolved, lastPlace, pending, nowMs, PlaceDwell.dwellFor(resolved?.basis, motion))
    }

    private suspend fun signals(now: ZonedDateTime, nowMs: Long, fresh: FreshSignals): Signals {
        val store = container.sensors
        val battery = fresh.battery ?: runCatching { store.lastReading.first() }.getOrNull()?.takeIf { nowMs - it.atMillis < 60 * 60_000L }
        val drain = fresh.drainPctPerHour ?: runCatching { store.lastDrainPctPerHour.first() }.getOrNull()
        val placeOn = store.isEnabled(Sensor.PLACE)
        val wifi = if (placeOn) runCatching { Sensors.currentSsid(appContext) }.getOrNull() else null
        val fix = if (placeOn || store.isEnabled(Sensor.LOCATION)) runCatching { Sensors.lastLocation(appContext) }.getOrNull() else null
        val lastPlace = runCatching { store.lastPlace.first() }.getOrNull()
        val saidPlace = runCatching { store.manualPlace.first() }.getOrNull()
        val pendingPlace = runCatching { store.pendingPlace.first() }.getOrNull()
        val resolved =
            fresh.place?.let { ResolvedPlace(it, "fresh", nowMs) }
                ?: if (placeOn) placeShown(nowMs, wifi, fix, lastPlace, saidPlace, pendingPlace)
                else saidPlace?.takeIf { nowMs - it.second in 0..PlaceResolver.SAID_HOLD_MINUTES * 60_000L }?.let { ResolvedPlace(it.first, "you said", it.second) }
        val screen = if (fresh.screenOn == null) Sensors.readScreen(appContext, nowMs) else null
        val screenOn = fresh.screenOn ?: (screen?.get("screen_on") as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val screenOnMinutes = fresh.screenOnMinutes ?: (screen?.get("screen_on_minutes") as? JsonPrimitive)?.content?.toIntOrNull()
        val lastInteractive = if (store.isEnabled(Sensor.SCREEN)) Sensors.lastInteractiveAt(appContext, nowMs) else null
        return Signals(battery, drain, wifi, fix, resolved, screenOn, screenOnMinutes, lastInteractive)
    }

    // --- phase 2: the commitments --------------------------------------------------------

    private class Commitments(
        val slots: List<CachedSlot>,
        val deadlines: List<CachedAssessment>,
        val reminders: List<ReminderEventEntity>,
        val tasks: List<CachedTask>,
        /** The changes he accepted, from today on: they bend the timetable everywhere. */
        val changes: List<ScheduleChangeRow>,
        /** The weekly review looks back two weeks: the changes that bent those. */
        val pastChanges: List<ScheduleChangeRow>,
        /** Open proposals about today on; one about a day gone is history (the worker expires it). */
        val proposed: List<ScheduleChangeRow>,
        /** Every word about those days, in any state: what each card replaced or contradicts. */
        val words: List<ScheduleChangeRow>,
        val todaySlots: List<CachedSlot>,
        /** The CATs, assignments and projects open — dated or not ([CourseworkBook]). */
        val coursework: List<Coursework>,
        /** What could not be read this time ("classes", "tasks"): not the same as having none. */
        val unreadable: List<String> = emptyList(),
        /** Every unit's timetable row, announced or not: which units are his, for revision and the record, never a class. */
        val catalogue: List<CachedSlot> = slots,
    )

    private suspend fun commitments(now: ZonedDateTime, nowMs: Long): Commitments {
        val db = container.database
        val today = now.toLocalDate()
        // What could not be read is named, never passed off as "none" (ChatGPT review, 2026-10-29).
        val unreadable = mutableListOf<String>()
        fun <T> need(name: String, r: DataRead<List<T>>): List<T> = r.also { if (it is DataRead.Unavailable) unreadable += name }.rows()
        val slots = need("classes", DataRead.of { db.academicDao().slots() })
        // Less the ones he ticked off (2026-11-13): gone from TASKS, TODAY and the day together.
        val deadlines = CourseworkDone.open(need("deadlines", DataRead.of { db.academicDao().assessments() }), CourseworkDone.keys(appContext))
        val reminders = need("reminders", DataRead.of { db.reminderDao().upcoming(nowMs) }).distinctBy { it.title to it.fireAt }
        // A task he skipped with a reason stays skipped even after the Dell's list comes back.
        val skippedTasks = runCatching { db.eventDao().ofType(EventType.TASK_SKIPPED, nowMs - 7L * 86_400_000L) }.getOrDefault(emptyList()).mapNotNull { it.refId }.toSet()
        val tasks = need("tasks", DataRead.of { db.taskDao().pending() }).filterNot { it.id in skippedTasks }.map { it.copy(title = TaskTitles.shown(it.title)) }
        val changes = need("class changes", DataRead.of { db.scheduleChangeDao().accepted(today.toString()) })
        val pastChanges = runCatching { db.scheduleChangeDao().accepted(today.minusDays(21).toString()) }.getOrDefault(changes)
        // One card per event, however many names and groups it came under (2026-10-01: seven cards for two talks).
        val proposed = Consequence.oneCardPerEvent(runCatching { db.scheduleChangeDao().proposed() }.getOrDefault(emptyList()).filter { it.date >= today.toString() })
        val words = runCatching { db.scheduleChangeDao().from(today.toString()) }.getOrDefault(emptyList())
        val coursework = runCatching { CourseworkBook.open(tasks, deadlines, today, now.toLocalDateTime()) }.getOrDefault(emptyList())
        // No fixed timetable (2026-11-03): a timetable slot is a class only on a day the group announced or changed it.
        val confirmed = runCatching { db.eventDao().ofType(EventType.CLASS_CONFIRMED, nowMs - 7L * 86_400_000L) }.getOrDefault(emptyList()).mapNotNull { it.refId }
        val week = Announced.week(slots, today, Announced.heard(confirmed, changes))
        return Commitments(week, deadlines, reminders, tasks, changes, pastChanges, proposed, words, ClassChanges.applyWeek(week, today, changes), coursework, unreadable, catalogue = slots)
    }

    // --- phase 3: what the day is planned from, then the plan ------------------------------

    private class DayInputs(
        val routine: Routine,
        val choreDoneOn: Map<String, LocalDate>,
        val gymDoneDates: Set<LocalDate>,
        /** His calendars (Google, synced to the phone): what someone else put in his day. Kept here. */
        val calendar: List<CalendarEvent>,
        /** Revision days already judged (§5.5). */
        val judged: List<EventRow>,
        /** The last 30 gym sessions: what the cycle carries, and the sessions read. */
        val workouts: List<WorkoutRow>,
        /** Today's gym session row, if he started one. */
        val session: WorkoutRow?,
        /** The ticks kept in the store for a day with no session row. */
        val storedTicks: Set<Int>,
        /** The rooms he has been seen in, learned from sharp in-class fixes. */
        val venues: Map<String, NamedSpot>,
        /** Screen readings, 14 days, parsed once: rhythm, study and sessions all read these. */
        val screen: List<Pair<Long, JsonObject>>,
        /** Today's place changes, for the sittings seen (study apps, a long library stay). */
        val placeChangesToday: List<EventRow>,
        /** The watch's nights: with the screen, when he really gets up (the wake for a free morning). */
        val watchNights: List<com.jarvis.app.sensors.SleepNight> = emptyList(),
    )

    private suspend fun dayInputs(now: ZonedDateTime, nowMs: Long, com: Commitments): DayInputs {
        val db = container.database
        val store = container.sensors
        val today = now.toLocalDate()
        val routine = store.routine.first().copy(gymLearned = GymLearned.read(appContext))
        // A chore done lately is not planned again.
        val choreDone = runCatching { db.eventDao().ofType(EventType.CHORE_DONE, nowMs - 60L * 86_400_000L) }.getOrDefault(emptyList())
        val workouts = runCatching { db.workoutDao().recent(30) }.getOrDefault(emptyList())
        val calendar =
            runCatching { CalendarEvents.relevant(Calendars.read(appContext, nowMs - 12L * 60 * 60_000L, nowMs + 15L * 86_400_000L, now.zone), com.slots, now) }
                .getOrDefault(emptyList())
                // An occurrence he dropped from his day (the clash card, 2026-10-19), by its key, never its title.
                .filterNot { EventDrops.has(appContext, EventDrops.calendarKey(it.id, it.start.toEpochSecond())) }
        val judged = runCatching { db.eventDao().ofType(EventType.BLOCK_JUDGED, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val session = runCatching { db.workoutDao().byDate(today.toString()) }.getOrNull()
        val storedTicks = if (session == null) runCatching { store.gymDone(today).first() }.getOrDefault(emptySet()) else emptySet()
        val venues = runCatching { store.learnedVenues() }.getOrDefault(emptyMap())
        val screenRows = runCatching { db.readingDao().since("screen", nowMs - 14L * 86_400_000L) }.getOrDefault(emptyList())
        val dayStartMs = today.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val placeChangesToday = runCatching { db.eventDao().ofType(EventType.PLACE_CHANGED, dayStartMs) }.getOrDefault(emptyList())
        // The gym days he really went, by place, beside the ticked ones (2026-10-10: an hour at the gym counted for nothing).
        // A stay counts when his pulse there agrees (2026-10-13: a walk past the gym at 101 had counted).
        val usualRest = runCatching { BodySense.median(BodyLog.restingBefore(appContext, today).takeLast(14)) }.getOrNull()
        val gymVisits =
            runCatching {
                GymConfirm.visitDays(db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 30L * 86_400_000L), now.zone, nowMs, { BodyLog.pulse(appContext, it) }, usualRest)
            }.getOrDefault(emptySet())
        // His gym days and time from eight weeks of real visits (GymPattern), kept for Body and the replan.
        runCatching {
            val visits = GymConfirm.visits(db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 56L * 86_400_000L), now.zone, nowMs, { BodyLog.pulse(appContext, it) }, usualRest)
            GymPatternBook.write(appContext, GymPattern.of(visits, now))
        }
        return DayInputs(
            routine = routine,
            choreDoneOn = choreDoneDays(choreDone, now),
            gymDoneDates = gymDoneDates(workouts) + gymVisits,
            calendar = calendar,
            judged = judged,
            workouts = workouts,
            session = session,
            storedTicks = storedTicks,
            venues = venues,
            screen = parseReadings(screenRows),
            placeChangesToday = placeChangesToday,
            watchNights = runCatching { store.healthSnapshot.first()?.nights }.getOrNull().orEmpty(),
        )
    }

    private fun choreDoneDays(rows: List<EventRow>, now: ZonedDateTime): Map<String, LocalDate> =
        rows.mapNotNull { e -> e.refId?.let { it to java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).toLocalDate() } }.toMap()

    private fun gymDoneDates(workouts: List<WorkoutRow>): Set<LocalDate> =
        workouts
            .filter { it.completed.split(',').any { c -> c.isNotBlank() } }
            .mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
            .toSet()

    private fun parseReadings(rows: List<ReadingRow>): List<Pair<Long, JsonObject>> =
        rows.mapNotNull { row -> runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.let { row.at to it } }

    private class Day(
        val plan: PlanInputs,
        val night: LocalDate,
        val revisionHabit: RoutineHabit?,
        val revision: RevisionToday?,
        val routineToday: List<RoutineItem>,
        val workout: Workout?,
        val ticks: Set<Int>,
        val skips: Set<Int>,
    )

    /** The planner's inputs, then today's plan, replanned around what already happened. No reads. */
    /** The pre-plan situation: no reads, only what phases 1, 2, 3a and 5 already have. */
    private fun situation(now: ZonedDateTime, nowMs: Long, sig: Signals, com: Commitments, inputs: DayInputs, cls: Classes): Situation =
        SituationReader.read(
            now = now,
            place = sig.resolved?.place,
            placeBasis = sig.resolved?.basis,
            placeAtMs = sig.resolved?.at,
            weekly = inputs.routine.weekly,
            classes = runCatching { ScheduleEngine.today(com.todaySlots, now) }.getOrDefault(emptyList()),
            classState = cls.nextClass?.state,
            gymLive = inputs.session?.let { it.startedAt != null && it.endedAt == null && nowMs - it.startedAt!! in 0..Sessions.GYM_OPEN_MAX_MS } == true,
        )

    private fun planDay(now: ZonedDateTime, nowMs: Long, sig: Signals, com: Commitments, inputs: DayInputs, situation: Situation): Day {
        val today = now.toLocalDate()
        val routine = inputs.routine
        // Revision aims at the nearest dated assessment; with none near, at the coursework open
        // (2026-09-29: two CATs in progress, no dates, and the block said just "Revision").
        val aimed = revisionFocus(com.deadlines, today) ?: CourseworkBook.focus(com.coursework, now.toLocalDateTime())
        // In the run-up, revision aims at the unit his December plan picks for the day (StudyPlan, 2026-10-13); the
        // next class's unit only when the plan has nothing.
        val studyHistory = runCatching { StudyPlan.history(appContext) }.getOrDefault(emptyList())
        val studyUnits = studyUnits(com.catalogue)
        // What he told Skye (Questions): which unit is a project, which worry him; and his CATs' dates.
        val said = runCatching { Questions.answers(appContext) }.getOrDefault(emptyMap())
        val studySettings = Questions.studySettings(said)
        val unitExams = examsByUnit(com.deadlines, today)
        fun planned(d: LocalDate): String? = StudyPlan.pick(studyUnits, studyHistory, d, studySettings, unitExams, count = 1).firstOrNull()?.let { StudyPlan.focus(it, studyHistory, d) }
        val focus = aimed ?: planned(today) ?: ExamSeason.revisionFocus(today, com.slots)
        // The season's "next class" focus is per day; a deadline's or coursework's is the same every day.
        val focusOn: ((LocalDate) -> String?)? = if (aimed == null) { d -> planned(d) ?: ExamSeason.revisionFocus(d, com.slots) } else null
        val assessmentsAhead = assessmentsAhead(com.deadlines, today)
        val busyByDay = busyByDay(com.reminders, inputs.calendar, now)
        // How revision really goes, from the days already judged (§5.5): when he actually
        // revises is where the planner puts it, when that time is free.
        val revisionHabit = runCatching { Recurring.habit(inputs.judged, now.zone) }.getOrNull()
        // His own alarms are the wakes they set, and a morning with nothing early follows his real
        // ones — not a fixed target (2026-10-01: "Wake up" 08:00 was ignored for a 05:40 gym wake).
        val alarms = RoutinePlanner.wakeAlarms(com.reminders, now.zone)
        val usualHabit =
            runCatching {
                // The nights she already keeps from his touches (BodyLog "phone": 23:43–09:16, 04:26–10:05) are the witness,
                // ahead of "the screen first lit after 04:00" (2026-11-13: his screen is lit at 04:00 on the nights he is
                // still up, so that proxy said he gets up at 05:15).
                val phoneNights = runCatching { BodyLog.nights(appContext, "phone") }.getOrDefault(emptyList())
                RhythmAnalytics.usualWake(screenOnReadings(inputs.screen), now, RhythmAnalytics.witnessed(inputs.watchNights, phoneNights)) { d -> com.slots.none { it.weekday == d.dayOfWeek.value - 1 } }
            }.getOrNull()
        // Still up past bedtime: a free morning moves to give him his hours (2026-10-08). A class or his alarm still wins.
        val awake = upNow(sig, nowMs)
        val late = runCatching { RoutinePlanner.lateUsual(routine, com.slots, now, alarms, usualHabit, awake) }.getOrDefault(usualHabit)
        // Only the morning after the night in progress moves; every other night keeps his usual (2026-10-09).
        val lateWake =
            late?.takeIf { it != usualHabit }?.let {
                RoutinePlanner.nightOf(now.toLocalDateTime(), RoutinePlanner.wakeTime(routine, com.todaySlots, today, now.zone, alarms[today], usualHabit)).plusDays(1) to it
            }
        val usualWake = usualHabit
        fun usualOn(date: LocalDate) = lateWake?.takeIf { it.first == date }?.second ?: usualWake
        // The night in progress runs to this morning's wake, not to 04:00 (2026-10-01 04:03: Friday's 07:00 class
        // made "bedtime" tonight's 23:45, read back as last night's — "Bedtime was 23:45 — 258 min ago" in a
        // sleep meant to last until his 08:00 alarm).
        val night = RoutinePlanner.nightOf(now.toLocalDateTime(), RoutinePlanner.wakeTime(routine, com.todaySlots, today, now.zone, alarms[today], usualOn(today)))
        val plan =
            PlanInputs(
                focus, focusOn, inputs.choreDoneOn, inputs.gymDoneDates, assessmentsAhead, busyByDay, revisionAt = revisionHabit?.usualWindow?.first,
                alarms = alarms, usualWake = usualWake, lateWake = lateWake,
            )
        val plannedToday =
            RoutinePlanner.day(
                routine, com.todaySlots, today, now.zone, focus, inputs.choreDoneOn, inputs.gymDoneDates, today,
                assessments = assessmentsAhead, busyExtra = busyByDay[today].orEmpty(), revisionAt = plan.revisionAt,
                alarms = alarms, usualWake = usualWake, lateWake = lateWake,
            ).let { items ->
                // "Not today" takes today's block off; the routine itself is untouched (repair notes S).
                val off = runCatching { NotToday.keys(appContext, today) }.getOrDefault(emptySet())
                // What he took from the suggestions today ([DayOptimizer]) is in his day like any block.
                val picks =
                    runCatching {
                        // A gym he took is done once he has been today, whatever time he took it for (2026-10-10).
                        // A gym still ahead stays (2026-12-02: two ticks this morning read as "done", and his 17:00 gym vanished).
                        val live = DayOptimizer.live(DayOptimizer.picks(appContext, today), nowMs, sig.resolved?.place).filterNot { it.kind == "gym" && today in inputs.gymDoneDates && it.startMs <= nowMs }
                        DayOptimizer.asItems(live, now.zone)
                    }.getOrDefault(emptyList())
                // A sitting he took at the library is that day's revision, not a second one.
                val sitting = picks.any { it.key.startsWith("pick:study:") }
                // A day with no class (none on the timetable, or all off) holds no gym or revision block: they are offers he
                // takes with a tap (2026-10-28, Brian: "after i said no classes the day should be rescheduled without any
                // classes only recommendations and stuff i need to approve"). What he took is a pick, and stays.
                val freeDay = com.todaySlots.none { it.weekday == today.dayOfWeek.value - 1 && !it.id.startsWith("event:") && !it.id.startsWith("weekly:") }
                // His gym days are his word since the week's plan (2026-11-16): a day with no class still has its session,
                // with its workout (2026-11-17: with no timetable since 11-03 every day was "free", so the gym never showed).
                val offered = if (freeDay) setOf(Recurring.KEY_REVISION) else emptySet()
                // A gym he took from the offers today is today's session: it takes the workout and the block goes.
                val gymBlock = items.firstOrNull { it.key == "gym" }
                val tookGym = gymBlock != null && picks.any { it.key.startsWith("pick:gym") }
                val kept = (if (off.isEmpty()) items else items.filterNot { it.key in off }).filterNot { (sitting && it.key == Recurring.KEY_REVISION) || it.key in offered || (tookGym && it.key == "gym") }
                // "Not today" on an offer he took drops it too (2026-10-13, Brian: "not today doesn't work" — only the
                // routine's own blocks were filtered, so a taken walk or library sitting stayed, and its reminder rang).
                val keptPicks =
                    picks.filterNot { it.key in off }.map { p ->
                        if (tookGym && gymBlock != null && p.key.startsWith("pick:gym")) p.copy(title = gymBlock.title, note = gymBlock.note, exercises = gymBlock.exercises) else p
                    }
                // A block he moved by hand sits where he put it (2026-10-09: "click them and set the time").
                runCatching { PlanMoves.apply(appContext, kept + keptPicks, today) }.getOrDefault(kept + keptPicks)
            }
        // Recovery (§8): a flexible block that slipped past reschedules around the
        // fixed classes, and the move explains itself. Gym keeps its own cycle.
        // Fixed for the replan: the classes, and today's calendar events that show him busy.
        val classesToday =
            // A club session at the gym is the gym, never a class that pushes the gym off (2026-12-02).
            runCatching { ScheduleEngine.today(com.todaySlots, now).filterNot { DayTick.GYM_EVENT.containsMatchIn(it.code) }.map { it.start to it.end } }.getOrDefault(emptyList()) +
                inputs.calendar.filter { it.busy && !it.allDay && it.start.toLocalDate() == today }.map { it.start to it.end }
        // A habit answered "done" is filed under its own key ("habit:watch_a_movie"), a chore under "chore:".
        val choreDoneKeys = inputs.choreDoneOn.filterValues { it == today }.keys.map { if (it.startsWith("habit:")) it else "chore:$it" }.toSet()
        // A moved block must be over by wind-down (else tonight's bedtime) — and never past midnight:
        // after a late bedtime the wind-down itself falls after midnight (2026-10-01).
        val tonightBed = RoutinePlanner.bedtime(routine, com.todaySlots, today, now.zone, alarms, usualOn(today.plusDays(1)))
        val dayEnd =
            (RoutinePlanner.windDown(routine, tonightBed) ?: tonightBed ?: routine.bedtimeLatest ?: LocalTime.of(22, 0))
                // …and never past 22:30 (2026-11-19: a missed revision block was moved to midnight under his stored 02:30 bed).
                .let { if (it < LocalTime.NOON || it > DayPlan.LATEST_END) DayPlan.LATEST_END else it }
        val occupied = occupied(now, nowMs, sig, com, inputs) + SituationReader.occupied(situation)
        // Today's sittings, observed (study apps, a long library stay): a revision block
        // that was sat is done — the replan stops chasing it round the evening.
        val dayStartMs = today.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val studyMinutesToday = studyMinutes(inputs.screen.filter { it.first >= dayStartMs })
        val studyToday =
            runCatching { Sessions.study(SessionInputs(nowMs, now.zone, inputs.placeChangesToday, emptyList(), emptyList(), study = studyMinutesToday)) }
                .getOrDefault(emptyList())
        // No usage readings today (no access, the screen sensor off): nothing could be seen, so nothing is judged.
        val revision =
            Recurring.today(
                plannedToday.firstOrNull { it.key == Recurring.KEY_REVISION }, studyToday, today.atTime(dayEnd).atZone(now.zone), nowMs,
                measurable = studyMinutesToday.isNotEmpty(),
            )
        // Study sat earlier today counts too: a long library stay before the planned block is that
        // block done, not a reason to ask again at night (2026-10-08, "asked to revise at 2am").
        val studiedToday = studyToday.filter { it.kind == SessionKind.STUDY }.sumOf { (((it.end ?: nowMs) - it.start) / 60_000L).coerceAtLeast(0) }
        val revisionLength = plannedToday.firstOrNull { it.key == Recurring.KEY_REVISION }?.let { r -> r.end?.let { java.time.Duration.between(r.start, it).toMinutes() } } ?: 0L
        val studiedEnough = revisionLength > 0 && studiedToday >= minOf(revisionLength * 3 / 4, 90L)
        // A workout under way is not a gym done: one step ticked must not take the block (and its card) off the day (2026-10-30).
        val gymOpen = inputs.session?.let { it.startedAt != null && it.endedAt == null } == true
        val gymDone = setOfNotNull("gym".takeIf { today in inputs.gymDoneDates && !gymOpen })
        val doneKeys = choreDoneKeys + gymDone + setOfNotNull(Recurring.KEY_REVISION.takeIf { revision?.seen != null || studiedEnough })
        // Still up inside the night: the sleep block starts now and says what is left of it (2026-10-09).
        val routineToday = RoutinePlanner.sleepNow(AdaptivePlan.replan(plannedToday, classesToday, now, doneKeys, dayEnd, occupied, if (HandMoved.gymToday(appContext, today)) java.time.LocalTime.MAX else GymPatternBook.read(appContext)?.latestStart() ?: java.time.LocalTime.of(20, 0)).first, now, awake)
        // A gym on a day off the plan (a gym he took or moved in, 2026-12-02: "gym now is just a task and not something connected
        // to body … where is the checklist"): the next session the week has for him, so Body and the block carry the workout.
        val gymInDay = routineToday.any { it.key == "gym" || it.key.startsWith("pick:gym") }
        val workout =
            RoutinePlanner.workoutOn(routine, today, inputs.gymDoneDates, today)?.first
                ?: if (gymInDay) (1L..7L).firstNotNullOfOrNull { RoutinePlanner.workoutOn(routine, today.plusDays(it), inputs.gymDoneDates, today)?.first } else null
        val session = inputs.session
        val ticks = session?.let { csv(it.completed) } ?: inputs.storedTicks
        val skips = session?.let { csv(it.skipped) } ?: emptySet()
        return Day(plan, night, revisionHabit, revision, routineToday, workout, ticks, skips)
    }

    /** Revision is for the nearest assessment in the next three weeks. */
    private fun revisionFocus(deadlines: List<CachedAssessment>, today: LocalDate): String? =
        deadlines
            .mapNotNull { d -> runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull()?.let { it to d } }
            .filter { (date, _) -> !date.isBefore(today) && date.isBefore(today.plusDays(22)) }
            .minByOrNull { it.first }
            ?.let { (date, d) ->
                val days = java.time.temporal.ChronoUnit.DAYS.between(today, date)
                "${d.courseCode} (${d.kind} ${if (days == 0L) "today" else if (days == 1L) "tomorrow" else "in $days days"})"
            }

    /**
     * Every assessment ahead, for revision to aim at per day (2026-09-23: revision sat on the
     * 09:00 "online class" and read "(cat tomorrow)" on the CAT's own day).
     */
    /** Each unit's nearest dated CAT or exam from today on: what pulls it forward in his plan. */
    private fun examsByUnit(deadlines: List<CachedAssessment>, today: LocalDate): Map<String, LocalDate> =
        deadlines.mapNotNull { d -> runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull()?.takeIf { !it.isBefore(today) }?.let { d.courseCode.uppercase() to it } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.min() }

    /** His units from the timetable (not a chat's events or his weekly blocks), for the December plan. */
    private fun studyUnits(slots: List<com.jarvis.app.data.local.CachedSlot>): List<String> = StudyPlan.unitsOf(slots)

    private fun assessmentsAhead(deadlines: List<CachedAssessment>, today: LocalDate): List<Pair<java.time.LocalDateTime, String>> =
        deadlines.mapNotNull { d ->
            val date = runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull() ?: return@mapNotNull null
            // A date with no time is a deadline by the end of that day, not a 09:00 sitting (2026-10-27: a date-only CAT
            // blocked 09:00–11:00 and revision was planned "before the 09:00 test"). RoutinePlanner treats 23:59 as untimed.
            val time = d.dueTime?.let { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() } ?: com.jarvis.app.sensors.RoutinePlanner.UNTIMED
            val kind = if (d.kind.equals("cat", ignoreCase = true)) "CAT" else d.kind.replaceFirstChar { it.uppercase() }
            date.atTime(time) to "${d.courseCode} $kind"
        }.filter { !it.first.toLocalDate().isBefore(today) }

    /** The timed things that are not classes (an online class, a form closing, a busy calendar event), per day. */
    private fun busyByDay(reminders: List<ReminderEventEntity>, calendar: List<CalendarEvent>, now: ZonedDateTime): Map<LocalDate, List<Pair<LocalTime, LocalTime>>> {
        val calendarBusy = CalendarEvents.busyByDay(calendar, now.zone)
        val reminderBusy =
            reminders
                .filter { it.kind == "reminder" }
                .groupBy { java.time.Instant.ofEpochMilli(it.fireAt).atZone(now.zone).toLocalDate() }
                .mapValues { (_, rows) ->
                    rows.map { r ->
                        val start = java.time.Instant.ofEpochMilli(r.fireAt).atZone(now.zone).toLocalTime()
                        start to minOf(start.plusMinutes(MeetingLength.minutes(r.title, r.body)), LocalTime.of(23, 59))
                    }
                }
        return (reminderBusy.keys + calendarBusy.keys).associateWith { d -> reminderBusy[d].orEmpty() + calendarBusy[d].orEmpty() }
    }

    /**
     * Receding horizon (§23): what is visibly running over right now pushes the flexible
     * blocks it overlaps at once — a class still in its room after its end, a gym session
     * not yet finished — instead of waiting for their windows to pass.
     */
    private fun occupied(now: ZonedDateTime, nowMs: Long, sig: Signals, com: Commitments, inputs: DayInputs): List<AdaptivePlan.Occupied> =
        buildList {
            ScheduleEngine.today(com.todaySlots, now).lastOrNull { !it.end.isAfter(now) && now.isBefore(it.end.plusMinutes(60)) }?.let { ended ->
                val room = ended.venue?.let { v -> inputs.venues[VenueBook.key(v)] }
                val inRoom = VenueBook.inRoom(room, sig.fix, nowMs) ?: (sig.resolved?.place?.uppercase() == "LECTURE_HALL")
                if (inRoom) add(AdaptivePlan.Occupied(ended.start, now.plusMinutes(10), "${ended.code} ran over"))
            }
            // Only a session started in the last few hours is "still going": one never finished with a
            // tap stayed open for ever and pushed the evening's blocks at midnight (2026-09-29).
            inputs.session?.takeIf { it.startedAt != null && it.endedAt == null && nowMs - it.startedAt!! in 0..Sessions.GYM_OPEN_MAX_MS }?.let { w ->
                add(AdaptivePlan.Occupied(java.time.Instant.ofEpochMilli(w.startedAt!!).atZone(now.zone), now.plusMinutes(15), "the gym session is still going"))
            }
        }

    // --- phase 4: money -----------------------------------------------------------------

    private class MoneyRead(val budgets: Budgets, val ledger: List<LedgerRow>?, val money: MoneySummary?, val period: com.jarvis.app.sensors.MoneyPeriod? = null, /** The money coach knows his usual day: it speaks for the money, the old budget bands do not. */ val coached: Boolean = false)

    private suspend fun money(now: ZonedDateTime, nowMs: Long): MoneyRead {
        val store = container.sensors
        // His "Cap today" (LifeActions) is today's budget: the bands, the runway and HOME all go by it.
        // His own plan (MoneySetup) is the budget every part of Skye uses (2026-11-25: an old "KSh 150 a day" card said
        // "Over today's budget · 126%" beside his KSh 1,200 week). Before he sets one, the stored budgets stand.
        val plan = runCatching { com.jarvis.app.sensors.MoneyPlan.load(appContext) }.getOrNull()
        val stored = store.budgets.first()
        val own = plan?.takeIf { it.chosen }?.let { p -> Budgets(dailyKes = p.dailyTarget.toDouble().coerceAtLeast(1.0), weeklyKes = p.budget.toDouble()) }
        val budgets = LifeActions.capped(own ?: stored, runCatching { LifeActions.capFor(appContext, now.toLocalDate()) }.getOrNull())
        val ledger = if (store.isEnabled(Sensor.MPESA)) runCatching { container.database.ledgerDao().since(nowMs - 60L * 24 * 60 * 60_000L) }.getOrDefault(emptyList()) else null
        // His money period, learned from when his money comes in (2026-12-01): the same days the Money page counts.
        val period = ledger?.takeIf { it.isNotEmpty() }?.let { rows -> runCatching { com.jarvis.app.sensors.MoneyPeriods.of(plan ?: com.jarvis.app.sensors.MoneyPlan(), rows, now.toLocalDate(), now.zone) }.getOrNull() }
        // The coach's figures are the budgets every card goes by (2026-12-01): today's money, and the period's spendable
        // (what came in less what to save), so a notice never says one number while the Money page says another.
        val coach = if (ledger != null && period != null) runCatching { com.jarvis.app.sensors.MoneyCoach.read(ledger, period, now.toLocalDate(), now.zone, com.jarvis.app.sensors.MoneySavings.amount(appContext, period.start)) }.getOrNull() else null
        val coached = coach?.takeIf { it.usualDaily != null && period != null && period.learned }
        val budgetsUsed = coached?.let { c -> Budgets(dailyKes = c.todayAllowance.toDouble().coerceAtLeast(1.0), weeklyKes = (c.cameIn - c.saveTarget).toDouble().coerceAtLeast(1.0)) } ?: budgets
        val periodUsed = coached?.let { c -> period!!.copy(budget = (c.cameIn - c.saveTarget).coerceAtLeast(1)) } ?: period
        return MoneyRead(budgetsUsed, ledger, ledger?.takeIf { it.isNotEmpty() }?.let { Money.summary(it, now, budgetsUsed, periodUsed) }, periodUsed, coached != null)
    }

    // --- phase 5: the class, from the timetable, the trips and his habits ----------------

    private class Classes(
        val travel: List<TravelRow>,
        val priors: Map<Pair<String, String>, Int>,
        /** The class log, for his habits: when he really sets off, and how each unit goes. */
        val classLog: List<EventRow>,
        val nextClass: ClassEvent?,
        /** The kinds of prediction on probation ([PredictionReview]): made and judged, steering nothing. */
        val probation: Set<String> = emptySet(),
    )

    private suspend fun classes(now: ZonedDateTime, nowMs: Long, sig: Signals, com: Commitments, inputs: DayInputs): Classes {
        val db = container.database
        val store = container.sensors
        val travel = runCatching { db.travelDao().recent() }.getOrDefault(emptyList())
        // Walking minutes between his named spots, off the map — the ceiling a
        // learned "trip" may not exceed (home→campus once learned 47 min).
        val spots = runCatching { store.spots.first() }.getOrDefault(emptyList())
        val priors = runCatching { PlaceAreas.priors(spots + store.learnedPlaces()) { a, b -> RouteBook.cached(appContext, a, b)?.minutes } }.getOrDefault(emptyMap())
        val placeLog = placeLog(db, nowMs)
        // What he said about each class: on its card, or from its row before it had one (2026-09-28:
        // a skip for a class not yet under way was written to a card that did not exist, and lost).
        val saidRows = runCatching { db.eventDao().ofType(EventType.INTERVENTION_RESPONSE, nowMs - 36L * 60 * 60_000L) }.getOrDefault(emptyList())
        val open = runCatching { db.interventionDao().open() }.getOrDefault(emptyList())
        val classLog = runCatching { db.eventDao().ofType(EventType.CLASS_STATE, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val said = classAnswers(saidRows) + open.mapNotNull { row -> row.response?.let { row.id to it } }.toMap()
        // In class once is in class (2026-11-12, his rule: "past time alone never missed"). On 10 Nov COSC 434 read
        // IN_CLASS at 19:04 on campus and MISSED at 19:24 when he walked to the hostel; on 6 Nov COSC 472 went
        // MISSED, IN_CLASS, MISSED. A class seen under way is "arrived" for the rest of it, unless he skipped it.
        val wasIn = classLog.filter { it.at >= nowMs - 36L * 60 * 60_000L && it.context?.contains("\"IN_CLASS\"") == true }.mapNotNull { it.refId }.toSet()
        val responses = said + wasIn.filter { said[it] != "skipped" }.associateWith { "arrived" }
        // A kind of prediction wrong three times running and reviewed steers nothing until it is right twice (M2).
        val probation =
            runCatching {
                val since = nowMs - 60L * 86_400_000L
                PredictionReview.onProbation(listOf(EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_WRONG, EventType.PREDICTION_REVIEWED).flatMap { db.eventDao().ofType(it, since) })
            }.getOrDefault(emptySet())
        val nextClass = nextClass(now, nowMs, sig, com, inputs, travel, priors, spots, placeLog, classLog, responses, probation)
        return Classes(travel, priors, classLog, nextClass, probation)
    }

    private fun classAnswers(rows: List<EventRow>): Map<String, String> =
        rows
            .filter { it.refId?.startsWith("class:") == true && it.outcome != null && it.outcome != InterventionAction.DISMISS.response }
            .sortedBy { it.at }
            .associate { it.refId!! to it.outcome!! }

    private fun nextClass(
        now: ZonedDateTime,
        nowMs: Long,
        sig: Signals,
        com: Commitments,
        inputs: DayInputs,
        travel: List<TravelRow>,
        priors: Map<Pair<String, String>, Int>,
        spots: List<NamedSpot>,
        placeLog: List<Pair<Long, String>>,
        classLog: List<EventRow>,
        responses: Map<String, String>,
        probation: Set<String> = emptySet(),
    ): ClassEvent? {
        val departures = Forecasts.departures(classLog) { row -> Forecasts.startOf(row, com.catalogue, now.zone) }
        return ScheduleEngine.current(
            slots = com.todaySlots,
            now = now,
            place = sig.resolved?.place,
            placeAt = sig.resolved?.at,
            travelHistory = travel,
            responses = responses,
            departurePlaceOf = { slot -> placeAround(placeLog, slot.start.minusMinutes(60).toInstant().toEpochMilli()) },
            prepareMinutes = BehaviorAnalytics.prepareMinutes(classLog.filter { it.at >= nowMs - 60L * 86_400_000L }),
            priors = priors,
            venues = inputs.venues,
            fix = sig.fix,
            spots = spots,
            // On probation, his "usual departure" stops moving the heads-up (Interventions.usualPassed).
            habitOf = { slot -> if (PredictionKind.DEPARTURE in probation) null else Forecasts.habit(departures, slot.code, slot.start) },
            departedAtOf = { id -> classLog.filter { it.refId == id && EventFields.string(it, "state") == ClassState.TRAVELLING.name }.minByOrNull { it.at }?.let { Forecasts.departedAt(it) } },
            attendanceOf = { code -> if (PredictionKind.ATTENDANCE in probation) null else Forecasts.attendance(Forecasts.record(classLog, code)) },
        )
    }

    /** The context so far, for the interventions and the fused read that need its derived values. */
    private fun partial(now: ZonedDateTime, sig: Signals, com: Commitments, inputs: DayInputs, day: Day, money: MoneyRead, cls: Classes): JarvisContext =
        JarvisContext(
            now = now, place = sig.resolved?.place, placeAt = sig.resolved?.at, wifi = sig.wifi, fix = sig.fix, battery = sig.battery, drainPctPerHour = sig.drain,
            drainHistory = emptyList(), knownSockets = emptyList(), screenOn = sig.screenOn, screenOnMinutes = sig.screenOnMinutes, lastInteractiveAt = sig.lastInteractive,
            slots = com.slots, deadlines = com.deadlines, reminders = com.reminders, tasks = com.tasks, routine = inputs.routine, plan = day.plan,
            wake = RoutinePlanner.wakeTime(inputs.routine, com.todaySlots, now.toLocalDate(), now.zone, day.plan.alarms[now.toLocalDate()], day.plan.usualOn(now.toLocalDate())),
            // His "Earlier bed" (LifeActions) only ever pulls tonight's bed forward.
            // Tonight's bed from tomorrow's classes as they now stand (2026-12-01: "Bedtime was 22:15" was worked back from
            // COSC 472's old 07:00 slot after the class moved to 10:30).
            bedtime = LifeActions.earlier(RoutinePlanner.bedtime(inputs.routine, com.todaySlots, day.night, now.zone, day.plan.alarms, day.plan.usualOn(day.night.plusDays(1))), runCatching { LifeActions.bedFor(appContext, day.night) }.getOrNull()),
            wakeFirm = RoutinePlanner.wakeFirm(inputs.routine, com.todaySlots, now.toLocalDate(), now.zone, day.plan.alarms[now.toLocalDate()]),
            routineToday = day.routineToday, workout = day.workout, gymTicks = day.ticks, gymSkips = day.skips, gymSession = inputs.session, money = money.money, budgets = money.budgets,
            changes = com.changes, travelHistory = cls.travel, nextClass = cls.nextClass, interventions = emptyList(), watch = WatchState(), nagsEnabled = true,
            coursework = com.coursework, unreadable = com.unreadable, upNow = upNow(sig, now.toInstant().toEpochMilli()),
            weather = runCatching { WeatherBook.current(appContext) }.getOrNull(),
            news = runCatching { NewsBrief.today(appContext, now.toLocalDate())?.lines.orEmpty() }.getOrDefault(emptyList()),
        )

    // --- phase 6: what Jarvis would say --------------------------------------------------

    private class Said(
        val interventions: List<Intervention>,
        val watchState: WatchState,
        val gymStarted: Boolean,
        /** The watch's real sleep, if it is syncing: the better witness than the screen. */
        val watchNights: List<SleepNight>,
        /** Class ids someone in the group confirmed, or a message changed: the rest are only the timetable's guess. */
        val confirmedClasses: Set<String> = emptySet(),
    )

    private suspend fun interventions(
        now: ZonedDateTime,
        nowMs: Long,
        sig: Signals,
        com: Commitments,
        inputs: DayInputs,
        day: Day,
        money: MoneyRead,
        cls: Classes,
        partial: JarvisContext,
    ): Said {
        val db = container.database
        val store = container.sensors
        // The screen readings the phone already keeps become Jarvis's read on
        // his real rhythm; a drift he has not just waved off becomes a proposal.
        val snapshot = runCatching { store.healthSnapshot.first() }.getOrNull()
        val watchNights = snapshot?.nights.orEmpty()
        val placeHistory = runCatching { db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - (WeeklyHabits.WEEKS * 7L + 1) * 86_400_000L) }.getOrDefault(emptyList())
        val rhythmAll = RhythmAnalytics.proposals(inputs.routine, screenOnReadings(inputs.screen), now, watchNights) + WeeklyHabits.proposals(inputs.routine, placeHistory, now)
        val keptAt = rhythmAll.associate { it.setting to runCatching { store.adjustKeptAt(it.setting) }.getOrNull() }
        val rhythm = rhythmAll.filter { keptAt[it.setting].let { k -> k == null || nowMs - k > 7L * 86_400_000L } }

        // The gym block is "under way" if he ticked it — or if the phone and
        // watch already say so: at a gym, heart rate up, or moving since it
        // began. Then Jarvis stops nagging without a tap (GymConfirm).
        val gymItem = day.routineToday.firstOrNull { it.key == "gym" }
        // Started by a tick, a skip — or by saying so ("start gym"), which stamps the session.
        val gymTapped = day.ticks.isNotEmpty() || day.skips.isNotEmpty() || inputs.session?.startedAt != null
        val gymStepsWindow =
            if (gymItem != null && !gymTapped && !now.isBefore(gymItem.start)) {
                runCatching { HealthConnect.stepsBetween(appContext, gymItem.start.toInstant(), now.toInstant()) }.getOrNull()
            } else null
        // Either witness's newest pulse: the link's own reading was never consulted here.
        val watchState = runCatching { container.watch.state() }.getOrDefault(WatchState())
        val gymFinished = GymConfirm.finished(day.workout, day.ticks, day.skips, inputs.session)
        // Under way means started and not yet over: a finished workout is not "exercising" for the fused read.
        val usualRest = runCatching { BodySense.median(BodyLog.restingBefore(appContext, now.toLocalDate()).takeLast(14)) }.getOrNull()
        // Once under way, it stays under way for the day (2026-11-12: on 10 Nov, at the gym 17:53 to 18:57, the block
        // went MISSED, STARTED, MISSED, STARTED, MISSED, STARTED, MISSED as his pulse rose and fell between sets).
        val gymLatched =
            gymItem != null &&
                runCatching {
                    val dayStart = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
                    val id = "routine:gym:${gymItem.start.toLocalDate()}"
                    db.eventDao().ofType(EventType.INTERVENTION_STATE, dayStart).any { it.refId == id && it.context?.contains("\"STARTED\"") == true }
                }.getOrDefault(false)
        val gymStarted = !gymFinished && (gymTapped || gymLatched || GymConfirm.active(sig.resolved?.place, watchState.heartRate, watchState.heartRateAt, gymStepsWindow, nowMs, usualRest))

        // Who said today's classes are on, and whose room or time is not settled yet: both ride on the class card.
        val since = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli() - 86_400_000L
        val confirmedRows = runCatching { db.eventDao().ofType(EventType.CLASS_CONFIRMED, since) }.getOrDefault(emptyList())
        val unsettledRows = runCatching { db.eventDao().ofType(EventType.CLASS_UNSETTLED, since) }.getOrDefault(emptyList())
        val errands = runCatching { db.errandDao().open() }.getOrDefault(emptyList())
        val list =
            interventionList(
                now, sig, com, money, cls, partial, rhythm.map { InterventionEngine.forAdjustment(it) }, confirmedWords(confirmedRows, now), unsettledWords(unsettledRows, now),
                errands.let { open ->
                    // The last move today: where he came from and when, for "when I leave" and "once on arrival".
                    val moved = inputs.placeChangesToday.maxByOrNull { it.at }
                    Errands.due(open, sig.resolved?.place, nowMs, previous = moved?.let { EventFields.string(it, "from") }, changedAt = moved?.at)
                        .map { (e, why) -> InterventionEngine.forErrand(e, why, now) } +
                        // "Did you do it?" once a habit's time or a task's due has passed (2026-10-08).
                        runCatching {
                            val overdue =
                                com.coursework.filter { it.taskId != null && it.due?.isBefore(now.toLocalDateTime()) == true }
                                    .mapNotNull { cw -> com.tasks.firstOrNull { it.id == cw.taskId }?.let { t -> t.title to cw.due!!.atZone(now.zone).toInstant().toEpochMilli() } }
                                    .toMap()
                            // Only a task still open is asked about: a deleted or done one keeps its due in the file (2026-10-28:
                            // "Done: no classes?" after he deleted it).
                            val open = com.tasks.map { it.title }.toSet()
                            CheckIns.cards(now, day.routineToday, CheckIns.dueTasks(appContext).filterKeys { it in open }, CheckIns.answered(appContext), overdue)
                        }.getOrDefault(emptyList())
                }, gymItem, gymStarted, gymFinished,
            )
        // A class is on only once the group says so (2026-10-30, Brian: no fixed timetable, classes are announced the day
        // before; COSC 451 at 07:00 drove "leave 06:…" with no word from the group).
        // A week back: a class can be confirmed days before it runs (only today's card needs the short window above).
        val confirmedWeek = runCatching { db.eventDao().ofType(EventType.CLASS_CONFIRMED, nowMs - 7L * 86_400_000L) }.getOrDefault(confirmedRows)
        val heard = confirmedWeek.mapNotNull { it.refId }.toSet() + com.changes.map { "class:${it.unit}:${it.date}" }
        return Said(list, watchState, gymStarted, watchNights, heard)
    }

    private fun screenOnReadings(screen: List<Pair<Long, JsonObject>>): List<Pair<Long, Boolean>> =
        screen.mapNotNull { (at, o) -> o["screen_on"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()?.let { at to it } }

    private fun eventSaid(e: EventRow, key: String): String? =
        runCatching { Json.parseToJsonElement(e.context ?: "{}") as JsonObject }.getOrNull()?.get(key)?.jsonPrimitive?.content

    /** "Silvia confirmed it at 15:22", by class id. */
    private fun confirmedWords(rows: List<EventRow>, now: ZonedDateTime): Map<String, Pair<Long, String>> =
        rows
            .mapNotNull { e -> e.refId?.let { it to (e.at to "${eventSaid(e, "by") ?: "The group"} confirmed it at ${java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).format(CLOCK)}") } }
            .toMap()

    /** "Venue not settled — Kelvin at 12:10; check before you go.", by class id. */
    private fun unsettledWords(rows: List<EventRow>, now: ZonedDateTime): Map<String, Pair<Long, String>> =
        rows
            .mapNotNull { e ->
                val what = eventSaid(e, "what") ?: "venue"
                e.refId?.let { it to (e.at to "${what.replaceFirstChar { c -> c.uppercase() }} not settled — ${eventSaid(e, "by") ?: "the group"} at ${java.time.Instant.ofEpochMilli(e.at).atZone(now.zone).format(CLOCK)}; check before you go.") }
            }
            .toMap()

    private fun interventionList(
        now: ZonedDateTime,
        sig: Signals,
        com: Commitments,
        money: MoneyRead,
        cls: Classes,
        partial: JarvisContext,
        adjustments: List<Intervention>,
        confirmedAt: Map<String, Pair<Long, String>>,
        unsettled: Map<String, Pair<Long, String>>,
        errands: List<Intervention>,
        gymItem: RoutineItem?,
        gymStarted: Boolean,
        gymFinished: Boolean,
    ): List<Intervention> {
        // What was said about the class, then the coursework open for its unit: its class is the moment to ask.
        val classWord = { cls: ClassEvent ->
            val said = listOfNotNull(confirmedAt[cls.id], unsettled[cls.id]).sortedBy { it.first }.map { it.second }
            (said + listOfNotNull(CourseworkBook.classNote(com.coursework, cls.code, now.toLocalDateTime()))).joinToString(" ") { it.trimEnd('.', ' ') + "." }.ifBlank { null }?.trimEnd('.')
        }
        val leaveFor = { start: ZonedDateTime -> ScheduleEngine.leaveAt(start, sig.resolved?.place, cls.travel, cls.priors) }
        val summary = money.money
        return adjustments +
            // A change is as loud as its consequence is near (Consequence): his leave time for the
            // class it touches, whether the word is sure, and what else was said about that class.
            com.proposed.map { row ->
                InterventionEngine.forChange(
                    row, now, com.slots, com.changes,
                    siblings = com.words.filter { it.id != row.id && Consequence.sameUnit(it.unit, row.unit) && it.date == row.date },
                    confirmed = confirmedAt["class:${row.unit}:${row.date}"],
                    leaveAt = leaveFor,
                )
            } +
            // What Jarvis applied itself, each with its Undo ([Trust]).
            Trust.applied(appContext).let { ids ->
                com.changes.filter { it.id in ids }.mapNotNull { row -> InterventionEngine.forApplied(row, now, Trust.record(Consequence.who(row.source), com.words)) }
            } +
            // Errands: here where it can be done, or its window closing.
            errands +
            listOfNotNull(
                // No morning brief (2026-11-21, Brian: "the weekly reports and morning briefs i never use those").
                cls.nextClass?.let { InterventionEngine.forClass(it, sig.resolved?.place, now, classWord(it), unconfirmed = it.id !in confirmedAt && com.changes.none { c -> "class:${c.unit}:${c.date}" == it.id }) },
                gymItem?.let { InterventionEngine.forRoutine(it, sig.resolved?.place, now, started = gymStarted, finished = gymFinished) },
                // Revision at the library, a gym he took: when he is not there, said as a trip with its leave time.
                partial.routineToday.filter { it.key == "revision" || it.key.startsWith("pick:") }
                    .firstNotNullOfOrNull { InterventionEngine.forTrip(it, sig.resolved?.place, now, leaveFor(it.start)) },
                // One budget card at a time (2026-12-01: a HIGH "over today's budget" card every day of a week is noise he
                // learns to ignore). The period's card speaks for the money period; a day's card only when the period is fine.
                // With the money coach on (2026-12-01), its big-day and broke cards speak; the old bands said "90% used · at this
                // rate KSh 48,015" on the day the money came in.
                summary?.takeIf { !money.coached }?.let { s ->
                    val periodStart = money.period?.start ?: Money.weekStart(now).toLocalDate()
                    InterventionEngine.forBudget("week", s.week, "from-$periodStart", InterventionEngine.moneyAdvice(s, now.toLocalDate(), week = true))
                        ?: InterventionEngine.forBudget("day", s.today, now.toLocalDate().toString(), InterventionEngine.moneyAdvice(s, now.toLocalDate(), week = false))
                },
                // One large spend, and money about to run out (2026-10-19, Brian's pack, brief 01 E).
                money.ledger?.takeIf { !money.coached }?.let { MoneyAlerts.bigSpend(it, now, money.budgets, summary) },
                MoneyAlerts.lowRunway(summary, now).takeIf { !money.coached },
            )
    }

    // --- phase 7: the fused read, and whether now is a time to speak ----------------------

    private class Read(val wake: LocalTime?, val bedtime: LocalTime?, val assessment: Assessment, val device: DeviceSignals, val attention: Assessed<AttentionState>)

    private suspend fun understand(
        now: ZonedDateTime,
        nowMs: Long,
        sig: Signals,
        inputs: DayInputs,
        cls: Classes,
        partial: JarvisContext,
        said: Said,
        fresh: FreshSignals,
        situation: Situation,
    ): Read {
        val db = container.database
        val observedMotion = runCatching { container.sensors.motion.first() }.getOrNull()
        // The same wake and bedtime the partial context already worked out, from the same inputs.
        val wake = partial.wake
        val bedtime = partial.bedtime
        // When the place last CHANGED, not when it was last confirmed: the resolver re-dates every tick, so a phone
        // asleep at home read "place changed in the last few minutes" → VEHICLE all night (2026-10-12, his dump at 05:25).
        val placeChangedAt = runCatching { db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 2 * 60 * 60_000L).maxOfOrNull { it.at } }.getOrNull()
        val assessment = assess(now, sig, inputs, cls, partial, said, wake, bedtime, observedMotion, situation, placeChangedAt)
        // Whether now is a useful time to speak: the fused read, the device, the watch,
        // and how he has been answering Jarvis this last hour.
        val device = fresh.device ?: runCatching { Sensors.device(appContext, sig.screenOn, nowMs) }.getOrDefault(DeviceSignals())
        val lastTouch =
            listOf(EventType.APP_OPENED, EventType.INTERVENTION_RESPONSE, EventType.NOTIFICATION_OPENED)
                .mapNotNull { type -> runCatching { db.eventDao().ofType(type, nowMs - 10 * 60_000L) }.getOrNull()?.lastOrNull()?.at }
                .maxOrNull()
        val recentDismissals =
            runCatching { db.eventDao().ofType(EventType.NOTIFICATION_DISMISSED, nowMs - 60 * 60_000L).size }.getOrDefault(0) +
                runCatching { db.eventDao().ofType(EventType.INTERVENTION_RESPONSE, nowMs - 60 * 60_000L).count { it.outcome == "dismissed" } }.getOrDefault(0)
        val still = assessment.movement.value == Movement.STATIONARY || assessment.movement.value == Movement.UNKNOWN
        val leftBehind = WatchFusion.phoneLeftBehind(said.watchState, nowMs, sig.lastInteractive, still)
        val attention = AttentionModel.read(AttentionInputs(nowMs, assessment, sig.screenOn, sig.lastInteractive, device, lastTouch, recentDismissals, leftBehind))
        return Read(wake, bedtime, assessment, device, attention)
    }

    /** The "understand" step: fuse the signals into one read, with confidence and provenance. */
    private fun assess(
        now: ZonedDateTime,
        sig: Signals,
        inputs: DayInputs,
        cls: Classes,
        partial: JarvisContext,
        said: Said,
        wake: LocalTime?,
        bedtime: LocalTime?,
        observedMotion: Pair<String, Long>?,
        situation: Situation,
        placeChangedAt: Long?,
    ): Assessment =
        Assessor.assess(
            Perception(
                now = now,
                place = sig.resolved?.place,
                placeAt = placeChangedAt,
                screenOn = sig.screenOn,
                lastInteractiveAt = sig.lastInteractive,
                screenOnMinutes = sig.screenOnMinutes,
                charging = sig.battery?.charging,
                watchConnected = said.watchState.heartRate != null,
                heartRate = said.watchState.heartRate,
                heartRateAt = said.watchState.heartRateAt,
                classState = cls.nextClass?.state,
                gymActive = partial.gymLive,
                gymConfirmed = said.gymStarted,
                revisionLive = partial.revisionLive,
                wake = wake,
                bedtime = bedtime,
                windDown = RoutinePlanner.windDown(inputs.routine, bedtime),
                observedMotion = observedMotion?.let { m -> runCatching { Movement.valueOf(m.first) }.getOrNull() },
                observedMotionAt = observedMotion?.second,
                // A class has its own state; a weekly block, or still being at one, is said here.
                commitment = situation.occupiedBy?.takeIf { situation.commitment?.kind == "weekly" || situation.stillThere },
            ),
        )

    // --- phase 8: predicted — where next, how the gym goes, how the forecasts have fared -----

    private class Ahead(
        val nextPlace: Predictor.PlacePrediction?,
        val stateLog: List<EventRow>,
        val workouts: List<WorkoutRow>,
        val gymHabit: RoutineHabit?,
        val sessions: List<Session>,
        val nextActivity: ActivityForecast?,
        val accuracy: List<Accuracy>,
        val calibration: List<PredictionLedger.Calibration> = emptyList(),
        val unusualDay: String? = null,
    )

    private suspend fun predictions(now: ZonedDateTime, nowMs: Long, sig: Signals, com: Commitments, inputs: DayInputs, cls: Classes, said: Said): Ahead {
        val db = container.database
        val moves = runCatching { Predictor.transitionsFromEvents(db.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 60L * 86_400_000L)) }.getOrDefault(emptyList())
        val stateLog = runCatching { db.eventDao().ofType(EventType.INTERVENTION_STATE, nowMs - 120L * 86_400_000L) }.getOrDefault(emptyList())
        val workouts = runCatching { db.workoutDao().recent(120) }.getOrDefault(emptyList())
        val gymHabit = runCatching { Forecasts.routine(cls.classLog + stateLog, workouts, now.zone) }.getOrNull()
        // What was learned is what the next plan uses (repair notes G): kept, small, for the planner's phase.
        // The start of his usual window (17:30) beats the bare hour (17:00) when the starts cluster.
        (gymHabit?.usualWindow?.first ?: gymHabit?.bestHour?.let { LocalTime.of(it, 0) })?.let { GymLearned.write(appContext, it) }
        // The day as stretches (§10), and what usually comes next.
        val since = nowMs - 14L * 86_400_000L
        val sessionEvents =
            runCatching {
                listOf(EventType.GYM_EXERCISE, EventType.ARRIVED_PLACE, EventType.LEFT_PLACE, EventType.PLACE_CHANGED).flatMap { db.eventDao().ofType(it, since) }
            }.getOrNull()
        val (sessions, nextActivity) =
            if (sessionEvents != null) {
                sessions(now, nowMs, since, com, inputs, cls, stateLog, sessionEvents, inputs.workouts, said.watchNights)
            } else {
                emptyList<Session>() to null
            }
        val judgedPredictions =
            runCatching { db.eventDao().ofType(EventType.PREDICTION_CONFIRMED, nowMs - 60L * 86_400_000L) + db.eventDao().ofType(EventType.PREDICTION_WRONG, nowMs - 60L * 86_400_000L) }.getOrNull()
        val accuracy = judgedPredictions?.let { rows -> runCatching { PredictionLedger.accuracy(rows) }.getOrNull() } ?: emptyList()
        val calibration = judgedPredictions?.let { rows -> runCatching { PredictionLedger.calibration(rows) }.getOrNull() } ?: emptyList()
        // How unusual today is so far (the trial, 2026-10-20).
        val unusual = if (Trial.on(appContext)) runCatching { DaySurprise.line(DaySurprise.today(moves, now)) }.getOrNull() else null
        return Ahead(nextPlace(now, sig, cls, moves), stateLog, workouts, gymHabit, sessions, nextActivity, accuracy, calibration, unusual)
    }

    private fun nextPlace(now: ZonedDateTime, sig: Signals, cls: Classes, moves: List<Predictor.Transition>): Predictor.PlacePrediction? =
        sig.resolved?.place?.let { here ->
            // A class soon, from somewhere off campus: the timetable votes for campus (a tie-breaker only).
            val due = cls.nextClass?.takeIf { !PlaceAreas.onCampus(here) && it.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) && it.start.isBefore(now.plusHours(3)) }
            val vote = due?.let { "CAMPUS" to "${it.code} at ${it.start.format(CLOCK)}" }
            // The trial (2026-10-20): honest percentages and how long he has been here; the old way when it is off.
            if (Trial.on(appContext)) {
                return@let runCatching { PlaceForecast.nextPlace(moves, here, now, arrivedAt = moves.lastOrNull { it.to == here }?.at, expected = vote) }.getOrNull()
            }
            Predictor.nextPlace(
                moves, here, now,
                previous = moves.lastOrNull { it.to == here }?.from,
                expected = due?.let { "CAMPUS" to "${it.code} at ${it.start.format(CLOCK)}" },
            )
        }

    private fun sessions(
        now: ZonedDateTime,
        nowMs: Long,
        since: Long,
        com: Commitments,
        inputs: DayInputs,
        cls: Classes,
        stateLog: List<EventRow>,
        placeEvents: List<EventRow>,
        workouts: List<WorkoutRow>,
        nights: List<SleepNight>,
    ): Pair<List<Session>, ActivityForecast?> =
        runCatching {
            val sessionEvents = cls.classLog.filter { it.at >= since } + stateLog.filter { it.at >= since } + placeEvents
            val parsed = inputs.screen.filter { it.first >= since }
            val all =
                Sessions.detect(
                    SessionInputs(
                        nowMs = nowMs,
                        zone = now.zone,
                        events = sessionEvents,
                        travel = cls.travel.filter { it.departedAt >= since },
                        workouts = workouts,
                        nights = nights,
                        screen = screenOnReadings(parsed),
                        study = studyMinutes(parsed),
                        slots = com.slots,
                    ),
                )
            val lastNight = now.toLocalDate().minusDays(1).atTime(18, 0).atZone(now.zone).toInstant().toEpochMilli()
            all.filter { (it.end ?: nowMs) >= lastNight && it.start <= nowMs } to NextActivity.predict(all, now)
        }.getOrDefault(emptyList<Session>() to null)

    // --- phase 9: the whole context ------------------------------------------------------

    private suspend fun assemble(
        now: ZonedDateTime,
        nowMs: Long,
        sig: Signals,
        com: Commitments,
        inputs: DayInputs,
        day: Day,
        money: MoneyRead,
        cls: Classes,
        said: Said,
        read: Read,
        ahead: Ahead,
        situation: Situation,
    ): JarvisContext {
        val db = container.database
        val drainHistory = drainHistory(db, nowMs)
        val knownSockets = knownSockets(db, nowMs)
        val nags = container.sensors.nagsEnabled.first()
        val ctx =
            context(now, sig, com, inputs, day, money, cls, said, read, ahead, drainHistory, knownSockets, nags)
                .copy(situation = situation.copy(assessment = read.assessment, nextPlace = ahead.nextPlace?.place, nextActivity = ahead.nextActivity?.token))
        return withSuggestions(withBody(withWeek(ctx, now, com, inputs, money, cls, said, ahead).copy(upNow = upNow(sig, nowMs)), now), now)
    }

    /**
     * Up and using the phone: the screen came on in the last quarter hour, or an app came to the front.
     * Not "the screen is on" — his never sleeps (2026-10-09: at 04:31 it was lit while he slept, and a
     * screen-on test would have moved his night to "now" all night long).
     */
    private fun upNow(sig: Signals, nowMs: Long): Boolean {
        val freshScreen = sig.screenOn == true && (sig.screenOnMinutes ?: Int.MAX_VALUE) < AWAKE_RECENT_MS / 60_000L
        val used = runCatching { Sensors.lastAppUseAt(appContext, nowMs) }.getOrNull()?.let { nowMs - it in 0..AWAKE_RECENT_MS } == true
        return freshScreen || used
    }

    /**
     * The body (2026-10-09): the watch's and the phone's step counters fused hour by hour, last night
     * from the watch, Health Connect or the screen, his sitting pulse against his usual, and anything
     * unusual, the rain at the door and a watch gone quiet, each said once ([BodySense]).
     */
    private suspend fun withBody(ctx: JarvisContext, now: ZonedDateTime): JarvisContext {
        val app = appContext
        val today = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        // The watch by hour: its own sync's hours (0x59) and its live counter read through the day (FEE1), the higher.
        val watchHourly =
            runCatching {
                BodySense.maxHourly(com.jarvis.app.sensors.BodyLog.watchSteps(app, today), BodySense.phoneHourly(com.jarvis.app.sensors.BodyLog.watchSamples(app), today, now.zone))
            }.getOrNull()
        val phoneHourly = runCatching { BodySense.phoneHourly(com.jarvis.app.sensors.BodyLog.phoneSamples(app), today, now.zone) }.getOrNull()
        // The watch's day total from Health Connect too, when the Bluetooth link is down (2026-12-01: the watch said 17,000,
        // Skye showed the phone's 10,000 — the Oraimo app's count reached Health Connect but was never read into the day).
        val healthSteps =
            runCatching { container.sensors.healthSnapshot.first() }.getOrNull()
                ?.takeIf { java.time.Instant.ofEpochMilli(it.at).atZone(now.zone).toLocalDate() == today }?.steps
        val watchTotal = listOfNotNull(ctx.watch.stepsToday, healthSteps).maxOrNull()
        val steps = BodySense.steps(watchHourly, phoneHourly, watchTotal)
        val stepsToday = steps?.total ?: ctx.watch.stepsToday
        // Last night as the screen saw it, kept once he is up.
        runCatching {
            val from = today.minusDays(1).atTime(18, 0).atZone(now.zone).toInstant().toEpochMilli()
            // The screen, and the apps he opens: his screen never sleeps, so the screen alone never shows a night.
            Sensors.activityMarks(app, from, nowMs)?.let { marks -> BodySense.screenNight(marks, today, now.zone, nowMs)?.let { com.jarvis.app.sensors.BodyLog.putNight(app, "phone", it) } }
        }
        val nights =
            runCatching { BodySense.nights(com.jarvis.app.sensors.BodyLog.nights(app, "watch"), ctx.sleepNights, com.jarvis.app.sensors.BodyLog.nights(app, "phone"), now.toLocalDateTime()) }.getOrDefault(ctx.sleepNights)
        val pulse = runCatching { com.jarvis.app.sensors.BodyLog.pulse(app, today) }.getOrDefault(emptyList())
        val resting = BodySense.resting(pulse, steps?.hourly)
        resting?.let { r -> runCatching { com.jarvis.app.sensors.BodyLog.putResting(app, today, r) } }
        val usualResting = runCatching { BodySense.median(com.jarvis.app.sensors.BodyLog.restingBefore(app, today).takeLast(14)) }.getOrNull()
        val usualSleep = BodySense.median(nights.filter { it.date.isBefore(today) }.takeLast(14).map { it.minutes })
        val asleep = ctx.assessment.sleep.value == SleepState.ASLEEP
        val awake = !asleep && (ctx.state != RoutineState.SLEEP_WINDOW || ctx.upNow)
        // Home since: back through today's place readings while they say home, never before this morning's wake.
        val homeSince =
            if (!PlaceCapabilities.samePlace(ctx.place, "HOME")) null
            else runCatching {
                val log = placeLog(container.database, nowMs).sortedByDescending { it.first }
                val arrived = log.takeWhile { PlaceCapabilities.samePlace(it.second, "HOME") }.lastOrNull()?.first ?: return@runCatching null
                val woke = nights.lastOrNull()?.takeIf { it.date == today }?.let { today.atTime(it.wake).atZone(now.zone).toInstant().toEpochMilli() }
                    ?: today.atTime(7, 0).atZone(now.zone).toInstant().toEpochMilli()
                maxOf(arrived, woke)
            }.getOrNull()
        val weather = runCatching { com.jarvis.app.ai.WeatherBook.cached(app) }.getOrNull()
        val notices =
            BodySense.anomalies(
                BodySense.Reading(
                    now, awake, ctx.watch.heartRate?.let { bpm -> ctx.watch.heartRateAt?.let { it to bpm } }, resting, usualResting,
                    steps?.hourly?.getOrNull(now.hour), stepsToday, nights.lastOrNull(), usualSleep, homeSince, weather?.takeIf { nowMs - it.at in 0..WEATHER_FRESH_MS }?.rainNext3h,
                    exerting = ctx.gymLive || World.kind(ctx.place)?.exertion == true,
                ),
            ).toMutableList()
        val next = ctx.nextClass
        val leaving = next?.leaveAt?.takeIf { next.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) }
        // "Raining now" only from a reading of the last hour and a half; an older one says nothing about now (2026-10-09).
        val fresh = weather?.takeIf { nowMs - it.at in 0..90 * 60_000L }
        val leavingRain = BodySense.rain(now, leaving, next?.code, Links.online(next?.venue.orEmpty()), fresh?.now, weather?.takeIf { nowMs - it.at in 0..3 * 60 * 60_000L }?.rainNext3h)
        leavingRain?.let { notices += it }
        // And rain coming at all, once a part of the day (2026-10-19: "alarm for rain"), unless the leaving one said it.
        if (leavingRain == null) BodySense.rainAhead(now, awake, fresh?.now, fresh?.rainNext3h, fresh?.rainWhen(nowMs, now.zone))?.let { notices += it }
        BodySense.watchOff(now, ctx.watch.connected, ctx.watch.lastSeenAt, ctx.watch.linkLostAt, awake)?.let { notices += it }
        // A public holiday tomorrow, said the evening before (2026-10-19).
        if (awake) Holidays.eve(now, ctx.calendar)?.let { notices += it }
        // The gym, noticed from where he was and what his pulse did there (2026-10-10; both, 2026-10-13).
        val placeChanges = runCatching { container.database.eventDao().ofType(EventType.PLACE_CHANGED, today.atStartOfDay(now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        runCatching {
            GymConfirm.visitToday(placeChanges, nowMs, now.zone, pulse, usualResting)?.let { (arrived, left) ->
                notices += BodySense.gymLogged(now, arrived, left, pulse)
            }
        }
        // At the gym now: does the pulse since he got there say training? (null: nothing from the watch, or too soon to say)
        val gymPulse =
            if (!PlaceCapabilities.samePlace(ctx.place, "GYM")) null
            else runCatching {
                val arrived = placeChanges.lastOrNull { it.refId.equals("GYM", ignoreCase = true) }?.at ?: return@runCatching null
                val a = java.time.Instant.ofEpochMilli(arrived).atZone(now.zone)
                val from = if (a.toLocalDate() == today) a.hour * 60 + a.minute else 0
                GymConfirm.trained(pulse, from, now.hour * 60 + now.minute, usualResting)?.takeIf { it || nowMs - arrived >= GymConfirm.WARM_UP_MS }
            }.getOrNull()
        // A day as the P4 read it, once, when it arrives (Nightly; the phone's own copy, kept in Room).
        runCatching { com.jarvis.app.ai.Nightly.load(app as com.jarvis.app.JarvisApp) }
        runCatching { com.jarvis.app.ai.Nightly.notice(com.jarvis.app.ai.Nightly.read(app), now, awake, ctx.state == RoutineState.IN_CLASS) }.getOrNull()?.let { notices += it }
        // The morning's news for him, once he is up (NewsBrief, 2026-10-13).
        runCatching { com.jarvis.app.ai.NewsBrief.today(app, today)?.let { com.jarvis.app.ai.NewsBrief.notice(it, now, awake, ctx.state == RoutineState.IN_CLASS) } }.getOrNull()?.let { notices += it }
        // Too much phone today, against his own usual (cached for 20 minutes by Sensors.dailyScreen).
        runCatching {
            val screen = Sensors.dailyScreen(app, nowMillis = nowMs).orEmpty()
            BodySense.phoneTime(now, screen[today]?.first, screen.filterKeys { it != today }.values.map { it.first }, Sensors.topToday, awake && ctx.state != RoutineState.IN_CLASS)
        }.getOrNull()?.let { notices += it }
        // Home a long time in the day: ask why, with a guess, instead of "a walk?" (HomeWhy, 2026-10-13). Once he has
        // answered, no more home-long nudges today.
        val whyAnswers = runCatching { HomeWhy.answers(app) }.getOrDefault(emptyList())
        val whyToday = HomeWhy.today(whyAnswers, today)
        if (whyToday != null) notices.removeAll { it.key.startsWith("home-long:") }
        val homeWhy =
            if (homeSince != null && ctx.state != RoutineState.IN_CLASS && HomeWhy.shouldAsk(homeSince, now, awake, whyToday != null)) {
                runCatching {
                    val signals =
                        HomeWhy.Signals(
                            foregroundApp = ctx.device.foregroundApp, topToday = Sensors.topToday, lastNightMinutes = nights.lastOrNull()?.takeIf { it.date == today }?.minutes,
                            usualNightMinutes = usualSleep, restingPulse = resting, usualResting = usualResting, stepsToday = stepsToday,
                        )
                    notices.removeAll { it.key.startsWith("home-long:") }
                    val dayType = OfferLearning.dayType(today, ctx.slots)
                    HomeWhy.ask(homeSince, now, HomeWhy.guess(signals, whyAnswers, dayType, now.hour, Learner.facts(app).at(dayType, now.hour)), ctx.place)
                }.getOrNull()
            } else null
        return ctx.copy(
            watch = ctx.watch.copy(stepsToday = stepsToday),
            sleepNights = nights,
            bodySteps = steps,
            restingPulse = resting,
            usualResting = usualResting,
            gymPulse = gymPulse,
            homeSince = homeSince,
            weather = weather,
            interventions = ctx.interventions + notices.map { InterventionEngine.forNotice(it, ctx) } + listOfNotNull(homeWhy),
        )
    }

    /** The free time, offered a use ([DayOptimizer]); the first, as it comes up, said once ([InterventionEngine.forSuggestion]). */
    private suspend fun withSuggestions(raw: JarvisContext, now: ZonedDateTime): JarvisContext {
        // Body and money first (2026-11-15): the day's offers are planned by them, and their alerts get acts.
        val life = runCatching { lifeOf(raw, now) }.getOrDefault(LifeSignals.Effects.NONE)
        val ctx = raw.copy(life = life, interventions = runCatching { LifeSignals.attach(raw.interventions, life) }.getOrDefault(raw.interventions))
        val weather = runCatching { com.jarvis.app.ai.WeatherBook.cached(appContext) }.getOrNull()
        // Only errands to go and do today: not "as I leave home" ones, not ones whose window opens tomorrow.
        val endOfToday = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val errands =
            runCatching { container.database.errandDao().open() }.getOrDefault(emptyList())
                .filter { e -> e.place?.startsWith("LEAVE:") != true && !PlaceCapabilities.samePlace(e.place, "HOME") && (e.windowStart == null || e.windowStart < endOfToday) }
                .map { it.title to it.place }
        val decided = runCatching { DayOptimizer.decided(appContext, now.toLocalDate()) }.getOrDefault(emptySet())
        val lastGym = ctx.plan.gymDoneDates.maxOrNull()
        // What his answers to past offers taught (M3): ninety days, the old ones counting for less.
        val learned =
            runCatching { OfferLearning.model(container.database.eventDao().ofType(EventType.SUGGESTION_DECIDED, now.toInstant().toEpochMilli() - 90L * 86_400_000L), now.toInstant().toEpochMilli()) }
                .getOrDefault(OfferLearning.Model.EMPTY)
        // His December plan for today (StudyPlan): how many sittings and how long, from how he slept, how he is and
        // the time he has; which units, by spacing, his CATs and his worries (Questions).
        val homeWhyToday = runCatching { HomeWhy.today(HomeWhy.answers(appContext), now.toLocalDate()) }.getOrNull()
        val plan =
            runCatching {
                val said = Questions.answers(appContext)
                val settings = Questions.studySettings(said)
                val today = now.toLocalDate()
                val night = ctx.sleepNights.lastOrNull()?.takeIf { it.date == today }?.minutes
                val usual = BodySense.median(ctx.sleepNights.filter { it.date.isBefore(today) }.takeLast(14).map { it.minutes })
                val free = com.jarvis.app.ai.Advisor.freeWindows(ctx).sumOf { it.minutes }.toInt()
                val (count, minutes) = StudyPlan.today(today, StudyPlan.Condition(night, usual, homeWhyToday?.why, free), settings)
                // Every unit of his, not only those the group has announced this week (2026-11-03).
                val units = studyUnits(runCatching { container.database.academicDao().slots() }.getOrDefault(ctx.slots))
                StudyPlan.pick(units,StudyPlan.history(appContext), today, settings, examsByUnit(ctx.deadlines, today), count) to minutes
            }.getOrNull()
        val s =
            runCatching {
                DayOptimizer.suggest(
                    ctx,
                    extra = DayOptimizer.Inputs(
                        steps = ctx.watch.stepsToday, rainNext3h = weather?.takeIf { now.toInstant().toEpochMilli() - it.at in 0..WEATHER_FRESH_MS }?.rainNext3h, errands = errands, decided = decided, homeSince = ctx.homeSince, lastGym = lastGym, learned = learned,
                        homeWhy = runCatching { HomeWhy.today(HomeWhy.answers(appContext), now.toLocalDate()) }.getOrNull(),
                        studyUnits = plan?.first.orEmpty(),
                        studyMinutes = plan?.second,
                        // The hours he games, as he said, and the stretches Skye learned he games or rests in (Learner).
                        gamingHours =
                            runCatching { Questions.gamingHours(Questions.answers(appContext), weekend = now.dayOfWeek.value >= 6) }.getOrDefault(emptySet()) +
                                runCatching { Learner.facts(appContext).keepFree(OfferLearning.dayType(now.toLocalDate(), ctx.slots)) }.getOrDefault(emptySet()),
                    ),
                )
            }.getOrDefault(emptyList())
        val nudge = runCatching { InterventionEngine.forSuggestion(s.firstOrNull(), ctx) }.getOrNull()
        return ctx.copy(suggestions = s, interventions = ctx.interventions + listOfNotNull(nudge))
    }

    private fun lifeOf(ctx: JarvisContext, now: ZonedDateTime): LifeSignals.Effects {
        val today = now.toLocalDate()
        val usual = BodySense.median(ctx.sleepNights.filter { it.date.isBefore(today) }.takeLast(14).map { it.minutes })
        return LifeSignals.of(
            night = ctx.sleepNights.lastOrNull(),
            usualMin = usual,
            today = today,
            summary = ctx.money,
            budgets = ctx.budgets,
            statedBed = ctx.bedtime,
            capAlready = LifeActions.capFor(appContext, today),
            bedAlready = LifeActions.bedFor(appContext, today),
        )
    }

    private fun context(
        now: ZonedDateTime,
        sig: Signals,
        com: Commitments,
        inputs: DayInputs,
        day: Day,
        money: MoneyRead,
        cls: Classes,
        said: Said,
        read: Read,
        ahead: Ahead,
        drainHistory: List<Double>,
        knownSockets: List<String>,
        nags: Boolean,
    ): JarvisContext =
        JarvisContext(
            now = now,
            place = sig.resolved?.place,
            placeAt = sig.resolved?.at,
            wifi = sig.wifi,
            fix = sig.fix,
            battery = sig.battery,
            drainPctPerHour = sig.drain,
            drainHistory = drainHistory,
            knownSockets = knownSockets,
            screenOn = sig.screenOn,
            screenOnMinutes = sig.screenOnMinutes,
            lastInteractiveAt = sig.lastInteractive,
            slots = com.slots,
            deadlines = com.deadlines,
            reminders = com.reminders,
            tasks = com.tasks,
            routine = inputs.routine,
            plan = day.plan,
            wake = read.wake,
            bedtime = read.bedtime,
            wakeFirm = RoutinePlanner.wakeFirm(inputs.routine, com.todaySlots, now.toLocalDate(), now.zone, day.plan.alarms[now.toLocalDate()]),
            routineToday = day.routineToday,
            workout = day.workout,
            gymTicks = day.ticks,
            gymSkips = day.skips,
            gymSession = inputs.session,
            money = money.money,
            budgets = money.budgets,
            changes = com.changes,
            travelHistory = cls.travel,
            nextClass = cls.nextClass,
            interventions = said.interventions,
            confirmedClasses = said.confirmedClasses,
            watch = said.watchState,
            nagsEnabled = nags,
            assessment = read.assessment,
            travelPriors = cls.priors,
            device = read.device,
            attention = read.attention,
            nextPlace = ahead.nextPlace,
            unusualDay = ahead.unusualDay,
            gymHabit = ahead.gymHabit,
            revision = day.revision,
            revisionHabit = day.revisionHabit,
            revisionDays = Recurring.days(inputs.judged).filter { it.first.isAfter(now.toLocalDate().minusDays(15)) },
            calendar = inputs.calendar,
            predictionAccuracy = ahead.accuracy,
            calibration = ahead.calibration,
            probation = cls.probation,
            sessions = ahead.sessions,
            nextActivity = ahead.nextActivity,
            coursework = com.coursework,
        )

    /** The week: the one just gone against its plan, and this one so far. */
    private fun withWeek(ctx: JarvisContext, now: ZonedDateTime, com: Commitments, inputs: DayInputs, money: MoneyRead, cls: Classes, said: Said, ahead: Ahead): JarvisContext {
        val week =
            WeekInputs(now.zone, now.toLocalDate(), com.slots, com.pastChanges, cls.classLog, ahead.stateLog + inputs.judged, ahead.workouts, inputs.routine, money.ledger, money.budgets, said.watchNights)
        return ctx.copy(
            lastWeek = runCatching { WeeklyReview.lastWeek(week, Headlines.upcoming(ctx), now) }.getOrNull()?.takeIf { !it.empty },
            thisWeek = runCatching { WeeklyReview.thisWeek(week) }.getOrNull()?.takeIf { !it.empty },
            sleepNights = said.watchNights,
            attendanceByUnit = com.catalogue.map { it.courseCode }.distinct().associateWith { code -> Forecasts.record(cls.classLog, code).let { it.attended to it.decided } },
        )
    }

    /** Today's place readings as (at, place), oldest first. */
    private suspend fun placeLog(db: JarvisDatabase, nowMs: Long): List<Pair<Long, String>> =
        runCatching { db.readingDao().since("place", nowMs - 24L * 60 * 60_000L) }
            .getOrDefault(emptyList())
            .mapNotNull { row -> placeOf(row)?.let { row.at to it } }

    /** The place on record nearest [atMs], within an hour either side. */
    private fun placeAround(log: List<Pair<Long, String>>, atMs: Long): String? =
        log.filter { kotlin.math.abs(it.first - atMs) <= 60 * 60_000L }.minByOrNull { kotlin.math.abs(it.first - atMs) }?.second

    private fun placeOf(row: ReadingRow): String? =
        runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("place")?.jsonPrimitive?.content?.takeIf { it != "UNKNOWN" }

    private fun csv(raw: String): Set<Int> = raw.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()

    /**
     * Minutes in study apps per screen reading — only readings cut from the usage
     * events (`usage_basis = events`). Older ones held the day's whole bucket, not
     * the half hour, and would read a whole afternoon as studying.
     */
    private fun studyMinutes(readings: List<Pair<Long, JsonObject>>): List<Pair<Long, Int>> =
        readings.mapNotNull { (at, o) ->
            if (o["usage_basis"]?.jsonPrimitive?.content != Sensors.USAGE_BASIS_EVENTS) return@mapNotNull null
            o["study_screen_minutes_30m"]?.jsonPrimitive?.content?.toIntOrNull()?.let { at to it }
        }

    /** Drain readings from the last week, today excluded — a baseline that includes today judges nothing. */
    private suspend fun drainHistory(db: JarvisDatabase, nowMs: Long): List<Double> =
        runCatching { db.readingDao().since("device", nowMs - 7L * 24 * 60 * 60_000L) }
            .getOrDefault(emptyList())
            .filter { it.at < nowMs - 24L * 60 * 60_000L }
            .mapNotNull { row ->
                runCatching { Json.parseToJsonElement(row.json) as JsonObject }.getOrNull()?.get("drain_pct_per_hour")?.jsonPrimitive?.doubleOrNull
            }
            .filter { it > 0 }

    /** Places the phone was charging at, by a place reading in the half hour before. */
    private suspend fun knownSockets(db: JarvisDatabase, nowMs: Long): List<String> {
        val since = nowMs - 30L * 24 * 60 * 60_000L
        val places = runCatching { db.readingDao().since("place", since) }.getOrDefault(emptyList())
        val devices = runCatching { db.readingDao().since("device", since) }.getOrDefault(emptyList())
        return sockets(places, devices)
    }

    private fun sockets(places: List<ReadingRow>, devices: List<ReadingRow>): List<String> {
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

        /** On the phone this recently counts as awake, for the night's plan. */
        const val AWAKE_RECENT_MS = 15 * 60_000L

        /** A forecast older than this says nothing a decision may lean on (2026-10-27): it is unknown, not dry. */
        const val WEATHER_FRESH_MS = 3 * 60 * 60_000L
    }
}
