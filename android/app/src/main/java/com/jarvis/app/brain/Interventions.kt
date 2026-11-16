package com.jarvis.app.brain

import com.jarvis.app.data.local.InterventionRow
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.Pace
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Urgency {
    NONE,
    LOW,
    NORMAL,
    HIGH,
    URGENT,
}

/** What he can say back to an intervention, from the screen, the notification or the watch. */
enum class InterventionAction(val label: String, val response: String) {
    GOING("I'm going", "going"),
    SKIP("Skip", "skipped"),
    DONE("Done", "done"),
    SNOOZE("Snooze 10 min", "snoozed"),
    DISMISS("Dismiss", "dismissed"),
    ACCEPT("Accept", "accepted"),
    IGNORE("Ignore", "ignored"),
    ADJUST("Adjust", "adjusted"),
    KEEP("Keep", "kept"),
    UNDO("Undo", "undone"),
    // A class on a public holiday (2026-10-19): his word, never assumed.
    CLASS_ON("It's on", "class_on"),
    CLASS_OFF("No class", "class_off"),
    // Why he is home (HomeWhy, 2026-10-13).
    GAMING("Gaming", "gaming"),
    UNWELL("Not well", "unwell"),
    RESTING("Resting", "resting"),
    STUDYING("Studying", "studying"),
    BUSY("Busy", "busy"),
    STAYING_IN("Staying in", "staying_in"),
    // Why a planned slot passed (FollowThrough, 2026-11-16): each answer teaches the planner something different.
    DOING_NOW("Doing it now", "now"),
    TIRED("Too tired", "tired"),
    NO_TIME("No time", "no_time"),
    NOT_NEEDED("Not needed", "not_needed"),

    // What body and money DO (2026-11-15, [LifeSignals]): each changes the day, not just the screen.
    CAP_TODAY("Cap today", "cap_today"),
    EARLY_BED("Bed early", "early_bed"),
}

/**
 * One thing Jarvis is doing about one event (§5, §7): the class at 13:00,
 * today's budget. The screen, the notification, the alarm and the watch all
 * render *this* — none of them works out its own text — so the app cannot
 * say "time to leave" while the notification says "class in 44 min".
 *
 * [level] is how loud it has had to be: 1 a notification, 2 a prominent
 * one, 3 urgent, 4 a repeat because nothing changed, 5 the outcome.
 */
data class Intervention(
    val id: String,
    val type: String,
    val eventId: String,
    /** The event's state: a [ClassState] name, or a [BudgetBand] name. */
    val status: String,
    val level: Int,
    val urgency: Urgency,
    /** "Time to leave" — the one headline. */
    val title: String,
    /** "COSC 434 at 13:00, SRP R403 · 25 min from home." — the one line under it. */
    val body: String,
    val startsAt: ZonedDateTime?,
    val leaveAt: ZonedDateTime?,
    val destination: String?,
    val currentPlace: String?,
    val actions: List<InterventionAction>,
    /** Over: an outcome is known and nothing more will be said. */
    val outcome: String?,
    /** Why it is as loud as it is, in words, for "why did Jarvis say that" (2026-09-25). Never shown as the message. */
    val why: List<String> = emptyList(),
) {
    val resolved: Boolean
        get() = outcome != null

    /** Worth a notification at all: something he should act on. */
    val speaks: Boolean
        get() = level in 1..4 && urgency != Urgency.NONE && outcome == null

    fun toRow(existing: InterventionRow?, now: Long): InterventionRow =
        InterventionRow(
            id = id,
            type = type,
            eventId = eventId,
            status = status,
            level = maxOf(level, existing?.level ?: 0),
            startsAt = startsAt?.toInstant()?.toEpochMilli(),
            leaveAt = leaveAt?.toInstant()?.toEpochMilli(),
            destination = destination,
            currentPlace = currentPlace,
            response = existing?.response,
            respondedAt = existing?.respondedAt,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            outcome = outcome,
        )

    companion object {
        const val TYPE_CLASS = "CLASS"
        const val TYPE_BUDGET = "BUDGET"
        const val TYPE_REMINDER = "REMINDER"
        const val TYPE_TASK = "TASK"
        /** A timetable change read off a message, waiting for one tap. */
        const val TYPE_CHANGE = "CHANGE"
        /** The day's plan, said once in the morning. */
        const val TYPE_BRIEF = "BRIEF"
        /** Jarvis noticed a rhythm drift and offers to adjust the plan. */
        const val TYPE_ADJUST = "ADJUST"

        /** A block he put in his own routine — gym today — that is due and not started. */
        const val TYPE_ROUTINE = "ROUTINE"

        /** Something to do here, or before its window closes (2026-09-28). */
        const val TYPE_ERRAND = "ERRAND"

        /** A use for the free time now ([DayOptimizer], 2026-10-08): Take it, or not now. */
        const val TYPE_SUGGEST = "SUGGEST"

        /** Something unusual about his body (2026-10-09): pulse, sleep, steps, home all day. */
        const val TYPE_BODY = "BODY"

        /** Rain as he is about to leave (2026-10-09). */
        const val TYPE_RAIN = "RAIN"

        /** The watch has been away from the phone a while (2026-10-09). */
        const val TYPE_WATCH = "WATCH"
    }
}

