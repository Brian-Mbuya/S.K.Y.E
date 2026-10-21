package com.jarvis.app.ui

import com.jarvis.app.ai.Weather
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.ScheduleEngine
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** One reading on the JARVIS page: a label, the value, and what it rests on. */
data class Reading(val label: String, val value: String, val basis: String = "")

/** One day of the week ahead: its label and its classes as Jarvis expects them. */
data class WeekDay(val label: String, val today: Boolean, val classes: List<String>)

/**
 * What the sensors, the forecasts and the learning hold, for the screens (2026-10-08, Brian:
 * "update the UI to show all these predictions, weather, rain, money, class … step count from the
 * watch and all the other sensors … but still keeping the aesthetics"). Pure: the same context and
 * forecast give the same lines.
 */
object Telemetry {
    /** HOME's one telemetry line under the time: "21° · RAIN 40% · 4,210 STEPS · KSH 152 · SLEPT 5H50". */
    fun line(ctx: JarvisContext, weather: Weather?): String =
        buildList {
            weather?.nowC?.let { add("${it.toInt()}°") }
            weather?.let { w -> (w.rainNext3h?.takeIf { it >= 30 } ?: w.rainToday)?.let { add("RAIN $it%") } }
            steps(ctx)?.let { add("%,d STEPS".format(it)) }
            ctx.money?.position?.let { p -> (p.effectiveKes ?: p.balanceKes)?.let { add("KSH ${it.toInt()}") } }
            ctx.sleepNights.lastOrNull()?.let { add("SLEPT ${it.minutes / 60}H${"%02d".format(it.minutes % 60)}") }
        }.joinToString(" · ")

    fun steps(ctx: JarvisContext): Int? = ctx.watch.stepsToday

    /** READINGS: the weather, his body, the phone, money. Only what there is. */
    fun readings(ctx: JarvisContext, weather: Weather?): List<Reading> =
        buildList {
            weather?.let { w ->
                add(Reading("WEATHER", w.line().ifBlank { "—" }, "today ${w.todayMinC?.toInt() ?: "?"}–${w.todayMaxC?.toInt() ?: "?"}° · tomorrow rain ${w.rainTomorrow ?: "?"}%"))
            }
            val body =
                listOfNotNull(
                    steps(ctx)?.let { "%,d steps".format(it) },
                    ctx.freshHeartRate?.let { "♥ $it" },
                    ctx.sleepNights.lastOrNull()?.let { "slept ${it.minutes / 60}h${"%02d".format(it.minutes % 60)}" },
                )
            // Where each number came from, as it is (2026-10-09: "from Health Connect" under a night the phone read).
            val from = listOfNotNull(ctx.bodySteps?.split?.ifBlank { null }, ctx.freshHeartRate?.let { "pulse from the watch" }).joinToString(" · ").ifBlank { null }
            if (body.isNotEmpty()) add(Reading("BODY", body.joinToString(" · "), from ?: ""))
            val phone =
                listOfNotNull(
                    ctx.battery?.let { "${it.pct}%${if (it.charging) " charging" else ""}" },
                    ctx.device.screenTodayMinutes?.let { "screen ${it / 60}h${"%02d".format(it % 60)} today" },
                )
            if (phone.isNotEmpty()) add(Reading("PHONE", phone.joinToString(" · ")))
            ctx.money?.let { m ->
                val have = m.position.effectiveKes ?: m.position.balanceKes
                add(
                    Reading(
                        "MONEY",
                        listOfNotNull(have?.let { "KSh ${it.toInt()}" }, "week ${m.week.spentKes.toInt()}/${m.week.budgetKes.toInt()}").joinToString(" · "),
                        m.runway?.let { "lasts ~${it.days.toInt()} days at your pace" } ?: "",
                    ),
                )
            }
            ctx.situation?.let { s -> add(Reading("NOW", s.line())) }
        }

