package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.ai.Advisor
import com.jarvis.app.sensors.RoutineItem
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * What to do with the free time (2026-10-08, Brian: "is the ai really doing anything in the background if
 * my day is so free, no library, no gym, no nothing … what's the need for prediction if it doesn't suggest
 * to do something rather than sit at home the whole day"). Every free stretch of the day is offered a
 * use, worked out from what Jarvis already knows and has learned: the coursework coming (what, and how
 * soon), where he actually studies (the library, by his own record), how long he sits, his gym record,
 * his steps, the weather, his errands. Each suggestion says why, in a few words. He takes one with a tap
 * (it becomes a block in his day, with a ring at its start) or leaves it; nothing is put in his day
 * without that tap. Pure: the same day gives the same suggestions.
 */
object DayOptimizer {
    data class Suggestion(
        /** Stable for the day and the kind: "study:COSC 464:2026-10-08". */
        val id: String,
        /** What it is, for the planner: "study", "gym", "walk", "out", "place", "errand". */
        val kind: String,
        val title: String,
        /** Where it is best done; null when anywhere will do. */
        val place: String?,
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        /** A few words: "CAT Tue · you study best at the library". */
        val why: String,
        val score: Double,
    ) {
        val minutes: Long get() = Duration.between(start, end).toMinutes()
    }

    /** Free stretches shorter than this are left alone. */
    const val MIN_WINDOW_MIN = 45L

    /** At most this many offered a day: a plan, not a to-do list. */
    const val MAX = 3

    data class Inputs(
        /** Today's steps so far, from the watch or Health Connect. */
        val steps: Int? = null,
        /** Rain chance in the next three hours, percent. */
        val rainNext3h: Int? = null,
        /** Open errands' titles with where they are done ("buy rice" → MARKET). */
        val errands: List<Pair<String, String?>> = emptyList(),
        /** What he already took or turned down today. */
        val decided: Set<String> = emptySet(),
        /** When he got home, while he is home (2026-10-09: "house too much"). */
        val homeSince: Long? = null,
        /** The last day he trained, when known. */
        val lastGym: LocalDate? = null,
        /** What his takes and declines taught ([OfferLearning], M3). */
        val learned: OfferLearning.Model = OfferLearning.Model.EMPTY,
        /** Why he is home today, when he said ([HomeWhy]): unwell clears the offers, gaming holds them a while. */
        val homeWhy: HomeWhy.Answer? = null,
        /** Today's units from his December plan ([StudyPlan]), at most two. */
        val studyUnits: List<String> = emptyList(),
        /** How long today's sittings are ([StudyPlan.today]): his answer, else the day's. */
        val studyMinutes: Int? = null,
        /** The hours he games, as he told Skye ([Questions.gamingHours]): a sitting is not offered into them. */
        val gamingHours: Set<Int> = emptySet(),
    )

    fun suggest(ctx: JarvisContext, windows: List<Advisor.Window> = Advisor.freeWindows(ctx), extra: Inputs = Inputs()): List<Suggestion> {
        val now = ctx.now
        // Nothing is offered in the night, and nothing is placed in it (2026-10-09, 04:31: "05:00 Off to the
        // campus" while he slept): the day's offers live between this morning's wake and tonight's bedtime.
        if (ctx.state == RoutineState.SLEEP_WINDOW) return emptyList()
        val date = now.toLocalDate()
        // Up before the planned wake (a 13:00 class put it at 11:45), the morning is his: it starts now (2026-10-09).
        // A protected morning stays his ("Saturday mornings are yours — not before 07:00") even when he is up.
        val earliest = ctx.routine.dayRules[date.dayOfWeek]?.earliestWake?.let { date.atTime(it).atZone(now.zone) }
        val dayStart =
            if (com.jarvis.app.sensors.RoutinePlanner.upForTheDay(now, ctx.upNow)) listOfNotNull(now, earliest).max()
            else date.atTime(ctx.wake ?: java.time.LocalTime.of(6, 0)).atZone(now.zone)
        val bed = ctx.bedtime?.let { b -> (if (b < java.time.LocalTime.NOON) date.plusDays(1) else date).atTime(b).atZone(now.zone) } ?: date.atTime(22, 30).atZone(now.zone)
        val free =
            windows
                .map { w -> Advisor.Window(maxOf(w.start, now.plusMinutes(5), dayStart), minOf(w.end, bed.minusMinutes(30))) }
                .filter { it.end.isAfter(it.start) && it.minutes >= MIN_WINDOW_MIN && it.end.isAfter(now) }
        if (free.isEmpty()) return emptyList()
        val candidates = mutableListOf<Candidate>()

        // Home most of the day (2026-10-09, Brian: "house too much … no library, no gym … or just going out").
        val homeHours = extra.homeSince?.let { (now.toInstant().toEpochMilli() - it) / 3_600_000L }
        val housebound = homeHours != null && homeHours >= 5 && now.hour in 10..18
        // Dry only when a fresh forecast says so (2026-10-27): no forecast, or an old one, is not "no rain", so nothing
        // outdoors is offered on it. The engine passes rain only from a forecast under three hours old.
        val dry = extra.rainNext3h?.let { it < 50 } == true

        // 1. Study: the coursework soonest due, where he really studies, for as long as he really sits. A
        // revision already planned at home is offered again at the library when he has not been out all day:
        // taking it moves that sitting there (the planned block gives way to the one he took).
        val work = Advisor.urgentWork(ctx)
        val plannedRevision = ctx.routineToday.firstOrNull { it.key == "revision" && it.end?.isAfter(now) == true }
        val outForIt = plannedRevision != null && housebound && dry
        // Already at it: at the library now, or a sitting of 90 minutes today. Five hours at the library were
        // offered "Revise COSC 434" every quarter hour (2026-10-09 simulation; "I'm at the library already").
        val nowMs = now.toInstant().toEpochMilli()
        val dayStartMs = date.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val satToday = ctx.sessions.filter { it.kind == SessionKind.STUDY && it.start >= dayStartMs }.sumOf { ((it.end ?: nowMs) - it.start) / 60_000L }
        val studying = StudyPlaces.isStudy(ctx.place) || satToday >= 90
        if (work != null && !studying && (plannedRevision == null || outForIt) && ctx.situation?.forbids(Doing.STUDY) != true) {
            val (label, days) = work
            val unit = Regex("""^[A-Z]{3,4} \d{3}""").find(label)?.value ?: label.take(20)
            val urgency = when {
                days < 0 -> 0.95
                days <= 2 -> 0.95
                days <= 7 -> 0.85
                days <= 21 -> 0.7
                else -> 0.6 // open, no date: still worth a sitting
            }
            val library = studiesAtLibrary(ctx) || outForIt
            val sit =
                plannedRevision?.end?.let { java.time.Duration.between(plannedRevision.start, it).toMinutes() }?.takeIf { outForIt }
                    ?: (ctx.revisionHabit?.durationMinutes?.toLong() ?: 90L).coerceIn(60L, 150L)
            val due = when {
                days < 0 -> "overdue"
                days == 0L -> "due today"
                days == 1L -> "due tomorrow"
                days <= 21 -> "due in $days days"
                else -> "no date yet"
            }
            val where = when {
                outForIt -> "home $homeHours h — same sitting, out of the house"
                library -> "you study best at the library"
                else -> "your two study places"
            }
            candidates +=
                Candidate(
                    "study", "Revise $unit at the library or Hillside", "LIBRARY", sit, urgency,
                    listOfNotNull(due, where).joinToString(" · "), unit,
                    preferredHour = plannedRevision?.start?.hour?.takeIf { outForIt },
                    // A trip to his study place is a daytime one (2026-10-11: study only at the library or Hillside).
                    within = java.time.LocalTime.of(6, 0) to java.time.LocalTime.of(20, 0),
                )
        }

        // 1b. His December plan (StudyPlan): with nothing due sooner, the day's units, at most two sittings, a late
        // morning one when the routine has none, a late afternoon one for the second (never two of the same unit, never
        // after 20:00, only at his study places). Not while he is at it already, or has sat three hours today.
        if (work == null && extra.studyUnits.isNotEmpty() && !StudyPlaces.isStudy(ctx.place) && satToday < 180 && ctx.situation?.forbids(Doing.STUDY) != true) {
            val mins = (extra.studyMinutes?.toLong() ?: ctx.revisionHabit?.durationMinutes?.toLong() ?: 90L).coerceIn(45L, 150L)
            val season = ExamSeason.line(now.toLocalDate())
            extra.studyUnits.forEachIndexed { i, unit ->
                // The routine's own revision block is the first sitting; an offer is only the one it does not cover.
                if (i == 0 && plannedRevision != null) return@forEachIndexed
                val second = i == 1 || plannedRevision != null
                // Out of his gaming hours: the nearest daytime hour that is free of them.
                val wanted = if (second) 16 else 10
                val hour = (listOf(wanted) + (1..9).flatMap { listOf(wanted + it, wanted - it) }).firstOrNull { it in 8..18 && it !in extra.gamingHours } ?: wanted
                candidates +=
                    Candidate(
                        "study", "Revise $unit at the library or Hillside", "LIBRARY", mins, if (second) 0.55 else 0.65,
                        listOfNotNull(if (second) "second sitting today" else "today's unit in your December plan", season).joinToString(" · "), unit,
                        afterHour = hour, preferredHour = hour,
                        within = java.time.LocalTime.of(6, 0) to java.time.LocalTime.of(20, 0),
                    )
            }
        }

        // What he usually does next, from his own sessions: a prediction is worth something only as an offer
        // (2026-10-09, Brian: "what's the purpose of prediction if it can't tell me what I want to do before I say it").
        // A prediction on probation (wrong three times running, M2) offers nothing.
        val usually = ctx.nextActivity?.takeIf { it.confidence >= 0.35 && PredictionKind.ACTIVITY !in ctx.probation }?.token?.uppercase().orEmpty()

        // 2. Gym: offered on a free afternoon once two days have gone by without it (2026-10-09, Brian twice:
        // "still no gym today"), at the hour his record says, else late afternoon. Never on a day his rules
        // keep free of it, never where the place forbids it. A tap puts it in; nothing is put in without one.
        val gym = ctx.gymHabit
        // Not on a day his rules keep free of it, not over a gym block, and not while he is at the gym already
        // (2026-10-10 simulation: ten minutes into his session, "Gym" was offered).
        val noGymToday = ctx.routine.dayRules[now.dayOfWeek]?.noGym == true || ctx.routineToday.any { it.key == "gym" || (it.key.startsWith("habit:") && Regex("""(?i)\b(gym|workout|training)\b""").containsMatchIn(it.title)) } || PlaceCapabilities.samePlace(ctx.place, "GYM")
        val sinceGym = extra.lastGym?.let { java.time.temporal.ChronoUnit.DAYS.between(it, now.toLocalDate()) }
        // The offer is a trip to the gym: what matters is that nothing holds him (a class, church), not whether his
        // current place "allows" gym — home never does, so until 2026-10-10 the gym was never offered from home,
        // the only place he decides from ("five days, no mention of it").
        // A very short night (LifeSignals, 2026-11-15) takes the gym off the day: training on under 4h30 of sleep is the
        // injury and the skipped class tomorrow; a walk is offered in its place below.
        val tooTired = ctx.life.veryShortNight
        // Only for someone who goes to a gym at all: a habit, a visit on record, or gym days in his routine (2026-12-01,
        // fresh-phone run: a stranger was offered "Gym · no gym on record yet" every afternoon).
        val hasGym = gym != null || extra.lastGym != null || ctx.routine.gymDays.isNotEmpty() || ctx.routine.gymCycle.isNotEmpty() || ctx.routine.gymOpen.isNotEmpty() || ctx.routine.gymStart != null
        if (hasGym && !noGymToday && !tooTired && (sinceGym == null || sinceGym >= 2) && ctx.situation?.occupiedBy == null) {
            val rate = gym?.let { it.started.toDouble() / it.decided.coerceAtLeast(1) } ?: 0.0
            val mins = (gym?.durationMinutes?.toLong() ?: 60L).coerceIn(40L, 90L)
            val why =
                listOfNotNull(
                    when {
                        sinceGym == null -> if (gym == null) "no gym on record yet" else null
                        sinceGym >= 7 -> "no gym in $sinceGym days"
                        else -> "no gym since ${extra.lastGym?.dayOfWeek?.name?.take(3)?.lowercase()?.replaceFirstChar { it.uppercase() }}"
                    },
                    gym?.takeIf { it.decided > 0 }?.let { "you went ${it.started} of ${it.decided} times" },
                    "it is usually what you do next".takeIf { "GYM" in usually },
                ).joinToString(" · ")
            val score = 0.5 + rate * 0.2 + (if ("GYM" in usually) 0.2 else 0.0)
            // His gym's hours that day, as he wrote them in How I Live (2026-10-10: "9am to 1pm on Saturdays, yet I'm
            // recommended 5pm"): the offer falls inside them or is not made. Else his own hour, else late afternoon.
            // An opening he has not said: not offered before five, a floor here and not his gym's hour.
            val open = ctx.routine.gymOpen[now.dayOfWeek]?.let { (a, b) -> (if (a == com.jarvis.app.sensors.RoutineForm.UNSAID) java.time.LocalTime.of(5, 0) else a) to b }
            val learned = gym?.usualWindow?.first?.hour ?: gym?.bestHour
            candidates +=
                if (open != null) Candidate("gym", "Gym", "GYM", mins, score, why, null, preferredHour = learned?.takeIf { it in open.first.hour until open.second.hour }, within = open)
                // No hours of his: an afternoon, and over by 20:00 — never "Gym 21:15" (2026-10-10 simulation).
                else Candidate("gym", "Gym", "GYM", mins, score, why, null, afterHour = 15, preferredHour = learned ?: 17, within = java.time.LocalTime.of(6, 0) to java.time.LocalTime.of(20, 0))
        }

        // 3. Out of the house: home most of the day, or few steps by the afternoon, and dry — a walk.
        val steps = extra.steps
        if (dry && (housebound || tooTired || (steps != null && steps < 3_000 && now.hour >= 14))) {
            val why = listOfNotNull(ctx.life.sleptMin?.takeIf { tooTired }?.let { "short night, so a walk not the gym" }, homeHours?.takeIf { housebound }?.let { "home $it h" }, steps?.let { "%,d steps so far".format(it) }).joinToString(" · ")
            candidates += Candidate("walk", "Walk 30 min", null, 30, if (housebound) 0.5 else 0.4, why, null, afterHour = if (housebound) 10 else 15)
        }

        // 4. Where he usually goes next, when that is not home and he is: "the library about now".
        // Only a guess about this part of the day, from a predictor that has earned it: the place guess was right
        // 32 times in 109 on his phone (2026-10-09), and "about now" rested on all his moves at any hour.
        val placeTrusted = ctx.predictionAccuracy.firstOrNull { it.kind == PredictionKind.PLACE }?.let { it.total < 20 || it.rate >= 0.5 } ?: true
        // Thin money (LifeSignals): no trip offered to a place where money goes (the market, town, eating out).
        ctx.nextPlace?.takeIf { !(ctx.life.lowMoney && LifeSignals.spendy(it.place)) }?.takeIf { it.when_ != null && placeTrusted && PredictionKind.PLACE !in ctx.probation && it.confidence >= 0.4 && !PlaceCapabilities.samePlace(it.place, "HOME") && PlaceCapabilities.samePlace(ctx.place, "HOME") }?.let { p ->
            val name = p.place.lowercase().replace('_', ' ')
            if (candidates.none { c -> c.place?.let { PlaceCapabilities.samePlace(it, p.place) } == true }) {
                candidates += Candidate("place", "Off to the $name", p.place, 60, 0.35 + p.confidence * 0.2, "you often go ${p.when_} (${(p.confidence * 100).toInt()}%)", p.place.lowercase())
            }
        }

        // 5. An errand, when he will be out anyway or has a long free stretch.
        extra.errands.firstOrNull()?.let { (title, place) ->
            candidates += Candidate("errand", title.replaceFirstChar { it.uppercase() }, place, 30, 0.35, if (place != null) "on your errands" else "an errand open", title.lowercase())
        }

        // Greedy: best first, each into the best free stretch it fits, never two in one stretch's same minutes.
        val taken = mutableListOf<Pair<ZonedDateTime, ZonedDateTime>>()
        val out = mutableListOf<Suggestion>()
        // His answers to past offers (M3): the band he takes a kind in is tried first; a band he keeps
        // declining it in is not offered at all.
        val dayType = OfferLearning.dayType(now.toLocalDate(), ctx.slots)
        for (raw in candidates.sortedByDescending { it.score }) {
            val id = "${raw.kind}:${raw.tag ?: raw.title}:${now.toLocalDate()}"
            if (id in extra.decided) continue
            if (HomeWhy.holds(extra.homeWhy, raw.kind, now.toInstant().toEpochMilli())) continue
            val learnedHour = extra.learned.preferredHour(raw.kind, dayType)?.takeIf { raw.preferredHour == null || raw.kind == "gym" || raw.kind == "walk" }
            val c = if (learnedHour != null) raw.copy(preferredHour = learnedHour, afterHour = null, why = listOf(raw.why, "the time you usually take it").filter { it.isNotBlank() }.joinToString(" · ")) else raw
            val slot = place(c, free, taken, ctx.place) ?: continue
            if (extra.learned.avoid(c.kind, dayType, slot.first.hour)) continue
            taken += slot
            out += Suggestion(id, c.kind, c.title, c.place, slot.first, slot.second, c.why, c.score)
            if (out.size >= MAX) break
        }
        return out.sortedBy { it.start }
    }

    private data class Candidate(
        val kind: String,
        val title: String,
        val place: String?,
        val minutes: Long,
        val score: Double,
        val why: String,
        val tag: String?,
        val afterHour: Int? = null,
        val preferredHour: Int? = null,
        /** Hours it must fall within, when the place keeps hours (the gym on a Saturday, 09:00–13:00). */
        val within: Pair<java.time.LocalTime, java.time.LocalTime>? = null,
    )

    /** The slot for [c]: in the first free stretch it fits (or its preferred hour), clear of what is already taken. */
    private fun place(c: Candidate, free: List<Advisor.Window>, taken: List<Pair<ZonedDateTime, ZonedDateTime>>, here: String?): Pair<ZonedDateTime, ZonedDateTime>? {
        // Going somewhere costs the walk there: a library sitting starts a quarter of an hour into the stretch.
        val lead = if (c.place != null && !PlaceCapabilities.samePlace(c.place, here)) 15L else 0L
        for (w0 in free) {
            val w =
                c.within?.let { (a, b) ->
                    val day = w0.start.toLocalDate()
                    Advisor.Window(maxOf(w0.start, day.atTime(a).atZone(w0.start.zone)), minOf(w0.end, day.atTime(b).atZone(w0.start.zone)))
                } ?: w0
            if (!w.end.isAfter(w.start)) continue
            var start = w.start.plusMinutes(lead)
            c.afterHour?.let { h -> if (start.hour < h) start = start.toLocalDate().atTime(h, 0).atZone(start.zone) }
            c.preferredHour?.let { h ->
                val at = start.toLocalDate().atTime(h, 0).atZone(start.zone)
                if (at.isAfter(start) && at.plusMinutes(c.minutes) <= w.end) start = at
            }
            // Round to the next quarter hour: 14:07 reads worse than 14:15.
            start = start.plusMinutes(((15 - start.minute % 15) % 15).toLong()).withSecond(0).withNano(0)
            for (t in taken.sortedBy { it.first }) if (start < t.second && start.plusMinutes(c.minutes) > t.first) start = t.second
            val end = start.plusMinutes(c.minutes)
            if (end <= w.end) return start to end
        }
        return null
    }

    /** He studies at the library: his record of sittings says so, or it is where he goes next from here. */
    fun studiesAtLibrary(ctx: JarvisContext): Boolean {
        val sat = ctx.sessions.filter { it.kind == SessionKind.STUDY }
        if (sat.isNotEmpty() && sat.count { StudyPlaces.isStudy(it.place) } * 2 >= sat.size) return true
        return PredictionKind.PLACE !in ctx.probation && ctx.nextPlace?.place == "LIBRARY" && ctx.nextPlace.confidence >= 0.3
    }

    /** "Free till 17:40": the stretch he is in now, said short. */
    fun freeLine(windows: List<Advisor.Window>, now: ZonedDateTime): String? {
        val w = windows.firstOrNull { !it.start.isAfter(now.plusMinutes(5)) && it.end.isAfter(now) } ?: return null
        if (Duration.between(now, w.end).toMinutes() < 30) return null
        return "Free till %02d:%02d".format(w.end.hour, w.end.minute)
    }

    // --- what he took: a block in his day ---------------------------------------------------------

    @Serializable
    data class Pick(val id: String, val kind: String, val title: String, val place: String? = null, val startMs: Long, val endMs: Long)

    private const val PREFS = "jarvis_picks"
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Pick.serializer())

    fun picks(context: Context, day: LocalDate): List<Pick> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(day.toString(), null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    /** What he took or turned down today: neither is offered again. */
    fun decided(context: Context, day: LocalDate): Set<String> =
        picks(context, day).map { it.id }.toSet() + context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("no:$day", emptySet()).orEmpty()

    fun take(context: Context, s: Suggestion) {
        val day = s.start.toLocalDate()
        // A sitting he took counts in his December plan, so the next day picks another unit.
        if (s.kind == "study") s.id.split(':').getOrNull(1)?.takeIf { Regex("""^[A-Z]{3,4} \d{3}$""").matches(it) }?.let { runCatching { StudyPlan.record(context, it, day) } }
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = picks(context, day).filterNot { it.id == s.id } + Pick(s.id, s.kind, s.title, s.place, s.start.toInstant().toEpochMilli(), s.end.toInstant().toEpochMilli())
        val e = p.edit()
        // Only the last few days are worth keeping.
        p.all.keys.filter { k -> runCatching { LocalDate.parse(k.removePrefix("no:")) }.getOrNull()?.isBefore(day.minusDays(3)) == true }.forEach { e.remove(it) }
        e.putString(day.toString(), json.encodeToString(ser, list)).apply()
    }

    /** The plan key a pick shows under ([asItems]). */
    fun keyOf(p: Pick): String = "pick:${p.kind}:${p.title.lowercase().replace(' ', '_')}"

    /** Pure: [p] starting at [startMs], the same length. */
    fun shifted(p: Pick, startMs: Long): Pick = p.copy(startMs = startMs, endMs = startMs + (p.endMs - p.startMs))

    /**
     * A taken offer he moved (2026-10-27, device audit D1/D2): the pick itself takes the new time, so its end, the day's
     * plan and a rebuild after a restart all agree. Until now a move was only an overlay on the plan, and the pick and its
     * reminder kept the old time: Gym showed at 16:00 and 17:00, and a restart re-armed 17:00. Returns (before, after),
     * or null when no pick has that key on [day].
     */
    fun movePick(context: Context, day: LocalDate, key: String, startMs: Long): Pair<Pick, Pick>? {
        val list = picks(context, day)
        val old = list.firstOrNull { keyOf(it) == key } ?: return null
        val moved = shifted(old, startMs)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(day.toString(), json.encodeToString(ser, list.map { if (it === old) moved else it })).apply()
        return old to moved
    }

    /** The pick a reminder was made for (its words, within a minute of its start), if any. */
    fun pickFor(picks: List<Pick>, r: com.jarvis.app.data.local.ReminderEventEntity): Pick? = picks.firstOrNull { madeFor(r, it.title, it.startMs) }

    /** A taken offer handed back (its ring cancelled): no longer in his day, and free to be offered again at another time. */
    fun untake(context: Context, day: LocalDate, id: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(day.toString(), json.encodeToString(ser, picks(context, day).filterNot { it.id == id })).apply()
    }

    fun decline(context: Context, id: String, day: LocalDate) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putStringSet("no:$day", p.getStringSet("no:$day", emptySet()).orEmpty() + id).apply()
    }

    /**
     * The taken offers still worth a place in the day (2026-10-09, his Friday: "Off to the library", taken for
     * 10:15, was chased to 20:57 and shown as NOW while he sat at home, and the library sitting to 21:57). A
     * taken offer is a moment, not a chore: it keeps its own time, ends when its time is over, and a trip to a
     * place is done the moment he is there. Nothing here is moved by the replan ([AdaptivePlan] leaves picks be).
     */
    fun live(picks: List<Pick>, nowMs: Long, place: String?): List<Pick> =
        picks.filter { p -> nowMs < p.endMs && !(p.kind == "place" && PlaceCapabilities.samePlace(p.place, place)) }

    /**
     * The reminder made when he took [p] (its words, at its start — InterventionNotifier): one thing, said once.
     * Until 2026-10-10 the day showed both, "Gym · gym" and "Gym", and kept the reminder after he had been.
     */
    fun madeFor(r: com.jarvis.app.data.local.ReminderEventEntity, title: String, startMs: Long): Boolean =
        r.kind == "reminder" && kotlin.math.abs(r.fireAt - startMs) < 60_000L &&
            com.jarvis.app.notifications.LocalReminders.displayTitle(r.title).substringBefore(" · ").equals(title, ignoreCase = true)

    /** Reminders still ahead for a taken offer that is over — done, or he is already there. */
    fun orphans(reminders: List<com.jarvis.app.data.local.ReminderEventEntity>, taken: List<Pick>, live: List<RoutineItem>, nowMs: Long): List<com.jarvis.app.data.local.ReminderEventEntity> =
        taken.filter { p -> live.none { it.key.startsWith("pick:${p.kind}:") && it.title == p.title } }
            .flatMap { p -> reminders.filter { r -> r.fireAt > nowMs && madeFor(r, p.title, p.startMs) } }

    /** Today's taken suggestions as plan blocks, at the time he took them for. */
    fun asItems(picks: List<Pick>, zone: java.time.ZoneId): List<RoutineItem> =
        picks.map { p ->
            RoutineItem(
                key = keyOf(p),
                title = p.title,
                start = java.time.Instant.ofEpochMilli(p.startMs).atZone(zone),
                end = java.time.Instant.ofEpochMilli(p.endMs).atZone(zone),
                place = p.place,
                note = "you took this",
            )
        }
}