/** What to do with a computed intervention against what is on record. */
data class Reconciled(val intervention: Intervention, val row: InterventionRow, val notify: Boolean, val cancel: Boolean)

/**
 * From the context to the interventions (§5–§7, §13). Deterministic: the
 * same context always yields the same title, body and level.
 */
object InterventionEngine {
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** Level 4: how often an unanswered "leave now" / "running late" is said again. */
    const val NAG_MINUTES = 10L

    // --- classes ------------------------------------------------------------------------

    /** The class intervention, or null while there is nothing to do about it yet. */
    fun forClass(event: ClassEvent, place: String?, now: ZonedDateTime, confirmed: String? = null, unconfirmed: Boolean = false): Intervention? {
        val where = event.venue ?: "campus"
        // "Silvia confirmed it at 15:22." — someone in the class group said it is on (2026-09-23).
        val said = confirmed?.let { " ${it.trimEnd('.', ' ')}." } ?: ""
        val at = event.start.format(CLOCK)
        val from = event.departurePlace?.lowercase()?.replace('_', ' ') ?: "here"
        val trip = "${event.travel.minutes} min from $from"
        val here = place?.lowercase()?.replace('_', ' ')
        fun make(status: ClassState, level: Int, urgency: Urgency, title: String, body: String, actions: List<InterventionAction>, outcome: String? = null) =
            Intervention(
                id = event.id,
                type = Intervention.TYPE_CLASS,
                eventId = event.code,
                status = status.name,
                level = level,
                urgency = urgency,
                title = title,
                body = body,
                startsAt = event.start,
                leaveAt = event.leaveAt,
                destination = event.venue ?: event.destination,
                currentPlace = place,
                actions = actions,
                outcome = outcome,
            )
        val going = listOf(InterventionAction.GOING, InterventionAction.SKIP)
        // In his exam season a class is said with what is coming (2026-10-09: "cats begin in November").
        val stake = (if (event.optional) "" else ExamSeason.classStake(event.start.toLocalDate())?.let { " $it." } ?: "") +
            // The lecturers' strike in the news (2026-10-12): the class may not run, so he checks before he walks.
            (if (event.optional) "" else com.jarvis.app.ai.NewsBook.strike?.let { " Lecturers' strike in the news — check your class group before you go." } ?: "")
        // His own habit, when there is one: when he usually sets off, and what that costs.
        val usual = event.usualDeparture
        val habit =
            when {
                usual == null -> ""
                (event.lateAtUsualMinutes ?: 0) > 0 -> " You usually set off at ${usual.format(CLOCK)} — ${event.lateAtUsualMinutes} min late for this."
                event.slipMinutes > 0 -> " You usually set off at ${usual.format(CLOCK)}."
                else -> ""
            }
        // Only the timetable's guess (2026-10-30): no fixed timetable, so a class nobody in the group confirmed is a
        // heads-up to check, never "leave now", "late" or "missed".
        if (unconfirmed && !event.optional) {
            return when (event.state) {
                ClassState.PREPARE, ClassState.LEAVE_NOW ->
                    make(event.state, 1, Urgency.NORMAL, "${event.code} at $at — not confirmed", "Nobody in the class group has confirmed it yet. If it's on: leave by ${event.leaveAt.format(CLOCK)}, $trip, $where.$stake", going)
                ClassState.TRAVELLING -> make(event.state, 5, Urgency.NONE, "On the way", "${event.code} at $at, $where.", listOf(InterventionAction.SKIP))
                ClassState.IN_CLASS -> make(event.state, 5, Urgency.NONE, "At ${event.code}", "Until ${event.end.format(CLOCK)}.", emptyList(), outcome = "in_class")
                else -> null
            }
        }
        if (event.optional) {
            // An event from a chat: a heads-up he can take or leave, once, never a nag (2026-10-09: a club's
            // fellowship and movie night said "running late" and "missed" for things he never said he would attend).
            val online = Links.online(event.venue)
            val noTrip = Links.noTrip(event.venue, event.start, optional = true)
            return when (event.state) {
                ClassState.PREPARE, ClassState.LEAVE_NOW ->
                    make(
                        event.state, 1, Urgency.NORMAL, "${event.code} at $at",
                        if (online) "Online — join at $at if you're going.$said"
                        else if (noTrip) "At $at, if you're joining. No place was named, so there is no leave time.$said"
                        else "Leave by ${event.leaveAt.format(CLOCK)} if you're going — $trip, $where.$said",
                        going,
                    )
                ClassState.TRAVELLING -> make(event.state, 5, Urgency.NONE, "On the way", "${event.code} at $at, $where.", listOf(InterventionAction.SKIP))
                ClassState.IN_CLASS -> make(event.state, 5, Urgency.NONE, "At ${event.code}", "Until ${event.end.format(CLOCK)}.", emptyList(), outcome = "in_class")
                else -> null
            }
        }
        if (Links.online(event.venue)) {
            // Joined, not travelled to: "join at 09:00", never "time to leave".
            return when (event.state) {
                ClassState.PREPARE -> make(event.state, 1, Urgency.HIGH, "Join ${event.code} at $at", "Online — no travel. Until ${event.end.format(CLOCK)}.$said", listOf(InterventionAction.SKIP))
                ClassState.IN_CLASS -> make(event.state, 5, Urgency.NONE, "In ${event.code}", "Online until ${event.end.format(CLOCK)}.", emptyList(), outcome = "in_class")
                ClassState.SKIPPED -> make(event.state, 5, Urgency.NONE, "Skipped ${event.code}", "You said so.", emptyList(), outcome = "skipped")
                ClassState.DONE -> make(event.state, 5, Urgency.NONE, "${event.code} done", "Ended ${event.end.format(CLOCK)}.", emptyList(), outcome = "completed")
                else -> null
            }
        }
        return when (event.state) {
            ClassState.UPCOMING -> null
            ClassState.PREPARE ->
                if (usualPassed(event, now)) {
                    // His usual moment has gone by and he is still where he was: say it
                    // again, a notch louder, before the plan's own "leave now" (§6).
                    make(event.state, 2, Urgency.HIGH, "Past your usual time for ${event.code}", "You usually set off by ${usual!!.format(CLOCK)}. Leave by ${event.leaveAt.format(CLOCK)} — $trip, $where at $at.$said", going)
                } else {
                    // Pressing, like "leave now" (2026-09-25: "not just time to leave but also start
                    // preparing"): as an ordinary line it waited whenever he was on the phone, so
                    // only "time to leave" ever reached him. In class the delivery goes quiet.
                    make(event.state, 1, Urgency.HIGH, "Get ready for ${event.code}", "Leave by ${event.leaveAt.format(CLOCK)} — $trip, $where at $at.$habit$said$stake", going)
                }
            ClassState.LEAVE_NOW ->
                make(event.state, 2, Urgency.HIGH, "Time to leave", "${event.code} at $at, $where · $trip.$said$stake", going)
            ClassState.RUNNING_LATE ->
                make(
                    event.state,
                    3,
                    Urgency.URGENT,
                    "Running late",
                    if (event.start.isAfter(now)) "${event.code} at $at, $where — ${here?.let { "still at $it" } ?: "not there yet"}, $trip."
                    else "${event.code} started at $at, $where — ${here?.let { "still at $it" } ?: "not there yet"}.",
                    going,
                )
            ClassState.TRAVELLING -> {
                // Where the trip should land, by his own trips: a forecast, said as one.
                val eta = Forecasts.arrival(event, event.departedAt)?.value
                val arrive =
                    eta?.let {
                        val late = java.time.Duration.between(event.start, it).toMinutes()
                        " There about ${it.format(CLOCK)}" + (if (late > 0) ", $late min after it starts." else ".")
                    } ?: ""
                make(event.state, 5, Urgency.NONE, "On the way", "${event.code} at $at, $where.$arrive", listOf(InterventionAction.SKIP))
            }
            ClassState.ARRIVED ->
                make(event.state, 5, Urgency.NONE, "At destination", "${event.code} at $at, $where.", emptyList())
            ClassState.IN_CLASS ->
                make(event.state, 5, Urgency.NONE, "In ${event.code}", "Until ${event.end.format(CLOCK)}, $where.", emptyList(), outcome = "in_class")
            // Running and he is not there: asked, never assumed (roadmap M2, the canvas: "Is COSC 428 on today?"). Off
            // makes it his own cancellation (Undo-able); Skip is his skip. Quiet: a card under NEEDS YOU, no push.
            ClassState.MISSED ->
                make(event.state, 5, Urgency.LOW, "Is ${event.code} on today?", "It started at $at at $where and you're not there. Skye won't guess.", listOf(InterventionAction.SKIP, InterventionAction.CLASS_OFF), outcome = "missed")
            ClassState.SKIPPED ->
                make(event.state, 5, Urgency.NONE, "Skipped ${event.code}", "You said so.", emptyList(), outcome = "skipped")
            ClassState.DONE ->
                make(event.state, 5, Urgency.NONE, "${event.code} done", "Ended ${event.end.format(CLOCK)}.", emptyList(), outcome = "completed")
        }
    }

