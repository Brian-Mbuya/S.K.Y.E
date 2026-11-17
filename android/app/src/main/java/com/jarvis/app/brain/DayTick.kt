package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.InterventionNotifier
import com.jarvis.app.notifications.LocalReminders
import com.jarvis.app.ui.OneDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * The times Skye gave his tasks today, kept (2026-11-16). Without them the plan slides every tick: a task placed at 14:00
 * at 13:00 drifts as the clock moves, and the alarm armed for it rings at a time the screen no longer shows. A pin is
 * the slot and the reminder row armed for it; pins are per day and the old days are dropped.
 */
object DayPins {
    private const val PREFS = "skye_day_pins"

    data class Pin(val start: Long, val end: Long, val reminderId: String?)

    fun all(context: Context, day: LocalDate): Map<String, Pin> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapNotNull { (k, v) ->
            if (!k.startsWith("$day|")) return@mapNotNull null
            val parts = (v as? String)?.split('|') ?: return@mapNotNull null
            val s = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val e = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            k.removePrefix("$day|") to Pin(s, e, parts.getOrNull(2)?.ifBlank { null })
        }.toMap()

    fun slots(context: Context, now: ZonedDateTime): Map<String, Pair<ZonedDateTime, ZonedDateTime>> =
        all(context, now.toLocalDate()).mapValues { (_, p) -> Instant.ofEpochMilli(p.start).atZone(now.zone) to Instant.ofEpochMilli(p.end).atZone(now.zone) }

    fun put(context: Context, day: LocalDate, id: String, pin: Pin) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        p.all.keys.filter { k -> runCatching { LocalDate.parse(k.substringBefore('|')) }.getOrNull()?.isBefore(day.minusDays(1)) == true }.forEach { e.remove(it) }
        e.putString("$day|$id", "${pin.start}|${pin.end}|${pin.reminderId.orEmpty()}").apply()
    }

    fun drop(context: Context, day: LocalDate, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("$day|$id").apply()
    }

    /** The reminder rows armed for pins: the day must not show them twice (once as the task, once as its ring). */
    fun reminderIds(context: Context, day: LocalDate): Set<String> = all(context, day).values.mapNotNull { it.reminderId }.toSet()
}

/**
 * The day, kept true in the background (2026-11-16): each worker tick builds [OneDay] from the same commitments HOME
 * reads, pins every newly placed task, arms its alarm (an exact local reminder, no model, works with the Dell off), moves
 * the alarm when the slot moves, and asks once — with its cost — about a slot he let pass ([FollowThrough]).
 */
object DayTick {
    private const val ASKED = "skye_followthrough"

    fun asked(context: Context): Set<String> = context.getSharedPreferences(ASKED, Context.MODE_PRIVATE).all.keys

    private fun markAsked(context: Context, id: String) =
        context.getSharedPreferences(ASKED, Context.MODE_PRIVATE).edit().putLong(id, System.currentTimeMillis()).apply()

    private const val NOT_TODAY = "skye_not_today"

    /** Tasks whose slot he took back today ([unplan]): not placed again until tomorrow. */
    fun notToday(context: Context, day: LocalDate): Set<String> =
        context.getSharedPreferences(NOT_TODAY, Context.MODE_PRIVATE).all.keys.filter { it.startsWith("$day|") }.map { it.substringAfter('|') }.toSet()

    /**
     * Undo on "I planned X for 14:15": the slot and its ring go, and X is left alone for today. The task itself stays
     * open — he said "not then", not "never".
     */
    suspend fun unplan(container: AppContainer, context: Context, entryId: String, day: LocalDate = LocalDate.now()) {
        DayPins.all(context, day)[entryId]?.reminderId?.let { rid ->
            runCatching { container.database.reminderDao().byId(rid)?.let { LocalReminders.remove(container, context, it) } }
        }
        DayPins.drop(context, day, entryId)
        val prefs = context.getSharedPreferences(NOT_TODAY, Context.MODE_PRIVATE)
        prefs.edit().apply {
            prefs.all.keys.filterNot { it.startsWith("$day|") }.forEach { remove(it) }
            putBoolean("$day|$entryId", true)
        }.apply()
        EventLog.record(container.database, EventType.SKYE_UNDONE, "plan:$entryId", mapOf("what" to "plan"), outcome = "undone")
    }

    /** How many slots he has been asked about today (an ask's id ends with its day). */
    fun askedToday(context: Context, day: LocalDate): Int = asked(context).count { it.endsWith(":$day") }

    private const val LESSONS = "skye_followthrough_lessons"

    /** What he answered about each task: "why|hour|day" under the task's id, read back by [build]. */
    fun lessons(context: Context, today: LocalDate): Map<String, FollowThrough.Learned> =
        context.getSharedPreferences(LESSONS, Context.MODE_PRIVATE).all.mapNotNull { (id, v) ->
            val bits = (v as? String)?.split('|') ?: return@mapNotNull null
            val why = FollowThrough.Why.entries.firstOrNull { it.response == bits.getOrNull(0) } ?: return@mapNotNull null
            val hour = bits.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            val day = runCatching { LocalDate.parse(bits.getOrNull(2)) }.getOrNull() ?: return@mapNotNull null
            if (java.time.temporal.ChronoUnit.DAYS.between(day, today) > FollowThrough.LESSON_DAYS) null else id to FollowThrough.Learned(why, hour, day)
        }.toMap()

