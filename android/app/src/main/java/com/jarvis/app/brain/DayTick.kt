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

    /** [title] is what the slot's ring says, so the ring is found again after the Dell's copy replaces the phone's row. */
    data class Pin(val start: Long, val end: Long, val reminderId: String?, val title: String? = null)

    fun all(context: Context, day: LocalDate): Map<String, Pin> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapNotNull { (k, v) ->
            if (!k.startsWith("$day|")) return@mapNotNull null
            val parts = (v as? String)?.split('|', limit = 4) ?: return@mapNotNull null
            val s = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val e = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            k.removePrefix("$day|") to Pin(s, e, parts.getOrNull(2)?.ifBlank { null }, parts.getOrNull(3)?.ifBlank { null })
        }.toMap()

    fun slots(context: Context, now: ZonedDateTime): Map<String, Pair<ZonedDateTime, ZonedDateTime>> =
        all(context, now.toLocalDate()).mapValues { (_, p) -> Instant.ofEpochMilli(p.start).atZone(now.zone) to Instant.ofEpochMilli(p.end).atZone(now.zone) }

    fun put(context: Context, day: LocalDate, id: String, pin: Pin) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        p.all.keys.filter { k -> runCatching { LocalDate.parse(k.substringBefore('|')) }.getOrNull()?.isBefore(day.minusDays(1)) == true }.forEach { e.remove(it) }
        e.putString("$day|$id", "${pin.start}|${pin.end}|${pin.reminderId.orEmpty()}|${pin.title.orEmpty()}").apply()
    }

    fun drop(context: Context, day: LocalDate, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("$day|$id").apply()
    }

    /** The reminder rows armed for pins: the day must not show them twice (once as the task, once as its ring). */
    fun reminderIds(context: Context, day: LocalDate): Set<String> = all(context, day).values.mapNotNull { it.reminderId }.toSet()

    /** Today's slots, as [SkyeRings] matches rings to them. */
    fun ringSlots(context: Context, day: LocalDate): List<SkyeRings.Slot> = all(context, day).values.map { SkyeRings.Slot(it.start, it.title) }

    private const val MADE = "skye_day_rings"

    /** Every ring Skye armed in the last two days, by words and minute ([SkyeRings.made]). */
    fun made(context: Context): Set<String> = context.getSharedPreferences(MADE, Context.MODE_PRIVATE).all.keys

    fun noteMade(context: Context, title: String, at: Long) {
        val p = context.getSharedPreferences(MADE, Context.MODE_PRIVATE)
        val e = p.edit()
        val old = at / SkyeRings.SAME_MINUTE_MS - 2 * 24 * 60
        p.all.keys.filter { (it.substringBefore('|').toLongOrNull() ?: 0L) < old }.forEach { e.remove(it) }
        e.putBoolean(SkyeRings.made(title, at), true).apply()
    }

    /** The phone's reminders as rings: the Dell's copies too, whatever their ids. */
    fun rings(rows: List<com.jarvis.app.data.local.ReminderEventEntity>): List<SkyeRings.Ring> =
        rows.filter { it.kind == "reminder" }.map { SkyeRings.Ring(it.id, LocalReminders.displayTitle(it.title), it.fireAt) }

    /** Of [commitments], the reminders that are Skye's own rings: the plan already holds what they ring for. */
    fun isSkyeRing(c: com.jarvis.app.ui.Commitment, made: Set<String>): Boolean =
        c.kind == com.jarvis.app.ui.Commitment.Kind.REMINDER && SkyeRings.isSkyes(SkyeRings.Ring(c.key.orEmpty(), c.title, c.start.toInstant().toEpochMilli()), made)

    /** Of [commitments], Skye's rings that ring for no slot of hers today (left behind), for a screen to leave out. */
    fun strayRings(context: Context, commitments: List<com.jarvis.app.ui.Commitment>, day: LocalDate): Set<String> {
        val rings = commitments.filter { it.kind == com.jarvis.app.ui.Commitment.Kind.REMINDER }.map { SkyeRings.Ring(it.key.orEmpty(), it.title, it.start.toInstant().toEpochMilli()) }
        return SkyeRings.orphans(rings, ringSlots(context, day), made(context)).map { it.id }.toSet()
    }
}