    /**
     * His usual departure for this class has passed by more than its usual
     * scatter, and the plan's own "leave now" is still at least ten minutes off
     * — so there is time a reminder can still buy. Otherwise "leave now" covers it.
     */
    fun usualPassed(event: ClassEvent, now: ZonedDateTime): Boolean {
        val usual = event.usualDeparture ?: return false
        val habit = event.habit ?: return false
        if (event.state != ClassState.PREPARE) return false
        val grace = maxOf(5, habit.spreadMinutes).toLong()
        return !now.isBefore(usual.plusMinutes(grace)) && java.time.Duration.between(now, event.leaveAt).toMinutes() >= 10
    }

    // --- routine blocks he committed to (gym) --------------------------------------------

    /** Before the gym block, this is the heads-up window; classes use their travel lead. */
    const val ROUTINE_LEAD_MINUTES = 15L

    /**
     * The gym block he put in his own routine, as an intervention — the thing
     * that was missing when "gym in 8 min" showed on the card but the phone
     * said nothing. It nudges once as the block nears, then, if he hasn't
     * started it (no exercise ticked) and is still somewhere else, it presses
     * — because a plan that never speaks up is just a wallpaper.
     *
     * [started] is the fusion point: an exercise ticked, OR (caller's choice)
     * the watch/phone seeing him already moving. [place] is where he is now, so
     * "still at the hostel, and it began at 10:15" is honest, not nagging blind.
     * Only the gym nudges for now; the softer blocks (meals, wind-down) stay
     * quiet on the timeline.
     */
    /**
     * A block of his day that happens somewhere else — revision at the library, a gym he took — said as a trip
     * while he is not there (2026-10-10: "I'm at home, it's saying revise; I only revise at the library"): where,
     * and when to leave, once, from 30 minutes before. Nothing once he is there.
     */
    fun forTrip(item: com.jarvis.app.sensors.RoutineItem, place: String?, now: ZonedDateTime, leaveAt: ZonedDateTime): Intervention? {
        val where = item.place ?: return null
        if (PlaceCapabilities.samePlace(where, place)) return null
        if (now.isBefore(item.start.minusMinutes(30)) || now.isAfter(item.start.plusMinutes(10))) return null
        val name = where.lowercase().replace('_', ' ')
        val title = item.title.substringBefore(" — ").removeSuffix(" at the $name")
        val leave = if (leaveAt.isAfter(now)) "Leave by ${leaveAt.format(CLOCK)}" else "Leave now"
        return Intervention(
            id = "trip:${item.key}:${item.start.toLocalDate()}",
            type = Intervention.TYPE_ROUTINE,
            eventId = item.key,
            status = "DUE",
            level = 1,
            urgency = Urgency.NORMAL,
            title = "$title at the $name, ${item.start.format(CLOCK)}",
            body = "$leave${place?.let { " — you're at ${it.lowercase().replace('_', ' ')}" } ?: ""}.",
            startsAt = item.start,
            leaveAt = leaveAt,
            destination = where,
            currentPlace = place,
            actions = listOf(InterventionAction.DISMISS),
            outcome = null,
        )
    }

