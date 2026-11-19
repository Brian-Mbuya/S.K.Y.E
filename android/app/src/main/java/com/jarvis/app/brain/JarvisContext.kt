package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.sensors.Situation
import com.jarvis.app.sensors.Workout
import com.jarvis.app.watch.WatchState
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Everything Jarvis knows right now, in one value (§1). Built once per
 * tick by [ContextEngine] from Room, the sensor store and the OS, and then
 * read by everyone: the screen, the rules, the interventions, the alarms,
 * the watch, and — later — a model, through [toJson]. Nobody works out
 * their own version of what is happening.
 */
data class JarvisContext(
    val now: ZonedDateTime,
    // --- signals --------------------------------------------------------------------
    /** The named place category, or null when the phone cannot tell. */
    val place: String?,
    /** Epoch millis when [place] was last confirmed. */
    val placeAt: Long?,
    /** The Wi-Fi name; stays on the phone. */
    val wifi: String?,
    val fix: Sensors.Fix?,
    val battery: BatteryReading?,
    val drainPctPerHour: Double?,
    val drainHistory: List<Double>,
    val knownSockets: List<String>,
    val screenOn: Boolean?,
    val screenOnMinutes: Int?,
    val lastInteractiveAt: Long?,
    // --- commitments ----------------------------------------------------------------
    val slots: List<CachedSlot>,
    val deadlines: List<CachedAssessment>,
    val reminders: List<ReminderEventEntity>,
    val tasks: List<CachedTask>,
    // --- routine --------------------------------------------------------------------
    val routine: Routine,
    /** What revision is for and when chores were last done — the planner's other inputs. */
    val plan: PlanInputs,
    val wake: LocalTime?,
    val bedtime: LocalTime?,
    val routineToday: List<RoutineItem>,
    val workout: Workout?,
    val gymTicks: Set<Int>,
    val gymSkips: Set<Int>,
    val gymSession: WorkoutRow?,
    /** The days this fortnight he trained (a ticked session or a held gym visit): BODY's week strip (2026-11-19). */
    val gymDoneDates: Set<java.time.LocalDate> = emptySet(),
    // --- money ----------------------------------------------------------------------
    val money: MoneySummary?,
    val budgets: Budgets,
    /** Timetable changes he accepted (from today on) — applied wherever the timetable is read. */
    val changes: List<ScheduleChangeRow>,
    // --- derived --------------------------------------------------------------------
    val travelHistory: List<TravelRow>,
    val nextClass: ClassEvent?,
    val interventions: List<Intervention>,
    /** Class ids ("class:COSC 451:2026-10-30") the group confirmed or a message changed; any other class is unconfirmed. */
    val confirmedClasses: Set<String> = emptySet(),
    val watch: WatchState,
    val nagsEnabled: Boolean,
    /** The fused read on what is happening — movement/sleep/activity with confidence + provenance. */
    val assessment: Assessment = Assessment.unknown(),
    /** What the phone could not read this time ("classes", "tasks"), as opposed to having none ([DataRead]). */
    val unreadable: List<String> = emptyList(),
    /** Walking minutes between his named places, off the map ([PlaceAreas.priors]). */
    val travelPriors: Map<Pair<String, String>, Int> = emptyMap(),
    /** The app in front, a call, audio, the ringer — what the attention read uses. Stays on the phone. */
    val device: DeviceSignals = DeviceSignals(),
    /** Whether now is a useful time to speak ([AttentionModel]), with its evidence. */
    val attention: Assessed<AttentionState> = Assessed(AttentionState.INTERRUPTIBLE, 0.0, Provenance.INFERRED),
    // --- predicted: forecasts, never facts (§5) -------------------------------------
    /** Where he will probably go next from here ([Predictor.nextPlace]); null on thin evidence. */
    val nextPlace: Predictor.PlacePrediction? = null,
    /** "Unusual day so far: campus at 16:00, a first at that hour in 28 days" ([DaySurprise], the trial); null on an ordinary day. */
    val unusualDay: String? = null,
    /** How the gym block tends to go, from its own record. */
    val gymHabit: RoutineHabit? = null,
    /** His calendars' events, next two weeks — on the phone only: not in [toJson], not sent to the Dell. */
    val calendar: List<CalendarEvent> = emptyList(),
    /** Today's revision block against the sittings the phone saw ([Recurring]). */
    val revision: RevisionToday? = null,
    /** How revision tends to go — seen, how late, how long, when — from the days judged. */
    val revisionHabit: RoutineHabit? = null,
    /** The revision days judged lately, as (day, seen) ([Recurring.days]). */
    val revisionDays: List<Pair<java.time.LocalDate, Boolean>> = emptyList(),
    /** How each kind of prediction has fared against reality. */
    val predictionAccuracy: List<Accuracy> = emptyList(),
    /** How well each kind's probabilities matched what happened (Brier, against its own hit rate; 2026-10-19). */
    val calibration: List<PredictionLedger.Calibration> = emptyList(),
    // --- sessions: the day as stretches, not events (§10) -----------------------------
    /** Last night and today, as sessions (sleep, trips, classes, gym, study). */
    val sessions: List<Session> = emptyList(),
    /** What he will probably do next, from the sequence of his sessions. */
    val nextActivity: ActivityForecast? = null,
    /** What Jarvis holds in mind, by kind, with how strongly ([Memory.beliefs]) — filled for the model boundary. */
    val memory: List<Belief> = emptyList(),
    // --- the week ([WeeklyReview]) — on the phone only: its "ahead" names his calendar ---
    /** The last complete week (Sunday to Saturday) against its plan, what moved, and the week ahead's pressure. */
    val lastWeek: WeekReview? = null,
    /** This week so far. */
    val thisWeek: WeekReview? = null,
    /** The watch's nights this last fortnight: what sleep is judged on (2026-09-28). On the phone only. */
    val sleepNights: List<com.jarvis.app.sensors.SleepNight> = emptyList(),
    /** What Skye recommends today, from his data ([Coach], 2026-11-03): the brief, BODY and the page say these. */
    val coach: List<String> = emptyList(),
    /** Still up in the small hours: the wake the plan's sleep block ends at, for "Alarm HH:mm" on HOME ([Coach.wakeAlarm]). */
    val coachWake: java.time.ZonedDateTime? = null,
    /** Each unit's record this term: (attended, decided), corrections applied. */
    val attendanceByUnit: Map<String, Pair<Int, Int>> = emptyMap(),
    /** The coursework he is carrying — CATs, assignments, projects — due or not yet dated ([CourseworkBook]). */
    val coursework: List<Coursework> = emptyList(),
    /**
     * Something real sets today's [wake] — his alarm, a stated time, a class, the gym. A wake that is
     * only his usual morning is not firm, and a free day never nags him awake (2026-10-01).
     */
    val wakeFirm: Boolean = true,
    /** What is happening, read before the day was planned, with the fused read added after ([Situation]). */
    val situation: com.jarvis.app.brain.Situation? = null,
    /** What the free time could be used for today ([DayOptimizer]), best placed; he takes one with a tap. */
    val suggestions: List<DayOptimizer.Suggestion> = emptyList(),
    /**
     * What his body and money say the day should do (2026-11-15, [LifeSignals]): short night, earlier bed, thin money,
     * a day cap. The one reading the planner, the actions and HOME share; the day-planner reads this, never re-derives it.
     */
    val life: LifeSignals.Effects = LifeSignals.Effects.NONE,
    /** Today's steps from the watch and the phone, hour by hour ([BodySense.steps], 2026-10-09). */
    val bodySteps: BodySense.Steps? = null,
    /** His sitting pulse today and his usual one. */
    val restingPulse: Int? = null,
    val usualResting: Int? = null,
    /** At the gym: whether his pulse since he got there says training; null with nothing from the watch, or too soon. */
    val gymPulse: Boolean? = null,
    /** When he got home, while he is home. */
    val homeSince: Long? = null,
    /** His hand is on the phone: the screen came on lately or an app came to the front (2026-10-09). */
    val upNow: Boolean = false,
    /** Kinds of prediction on probation ([PredictionReview], M2): made and judged, steering nothing. */
    val probation: Set<String> = emptySet(),
    /** The forecast the phone last fetched for his town ([com.jarvis.app.ai.WeatherBook]), and when. */
    val weather: com.jarvis.app.ai.Weather? = null,
    /** This morning's news picked by what his chats talk about ([com.jarvis.app.ai.NewsBrief]), for the brief. */
    val news: List<com.jarvis.app.ai.NewsBrief.Line> = emptyList(),
) {
    /**
     * The workout is over: every exercise ticked or skipped, or the session ended (2026-09-29: all
     * five ticked at 09:53, before the 10:15 block, and "Gym — Push underway" held till 11:15 while
     * the fused read called him EXERCISING and held his alerts).
     */
    val gymFinished: Boolean
        get() = GymConfirm.finished(workout, gymTicks, gymSkips, gymSession)

    val gymLive: Boolean
        get() = routineToday.any { it.key == "gym" && it.end != null && !it.start.isAfter(now) && it.end.isAfter(now) }

    val revisionLive: Boolean
        get() = routineToday.any { it.key == "revision" && it.end != null && !it.start.isAfter(now) && it.end.isAfter(now) }

    /** What he is doing, by rule. */
    val state: RoutineState
        get() = RoutineEngine.state(this)

    val classIntervention: Intervention?
        get() = interventions.firstOrNull { it.type == Intervention.TYPE_CLASS }

    private val nowMs: Long
        get() = now.toInstant().toEpochMilli()

    /** Where the watch stands with the phone (§18), from what it said and when. */
    val watchPresence: Assessed<WatchPresence>
        get() = WatchFusion.presence(watch, nowMs)

    /** A heart rate that still describes now, from either witness — or null. */
    val freshHeartRate: Int?
        get() = WatchFusion.freshHeartRate(watch, nowMs)

    /** When he will probably set off for the next class, by his habit. */
    val departureForecast: Assessed<ZonedDateTime>?
        get() = nextClass?.let { Forecasts.departure(it) }

    /** When he will probably get there, once he has set off. */
    val arrivalForecast: Assessed<ZonedDateTime>?
        get() = nextClass?.let { Forecasts.arrival(it, it.departedAt) }

    /**
     * The phone may not be where he is: the watch link dropped and the phone
     * has sat still and untouched since. Null when nothing says either way.
     */
    val phoneLeftBehind: Assessed<Boolean>?
        get() = WatchFusion.phoneLeftBehind(watch, nowMs, lastInteractiveAt, assessment.movement.value == Movement.STATIONARY || assessment.movement.value == Movement.UNKNOWN)

    /** The rules' view of the same facts — [com.jarvis.app.sensors.LocalJarvis] reads this. */
    fun situation(): Situation =
        Situation(
            now = now,
            battery = battery,
            drainPctPerHour = drainPctPerHour,
            drainHistory = drainHistory,
            knownSockets = knownSockets,
            place = place,
            screenOn = screenOn,
            screenOnMinutes = screenOnMinutes,
            slots = slots,
            money = money,
            routine = routine,
            bedtime = bedtime,
            wake = wake,
            wakeFirm = wakeFirm,
            lastInteractiveAt = lastInteractiveAt,
            upNow = upNow,
            nagsEnabled = nagsEnabled,
            leaveAt = nextClass?.takeIf { it.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) && it.leaveAt.isAfter(now) }?.leaveAt,
            assessments = plan.assessments,
            revisionDays = revisionDays,
            revisionSeenToday = revision?.seen != null,
        )

    /**
     * The boundary a model would read (§22): prepared, structured, no raw
     * phone data — no Wi-Fi name, no coordinates, no message text. The
     * same shape the Dell's `context_snapshots` accept.
     */
    fun toJson(): JsonObject {
        val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        fun s(v: String?): JsonElement = v?.let { JsonPrimitive(it) } ?: JsonNull
        fun n(v: Number?): JsonElement = v?.let { JsonPrimitive(it) } ?: JsonNull
        val cls = nextClass
        return JsonObject(
            mapOf(
                "now" to JsonPrimitive(now.toOffsetDateTime().toString()),
                "currentState" to JsonPrimitive(state.name),
                "currentPlace" to s(place),
                "battery" to n(battery?.pct),
                "charging" to (battery?.let { JsonPrimitive(it.charging) } ?: JsonNull),
                "screenOn" to (screenOn?.let { JsonPrimitive(it) } ?: JsonNull),
                "screenOnMinutes" to n(screenOnMinutes),
                "nextEvent" to s(cls?.code),
                "eventState" to s(cls?.state?.name),
                "startsAt" to s(cls?.start?.format(clock)),
                "leaveAt" to s(cls?.leaveAt?.format(clock)),
                "destination" to s(cls?.venue ?: cls?.destination),
                "travelEstimate" to n(cls?.travel?.minutes),
                "travelBasis" to s(cls?.travel?.basis),
                "activeTasks" to JsonArray(tasks.map { JsonPrimitive(it.title) }),
                "remindersToday" to JsonPrimitive(reminders.count { it.kind == "reminder" && it.fireAt >= now.toInstant().toEpochMilli() && it.fireAt < now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli() }),
                "workout" to s(workout?.name),
                "workoutProgress" to s(workout?.let { "${gymTicks.size}/${it.exercises.size}" }),
                "budgetState" to
                    (money?.let { m ->
                        JsonObject(
                            mapOf(
                                "todaySpent" to JsonPrimitive(m.today.spentKes),
                                "todayBudget" to JsonPrimitive(m.today.budgetKes),
                                "todayBand" to JsonPrimitive(InterventionEngine.band(m.today).name),
                                "weekSpent" to JsonPrimitive(m.week.spentKes),
                                "weekBudget" to JsonPrimitive(m.week.budgetKes),
                                "weekBand" to JsonPrimitive(InterventionEngine.band(m.week).name),
                                "balance" to n(m.position.effectiveKes),
                            )
                        )
                    } ?: JsonNull),
                "interventions" to JsonArray(interventions.map { JsonPrimitive("${it.type}:${it.status}:L${it.level}") }),
                "watch" to
                    JsonObject(
                        mapOf(
                            "connected" to JsonPrimitive(watch.connected),
                            "presence" to assessed(watchPresence.value.name, watchPresence),
                            "worn" to (WatchFusion.worn(watch, nowMs)?.let { assessed(it.value.toString(), it) } ?: JsonNull),
                            "battery" to n(watch.batteryPct),
                            // Only a pulse that still describes now; its age says how fresh.
                            "heartRate" to n(freshHeartRate),
                            "heartRateAgeMin" to n(watch.heartRateAt?.let { (nowMs - it) / 60_000L }),
                            "steps" to n(watch.stepsToday),
                            "phoneLeftBehind" to (phoneLeftBehind?.let { assessed(it.value.toString(), it) } ?: JsonNull),
                        ),
                    ),
                // The fused read — a model reasons over this, never re-derives it. Each carries confidence + provenance.
                "assessment" to
                    JsonObject(
                        mapOf(
                            "activity" to assessed(assessment.activity.value.name, assessment.activity),
                            "movement" to assessed(assessment.movement.value.name, assessment.movement),
                            "sleep" to assessed(assessment.sleep.value.name, assessment.sleep),
                            "availability" to assessed(assessment.availability.value.name, assessment.availability),
                            "attention" to assessed(attention.value.name, attention),
                        ),
                    ),
                // Forecasts, kept apart from what was observed and what was inferred: each
                // says how sure it is and how many samples it rests on (§4, §5).
                "predicted" to
                    JsonObject(
                        buildMap {
                            put(
                                "nextPlace",
                                nextPlace?.let {
                                    JsonObject(
                                        mapOf(
                                            "value" to JsonPrimitive(it.place),
                                            "confidence" to JsonPrimitive((it.confidence * 100).toInt() / 100.0),
                                            "basis" to JsonPrimitive(Provenance.PREDICTED.name),
                                            "why" to JsonArray(it.why.map { w -> JsonPrimitive(w) }),
                                            "samples" to JsonPrimitive(it.samples),
                                        ),
                                    )
                                } ?: JsonNull,
                            )
                            put("departure", departureForecast?.let { assessed(it.value.format(clock), it) } ?: JsonNull)
                            put("arrival", arrivalForecast?.let { assessed(it.value.format(clock), it) } ?: JsonNull)
                            put("attendance", nextClass?.attendance?.let { assessed("${(it.value * 100).toInt()}%", it) } ?: JsonNull)
                            put(
                                "gym",
                                gymHabit?.let { g ->
                                    JsonObject(
                                        mapOf(
                                            "started" to JsonPrimitive(g.started),
                                            "decided" to JsonPrimitive(g.decided),
                                            "startDelayMin" to n(g.startDelayMinutes),
                                            "durationMin" to n(g.durationMinutes),
                                            "bestHour" to n(g.bestHour),
                                        ),
                                    )
                                } ?: JsonNull,
                            )
                            put(
                                "revision",
                                revisionHabit?.takeIf { it.decided >= Recurring.MIN_JUDGED }?.let { r ->
                                    JsonObject(
                                        mapOf(
                                            "seen" to JsonPrimitive(r.started),
                                            "judged" to JsonPrimitive(r.decided),
                                            "startDelayMin" to n(r.startDelayMinutes),
                                            "durationMin" to n(r.durationMinutes),
                                            "usualWindow" to (r.usualWindow?.let { (a, b) -> JsonPrimitive("$a–$b") } ?: JsonNull),
                                            "basis" to JsonPrimitive("study apps or the library, as seen by the phone"),
                                        ),
                                    )
                                } ?: JsonNull,
                            )
                            put("accuracy", JsonObject(predictionAccuracy.associate { it.kind to JsonPrimitive("${it.right}/${it.total}" + (it.meanErrorMinutes?.let { e -> " ±${e}m" } ?: "")) }))
                            put(
                                "nextActivity",
                                nextActivity?.let { a ->
                                    JsonObject(
                                        mapOf(
                                            "value" to JsonPrimitive(a.token),
                                            "confidence" to JsonPrimitive((a.confidence * 100).toInt() / 100.0),
                                            "basis" to JsonPrimitive(Provenance.PREDICTED.name),
                                            "why" to JsonArray(a.why.map { JsonPrimitive(it) }),
                                            "samples" to JsonPrimitive(a.samples),
                                            "startsAfterMin" to n(a.startsAfterMinutes),
                                            "durationMin" to n(a.durationMinutes),
                                        ),
                                    )
                                } ?: JsonNull,
                            )
                        },
                    ),
                // What Jarvis believes, by kind (fact / preference / pattern / prediction / outcome / episode),
                // with how strongly after ageing and how much evidence — derived, never stored as a verdict.
                "memory" to
                    JsonArray(
                        memory.map { b ->
                            JsonObject(
                                buildMap {
                                    put("kind", JsonPrimitive(b.kind.name))
                                    put("statement", JsonPrimitive(b.statement))
                                    put("confidence", JsonPrimitive((b.decayed(now.toInstant().toEpochMilli()) * 100).toInt() / 100.0))
                                    b.samples?.let { put("samples", JsonPrimitive(it)) }
                                    b.lastObserved?.let { put("lastObserved", JsonPrimitive(java.time.Instant.ofEpochMilli(it).atZone(now.zone).toLocalDate().toString())) }
                                    put("source", JsonPrimitive(b.source))
                                },
                            )
                        },
                    ),
                // The day as stretches with a beginning and an end — observed or inferred, each says which.
                "sessions" to
                    JsonArray(
                        sessions.map { se ->
                            JsonObject(
                                buildMap {
                                    put("kind", JsonPrimitive(se.kind.name))
                                    put("start", JsonPrimitive(java.time.Instant.ofEpochMilli(se.start).atZone(now.zone).format(clock)))
                                    put("end", se.end?.let { JsonPrimitive(java.time.Instant.ofEpochMilli(it).atZone(now.zone).format(clock)) } ?: JsonNull)
                                    put("basis", JsonPrimitive(se.basis.name))
                                    put("confidence", JsonPrimitive((se.confidence * 100).toInt() / 100.0))
                                    put("why", JsonArray(se.why.map { JsonPrimitive(it) }))
                                    se.place?.let { put("place", JsonPrimitive(it)) }
                                    if (se.phases.isNotEmpty()) put("phases", JsonArray(se.phases.map { ph -> JsonPrimitive("${java.time.Instant.ofEpochMilli(ph.at).atZone(now.zone).format(clock)} ${ph.name}" + (ph.detail?.let { d -> " $d" } ?: "")) }))
                                },
                            )
                        },
                    ),
            )
        )
    }

    private fun assessed(value: String, a: Assessed<*>): JsonObject =
        JsonObject(
            buildMap {
                put("value", JsonPrimitive(value))
                put("confidence", JsonPrimitive((a.confidence * 100).toInt() / 100.0))
                put("basis", JsonPrimitive(a.basis.name))
                put("why", JsonArray(a.why.map { JsonPrimitive(it) }))
                a.at?.let { put("at", JsonPrimitive(java.time.Instant.ofEpochMilli(it).atZone(now.zone).toOffsetDateTime().toString())) }
                a.samples?.let { put("samples", JsonPrimitive(it)) }
            },
        )
}
