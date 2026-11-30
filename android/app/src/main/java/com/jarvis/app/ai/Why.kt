package com.jarvis.app.ai

import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalTime

/**
 * "Why is revision at 6?", "why wake me at 5:45?", "why did you nag me?" (repair notes M2, decision
 * provenance, 2026-10-08). Answered from the reason each block was given when it was placed or
 * moved — the planner's own note, never an explanation made up afterwards — and from what Jarvis
 * read the moment was. Deterministic; no model.
 */
object Why {
    private val WHY = Regex("""\bwhy\b|\bhow come\b|\bwhat made you\b""")
    private val WAKE = Regex("""\b(wake|waking|get up|getting up|up at|alarm|so early)\b""")
    private val NAG = Regex("""\b(nag|nagging|told|tell|telling|ask|asked|asking|remind|reminded|notif\w*|buzz\w*|ping\w*)\b""")
    private val KEYS =
        listOf(
            Regex("""\b(revis\w*|study\w*|read(ing)?)\b""") to "revision",
            Regex("""\b(gym|workout|train\w*|exercise)\b""") to "gym",
            Regex("""\b(sleep|bed|bedtime)\b""") to "sleep",
            Regex("""\b(wind ?down)\b""") to "wind_down",
            Regex("""\b(breakfast)\b""") to "breakfast",
            Regex("""\b(supper|dinner)\b""") to "supper",
        )

    fun answer(ctx: JarvisContext, question: String): String? {
        val q = question.lowercase()
        if (!WHY.containsMatchIn(q)) return null
        block(ctx, q)?.let { return it }
        if (WAKE.containsMatchIn(q)) return wake(ctx)
        if (NAG.containsMatchIn(q)) return lastSaid(ctx)
        return null
    }

    private fun clock(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)

    private fun block(ctx: JarvisContext, q: String): String? {
        val key = KEYS.firstOrNull { it.first.containsMatchIn(q) }?.second
        val item: RoutineItem? =
            if (key != null) ctx.routineToday.firstOrNull { it.key == key }
            // A habit, chore or weekly block named by one of its words ("why is the movie at 10?").
            else ctx.routineToday.firstOrNull { i -> i.title.lowercase().split(' ').any { w -> w.length > 3 && w in q } }
        if (item == null) return key?.let { missing(ctx, it) }
        val now = ctx.situation?.occupiedBy?.let { " Right now: $it." }.orEmpty()
        val reason = item.note?.takeIf { it.isNotBlank() } ?: "its usual place in your day"
        return "${item.title} is at ${clock(item.start.toLocalTime())} — $reason.$now"
    }

    /** Why a block is not in today's plan at all. */
    private fun missing(ctx: JarvisContext, key: String): String? {
        val day = ctx.now.dayOfWeek
        val name = day.name.lowercase().replaceFirstChar { it.uppercase() }
        return when (key) {
            "revision" ->
                if (ctx.revision?.seen != null) "Revision is done for today — you studied already."
                else "No revision today — nothing to revise for in the next three weeks and no habit of it, so the time is yours."
            "gym" ->
                when {
                    ctx.routine.dayRules[day]?.noGym == true -> "${name}s have no gym — your rule."
                    day !in ctx.routine.gymDays -> "$name isn't a gym day."
                    else -> "No gym slot fits today around your classes."
                }
            else -> null
        }
    }

    private fun wake(ctx: JarvisContext): String {
        val w = ctx.wake ?: return "No wake time is set — nothing early needs you."
        // Before noon and the wake still ahead, it is this morning's; otherwise tomorrow's.
        val day = if (ctx.now.toLocalTime() < w && ctx.now.hour < 12) ctx.now.toLocalDate() else ctx.now.toLocalDate().plusDays(1)
        val at = if (day == ctx.now.toLocalDate()) w else RoutinePlanner.wakeTime(ctx.routine, com.jarvis.app.brain.ClassChanges.apply(ctx.slots, day, ctx.changes), day, ctx.now.zone, ctx.plan.alarms[day], ctx.plan.usualWake) ?: w
        val why = RoutinePlanner.wakeReason(ctx.routine, ctx.slots, day, ctx.now.zone, ctx.plan.alarms[day], ctx.plan.usualWake) ?: "nothing early"
        val sleep = ctx.routineToday.firstOrNull { it.key == "sleep" }?.note?.substringBefore(" · ")?.takeIf { "sleep" in it }?.let { " That gives you $it." }.orEmpty()
        return "Up at ${clock(at)} — $why.$sleep"
    }

    /** The last thing Jarvis said out loud, and the reasons it was as loud as it was. */
    private fun lastSaid(ctx: JarvisContext): String? {
        val said = ctx.interventions.filter { it.speaks }.maxByOrNull { it.level } ?: return "I haven't pushed anything right now."
        val why = said.why.takeIf { it.isNotEmpty() }?.joinToString("; ") ?: said.body
        return "${said.title}: $why."
    }
}
