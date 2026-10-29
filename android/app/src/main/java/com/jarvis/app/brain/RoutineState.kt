package com.jarvis.app.brain

import java.time.LocalTime

/** What he is doing, as far as the phone can tell (§14). */
enum class RoutineState {
    SLEEP_WINDOW,
    AWAKE,
    AT_HOME,
    PREPARING,
    TRAVELLING,
    AT_CAMPUS,
    IN_CLASS,
    STUDYING,
    AT_GYM,
    RESTING,
    FREE,
    WINDING_DOWN,
}

/**
 * The state, by rule, from the clock, the timetable, the place and what is
 * live in the routine. Order matters: a class in progress outranks the
 * place; the place outranks the hour.
 */
object RoutineEngine {
    fun state(ctx: JarvisContext): RoutineState {
        val t = ctx.now.toLocalTime()
        val place = ctx.place?.uppercase()
        val cls = ctx.nextClass
        if (cls != null) {
            when (cls.state) {
                ClassState.IN_CLASS -> return RoutineState.IN_CLASS
                ClassState.PREPARE, ClassState.LEAVE_NOW, ClassState.RUNNING_LATE -> return RoutineState.PREPARING
                ClassState.TRAVELLING -> return RoutineState.TRAVELLING
                else -> Unit
            }
        }
        // At the gym is the place and the pulse together (2026-10-13): walking past the spot at 101 is not the gym. His
        // tick or a started session says it whatever the pulse.
        val tapped = ctx.gymTicks.isNotEmpty() || ctx.gymSession?.startedAt != null
        if (((place == "GYM" && (ctx.gymPulse != false || tapped)) || (ctx.gymLive && ctx.gymTicks.isNotEmpty())) && !ctx.gymFinished) return RoutineState.AT_GYM
        // At the library or Hillside he is studying, whatever the plan said (2026-10-13: 16:53 at Hillside read FREE
        // because the planned revision was 10:00–12:00).
        if (StudyPlaces.isStudy(place)) return RoutineState.STUDYING
        val bedtime = ctx.bedtime
        val wake = ctx.wake
        // Up in the morning before the planned wake: he is up, and the day starts now (2026-10-09).
        val upEarly = com.jarvis.app.sensors.RoutinePlanner.upForTheDay(ctx.now, ctx.upNow)
        if (bedtime != null && wake != null && inNight(t, bedtime, wake) && !upEarly) return RoutineState.SLEEP_WINDOW
        // Wind-down runs from its time until bedtime — never "all afternoon" because it falls after midnight.
        val windDown = com.jarvis.app.sensors.RoutinePlanner.windDown(ctx.routine, bedtime)
        if (windDown != null && (bedtime?.let { inNight(t, windDown, it) } ?: (t >= windDown))) return RoutineState.WINDING_DOWN
        if (ctx.revisionLive && (place == null || place in ScheduleEngine.ON_CAMPUS)) return RoutineState.STUDYING
        if (place != null && place in ScheduleEngine.ON_CAMPUS) return RoutineState.AT_CAMPUS
        if (place == "HOME" || place == "HOSTEL") {
            ctx.routine.supperPrep?.let { if (ctx.routine.enabled && t >= it) return RoutineState.RESTING }
            // After midnight, before a late bedtime and before he is up: at rest, not "awake".
            if (wake != null && t < wake) return RoutineState.RESTING
            if (wake != null && t < wake.plusMinutes(60)) return RoutineState.AWAKE
            return RoutineState.AT_HOME
        }
        if (wake != null && t < wake.plusMinutes(60) && t >= wake) return RoutineState.AWAKE
        return RoutineState.FREE
    }

    /** Between bedtime and the wake time, across midnight. */
    fun inNight(t: LocalTime, bedtime: LocalTime, wake: LocalTime): Boolean =
        if (bedtime > wake) t >= bedtime || t < wake else t >= bedtime && t < wake

    /** "PREPARING" → "Preparing", for the kicker. */
    fun label(state: RoutineState): String = state.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}