    fun forRoutine(item: com.jarvis.app.sensors.RoutineItem, place: String?, now: ZonedDateTime, started: Boolean, finished: Boolean = false): Intervention? {
        if (item.key != "gym") return null
        val start = item.start
        val end = item.end ?: start.plusMinutes(60)
        if (now.isBefore(start.minusMinutes(ROUTINE_LEAD_MINUTES))) return null
        val at = start.format(CLOCK)
        val here = place?.lowercase()?.replace('_', ' ')
        val name = item.title
        val opener = item.exercises.take(2).joinToString(", ")
        fun make(status: String, level: Int, urgency: Urgency, title: String, body: String, actions: List<InterventionAction>, outcome: String? = null) =
            Intervention(
                id = "routine:${item.key}:${start.toLocalDate()}",
                type = Intervention.TYPE_ROUTINE,
                eventId = item.key,
                status = status,
                level = level,
                urgency = urgency,
                title = title,
                body = body,
                startsAt = start,
                leaveAt = null,
                destination = item.place,
                currentPlace = place,
                actions = actions,
                outcome = outcome,
            )
        val onit = listOf(InterventionAction.GOING, InterventionAction.SKIP)
        // Standing in the gym is not "not started" (2026-11-12: "gym due" was shown at 18:00 and 18:13 on 10 Nov while he
        // was there from 17:53). GymConfirm keeps a walk past from counting the day; here it only quiets the nag.
        val atGym = place?.contains("GYM", ignoreCase = true) == true
        return when {
            // Done is done, whenever it happened — before the block, in it, or on the way home.
            finished -> make("DONE", 5, Urgency.NONE, "$name done", "Every exercise ticked or skipped.", emptyList(), outcome = "done")
            started -> make("STARTED", 5, Urgency.NONE, "$name underway", "Until ${end.format(CLOCK)}.", emptyList(), outcome = "in_progress")
            atGym && !now.isBefore(start.minusMinutes(ROUTINE_LEAD_MINUTES)) -> make("AT_GYM", 5, Urgency.NONE, "At the gym", "Tick an exercise when you start.", emptyList())
            now.isAfter(end) -> make("MISSED", 5, Urgency.LOW, "Missed $name", "It was at $at — it carries to your next gym day.", emptyList(), outcome = "missed")
            now.isBefore(start) -> {
                val mins = java.time.Duration.between(now, start).toMinutes().coerceAtLeast(0)
                make(
                    "DUE", 2, Urgency.HIGH, "$name in $mins min",
                    buildString {
                        append("At $at")
                        if (here != null) append(" · still at $here")
                        append(".")
                        if (opener.isNotBlank()) append(" $opener to open.")
                    },
                    onit,
                )
            }
            // HIGH, not URGENT (2026-11-12): an unstarted gym is not a class in 20 minutes, so a kind that never
            // lands (0 of 64 gym alerts) stops being pushed, as Policy does for the rest.
            else -> {
                val over = java.time.Duration.between(start, now).toMinutes()
                make(
                    "DUE", if (over >= NAG_MINUTES) 4 else 3, Urgency.HIGH, "$name — not started",
                    buildString {
                        if (here != null) append("Still at $here. ")
                        append("It began at $at.")
                    },
                    onit,
                )
            }
        }
    }