/**
 * The day, kept true in the background (2026-11-16): each worker tick builds [OneDay] from the same commitments HOME
 * reads, pins every newly placed task, arms its alarm (an exact local reminder, no model, works with the Dell off), moves
 * the alarm when the slot moves, and asks once — with its cost — about a slot he let pass ([FollowThrough]).
 */
object DayTick {
    /** Room around a gym session for the way there and back. */
    private const val GYM_ROOM_MS = 30 * 60_000L

    /** How long a meeting or reminder is taken to hold the time, when nothing says. */
    private const val MEETING_MS = 60 * 60_000L

    /**
     * How long a gym session of his is: what his stays at the gym say, else what he said ("like an hour"), never the routine's
     * stored 75 minutes or a club's two hours (2026-12-02).
     */
    suspend fun gymMinutes(container: AppContainer, nowMs: Long, @Suppress("UNUSED_PARAMETER") stored: Int?): Long =
        (runCatching { GymConfirm.usualStayMinutes(container.database.eventDao().ofType(EventType.PLACE_CHANGED, nowMs - 56L * 86_400_000L), nowMs) }.getOrNull() ?: 60).toLong()

    /** Walking to the gym, from his trips; a quarter of an hour until they say otherwise. */
    const val GYM_WALK_MIN = 15L

    /** An event that is a session at the gym: a boxing or fitness club, training. */
    val GYM_EVENT = Regex("""(?i)\b(gym|boxing|fitness|workout|training|weightlifting|karate|taekwondo)\b""")

    /** A ring that is a meeting holds its hour; any other ring (a task, a reminder) only its moment. */
    private val MEETING = Regex("""(?i)^(see|meet|meeting|appointment|interview)\b""")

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

    /**
     * Tomorrow as Skye would plan it now (2026-11-24, "tasks are still empty" at 20:40): the same planner from his usual
     * wake to wind-down, so the evening shows what tomorrow holds. A preview: nothing is pinned or rung from it.
     */
    fun tomorrow(context: Context, ctx: JarvisContext): OneDay {
        val day = ctx.now.toLocalDate().plusDays(1)
        val zone = ctx.now.zone
        val wake = runCatching { com.jarvis.app.sensors.RoutinePlanner.wakeTime(ctx.routine, ClassChanges.apply(ctx.slots, day, ctx.changes), day, zone) }.getOrNull() ?: java.time.LocalTime.of(7, 0)
        val from = day.atTime(wake).atZone(zone)
        // Tomorrow's classes as the timetable and accepted changes have them: the plan works around them and shows them.
        val classes =
            runCatching { ScheduleEngine.today(ClassChanges.apply(ctx.slots, day, ctx.changes), day.atTime(12, 0).atZone(zone)) }.getOrDefault(emptyList())
                .filterNot { it.optional }
                .map { com.jarvis.app.ui.Commitment(com.jarvis.app.ui.Commitment.Kind.CLASS, it.code, it.start, it.end, it.venue, key = "class:${it.code}") }
        val planned = build(context, ctx, from, classes)
        // The rest of his day, in the gaps the work left: the gym, time out, as Skye's plan, never over a class.
        val end = DayPlan.dayEnd(from, null, ctx.bedtime)
        return planned.copy(plan = planned.plan.copy(entries = TomorrowPlan.fill(planned.plan.entries, from, end)))
    }