    /** The day as HOME and the worker both see it. */
    fun build(context: Context, ctx: JarvisContext): OneDay {
        val now = ctx.now
        val armed = DayPins.reminderIds(context, now.toLocalDate())
        val timed = com.jarvis.app.ui.TaskTimes.commitments(ctx.tasks, CheckIns.dueTasks(context), now) { CourseworkBook.isCoursework(it) }
        val commitments = (com.jarvis.app.ui.Headlines.upcoming(ctx) + timed).filterNot { it.kind == com.jarvis.app.ui.Commitment.Kind.REMINDER && it.key in armed }
        return OneDay.of(
            commitments, ctx.tasks, ctx.coursework, now,
            DayPlan.dayEnd(now, null, ctx.bedtime),
            settled = notToday(context, now.toLocalDate()),
            asked = asked(context),
            pins = DayPins.slots(context, now),
            lessons = lessons(context, now.toLocalDate()),
        )
    }

    suspend fun tick(
        container: AppContainer,
        context: Context,
        ctx: JarvisContext,
        inClass: Boolean,
        /** The one decision about interrupting ([Policy]); the worker passes its own, with density and what he lets pass. */
        weigh: (Proposal) -> PolicyVerdict = { Policy.decide(it, ctx.attention) },
    ) {
        val now = ctx.now
        val day = now.toLocalDate()
        val oneDay = build(context, ctx)
        val pins = DayPins.all(context, day)
        val nowMs = now.toInstant().toEpochMilli()
        // 1. Pin and ring every placed task; a slot that moved takes its ring with it.
        for (e in oneDay.plan.entries.filter { it.placed }) {
            val startMs = e.start.toInstant().toEpochMilli()
            val old = pins[e.id]
            if (old != null && old.start == startMs) continue
            old?.reminderId?.let { rid -> container.database.reminderDao().byId(rid)?.let { LocalReminders.remove(container, context, it) } }
            val rid =
                if (e.alarm && startMs > nowMs + 5 * 60_000L) runCatching { LocalReminders.add(container, context, e.title, e.start).id }.getOrNull() else null
            DayPins.put(context, day, e.id, DayPins.Pin(startMs, e.end.toInstant().toEpochMilli(), rid))
            EventLog.record(container.database, EventType.RHYTHM_ADJUST, e.id, mapOf("placed" to e.start.toString(), "why" to e.why), outcome = "placed")
            // Said once, in her words, where he can take it back ([SkyeLog]). Only a slot still ahead is news.
            if (startMs > nowMs) {
                EventLog.record(
                    container.database, EventType.SKYE_ACTED, "plan:${e.id}",
                    mapOf("line" to SkyeLog.planned(e.title, e.start, e.why, moved = old != null), "from" to SkyeLog.FROM_PLAN, "undo" to "plan:${e.id}"),
                    outcome = "acted",
                )
            }
        }
        // 2. A slot he let pass: asked once, with what it costs. Never in class (FollowThrough already keeps nights quiet).
        // One voice (ADR 0013): an ask is an interruption like any other, so it waits for a good moment, is said one
        // at a time and at most FollowThrough.MAX_ASKS_PER_DAY a day. Held, it is still owed while its slot is fresh.
        if (inClass) return
        val a = FollowThrough.gate(oneDay.asks, askedToday(context, day)) ?: return
        val verdict = weigh(Proposal(Intervention.TYPE_TASK, Urgency.NORMAL))
        if (!verdict.acts) return
        markAsked(context, a.id)
        InterventionNotifier.show(context, intervention(a, now))
        EventLog.record(container.database, EventType.INTERVENTION_STATE, a.id, mapOf("entry" to a.entryId, "cost" to a.repercussion, "policy" to verdict.reason), outcome = "asked")
    }

    /** The ask as a notification: the cost is the body, his three likeliest answers are the buttons. */
    fun intervention(a: FollowThrough.Ask, now: ZonedDateTime): Intervention =
        Intervention(
            id = a.id,
            type = Intervention.TYPE_TASK,
            eventId = a.entryId,
            status = "ASK",
            level = 2,
            urgency = Urgency.NORMAL,
            title = a.title,
            body = "${a.question} ${a.repercussion}",
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = listOf(InterventionAction.DOING_NOW, InterventionAction.TIRED, InterventionAction.NO_TIME),
            outcome = null,
            why = listOf("a planned slot passed with no sign of it"),
        )

    /**
     * His answer. "Doing it now" keeps the slot; "too tired", "no time" and "forgot" free the task to be placed again
     * (later today, or tomorrow's first free slot); "not needed" takes it off. Every answer is logged as the planner's
     * lesson ([FollowThrough.lesson]).
     */
    suspend fun answer(container: AppContainer, context: Context, id: String, response: String) {
        val why = FollowThrough.Why.entries.firstOrNull { it.response == response } ?: return
        val entryId = id.removePrefix(FollowThrough.PREFIX).substringBeforeLast(':')
        val day = LocalDate.now()
        val db = container.database
        // The lesson is kept under the task, with the hour its slot started, so the next placing can use it.
        if (!entryId.startsWith("routine:")) {
            val hour = DayPins.all(context, day)[entryId]?.start?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).hour }
            if (hour != null) context.getSharedPreferences(LESSONS, Context.MODE_PRIVATE).edit().putString(entryId, "${why.response}|$hour|$day").apply()
        }
        when (why) {
            FollowThrough.Why.NOW -> Unit
            FollowThrough.Why.NOT_NEEDED -> {
                runCatching { db.taskDao().setStatus(entryId, "skipped") }
                runCatching { container.outbox.queueTaskSkip(entryId) }
                DayPins.drop(context, day, entryId)
            }
            else -> DayPins.drop(context, day, entryId)
        }
        val lesson = FollowThrough.lesson(why)
        EventLog.record(
            db, EventType.INTERVENTION_RESPONSE, id,
            mapOf("why" to why.response, "minutesDelta" to lesson.minutesDelta, "hourDelta" to lesson.hourDelta, "slack" to lesson.slackMin, "drop" to lesson.drop),
            outcome = why.response,
        )
    }
}