    /** A rhythm proposal as a card: what Jarvis noticed, and Adjust / Keep. */
    fun forAdjustment(proposal: RhythmAnalytics.Proposal): Intervention =
        Intervention(
            id = proposal.id,
            type = Intervention.TYPE_ADJUST,
            eventId = proposal.setting,
            status = "PROPOSED",
            level = 1,
            urgency = Urgency.NORMAL,
            title = proposal.title,
            body = proposal.reason,
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = listOf(InterventionAction.ADJUST, InterventionAction.KEEP),
            outcome = null,
        )

    // --- timetable changes from messages --------------------------------------------------

    /** A change to a class starting within this long is urgent: said now, whatever he is doing. */
    const val CHANGE_URGENT_HOURS = 3L

    /**
     * A proposed change as a card, with where it came from and Accept / Ignore. It is as loud
     * as its consequence is near ([Consequence.assess]), not as its words are loud (2026-09-25:
     * "how am I supposed to know what happened if it's urgent, like within an hour"):
     *  - he must act within the hour, or in a few hours, and the word is sure: URGENT. It
     *    interrupts and stays until answered;
     *  - later today: HIGH;
     *  - tomorrow: an ordinary word;
     *  - further off: a card only, never a push.
     *
     * An unsure word (a hedge, a model's reading, someone saying otherwise) is a step quieter
     * and is said as unconfirmed, except when he must act now. Once its class is over it
     * expires. That retracts the notification and closes the card.
     *
     * [slots] is his timetable and [accepted] the changes he took. [siblings] is every other
     * word about the same class and day (what this one replaced or contradicts). [confirmed]
     * is someone saying the class is on: when, and in what words.
     */
    fun forChange(
        row: com.jarvis.app.data.local.ScheduleChangeRow,
        now: ZonedDateTime? = null,
        slots: List<com.jarvis.app.data.local.CachedSlot> = emptyList(),
        accepted: List<com.jarvis.app.data.local.ScheduleChangeRow> = emptyList(),
        siblings: List<com.jarvis.app.data.local.ScheduleChangeRow> = emptyList(),
        confirmed: Pair<Long, String>? = null,
        leaveAt: (ZonedDateTime) -> ZonedDateTime = { it.minusMinutes(Consequence.DEFAULT_LEAD_MINUTES) },
    ): Intervention {
        // A plan from a one-to-one chat (2026-10-10): only the other side is heard, so it is his to confirm — said as
        // a plan with that person, never as a class or "check the group".
        if (row.kind == ScheduleChange.Kind.EVENT.name && row.unit.startsWith(Consequence.PLAN_PREFIX)) {
            val day = now?.toLocalDate()?.let { d -> if (row.date == d.toString()) "today" else if (row.date == d.plusDays(1).toString()) "tomorrow" else row.date } ?: row.date
            val startsAt = now?.let { n -> row.time?.let { t -> runCatching { java.time.LocalDate.parse(row.date).atTime(java.time.LocalTime.parse(t)).atZone(n.zone) }.getOrNull() } }
            return Intervention(
                id = "change:${row.id}",
                type = Intervention.TYPE_CHANGE,
                eventId = row.unit,
                status = row.status.uppercase(),
                level = 2,
                urgency = Urgency.NORMAL,
                title = "${row.unit} · $day ${row.time ?: ""}?".replace(" ?", "?"),
                body = "${Consequence.chatOf(row.source)}: “${row.excerpt}” — add it to your day?",
                startsAt = startsAt,
                leaveAt = null,
                destination = row.venue,
                currentPlace = null,
                actions = listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE),
                outcome = if (startsAt != null && now != null && now.isAfter(startsAt.plusHours(2))) "expired" else null,
            )
        }
        val change =
            ClassChanges.fromRow(row)
                ?: return Intervention("change:${row.id}", Intervention.TYPE_CHANGE, row.unit, row.status.uppercase(), 5, Urgency.NONE, row.unit, "", null, null, null, null, emptyList(), outcome = "unreadable")
        val contest = Consequence.contest(row, siblings, confirmed)
        val pending = siblings.filter { it.status == com.jarvis.app.data.local.ScheduleChangeRow.PROPOSED }
        val reading = now?.let { Consequence.assess(change, slots, accepted, it, leaveAt, contest, pending) }
        val earlier = Consequence.earlier(row, siblings)
        val (level, urgency) =
            when (reading?.urgency) {
                // No clock to read it against: the plain card.
                null -> 1 to Urgency.NORMAL
                Urgency.URGENT -> 4 to Urgency.URGENT
                Urgency.HIGH -> 3 to Urgency.HIGH
                Urgency.NORMAL -> 2 to Urgency.NORMAL
                Urgency.LOW -> 1 to Urgency.LOW
                Urgency.NONE -> 5 to Urgency.NONE
            }
        val startsAt = now?.let { n -> change.time?.let { change.date.atTime(it).atZone(n.zone) } ?: reading?.startsAt }
        val today = now != null && change.date == now.toLocalDate()
        val clash = reading?.why?.firstOrNull { it.startsWith("clashes with ") }?.let { " · $it" } ?: ""
        val at = (startsAt?.takeIf { today }?.let { " · class at ${it.format(CLOCK)}" } ?: "") + clash
        val heardAt = now?.let { java.time.Instant.ofEpochMilli(row.createdAt).atZone(it.zone) }?.takeIf { row.createdAt > 0 }
        val lead =
            when {
                contest != null -> "$contest — check the group. "
                earlier != null && earlier.status == com.jarvis.app.data.local.ScheduleChangeRow.ACCEPTED -> "Changed again: you accepted ${Consequence.said(earlier)}. "
                earlier != null -> "Corrected: earlier word was ${Consequence.said(earlier)}. "
                reading != null && !reading.sure -> "Not confirmed — check the group. "
                else -> ""
            }
        val head = change.headline(now?.toLocalDate())
        return Intervention(
            id = "change:${row.id}",
            type = Intervention.TYPE_CHANGE,
            eventId = row.unit,
            status = row.status.uppercase(),
            level = level,
            urgency = urgency,
            title = if (reading != null && !reading.sure) "Unconfirmed: $head" else head,
            body = lead + "From ${row.source}" + (heardAt?.let { " at ${it.format(CLOCK)}" } ?: "") + ": \u201c${row.excerpt}\u201d$at",
            startsAt = startsAt,
            leaveAt = reading?.actBy,
            destination = row.venue,
            currentPlace = null,
            actions = listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE),
            // Its class came and went: the card closes and its notification is taken back.
            outcome = if (reading?.horizon == Consequence.Horizon.OVER) "expired" else null,
            why = reading?.why.orEmpty(),
        )
    }

    /**
     * A change Jarvis applied itself ([Trust]): said once, with who said it and how often they have
     * been right, and Undo. Quiet when its class is not today.
     */
    fun forApplied(row: com.jarvis.app.data.local.ScheduleChangeRow, now: ZonedDateTime, record: Pair<Int, Int>): Intervention? {
        val change = ClassChanges.fromRow(row) ?: return null
        if (change.date.isBefore(now.toLocalDate())) return null
        val today = change.date == now.toLocalDate()
        return Intervention(
            id = "applied:${row.id}",
            type = Intervention.TYPE_CHANGE,
            eventId = row.unit,
            status = "APPLIED",
            level = 1,
            urgency = if (today) Urgency.NORMAL else Urgency.LOW,
            title = "Applied: " + change.headline(now.toLocalDate()).removeSuffix("?"),
            body = "From ${row.source}: \u201c${row.excerpt}\u201d — " +
                // The class group is where his classes are decided (2026-11-03): said so, not a record its poster may not have.
                (if (Announced.isClassGroup(row.source)) "the class group said it" else "${Consequence.who(row.source)} has " + (if (record.first >= Trust.MIN_ACCEPTED) "been right ${record.first} times" else "always been right")) +
                ", so I put it in your day. Undo if not.",
            startsAt = change.time?.let { change.date.atTime(it).atZone(now.zone) },
            leaveAt = null,
            destination = row.venue,
            currentPlace = null,
            actions = listOf(InterventionAction.UNDO, InterventionAction.KEEP),
            outcome = null,
            why = listOf(if (Announced.isClassGroup(row.source)) "applied without asking: the class group's word on his classes" else "applied without asking: ${record.first} of their words accepted, none ignored"),
        )
    }

    /**
     * The first suggestion for the free time, said as it comes up (within [SUGGEST_LEAD_MIN] of its start)
     * and only while nothing holds him and he is not asleep: "Free till 17:40 · Revise COSC 464 · library
     * 14:15–15:45". Take it puts it in his day with a ring at the start; Not now drops it for the day.
     */
    fun forSuggestion(s: DayOptimizer.Suggestion?, ctx: JarvisContext): Intervention? {
        s ?: return null
        val now = ctx.now
        if (now.isBefore(s.start.minusMinutes(SUGGEST_LEAD_MIN)) || now.isAfter(s.start.plusMinutes(30))) return null
        if (ctx.situation?.occupiedBy != null || ctx.assessment.sleep.value == SleepState.ASLEEP) return null
        val free = DayOptimizer.freeLine(com.jarvis.app.ai.Advisor.freeWindows(ctx), now)
        val where = s.place?.let { " · ${it.lowercase().replace('_', ' ')}" } ?: ""
        return Intervention(
            id = "suggest:${s.id}",
            type = Intervention.TYPE_SUGGEST,
            eventId = s.kind,
            status = "OFFERED",
            level = 1,
            // The gym is his core habit (2026-10-10: "five days, no mention of it"): said out loud, once. The rest stay cards.
            urgency = if (s.kind == "gym") Urgency.NORMAL else Urgency.LOW,
            title = listOfNotNull(free, s.title).joinToString(" · "),
            body = "${s.title}$where ${s.start.format(CLOCK)}–${s.end.format(CLOCK)} · ${s.why}",
            startsAt = s.start,
            leaveAt = null,
            destination = s.place,
            currentPlace = ctx.place,
            actions = listOf(InterventionAction.ACCEPT, InterventionAction.DISMISS),
            outcome = null,
            why = listOf("a use for free time: ${s.why}"),
        )
    }

    /** How long before a suggestion's start it is said. */
    const val SUGGEST_LEAD_MIN = 20L

    /** Something about his body, the rain at the door, or the watch gone quiet: said once ([BodySense]). */
    fun forNotice(n: BodySense.Notice, ctx: JarvisContext): Intervention {
        val watch = n.key.startsWith("watch-off:")
        return Intervention(
            id = "body:${n.key}",
            type =
                when {
                    n.key.startsWith("rain:") -> Intervention.TYPE_RAIN
                    watch -> Intervention.TYPE_WATCH
                    else -> Intervention.TYPE_BODY
                },
            eventId = n.key.substringBefore(':'),
            status = "RAISED",
            level = if (n.pressing) 2 else 1,
            urgency = if (n.pressing) Urgency.NORMAL else Urgency.LOW,
            title = n.title,
            body = n.body,
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = ctx.place,
            actions = if (watch) listOf(InterventionAction.ACCEPT, InterventionAction.DISMISS) else listOf(InterventionAction.DISMISS),
            outcome = null,
            why = listOf(n.why),
        )
    }

    // --- errands ----------------------------------------------------------------------------

    /**
     * An errand worth a word now ([Errands.due]): he is where it can be done, or its window
     * is closing. Said once per place per day, or once as it closes. Done or Not now.
     */
    fun forErrand(e: com.jarvis.app.data.local.ErrandRow, why: String, now: ZonedDateTime): Intervention {
        val closing = why.startsWith("its window")
        return Intervention(
            id = "errand:${e.id}",
            type = Intervention.TYPE_ERRAND,
            eventId = e.id,
            status = if (closing) "CLOSING" else "HERE:${e.place}:${now.toLocalDate()}",
            level = 1,
            urgency = Urgency.NORMAL,
            title = e.title,
            body = why.replaceFirstChar { it.uppercase() } + ".",
            startsAt = null,
            leaveAt = null,
            destination = e.place,
            currentPlace = null,
            actions = listOf(InterventionAction.DONE, InterventionAction.DISMISS),
            outcome = null,
            why = listOf(if (closing) "window closing" else "at the place it is for"),
        )
    }

    // --- the morning brief ------------------------------------------------------------------

    /** The brief goes out at the stated wake, else 45 min before the first leave, else seven; never after noon. */
    fun briefAt(ctx: JarvisContext): ZonedDateTime? {
        val day = ctx.now.toLocalDate()
        val first = ScheduleEngine.today(ctx.slots, ctx.now).firstOrNull()
        val at =
            ctx.routine.wakeTarget?.let { day.atTime(it).atZone(ctx.now.zone) }
                ?: first?.let { ScheduleEngine.leaveAt(it.start, ctx.place, ctx.travelHistory, ctx.travelPriors).minusMinutes(45) }
                ?: day.atTime(7, 0).atZone(ctx.now.zone)
        return at.takeIf { it.toLocalTime() < java.time.LocalTime.of(12, 0) }
    }

    /**
     * The day in one notification, once, when he is up: the classes with
     * their leave times, what the routine puts around them, the budget.
     * Nothing he did not state or commit to appears in it.
     */
    fun forBrief(ctx: JarvisContext): Intervention? {
        val at = briefAt(ctx) ?: return null
        if (ctx.now.isBefore(at) || ctx.now.toLocalTime() >= java.time.LocalTime.of(12, 0)) return null
        val body = Guidance.brief(ctx) ?: return null
        val day = ctx.now.toLocalDate()
        return Intervention(
            id = "brief:$day",
            type = Intervention.TYPE_BRIEF,
            eventId = day.toString(),
            status = "MORNING",
            level = 1,
            urgency = Urgency.NORMAL,
            // Said as Jarvis would (2026-10-09: "make jarvis seem like a real person"): a greeting, then the day.
            title = "Good morning, Brian — ${day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)} ${day.dayOfMonth} ${day.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)}",
            body = body,
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = ctx.place,
            actions = emptyList(),
            outcome = null,
        )
    }

    // --- budgets --------------------------------------------------------------------------

    /** In order of alarm: each band is louder than the one before, and a period only moves up. */
    enum class BudgetBand {
        NONE,
        /** Under the line, but spending at a rate that ends the period over it. */
        ON_COURSE,
        APPROACHING,
        EXHAUSTED,
        OVER,
    }

    const val APPROACHING_AT = 0.8

    fun band(pace: Pace): BudgetBand =
        when {
            pace.spentKes > pace.budgetKes + 0.5 -> BudgetBand.OVER
            pace.spentKes >= pace.budgetKes -> BudgetBand.EXHAUSTED
            pace.ratio >= APPROACHING_AT -> BudgetBand.APPROACHING
            pace.onCourseToOverstep -> BudgetBand.ON_COURSE
            else -> BudgetBand.NONE
        }

    /** The budget line the screen shows under the bar; the same words the notification uses. */
    fun budgetLine(period: String, pace: Pace): String {
        val word = periodWord(period)
        return when (band(pace)) {
            BudgetBand.NONE -> ""
            BudgetBand.ON_COURSE -> "At this rate: ${Money.format(pace.projectedKes)} by the end of $word."
            BudgetBand.APPROACHING -> "Approaching $word's limit — ${Money.format(pace.budgetKes - pace.spentKes)} left."
            BudgetBand.EXHAUSTED -> "${word.replaceFirstChar { it.uppercase() }}'s normal budget is used up."
            BudgetBand.OVER -> "Over $word's normal budget by ${Money.format(pace.spentKes - pace.budgetKes)}."
        }
    }

    /** "day" → "today", "week" → "this week", as a sentence starts. */
    private fun periodWord(period: String) = if (period == "day") "today" else "this week"

    fun forBudget(period: String, pace: Pace, periodKey: String, advice: String? = null): Intervention? {
        val band = band(pace)
        if (band == BudgetBand.NONE) return null
        val word = periodWord(period)
        val pct = (pace.ratio * 100).toInt()
        val (level, urgency, title) =
            when (band) {
                BudgetBand.ON_COURSE -> Triple(1, Urgency.NORMAL, "On course to overspend $word")
                BudgetBand.APPROACHING -> Triple(1, Urgency.NORMAL, "Approaching $word's budget")
                BudgetBand.EXHAUSTED -> Triple(2, Urgency.HIGH, "${word.replaceFirstChar { it.uppercase() }}'s budget is used up")
                BudgetBand.OVER -> Triple(3, Urgency.HIGH, "Over $word's budget by ${Money.format(pace.spentKes - pace.budgetKes)}")
                BudgetBand.NONE -> return null
            }
        val body =
            "${Money.format(pace.spentKes)} of ${Money.format(pace.budgetKes)} · $pct% used" +
                (if (band == BudgetBand.APPROACHING) " · ${Money.format(pace.budgetKes - pace.spentKes)} left" else "") +
                (if (pace.elapsed < 0.85 && band != BudgetBand.OVER && pace.projectedKes > pace.budgetKes) " · at this rate ${Money.format(pace.projectedKes)}" else "") + "." +
                (advice?.let { " $it" } ?: "")
        return Intervention(
            id = "budget:$period:$periodKey",
            type = Intervention.TYPE_BUDGET,
            eventId = "budget:$period",
            status = band.name,
            level = level,
            urgency = urgency,
            title = title,
            body = body,
            startsAt = null,
            leaveAt = null,
            destination = null,
            currentPlace = null,
            actions = listOf(InterventionAction.DISMISS),
            outcome = null,
        )
    }

    /**
     * What a budget line is worth saying with (2026-10-09, Brian: "spending assistant and advisor … overspending"):
     * where the week's money went, by kind, and how long what he has lasts at his own pace.
     */
    fun moneyAdvice(summary: com.jarvis.app.sensors.MoneySummary, today: java.time.LocalDate, week: Boolean): String? {
        val parts = mutableListOf<String>()
        if (week) {
            summary.byKindThisWeek.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(2)
                .takeIf { it.isNotEmpty() }?.let { top -> parts += "Most on " + top.joinToString(" and ") { "${kindWord(it.key)} ${Money.format(it.value)}" } + "." }
        }
        summary.runway?.takeIf { it.samples >= 3 && it.days.isFinite() && it.haveKes > 0 }?.let { r ->
            val until = r.until(today)
            val day = if (until == today) "today" else until.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            parts += "At your usual ${Money.format(r.perDayKes)} a day, ${Money.format(r.haveKes)} lasts till $day."
        }
        return parts.joinToString(" ").ifBlank { null }
    }

    private fun kindWord(kind: String): String =
        when (kind) {
            "buygoods" -> "shops"
            "paybill" -> "bills"
            "send" -> "sending"
            "withdraw" -> "cash"
            "airtime" -> "airtime"
            else -> kind.replace('_', ' ')
        }

    // --- reconciling with the record ------------------------------------------------------

    /**
     * Whether to say it: the first time a level is reached, and again every
     * [NAG_MINUTES] at level 2+ while nothing has changed and he has not
     * answered. A resolved intervention cancels its notification.
     */
    fun reconcile(intervention: Intervention, existing: InterventionRow?, now: ZonedDateTime): Reconciled {
        val nowMs = now.toInstant().toEpochMilli()
        val row = intervention.toRow(existing, nowMs)
        if (intervention.resolved || !intervention.speaks) {
            return Reconciled(intervention, row, notify = false, cancel = existing != null && existing.outcome == null)
        }
        val answered = existing?.response != null && existing.status == intervention.status
        // An answered gym ("I'm going") must not re-fire just because it grew louder.
        val louder = intervention.level > (existing?.level ?: 0) && !(intervention.type == Intervention.TYPE_ROUTINE && answered)
        val changed = existing == null || existing.status != intervention.status
        // A class or the gym block nags: "leave now" / "not started" unanswered
        // is said again. A budget band said once is said.
        val nag =
            !answered &&
                (intervention.type == Intervention.TYPE_CLASS || intervention.type == Intervention.TYPE_ROUTINE) &&
                intervention.level >= 2 && existing != null &&
                existing.status == intervention.status && nowMs - existing.updatedAt >= NAG_MINUTES * 60_000L
        val notify = (changed && !answered) || louder || nag
        val leveled = if (nag) row.copy(level = maxOf(row.level, 4)) else row
        // A nag or a fresh word resets the clock; a silent tick must not, or
        // the next tick would never be "ten minutes later".
        return Reconciled(intervention.copy(level = leveled.level), if (notify) leveled else leveled.copy(updatedAt = existing?.updatedAt ?: nowMs), notify, cancel = false)
    }
}
