package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.watch.WatchState
import java.time.LocalTime
import java.time.ZonedDateTime

/** One [JarvisContext] with quiet defaults, for tests of what is rendered from it. */
object Fixtures {
    fun context(
        now: ZonedDateTime,
        place: String? = null,
        wifi: String? = null,
        fix: Sensors.Fix? = null,
        battery: BatteryReading? = null,
        screenOn: Boolean? = null,
        slots: List<CachedSlot> = emptyList(),
        nextClass: ClassEvent? = null,
        interventions: List<Intervention> = emptyList(),
        money: MoneySummary? = null,
        watch: WatchState = WatchState(),
        assessment: Assessment = Assessment.unknown(),
        attention: Assessed<AttentionState> = Assessed(AttentionState.INTERRUPTIBLE, 0.5, Provenance.INFERRED),
        wake: LocalTime? = null,
        bedtime: LocalTime? = null,
        sessions: List<Session> = emptyList(),
        nextActivity: ActivityForecast? = null,
        nextPlace: Predictor.PlacePrediction? = null,
        routineToday: List<RoutineItem> = emptyList(),
        revisionHabit: RoutineHabit? = null,
    ) = JarvisContext(
        now = now, place = place, placeAt = null, wifi = wifi, fix = fix, battery = battery, drainPctPerHour = null,
        drainHistory = emptyList(), knownSockets = emptyList(), screenOn = screenOn, screenOnMinutes = null, lastInteractiveAt = null,
        slots = slots, deadlines = emptyList(), reminders = emptyList(), tasks = emptyList(), routine = Routine(), plan = PlanInputs(),
        wake = wake, bedtime = bedtime, routineToday = routineToday, workout = null, gymTicks = emptySet(), gymSkips = emptySet(),
        gymSession = null, money = money, budgets = Budgets(), changes = emptyList(), travelHistory = emptyList(), nextClass = nextClass,
        interventions = interventions, watch = watch, nagsEnabled = true, assessment = assessment, attention = attention,
        sessions = sessions, nextActivity = nextActivity, nextPlace = nextPlace, revisionHabit = revisionHabit,
    )
}
