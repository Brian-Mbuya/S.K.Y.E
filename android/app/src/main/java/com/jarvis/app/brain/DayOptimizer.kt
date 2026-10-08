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
        /** What it is, for the planner: "study", "gym", "walk", "errand". */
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
    )

    fun suggest(ctx: JarvisContext, windows: List<Advisor.Window> = Advisor.freeWindows(ctx), extra: Inputs = Inputs()): List<Suggestion> {
        val now = ctx.now
        val free = windows.filter { it.minutes >= MIN_WINDOW_MIN && it.end.isAfter(now) }.map { w -> Advisor.Window(maxOf(w.start, now.plusMinutes(5)), w.end) }
        if (free.isEmpty()) return emptyList()
        val candidates = mutableListOf<Candidate>()

        // 1. Study: the coursework soonest due, where he really studies, for as long as he really sits.
        val work = Advisor.urgentWork(ctx)
        val planned = ctx.routineToday.any { it.key == "revision" && it.end?.isAfter(now) == true }
        if (work != null && !planned && ctx.situation?.forbids(Doing.STUDY) != true) {
            val (label, days) = work
            val unit = Regex("""^[A-Z]{3,4} \d{3}""").find(label)?.value ?: label.take(20)
            val urgency = when {
                days < 0 -> 0.95
                days <= 2 -> 0.95
                days <= 7 -> 0.85
                days <= 21 -> 0.7
                else -> 0.6 // open, no date: still worth a sitting
            }
            val library = studiesAtLibrary(ctx)
            val sit = (ctx.revisionHabit?.durationMinutes?.toLong() ?: 90L).coerceIn(60L, 150L)
            val due = when {
                days < 0 -> "overdue"
                days == 0L -> "due today"
                days == 1L -> "due tomorrow"
                days <= 21 -> "due in $days days"
                else -> "no date yet"
            }
            candidates += Candidate("study", "Revise $unit", if (library) "LIBRARY" else null, sit, urgency, listOfNotNull(due, if (library) "you study best at the library" else null).joinToString(" · "), unit)
        }

        // 2. Gym: only on his own record (he started it before), never on a day his rules keep free of it.
        val gym = ctx.gymHabit
        val noGymToday = ctx.routine.dayRules[now.dayOfWeek]?.noGym == true || ctx.routineToday.any { it.key == "gym" }
        if (gym != null && gym.started >= 3 && !noGymToday && ctx.situation?.forbids(Doing.GYM) != true) {
            val rate = gym.started.toDouble() / gym.decided.coerceAtLeast(1)
            val mins = (gym.durationMinutes?.toLong() ?: 60L).coerceIn(40L, 90L)
            candidates += Candidate("gym", "Gym", "GYM", mins, 0.45 + rate * 0.2, "you went ${gym.started} of ${gym.decided} times", null, afterHour = 15, preferredHour = gym.usualWindow?.first?.hour ?: gym.bestHour)
        }

        // 3. A walk, when the day has had few steps and it is dry.
        val steps = extra.steps
        if (steps != null && steps < 3_000 && now.hour >= 14 && (extra.rainNext3h ?: 0) < 50) {
            candidates += Candidate("walk", "Walk 20 min", null, 20, 0.4, "%,d steps so far".format(steps), null, afterHour = 15)
        }

        // 4. An errand, when he will be out anyway or has a long free stretch.
        extra.errands.firstOrNull()?.let { (title, place) ->
            candidates += Candidate("errand", title.replaceFirstChar { it.uppercase() }, place, 30, 0.35, place?.let { "at the ${it.lowercase().replace('_', ' ')}" } ?: "an errand open", title.lowercase())
        }

        // Greedy: best first, each into the best free stretch it fits, never two in one stretch's same minutes.
        val taken = mutableListOf<Pair<ZonedDateTime, ZonedDateTime>>()
        val out = mutableListOf<Suggestion>()
        for (c in candidates.sortedByDescending { it.score }) {
            val id = "${c.kind}:${c.tag ?: c.title}:${now.toLocalDate()}"
            if (id in extra.decided) continue
            val slot = place(c, free, taken, ctx.place) ?: continue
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
    )

    /** The slot for [c]: in the first free stretch it fits (or its preferred hour), clear of what is already taken. */
    private fun place(c: Candidate, free: List<Advisor.Window>, taken: List<Pair<ZonedDateTime, ZonedDateTime>>, here: String?): Pair<ZonedDateTime, ZonedDateTime>? {
        // Going somewhere costs the walk there: a library sitting starts a quarter of an hour into the stretch.
        val lead = if (c.place != null && !PlaceCapabilities.samePlace(c.place, here)) 15L else 0L
        for (w in free) {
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
        if (sat.isNotEmpty() && sat.count { it.place == "LIBRARY" } * 2 >= sat.size) return true
        return ctx.nextPlace?.place == "LIBRARY" && ctx.nextPlace.confidence >= 0.3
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
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = picks(context, day).filterNot { it.id == s.id } + Pick(s.id, s.kind, s.title, s.place, s.start.toInstant().toEpochMilli(), s.end.toInstant().toEpochMilli())
        val e = p.edit()
        // Only the last few days are worth keeping.
        p.all.keys.filter { k -> runCatching { LocalDate.parse(k.removePrefix("no:")) }.getOrNull()?.isBefore(day.minusDays(3)) == true }.forEach { e.remove(it) }
        e.putString(day.toString(), json.encodeToString(ser, list)).apply()
    }

    fun decline(context: Context, id: String, day: LocalDate) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putStringSet("no:$day", p.getStringSet("no:$day", emptySet()).orEmpty() + id).apply()
    }

    /** Today's taken suggestions as plan blocks: flexible, so they move when the day moves. */
    fun asItems(picks: List<Pick>, zone: java.time.ZoneId): List<RoutineItem> =
        picks.map { p ->
            RoutineItem(
                key = "pick:${p.kind}:${p.title.lowercase().replace(' ', '_')}",
                title = p.title,
                start = java.time.Instant.ofEpochMilli(p.startMs).atZone(zone),
                end = java.time.Instant.ofEpochMilli(p.endMs).atZone(zone),
                place = p.place,
                note = "you took this",
            )
        }
}
