package com.jarvis.app.brain

import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.Money
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Deterministic wording over concrete context.
 *
 * Personal lifestyle guidance is opt-in. With no routine configured, Jarvis
 * talks about actual commitments, observed events, money state and other facts.
 */
object Guidance {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** No lifestyle guidance is generated unless the owner explicitly configures a routine. */
    fun forRoutine(ctx: JarvisContext, key: String?, workouts: List<WorkoutRow> = emptyList()): String? = null

    /**
     * Summarise what actually happened today. Future lifestyle activities are
     * not invented here; only explicit commitments and observed events count.
     */
    fun dayLine(ctx: JarvisContext, events: List<EventRow>, decisions: List<DecisionRow>): String {
        val now = ctx.now
        val dayStart = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
        val today = events.filter { it.at >= dayStart }

        val classes = today
            .filter { it.type == EventType.CLASS_STATE && it.outcome != null }
            .groupBy { it.refId }
            .mapValues { (_, rows) -> rows.last().outcome }
        val made = classes.values.count { it == "completed" || it == "in_class" }
        val missed = classes.values.count { it == "missed" }
        val skipped = classes.values.count { it == "skipped" }
        val gym = today.firstOrNull { it.type == EventType.GYM_COMPLETED }
        val spoken = decisions.filter { it.spoke && it.at >= dayStart }.sortedByDescending { it.at }
        val parts = mutableListOf<String>()

        if (made + missed + skipped > 0) {
            parts += buildString {
                append(made)
                append(" of ")
                append(made + missed + skipped)
                append(" classes made")
                if (missed > 0) { append(", "); append(missed); append(" missed") }
                if (skipped > 0) { append(", "); append(skipped); append(" skipped") }
            }
        }

        if (gym != null) {
            val minutes = gym.context?.let {
                runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject["minutes"]?.jsonPrimitive?.content
                }.getOrNull()
            }
            parts += "gym done" + (minutes?.let { " (" + it + " min)" } ?: "")
        }

        ctx.money?.let { money ->
            if (money.today.spentKes > 0) {
                parts += Money.format(money.today.spentKes) + " of " + Money.format(money.today.budgetKes) + " spent"
            }
        }

        if (spoken.isNotEmpty()) {
            val lastAt = Instant.ofEpochMilli(spoken.first().at).atZone(now.zone).format(CLOCK)
            parts += spoken.size.toString() + " thing" + if (spoken.size == 1) " said, last at " else "s said, last at " + lastAt
            if (spoken.size == 1) parts[parts.lastIndex] += lastAt
        }

        if (parts.isNotEmpty()) return "Today: " + parts.joinToString(" · ") + "."

        val plan = mutableListOf<String>()
        ScheduleEngine.today(ctx.slots, now)
            .filter { it.end.isAfter(now) }
            .forEach { plan += it.code + " at " + it.start.format(CLOCK) }
        ctx.money?.let { plan += "budget " + Money.format(it.today.budgetKes) }

        return if (plan.isEmpty()) "Nothing on record yet today." else "Today: " + plan.joinToString(" · ") + "."
    }

    private val kotlinx.serialization.json.JsonElement.jsonObject:
        kotlinx.serialization.json.JsonObject
        get() = this as kotlinx.serialization.json.JsonObject

    private val kotlinx.serialization.json.JsonElement.jsonPrimitive:
        kotlinx.serialization.json.JsonPrimitive
        get() = this as kotlinx.serialization.json.JsonPrimitive
}