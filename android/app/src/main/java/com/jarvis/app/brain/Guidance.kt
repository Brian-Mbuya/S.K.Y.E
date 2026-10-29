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
     * The morning brief: the day laid out around the classes — leave times
     * from his own trips, the routine he stated (gym, revision for the
     * nearest CAT, a chore), the reminders, the budget. Null on a day with
     * nothing in it.
     */
    fun brief(ctx: JarvisContext): String? {
        val now = ctx.now
        val parts = mutableListOf<String>()
        val classes = ScheduleEngine.today(ClassChanges.apply(ctx.slots, now.toLocalDate(), ctx.changes), now).filter { it.end.isAfter(now) }
        for (c in classes) {
            val leave = ScheduleEngine.leaveAt(c.start, ctx.place, ctx.travelHistory, ctx.travelPriors)
            parts += "${c.code} at ${c.start.format(CLOCK)}${c.venue?.let { " in $it" } ?: ""} — leave by ${leave.format(CLOCK)}"
        }
        for (item in ctx.routineToday.filter { it.end?.isAfter(now) ?: it.start.isAfter(now) }) {
            when {
                item.key == "gym" || item.key == "revision" -> parts += "${item.title} ${item.start.format(CLOCK)}${item.end?.let { "–${it.format(CLOCK)}" } ?: ""}"
                item.key.startsWith("chore:") -> parts += "${item.title} ${item.start.format(CLOCK)}"
            }
        }
        val dayEnd = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        for (r in ctx.reminders.filter { it.kind == "reminder" && it.fireAt >= now.toInstant().toEpochMilli() && it.fireAt < dayEnd }.take(3)) {
            parts += "\u201c${r.title}\u201d at ${Instant.ofEpochMilli(r.fireAt).atZone(now.zone).format(CLOCK)}"
        }
        ctx.money?.let { parts += "KSh ${it.today.budgetKes.toInt()} for the day" }
        // The coursework he is carrying, every morning until it is ticked (2026-09-29: "no reminder or anywhere").
        CourseworkBook.briefLine(ctx.coursework, now.toLocalDateTime())?.let { parts += it }
        // His exam season (CATs in November, finals in December): every morning of the run-up says how near.
        ExamSeason.line(now.toLocalDate())?.let { parts += it }
        // A public holiday today (2026-10-19).
        Holidays.on(now.toLocalDate(), ctx.calendar)?.let { parts += "Today is $it, a public holiday" }
        // Today's forecast, every morning (2026-10-19, Brian: "the brief should have today's weather forecast"), from a
        // forecast of the last six hours: a forecast from last night says nothing about today's rain.
        ctx.weather?.takeIf { now.toInstant().toEpochMilli() - it.at in 0..6 * 60 * 60_000L }?.todayLine()?.let { parts += it }
        // His news (2026-10-15, Brian: "the morning briefs for goodness sake, all based on my messages … my news and
        // stuff for the day"): what his chats talk about first, then Kenya's top story; the headlines are the news
        // service's own words, each said with why it is there.
        ctx.news.take(3).takeIf { it.isNotEmpty() }?.let { lines ->
            parts += "In the news for you: " + lines.joinToString("; ") { l -> l.title.trimEnd('.') + (l.topic?.let { " (your chats talk about $it)" } ?: "") }
        }
        if (parts.isEmpty()) return null
        // Sentences, not a ticker: one fact each, the way it would be said.
        return parts.joinToString(". ") { it.replaceFirstChar { c -> c.uppercase() } } + "."
    }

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