    /** PREDICTED: what the learning expects, each with how sure and on how much. */
    fun predictions(ctx: JarvisContext): List<Reading> =
        buildList {
            // A kind on probation (wrong three times running, M2) says so: shown, steering nothing.
            fun trust(kind: String) = if (kind in ctx.probation) " · on probation" else ""
            // What the number means, and on how much (2026-10-19, Brian's pack, brief 04): a guess about what he may do,
            // never a plan or a fact; under [com.jarvis.app.brain.ForecastWords.WARM] comparable times it is "warming up".
            ctx.nextPlace?.let { add(Reading("NEXT PLACE", it.place.lowercase().replace('_', ' '), com.jarvis.app.brain.ForecastWords.place(it.place, it.confidence, it.samples) + trust(com.jarvis.app.brain.PredictionKind.PLACE))) }
            // The trial's unusual-day score (2026-10-20): only on a day that stands out.
            ctx.unusualDay?.let { add(Reading("TODAY", "unusual so far", it.removePrefix("Unusual day so far: "))) }
            ctx.nextActivity?.let { a ->
                add(Reading("NEXT", a.token.lowercase().replace('_', ' ') + (a.startsAfterMinutes?.let { " in ~${it / 60}h${"%02d".format(it % 60)}" } ?: ""), com.jarvis.app.brain.ForecastWords.activity(a.token, a.confidence, a.samples) + trust(com.jarvis.app.brain.PredictionKind.ACTIVITY)))
            }
            ctx.nextClass?.habit?.let { h -> add(Reading("LEAVING", "you set off ~${h.leadMinutes} min before class", "±${h.spreadMinutes} · ${h.samples} classes")) }
            ctx.revisionHabit?.let { r -> add(Reading("REVISION", r.bestHour?.let { "usually around $it:00" } ?: "seen ${r.started} of ${r.started + r.missed} planned", r.durationMinutes?.let { "~$it min a sitting" } ?: "")) }
            ctx.gymHabit?.let { g -> add(Reading("GYM", g.bestHour?.let { "usually around $it:00" } ?: "started ${g.started} of ${g.started + g.missed}", "")) }
            if (ctx.predictionAccuracy.isNotEmpty()) {
                add(Reading("ACCURACY", ctx.predictionAccuracy.joinToString(" · ") { "${it.kind} ${it.right}/${it.total}" + if (it.kind in ctx.probation) " (probation)" else "" }, "how Skye's guesses have fared"))
            }
            ctx.calibration.forEach { c -> add(Reading("CALIBRATION", c.kind.lowercase(), com.jarvis.app.brain.ForecastWords.calibration(c))) }
        }

    /**
     * The week's classes as Jarvis expects them (2026-10-08: "based on how classes are placed every
     * week, she should try to predict what classes I would have in a week"): the timetable, with the
     * changes he accepted and the ones still only rumoured, and how often he has made each unit.
     */
    fun week(ctx: JarvisContext, proposed: List<ScheduleChangeRow> = emptyList()): List<WeekDay> {
        val today = ctx.now.toLocalDate()
        val monday = today.with(DayOfWeek.MONDAY)
        return (0L..6L).map { monday.plusDays(it) }.filter { !it.isBefore(today) }.map { day ->
            val noon = day.atTime(12, 0).atZone(ctx.now.zone)
            val planned = runCatching { ScheduleEngine.today(com.jarvis.app.brain.ClassChanges.apply(ctx.slots, day, ctx.changes), noon) }.getOrDefault(emptyList())
            val lines =
                planned.map { s ->
                    val rumour = proposed.firstOrNull { it.date == day.toString() && it.unit.equals(s.code, true) }
                    val made = ctx.attendanceByUnit[s.code]?.takeIf { it.second > 0 }?.let { (a, d) -> " · you made $a/$d" } ?: ""
                    "%02d:%02d ${s.code}${s.venue?.let { " · $it" } ?: ""}".format(s.start.hour, s.start.minute) +
                        (rumour?.let { " · maybe ${it.kind.lowercase()} (unconfirmed)" } ?: made)
                } + proposed.filter { it.date == day.toString() && it.kind == "CANCELLED" && planned.none { p -> p.code.equals(it.unit, true) } }.map { "${it.unit} · cancelled" }
            WeekDay(label(day, today), day == today, lines)
        }
    }

    private fun label(day: LocalDate, today: LocalDate): String =
        when (day) {
            today -> "TODAY"
            today.plusDays(1) -> "TOMORROW"
            else -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " " + day.dayOfMonth
        }
}