    /** The day as HOME and the worker both see it. */
    fun build(
        context: Context,
        ctx: JarvisContext,
        from: java.time.ZonedDateTime = ctx.now,
        extra: List<com.jarvis.app.ui.Commitment> = emptyList(),
        tasks: List<com.jarvis.app.data.local.CachedTask> = ctx.tasks,
        coursework: List<Coursework> = ctx.coursework,
    ): OneDay {
        val now = from
        // Work handed in at a class (2026-11-24: "COSC 428 Kesho 8am. Get ready to present your group project"): from that
        // class on, the unit's coursework due within three days is done, so no block, no ring and no revision is planned
        // for it after the class, on that day or the days after (his Wednesday had "Revise COSC 428" at 11:00 and "COSC 428
        // assignment due tomorrow" at 19:00 after the 08:00 presentation).
        val deliveries = TomorrowPlan.deliveries(ctx.changes, ctx.tasks.map { it.title }, ctx.now.toLocalDate().minusDays(1), now.toLocalDate(), now.zone)
        val deliveredTasks = tasks.filterNot { t -> deliveries.keys.any { u -> t.title.startsWith(u, ignoreCase = true) && TomorrowPlan.DELIVER.containsMatchIn(t.title.lowercase()) } }
        // A CAT the class announced with a date (an accepted ASSESSMENT change, "Cosc 464 cat 2nd dec") is due then, even
        // when its task was written before the date was known.
        val catDates = ctx.changes.filter { it.kind == ScheduleChange.Kind.ASSESSMENT.name && it.status == com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED }
            .mapNotNull { c -> runCatching { java.time.LocalDate.parse(c.date) }.getOrNull()?.takeIf { !it.isBefore(ctx.now.toLocalDate()) }?.let { c.unit.uppercase() to it } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, d) -> d.min() }
        val dated = coursework.map { cw -> if (cw.due == null && TomorrowPlan.DELIVER.containsMatchIn(cw.title.lowercase())) catDates[cw.unit.uppercase()]?.let { cw.copy(due = it.atTime(8, 0)) } ?: cw else cw }
        val deliveredWork = dated.filterNot { cw -> deliveries[cw.unit.uppercase()]?.let { at -> cw.due == null || !cw.due.toLocalDate().isAfter(at.toLocalDate().plusDays(3)) } == true }
        val armed = DayPins.reminderIds(context, now.toLocalDate())
        val made = DayPins.made(context)
        val timed = com.jarvis.app.ui.TaskTimes.commitments(ctx.tasks, CheckIns.dueTasks(context), now) { CourseworkBook.isCoursework(it) }
        // Her own rings are not things in his day: the plan holds what they ring for (2026-11-17, four copies of one task).
        val commitments = (com.jarvis.app.ui.Headlines.upcoming(ctx) + extra + timed.filterNot { com.jarvis.app.ui.Headlines.gymSaid(ctx, it.title, it.start.toInstant().toEpochMilli()) }).filterNot { it.kind == com.jarvis.app.ui.Commitment.Kind.REMINDER && (it.key in armed || DayPins.isSkyeRing(it, made)) }
        // Work stops at wind-down, never at a late bedtime (2026-11-17: his stored 02:30 had work placed at 23:30 and 00:30).
        val windDown =
            ctx.routineToday.firstOrNull { it.key == "wind_down" && it.start.toLocalDate() == now.toLocalDate() }?.start?.toLocalTime()
                ?: com.jarvis.app.sensors.RoutinePlanner.windDown(ctx.routine, ctx.bedtime)
        val day =
            OneDay.of(
                commitments, deliveredTasks, deliveredWork, now,
                DayPlan.dayEnd(now, windDown, ctx.bedtime),
                settled = notToday(context, now.toLocalDate()),
                asked = asked(context),
                pins = DayPins.slots(context, now),
                lessons = lessons(context, now.toLocalDate()),
            )
        if (deliveries.isEmpty()) return day
        return day.copy(plan = day.plan.copy(entries = day.plan.entries.filterNot { e -> deliveries.any { (u, at) -> e.kind != DayPlan.Kind.CLASS && e.title.uppercase().contains(u) && e.start.isAfter(at) } }))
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
        // Each rule is its own function (2026-12-02): this tick was 11,634 code units, past what ART compiles, so it ran
        // interpreted on every tick. Keep new rules in functions of their own.
        handBackLateGym(container, context, ctx)
        gymWhereHeIs(container, context, ctx)
        clubIsGym(container, context, ctx)
        gymOffFixed(container, context, ctx)
        dropUnannouncedClassRings(container, context, ctx)
        // 1. Pin and ring every placed task; a slot that moved takes its ring with it.
        for (e in oneDay.plan.entries.filter { it.placed }) pinPlaced(container, context, day, e, pins[e.id], nowMs)
        // 2. Her rings that ring for nothing (a slot that moved after the Dell's copy took the row's place, a second
        // ring for one slot) come off the phone and the Dell. His own reminders are never touched.
        runCatching { dropStrayRings(container, context, ctx, oneDay, nowMs) }
        // 2b. The day he is actually having (2026-11-19, [Adapt]): slots let pass at home, what he said he's doing, a short
        // night. Once a day: the work that can wait goes to tomorrow, an evening film is offered, one line with Undo.
        if (!inClass) runCatching { adapt(container, context, ctx, oneDay, pins) }
        // 3. A slot he let pass: asked once, with what it costs. Never in class (FollowThrough already keeps nights quiet).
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

