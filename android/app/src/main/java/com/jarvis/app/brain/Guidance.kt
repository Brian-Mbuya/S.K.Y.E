package com.jarvis.app.brain

import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.RoutinePlanner
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the collected data says he should know right now (2026-09-21: "use
 * the data collected to guide me"). Sentences, by rule, from the context —
 * why the wake time is what it is, how much sleep that leaves, whether the
 * phone will last the night, what tomorrow's first trip needs. Nothing here
 * is a suggestion a model wrote; every clause names the fact behind it.
 *
 * Pure Kotlin so the wording is pinned on the JVM.
 */
object Guidance {
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** The line under the card for the next routine item, or null when the item's own note will do. */
    fun forRoutine(ctx: JarvisContext, key: String?, workouts: List<WorkoutRow> = emptyList()): String? {
        val now = ctx.now
        val tomorrow = now.toLocalDate().plusDays(1)
        val wake = RoutinePlanner.wakeTime(ctx.routine, ctx.slots, tomorrow, now.zone)
        val first = firstThing(ctx, tomorrow)
        return when (key) {
            "sleep", "wind_down" -> {
                val bed = ctx.bedtime ?: ctx.routine.bedtimeLatest
                val hours = java.time.Duration.between(bed, wake).let { if (it.isNegative) it.plusDays(1) else it }
                val sleep = "%.1f".format(hours.toMinutes() / 60.0).removeSuffix(".0") + " h"
                val why = first?.let { " for $it" } ?: ""
                val head =
                    if (key == "sleep") "Up at ${wake.format(CLOCK)}$why — $sleep if you're asleep by ${bed.format(CLOCK)}."
                    else "Phone down. Sleep by ${bed.format(CLOCK)} — up at ${wake.format(CLOCK)}$why."
                listOfNotNull(head, batteryTonight(ctx)).joinToString(" ")
            }
            "gym" -> {
                val w = ctx.workout ?: return null
                val usual = BehaviorAnalytics.gymMinutes(workouts)?.let { ", about ${it.value} min last time" } ?: ""
                "${w.name} day — ${w.exercises.size} exercises$usual."
            }
            "breakfast" -> {
                val cls = ctx.nextClass ?: return null
                if (cls.state != ClassState.UPCOMING) return null
                "Then ${cls.code} at ${cls.start.format(CLOCK)} — leave by ${cls.leaveAt.format(CLOCK)} (${cls.travel.minutes} min ${if (cls.travel.learned) "on your trips" else "assumed"})."
            }
            else -> null
        }
    }

    /** "COSC 472 at 07:00", "the gym at 06:00", or null on a free morning. */
    private fun firstThing(ctx: JarvisContext, date: java.time.LocalDate): String? {
        val cls = ScheduleEngine.today(ctx.slots, date.atStartOfDay(ctx.now.zone).plusHours(12)).firstOrNull()
        val gym = RoutinePlanner.gymWindow(ctx.routine, ctx.slots, date, ctx.now.zone)
        return when {
            cls != null && (gym == null || cls.start.toLocalTime() <= gym.first) -> "${cls.code} at ${cls.start.format(CLOCK)}"
            gym != null -> "the gym at ${gym.first.format(CLOCK)}"
            else -> null
        }
    }

    /** "Phone at 19% — charge it tonight." when it will not see the morning. */
    private fun batteryTonight(ctx: JarvisContext): String? {
        val b = ctx.battery ?: return null
        if (b.charging) return null
        return if (b.pct < 50) "Phone at ${b.pct}% — charge it tonight." else null
    }

    /**
     * The one line under JARVIS: the day's tally once there is one — classes
     * made or missed, the workout, the spend against the budget — and the
     * plan until then. Counts what happened, never what was checked.
     */
    fun dayLine(ctx: JarvisContext, events: List<EventRow>, decisions: List<DecisionRow>): String {
        val now = ctx.now
        val dayStart = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
        val today = events.filter { it.at >= dayStart }
        val classes = today.filter { it.type == EventType.CLASS_STATE && it.outcome != null }.groupBy { it.refId }.mapValues { (_, rows) -> rows.last().outcome }
        val made = classes.values.count { it == "completed" || it == "in_class" }
        val missed = classes.values.count { it == "missed" }
        val skipped = classes.values.count { it == "skipped" }
        val gym = today.firstOrNull { it.type == EventType.GYM_COMPLETED }
        val spoke = decisions.filter { it.spoke && it.at >= dayStart }.sortedByDescending { it.at }
        val parts = mutableListOf<String>()
        if (made + missed + skipped > 0) {
            parts += buildString {
                append("$made of ${made + missed + skipped} classes made")
                if (missed > 0) append(", $missed missed")
                if (skipped > 0) append(", $skipped skipped")
            }
        }
        if (gym != null) {
            val minutes = gym.context?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject["minutes"]?.jsonPrimitive?.content }.getOrNull() }
            parts += "gym done" + (minutes?.let { " ($it min)" } ?: "")
        }
        ctx.money?.let { m -> if (m.today.spentKes > 0) parts += "${Money.format(m.today.spentKes)} of ${Money.format(m.today.budgetKes)} spent" }
        if (spoke.isNotEmpty()) parts += "${spoke.size} thing${if (spoke.size == 1) "" else "s"} said, last at ${Instant.ofEpochMilli(spoke.first().at).atZone(now.zone).format(CLOCK)}"
        if (parts.isNotEmpty()) return "Today: " + parts.joinToString(" · ") + "."
        // Nothing has happened yet: the plan.
        val plan = mutableListOf<String>()
        ScheduleEngine.today(ctx.slots, now).filter { it.end.isAfter(now) }.forEach { plan += "${it.code} at ${it.start.format(CLOCK)}" }
        ctx.routineToday.firstOrNull { it.key == "gym" && it.end?.isAfter(now) == true }?.let { plan += "gym at ${it.start.format(CLOCK)}" }
        ctx.routineToday.firstOrNull { it.key == "revision" && it.end?.isAfter(now) == true }?.let { plan += "revision at ${it.start.format(CLOCK)}" }
        ctx.money?.let { plan += "budget ${Money.format(it.today.budgetKes)}" }
        return if (plan.isEmpty()) "Nothing on record yet today." else "Today: " + plan.joinToString(" · ") + "."
    }

    private val kotlinx.serialization.json.JsonElement.jsonObject: kotlinx.serialization.json.JsonObject
        get() = this as kotlinx.serialization.json.JsonObject

    private val kotlinx.serialization.json.JsonElement.jsonPrimitive: kotlinx.serialization.json.JsonPrimitive
        get() = this as kotlinx.serialization.json.JsonPrimitive
}
