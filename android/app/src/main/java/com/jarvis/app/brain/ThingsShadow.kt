package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.ErrandRow
import com.jarvis.app.di.AppContainer
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.OneDay
import com.jarvis.app.ui.Resolve
import com.jarvis.app.ui.ResolvedCommitment
import com.jarvis.app.ui.TaskTimes
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The one ledger, in the shadow (2026-11-17, step 1 of 5). On the worker's tick the six old places are read into
 * [Thing] rows and [Things.ledger] says where they disagree. Nothing reads the result yet: no screen, no alarm, no
 * message. It is written to the event log when it changes and printed by [Dump], so the duplicates on his phone can
 * be counted before anything is switched over. No Room table yet: in the shadow the rows are derived, so there is
 * nothing to keep; the table arrives with step 4, when things are first written to the ledger.
 */
object ThingsShadow {
    private const val PREFS = "skye_things_shadow"

    /** The check is a read of the whole day: once an hour is plenty. */
    private const val EVERY_MS = 60 * 60_000L

    /** How far back a chat's meeting is still looked at, so one that never closed is seen. */
    private const val PAST_DAYS = 3L

    /** The day the old places last started agreeing, "2026-11-17"; null while they disagree. Step 5 needs a week. */
    fun cleanSince(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("cleanSince", null)

    /** The rows of the six old places, unmerged. Pure, so a day can be replayed in a test. */
    fun rows(
        ctx: JarvisContext,
        resolved: List<ResolvedCommitment>,
        oneDay: OneDay,
        /** A timed task's time, by "task:<id>". */
        taskTimes: Map<String, ZonedDateTime>,
        /** Reminder rows Skye armed for a planned slot. */
        armed: Set<String>,
        errands: List<ErrandRow>,
    ): List<Thing> {
        val zone = ctx.now.zone
        val slots = oneDay.plan.entries.filter { it.placed }
        val out = mutableListOf<Thing>()
        out += resolved.map { thing(it, armed) }
        for (t in ctx.tasks) {
            if (CourseworkBook.isCoursework(t.title)) continue
            out +=
                Thing(
                    id = "task:${t.id}", type = Thing.Type.TASK, title = t.title, unit = Things.unitOf(t.title),
                    start = taskTimes["task:${t.id}"],
                    slot = slots.firstOrNull { it.taskId == t.id || it.id == t.id || it.id == "task:${t.id}" }?.start,
                    // The task table does not say who made it; step 4 writes that down.
                    source = Thing.Source.YOU, from = setOf("tasks"),
                )
        }
        for (c in ctx.coursework) {
            out +=
                Thing(
                    id = "coursework:${c.unit}:${c.label}", type = if (c.isCat) Thing.Type.CAT else Thing.Type.DEADLINE, title = c.title, unit = c.unit,
                    due = c.due?.atZone(zone),
                    slot = c.taskId?.let { id -> slots.firstOrNull { it.taskId == id }?.start },
                    source = Thing.Source.MESSAGE, from = setOf("coursework"), noDone = c.taskId == null,
                )
        }
        for (e in errands) {
            out +=
                Thing(
                    id = "errand:${e.id}", type = Thing.Type.ERRAND, title = e.title, place = e.place,
                    due = e.windowEnd?.let { Instant.ofEpochMilli(it).atZone(zone) },
                    source = Thing.Source.YOU, from = setOf("errands"),
                )
        }
        return out
    }

    private fun thing(r: ResolvedCommitment, armed: Set<String>): Thing {
        val calendar = r.id.startsWith("calendar:")
        val type =
            when (r.kind) {
                Commitment.Kind.CLASS -> Thing.Type.CLASS
                Commitment.Kind.EVENT -> Thing.Type.MEETING
                Commitment.Kind.ROUTINE -> if (r.id.contains("film")) Thing.Type.FILM else Thing.Type.ROUTINE
                Commitment.Kind.REMINDER -> Thing.Type.REMINDER
                Commitment.Kind.DEADLINE -> Thing.Type.DEADLINE
            }
        val source =
            when {
                calendar -> Thing.Source.CALENDAR
                r.kind == Commitment.Kind.REMINDER -> if (r.id.removePrefix("reminder:") in armed) Thing.Source.SKYE else Thing.Source.YOU
                r.kind == Commitment.Kind.ROUTINE -> Thing.Source.SKYE
                r.why.startsWith("you") -> Thing.Source.YOU
                // His classes and events are announced in chats; there is no fixed timetable (2026-11-03).
                else -> Thing.Source.MESSAGE
            }
        val from =
            when {
                calendar -> "calendar"
                r.kind == Commitment.Kind.REMINDER -> "reminders"
                r.kind == Commitment.Kind.ROUTINE -> "routine"
                else -> "classes"
            }
        return Thing(
            id = r.id, type = type, title = r.title, unit = Things.unitOf(r.title), start = r.start, end = r.end,
            place = if (Links.online(r.place)) Thing.ONLINE else r.place,
            status = r.status.name, source = source, evidence = r.why,
            replaces = r.changeId?.let { "change:$it" }, from = setOf(from), private = calendar,
        )
    }

    /** The ledger as it would stand now, read fresh. */
    suspend fun build(container: AppContainer, context: Context, ctx: JarvisContext): Things.Ledger {
        val today = ctx.now.toLocalDate()
        val from = today.minusDays(PAST_DAYS)
        val log = runCatching { container.database.eventDao().ofType(EventType.CLASS_STATE, from.atStartOfDay(ctx.now.zone).toInstant().toEpochMilli()) }.getOrDefault(emptyList())
        val outcomes: Map<String?, Set<String>> = log.groupBy { it.refId }.mapValues { (_, v) -> v.mapNotNull { it.outcome }.toSet() }
        val resolved = mutableListOf<ResolvedCommitment>()
        var d = from
        while (!d.isAfter(today.plusDays(1))) {
            resolved += Resolve.classes(ctx, d, outcomes)
            d = d.plusDays(1)
        }
        resolved += Resolve.routine(ctx, today)
        resolved += Resolve.reminders(ctx, today.minusDays(1), today.plusDays(1))
        resolved += Resolve.calendar(ctx, today, today.plusDays(1))
        val oneDay = runCatching { DayTick.build(context, ctx) }.getOrDefault(OneDay.EMPTY)
        val times =
            TaskTimes.commitments(ctx.tasks, CheckIns.dueTasks(context), ctx.now) { CourseworkBook.isCoursework(it) }
                .mapNotNull { c -> c.key?.let { k -> k to c.start } }.toMap()
        val errands = runCatching { container.database.errandDao().open() }.getOrDefault(emptyList())
        return Things.ledger(rows(ctx, resolved, oneDay, times, DayPins.reminderIds(context, today), errands), ctx.now)
    }

    /** The hourly self-check: written down only when what it found has changed. */
    suspend fun tick(container: AppContainer, context: Context, ctx: JarvisContext) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nowMs = ctx.now.toInstant().toEpochMilli()
        if (nowMs - prefs.getLong("at", 0L) < EVERY_MS) return
        val ledger = build(container, context, ctx)
        val edit = prefs.edit().putLong("at", nowMs)
        if (ledger.findings.isNotEmpty()) edit.remove("cleanSince") else if (prefs.getString("cleanSince", null) == null) edit.putString("cleanSince", ctx.now.toLocalDate().toString())
        if (ledger.signature != prefs.getString("signature", "-")) {
            edit.putString("signature", ledger.signature)
            EventLog.record(
                container.database, EventType.LEDGER_CHECK, null,
                mapOf("things" to ledger.things.size, "findings" to ledger.findings.size, "lines" to ledger.findings.take(8).joinToString(" | ") { it.line }),
                outcome = if (ledger.findings.isEmpty()) "clean" else "disagree",
            )
        }
        edit.apply()
    }
}