    /**
     * 0. A gym he took that got pushed past his usual time (a class took its slot) is handed back, ring and all, so it
     * is offered again at a time he goes, today or another day (2026-11-25: gym landed at 21:00).
     */
    private suspend fun handBackLateGym(container: AppContainer, context: Context, ctx: JarvisContext) {
        val now = ctx.now
        val day = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        runCatching {
            val latest = GymPatternBook.read(context)?.latestStart() ?: java.time.LocalTime.of(20, 0)
            val late = DayOptimizer.picks(context, day).filter { !HandMoved.gymToday(context, day) && it.kind == "gym" && java.time.Instant.ofEpochMilli(it.startMs).atZone(now.zone).toLocalTime().isAfter(latest) && it.startMs > nowMs }
            if (late.isNotEmpty()) {
                val rows = container.database.reminderDao().all()
                for (p in late) {
                    rows.filter { DayOptimizer.pickFor(listOf(p), it) != null }.forEach { LocalReminders.remove(container, context, it) }
                    DayOptimizer.untake(context, day, p.id)
                    DayOptimizer.decline(context, p.id, day)
                }
            }
        }
    }

    /**
     * 00. At the gym now (2026-12-02, Brian: "if i randomly want to go to the gym, it should change with it"): the day's gym is
     * now, taken or moved to the time he arrived, so the checklist is there while he trains.
     */
    private suspend fun gymWhereHeIs(container: AppContainer, context: Context, ctx: JarvisContext) {
        if (!PlaceCapabilities.samePlace(ctx.place, "GYM")) return
        val now = ctx.now
        val day = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        runCatching {
            val picks = DayOptimizer.picks(context, day).filter { it.kind == "gym" }
            val covering = picks.any { it.startMs <= nowMs + 15 * 60_000L && it.endMs >= nowMs }
            if (!covering) {
                val start = now.withSecond(0).withNano(0).let { it.withMinute(it.minute / 5 * 5) }
                val minutes = gymMinutes(container, nowMs, ctx.routine.gymMinutes)
                val old = picks.firstOrNull()
                if (old != null) TakenMoves.move(container, context, day, DayOptimizer.keyOf(old), start)
                else DayOptimizer.take(context, DayOptimizer.Suggestion("gym:Here:$day", "gym", "Gym", "GYM", start, start.plusMinutes(minutes), "you're at the gym", 1.0))
                HandMoved.mark(context, day, "pick:gym:gym")
                EventLog.record(container.database, EventType.RHYTHM_ADJUST, "gym:$day", mapOf("at" to start.toLocalTime().toString(), "why" to "at the gym"), outcome = "moved")
            }
        }
    }

    /**
     * 0. A club session at the gym is his gym session (2026-12-02, Brian: "chuka university boxing club is meeting at the
     * gym, that still counts as going to the gym, so give it the checklist and make it move"): taken onto the day at the
     * club's time, so it carries the workout and moves like any gym, unless he already has one or said no to it today.
     */
    private suspend fun clubIsGym(container: AppContainer, context: Context, ctx: JarvisContext) {
        val now = ctx.now
        val day = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        runCatching {
            val decided = DayOptimizer.decided(context, day)
            if (DayOptimizer.picks(context, day).none { it.kind == "gym" } && "gym:Club:$day" !in decided) {
                ScheduleEngine.today(ClassChanges.apply(ctx.slots, day, ctx.changes), now)
                    .firstOrNull { GYM_EVENT.containsMatchIn(it.code) && it.start.isAfter(now) }
                    ?.let { e ->
                        val end = e.start.plusMinutes(gymMinutes(container, nowMs, ctx.routine.gymMinutes))
                        DayOptimizer.take(context, DayOptimizer.Suggestion("gym:Club:$day", "gym", "Gym", "GYM", e.start, end, "with ${e.code}", 1.0))
                        HandMoved.mark(context, day, "pick:gym:gym")
                        EventLog.record(container.database, EventType.RHYTHM_ADJUST, "gym:$day", mapOf("with" to e.code, "at" to e.start.toLocalTime().toString()), outcome = "taken")
                    }
            }
        }
    }

    /**
     * 0a. A gym he took that something fixed now lands on (2026-12-02, Brian: "how am I supposed to go to the gym for 30 mins
     * then go and see my supervisor"): moved to the first stretch after it that fits the whole session and the way back,
     * ring and all, unless he placed it there himself.
     */
    private suspend fun gymOffFixed(container: AppContainer, context: Context, ctx: JarvisContext) {
        val now = ctx.now
        val day = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        runCatching {
            val rows = container.database.reminderDao().all()
            val classes = ScheduleEngine.today(ClassChanges.apply(ctx.slots, day, ctx.changes), now).filter { !it.optional && !GYM_EVENT.containsMatchIn(it.code) }.map { it.start.toInstant().toEpochMilli() to it.end.toInstant().toEpochMilli() }
            // The way there and back, from his own trips home to the gym (2026-12-02: "walking there is like 15 min"), not a fixed half hour.
            val walk = runCatching { TravelTimeEstimator.estimate(container.database.travelDao().recent(), "HOME", "GYM", now).minutes.toLong() * 60_000L }.getOrDefault(GYM_ROOM_MS)
            val latest = day.atTime(GymPatternBook.read(context)?.latestStart() ?: java.time.LocalTime.of(20, 0)).atZone(now.zone).toInstant().toEpochMilli()
            for (p in DayOptimizer.picks(context, day).filter { it.kind == "gym" && it.startMs > nowMs && !HandMoved.gymToday(context, day) }) {
                val own = rows.filter { DayOptimizer.pickFor(listOf(p), it) != null }.map { it.id }.toSet()
                val fixed = classes + rows.filter { it.id !in own && it.fireAt in p.startMs - GYM_ROOM_MS..(p.endMs + 6 * 3_600_000L) }.map { it.fireAt to it.fireAt + (if (MEETING.containsMatchIn(it.title)) MEETING_MS else 15 * 60_000L) }
                val start = gymSlot(fixed, p.startMs, p.endMs, walk, nowMs, latest) ?: continue
                if (start == p.startMs) continue
                val at = java.time.Instant.ofEpochMilli(start).atZone(now.zone)
                if (TakenMoves.move(container, context, day, DayOptimizer.keyOf(p), at)) {
                    EventLog.record(container.database, EventType.RHYTHM_ADJUST, "move:${DayOptimizer.keyOf(p)}", mapOf("to" to at.toLocalTime().toString(), "why" to "clashed with something fixed"), outcome = "moved")
                }
            }
        }
    }

    /**
     * Where a gym from [startMs] to [endMs] can go with [walk] each way around the [fixed] stretches: where it is when that
     * is clear, else the first quarter hour after a fixed thing ends (plus [GYM_ROOM_MS]) that fits whole by [latestMs];
     * null when nothing does.
     */
    fun gymSlot(fixed: List<Pair<Long, Long>>, startMs: Long, endMs: Long, walk: Long, nowMs: Long, latestMs: Long): Long? {
        fun clear(s: Long, e: Long) = fixed.none { (fs, fe) -> fs < e + walk && fe + walk > s }
        if (clear(startMs, endMs)) return startMs
        val length = endMs - startMs
        return fixed.map { it.second + GYM_ROOM_MS }.filter { it > nowMs }.sorted()
            .map { (it + 15 * 60_000L - 1) / (15 * 60_000L) * (15 * 60_000L) }
            .firstOrNull { s -> s <= latestMs && clear(s, s + length) }
    }

    /**
     * 0b. The Dell rings his old fixed timetable; on the phone a class is on only when the group announces it (his rule
     * since 2026-10-30). A Dell class ring today for a unit not announced for today is taken down (2026-11-25: "COSC 435
     * at 13:00" and "COSC 464 at 16:00" rang for classes nobody announced; Brian: "lets do it").
     */
    private suspend fun dropUnannouncedClassRings(container: AppContainer, context: Context, ctx: JarvisContext) {
        val now = ctx.now
        val day = now.toLocalDate()
        val nowMs = now.toInstant().toEpochMilli()
        runCatching {
            val announced = ScheduleEngine.today(ClassChanges.apply(ctx.slots, day, ctx.changes), now).map { it.code.uppercase() }.toSet()
            val units = (container.database.academicDao().slots().map { it.courseCode.uppercase() } + ctx.slots.map { it.courseCode.uppercase() }).toSet()
            container.database.reminderDao().all().filter { r ->
                r.id.startsWith("class_start:") && r.fireAt > nowMs &&
                    java.time.Instant.ofEpochMilli(r.fireAt).atZone(now.zone).toLocalDate() == day &&
                    units.firstOrNull { u -> r.title.uppercase().startsWith(u) }?.let { u -> u !in announced } == true
            }.forEach { LocalReminders.remove(container, context, it) }
        }
    }

    /** 1. One placed slot pinned and rung; a slot that moved takes its ring with it. */
    private suspend fun pinPlaced(container: AppContainer, context: Context, day: LocalDate, e: DayPlan.Entry, old: DayPins.Pin?, nowMs: Long) {
        val dao = container.database.reminderDao()
        val startMs = e.start.toInstant().toEpochMilli()
        if (old != null && old.start == startMs) {
            // A pin from before 687 learns its words, so its ring is found once the Dell's copy replaces the row.
            if (old.title == null) DayPins.put(context, day, e.id, old.copy(title = e.title))
            // A pin left with no ring (placed too close to its start to arm one) gets it while the slot is still ahead.
            if (old.reminderId == null && e.alarm && startMs > nowMs + 60_000L) {
                val rid = runCatching { LocalReminders.add(container, context, e.title, e.start).id.also { DayPins.noteMade(context, e.title, startMs) } }.getOrNull()
                if (rid != null) DayPins.put(context, day, e.id, old.copy(reminderId = rid, title = e.title))
            }
            return
        }
        old?.reminderId?.let { rid -> dao.byId(rid)?.let { LocalReminders.remove(container, context, it) } }
        // A ring already at this minute with these words (the Dell's copy of one she armed) is this slot's ring.
        val existing = runCatching { SkyeRings.ringFor(DayPins.rings(dao.all()), SkyeRings.Slot(startMs, e.title)) }.getOrNull()
        val rid =
            existing?.id
                // A slot placed to start right now rings in a minute, not never (2026-11-24: "I don't get reminders anymore
                // for tasks" — the plan put his coursework at the next quarter hour, within the old 5-minute cut, so it
                // was pinned with no ring and never armed again).
                ?: if (e.alarm && e.end.toInstant().toEpochMilli() > nowMs + 10 * 60_000L) {
                    // Armed at the slot's own minute (the stray-ring sweep matches rings by it); a minute just passed rings at once.
                    runCatching { LocalReminders.add(container, context, e.title, e.start).id.also { DayPins.noteMade(context, e.title, startMs) } }.getOrNull()
                } else {
                    null
                }
        DayPins.put(context, day, e.id, DayPins.Pin(startMs, e.end.toInstant().toEpochMilli(), rid, e.title))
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

    /** 2. A pin ahead for something no longer in the plan is let go, and its ring with it; rings for nothing come off. */
    private suspend fun dropStrayRings(container: AppContainer, context: Context, ctx: JarvisContext, oneDay: OneDay, nowMs: Long) {
        val day = ctx.now.toLocalDate()
        val placedIds = oneDay.plan.entries.filter { it.placed }.map { it.id }.toSet()
        val before = DayPins.all(context, day)
        val pinnedTitles = ctx.tasks.filter { it.id in before.keys }.flatMap { listOf(it.title, SkyeRings.short(it.title)) }.toSet()
        before.filter { (id, p) -> id !in placedIds && p.start > nowMs }.keys.forEach { DayPins.drop(context, day, it) }
        val rows = container.database.reminderDao().all()
        val stray = SkyeRings.orphans(DayPins.rings(rows), DayPins.ringSlots(context, day), DayPins.made(context), pinnedTitles).map { it.id }.toSet()
        rows.filter { it.id in stray }.forEach { LocalReminders.remove(container, context, it) }
    }

    private const val ADAPTED = "skye_adapted"

    /** [Adapt] read once a day; what it eases off is "not today" like his own Undo, so tomorrow's plan takes it. */
    private suspend fun adapt(container: AppContainer, context: Context, ctx: JarvisContext, oneDay: OneDay, pins: Map<String, DayPins.Pin>) {
        val now = ctx.now
        val day = now.toLocalDate()
        val prefs = context.getSharedPreferences(ADAPTED, Context.MODE_PRIVATE)
        if (prefs.getString("day", null) == day.toString()) return
        val nowMs = now.toInstant().toEpochMilli()
        val open = ctx.tasks.filter { it.status == "pending" || it.status == "open" }.map { it.id }.toSet()
        val due = CheckIns.dueTasks(context)
        fun zoned(ms: Long) = Instant.ofEpochMilli(ms).atZone(now.zone)
        fun study(title: String) = CourseworkBook.isCoursework(title) || Regex("""(?i)\b(revise|revision|study|read|assignment|report|cat|exam)\b""").containsMatchIn(title)
        val entries = oneDay.plan.entries.filter { it.placed }
        val passed =
            pins.filter { (id, p) -> p.end < nowMs && (entries.firstOrNull { it.id == id }?.taskId ?: id).let { it in open || id.startsWith("coursework:") } }
                .map { (id, p) -> Adapt.Slot(id, p.title ?: id, zoned(p.start), zoned(p.end), study(p.title ?: id)) }
        val ahead = entries.filter { it.start.isAfter(now) }.map { e -> Adapt.Slot(e.id, e.title, e.start, e.end, study(e.title), due[e.title]?.let(::zoned)) }
        val mood =
            when (HomeWhy.today(HomeWhy.answers(context), day)?.why) {
                HomeWhy.Reason.RESTING -> Adapt.Mood.RESTING
                HomeWhy.Reason.GAMING -> Adapt.Mood.GAMING
                HomeWhy.Reason.UNWELL -> Adapt.Mood.UNWELL
                HomeWhy.Reason.STUDYING -> Adapt.Mood.STUDYING
                HomeWhy.Reason.BUSY -> Adapt.Mood.BUSY
                else -> Adapt.Mood.NONE
            }
        val filmReady = runCatching { com.jarvis.app.ai.FilmBook.titles(context).isNotEmpty() }.getOrDefault(false)
        val r = Adapt.read(Adapt.Inputs(now, passed, ahead, ctx.place, ctx.homeSince, mood, ctx.life.veryShortNight, filmReady)) ?: return
        prefs.edit().putString("day", day.toString()).apply()
        r.easeOff.forEach { s ->
            unplan(container, context, s.id, day)
            EventLog.record(container.database, EventType.RHYTHM_ADJUST, s.id, mapOf("moved" to "tomorrow", "why" to r.because), outcome = "eased")
        }
        if (r.offerFilm) com.jarvis.app.ai.FilmBook.askNow(context, now, minutes = com.jarvis.app.ai.FilmBook.minutesUntilBed(now))
        EventLog.record(
            container.database, EventType.SKYE_ACTED, "adapt:$day",
            mapOf("line" to r.line, "from" to SkyeLog.FROM_PLAN, "why" to r.because),
            outcome = "acted",
        )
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
