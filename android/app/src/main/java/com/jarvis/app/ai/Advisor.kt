package com.jarvis.app.ai

import com.jarvis.app.brain.CalendarEvents
import com.jarvis.app.brain.Doing
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.PlaceCapabilities
import com.jarvis.app.brain.ScheduleEngine
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * The reasoning, done in code so the small model only has to choose and say it (2026-10-08,
 * Brian: "you can help the model since you're definitely smarter"). A 0.6B model cannot weigh a
 * CAT in two days against a short night and a free hour; Jarvis can, exactly, every time. So for
 * "what should I do", "should I gym or revise", "when am I free", "can I afford 800" the options
 * are worked out here — each with its reason — and handed to the model already ranked.
 */
object Advisor {
    data class Window(val start: ZonedDateTime, val end: ZonedDateTime) {
        val minutes: Long get() = Duration.between(start, end).toMinutes()
    }

    /** One worked-out option: what, why, and how strongly Jarvis favours it. */
    data class Option(val what: String, val why: String, val score: Double)

    // --- free time -------------------------------------------------------------------------

    /** The free stretches between now and tonight's bed (or 23:00), around everything that holds the clock. */
    fun freeWindows(ctx: JarvisContext): List<Window> {
        val now = ctx.now
        val endTime = ctx.bedtime?.takeIf { it.isAfter(LocalTime.of(18, 0)) } ?: LocalTime.of(23, 0)
        val end = now.toLocalDate().atTime(endTime).atZone(now.zone)
        if (!end.isAfter(now)) return emptyList()
        val busy = mutableListOf<Pair<ZonedDateTime, ZonedDateTime>>()
        // The plan's blocks that hold time (not sleep, which is the end itself, and not free revision — that is what we are placing).
        ctx.routineToday.filter { it.key !in setOf("sleep", "revision") }.forEach { busy += it.start to (it.end ?: it.start.plusMinutes(30)) }
        runCatching { ScheduleEngine.today(ctx.slots, now) }.getOrDefault(emptyList()).forEach { busy += it.start to it.end }
        CalendarEvents.busyByDay(ctx.calendar, now.zone)[now.toLocalDate()].orEmpty().forEach { (s, e) -> busy += now.toLocalDate().atTime(s).atZone(now.zone) to now.toLocalDate().atTime(e).atZone(now.zone) }
        ctx.reminders.filter { it.kind == "reminder" }.forEach { r ->
            val at = Instant.ofEpochMilli(r.fireAt).atZone(now.zone)
            busy += at to at.plusMinutes(com.jarvis.app.brain.MeetingLength.minutes(r.title, r.body))
        }
        ctx.situation?.commitment?.let { busy += it.start to it.end }
        // At the library or Hillside he is studying: the next hour is his sitting, not free time (2026-10-13). Read
        // again each tick, so it lasts as long as he stays.
        if (com.jarvis.app.brain.StudyPlaces.isStudy(ctx.place)) busy += now to now.plusMinutes(60)
        val out = mutableListOf<Window>()
        var cursor = now
        for ((s, e) in busy.filter { it.second.isAfter(now) && it.first.isBefore(end) }.sortedBy { it.first }) {
            if (s.isAfter(cursor) && Duration.between(cursor, s).toMinutes() >= 20) out += Window(cursor, minOf(s, end))
            if (e.isAfter(cursor)) cursor = e
        }
        if (end.isAfter(cursor) && Duration.between(cursor, end).toMinutes() >= 20) out += Window(cursor, end)
        return out
    }

    // --- what should I do ---------------------------------------------------------------------

    /** The options for now, best first. Every one carries the fact behind it. */
    fun options(ctx: JarvisContext): List<Option> {
        val now = ctx.now
        val out = mutableListOf<Option>()
        val free = freeWindows(ctx)
        val nowFree = free.firstOrNull { !it.start.isAfter(now.plusMinutes(5)) }
        val s = ctx.situation

        s?.occupiedBy?.let { out += Option("Carry on — $it", "that is what holds you now", 0.95) }

        ctx.nextClass?.let { c ->
            val leave = c.start.minusMinutes((c.travel.minutes + c.marginMinutes).toLong())
            val mins = ChronoUnit.MINUTES.between(now, leave)
            if (mins in -5..60) out += Option("Get ready for ${c.code} — leave by ${hm(leave)}", "it starts at ${hm(c.start)}${c.venue?.let { " in $it" } ?: ""}", 0.9 - mins / 600.0)
        }

        // Sleep: past his bed, or a short last night and the evening is late.
        val bed = ctx.bedtime
        val lastNight = ctx.sleepNights.lastOrNull()
        if (bed != null && pastBed(now, bed)) {
            out += Option("Sleep", "bedtime was ${hm(bed)}" + (lastNight?.let { "; last night was ${it.minutes / 60}h${it.minutes % 60}m" } ?: ""), 0.92)
        }

        // Battery that will not last.
        ctx.battery?.takeIf { it.pct <= 20 && !it.charging }?.let { out += Option("Charge the phone", "it's at ${it.pct}%", 0.6 + (20 - it.pct) / 50.0) }

        // Coursework and revision, by urgency, where he is allowed to study and only with time to do it.
        val studyOk = s?.forbids(Doing.STUDY) != true
        val work = urgentWork(ctx)
        if (work != null) {
            val (label, days) = work
            val why = when {
                days < 0 -> "it was due ${-days} day${if (days == -1L) "" else "s"} ago"
                days == 0L -> "it's due today"
                days == 1L -> "it's due tomorrow"
                else -> "it's due in $days days"
            }
            val room = nowFree?.let { " until ${hm(it.end)} (${it.minutes} min free)" } ?: ""
            when {
                !studyOk -> out += Option("Work on $label once you've left ${s?.placeKind?.lowercase() ?: "here"}", "$why; this isn't a place for study", 0.5)
                nowFree != null && nowFree.minutes >= 40 -> out += Option("Work on $label now$room", why, 0.85 - (days.coerceAtLeast(0) / 20.0))
                free.isNotEmpty() -> out += Option("Work on $label at ${hm(free.first().start)}", "$why; that's your next free stretch", 0.7 - (days.coerceAtLeast(0) / 20.0))
            }
        }
        // The planned revision, when it is now or next.
        ctx.routineToday.firstOrNull { it.key == "revision" && it.end?.isAfter(now) == true }?.let { r ->
            if (studyOk) out += Option("Revision at ${hm(r.start)}${r.note?.let { " ($it)" } ?: ""}", "it's on today's plan", 0.6)
        }

        // Tasks with nothing timed: the oldest open one, in a free stretch.
        ctx.tasks.filter { it.status == "pending" }.minByOrNull { it.seenAt }?.let { t ->
            if (nowFree != null) out += Option("Knock out a task: ${t.title}", "you have ${nowFree.minutes} min free now", 0.4)
        }

        // Money worth a word.
        ctx.money?.let { m ->
            if (m.week.spentKes > m.week.budgetKes) out += Option("Keep spending low today", "you're KSh ${(m.week.spentKes - m.week.budgetKes).toInt()} over this week's budget", 0.35)
        }

        if (nowFree != null && out.none { it.score >= 0.6 }) out += Option("Rest — you're free until ${hm(nowFree.end)}", "nothing is due and nothing is on", 0.3)
        return out.sortedByDescending { it.score }.take(4)
    }

    /** The open coursework or dated assessment most pressing now, as (label, days until due; negative = overdue). */
    fun urgentWork(ctx: JarvisContext): Pair<String, Long>? {
        val today = ctx.now.toLocalDate()
        val dated =
            ctx.deadlines.mapNotNull { d -> runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull()?.let { "${d.courseCode} ${d.title ?: d.kind}" to ChronoUnit.DAYS.between(today, it) } }
                .filter { it.second in -3..21 }
        // Work more than three days overdue is asked about ("Done: …?", CheckIns), not revised for every day: on his
        // phone a CAT due 5 Oct still sent him to "Revise COSC 434" daily on the 13th (2026-10-13).
        val work = ctx.coursework.map { it.title to (it.due?.toLocalDate()?.let { d -> ChronoUnit.DAYS.between(today, d) } ?: 30L) }.filter { it.second >= -3 }
        return (dated + work).minByOrNull { it.second }
    }

    // --- should I A or B -----------------------------------------------------------------------

    private val CHOICE = Regex("""(?i)\b(?:should|shall|do) i\s+(.+?)\s+or\s+(.+?)\s*\??$""")

    /** "should I gym or revise?" → each side scored on the facts, best first; null when the line is not a choice. */
    fun choose(ctx: JarvisContext, question: String): List<Option>? {
        val m = CHOICE.find(question.trim()) ?: return null
        val sides = listOf(m.groupValues[1], m.groupValues[2]).map { it.trim().removePrefix("go to the ").removePrefix("go ").trim() }
        val ranked = sides.map { score(ctx, it) }.sortedByDescending { it.score }
        // Past bedtime, still up: the answer is neither (2026-10-08, asked at 02:00 after three hours in the library).
        val bed = ctx.bedtime
        if (bed != null && pastBed(ctx.now, bed) && ranked.none { Regex("""sleep|rest|bed|nap""").containsMatchIn(it.what.lowercase()) }) {
            val why = "it's past your ${hm(bed)} bedtime" + (ctx.wake?.let { " and you're up at ${hm(it)}" } ?: "")
            return listOf(Option("Neither — sleep", why, 2.0)) + ranked
        }
        return ranked
    }

    private fun score(ctx: JarvisContext, side: String): Option {
        val w = side.lowercase()
        val now = ctx.now
        val s = ctx.situation
        val free = freeWindows(ctx).firstOrNull { !it.start.isAfter(now.plusMinutes(10)) }
        val doing =
            when {
                Regex("""gym|work ?out|lift|run|exercise|train""").containsMatchIn(w) -> Doing.GYM
                Regex("""revis|study|read|cat|assignment|homework|project|work on""").containsMatchIn(w) -> Doing.STUDY
                Regex("""sleep|nap|rest|bed""").containsMatchIn(w) -> Doing.REST
                Regex("""shop|market|town|buy|errand""").containsMatchIn(w) -> Doing.ERRANDS
                Regex("""eat|food|lunch|supper|dinner|breakfast""").containsMatchIn(w) -> Doing.MEAL
                else -> null
            }
        val reasons = mutableListOf<String>()
        var score = 0.5
        if (doing != null && s?.forbids(doing) == true) {
            score -= 0.4
            reasons += "not something to do at ${s.placeKind?.lowercase() ?: "this place"}"
        }
        when (doing) {
            Doing.STUDY -> {
                urgentWork(ctx)?.let { (label, days) ->
                    score += (0.4 - days.coerceAtLeast(0) * 0.05).coerceAtLeast(0.0)
                    reasons += "$label is due ${if (days <= 0) "now" else "in $days day${if (days == 1L) "" else "s"}"}"
                }
                // What the phone already saw him study today counts (the library, study apps).
                studiedMinutes(ctx).takeIf { it >= 60 }?.let { m ->
                    score -= 0.25
                    reasons += "you've already studied ${m / 60}h${m % 60}m today"
                }
            }
            Doing.GYM -> {
                ctx.gymHabit?.bestHour?.let { h -> if (kotlin.math.abs(now.hour - h) <= 1) { score += 0.15; reasons += "you usually train around $h:00" } }
                if (now.hour >= 21) { score -= 0.2; reasons += "it's late for training" }
                if (ctx.gymSession != null) { score -= 0.2; reasons += "you've already been today" }
            }
            Doing.REST -> {
                val bed = ctx.bedtime
                if (bed != null && pastBed(now, bed)) { score += 0.35; reasons += "it's past your ${hm(bed)} bedtime" }
                ctx.sleepNights.lastOrNull()?.takeIf { it.minutes < 360 }?.let { score += 0.2; reasons += "last night was only ${it.minutes / 60}h${it.minutes % 60}m" }
            }
            Doing.ERRANDS, Doing.MEAL -> {
                ctx.money?.takeIf { it.week.spentKes > it.week.budgetKes }?.let { score -= 0.1; reasons += "you're over this week's budget" }
            }
            else -> Unit
        }
        if (free != null && doing != Doing.REST) reasons += "you have ${free.minutes} min free now"
        if (free == null && doing != Doing.REST) { score -= 0.15; reasons += "your time is taken right now" }
        return Option(side, reasons.ifEmpty { listOf("nothing for or against it in what Skye knows") }.joinToString("; "), score)
    }

    // --- answers that need no model --------------------------------------------------------------

    private val FREE_Q = Regex("""(?i)\b(when am i free|am i free|free time|free today|when (?:can|could) i)\b""")
    private val OTHER_DAY = Regex("""(?i)\b(tomorrow|kesho|keshokutwa|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|weekend)\b""")
    private val AFFORD =Regex("""(?i)\bcan i (?:afford|spend|buy)\b.*?(\d[\d,]*)""")

    /** "when am I free" and "can I afford 800" answered exactly; null for anything else. */
    fun direct(ctx: JarvisContext, question: String): String? {
        // "Am I free tomorrow at 2" is about tomorrow: the day's own answer reads it (2026-10-12: it got today's hours).
        if (FREE_Q.containsMatchIn(question) && OTHER_DAY.containsMatchIn(question)) return null
        if (FREE_Q.containsMatchIn(question)) {
            val w = freeWindows(ctx)
            // A time asked about: yes or no, from the same windows.
            val at = com.jarvis.app.capture.CaptureParser.parse(question, ctx.now.toLocalDate())?.time
            if (at != null) {
                val t = ctx.now.toLocalDate().atTime(at).atZone(ctx.now.zone)
                val hit = w.firstOrNull { !t.isBefore(it.start) && t.isBefore(it.end) }
                return if (hit != null) "Yes — free at ${hm(t)} (${hm(hit.start)}–${hm(hit.end)})."
                else "No — ${hm(t)} is taken." + (w.firstOrNull { it.start.isAfter(t) }?.let { " Next free: ${hm(it.start)}–${hm(it.end)}." } ?: "")
            }
            return if (w.isEmpty()) "Nothing free before bed today." else "Free today: " + w.joinToString(", ") { "${hm(it.start)}–${hm(it.end)}" } + "."
        }
        AFFORD.find(question)?.let { m ->
            val amount = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            val money = ctx.money ?: return "I haven't read your M-Pesa yet, so I can't say."
            val have = money.position.effectiveKes ?: money.position.balanceKes ?: return "I don't know your balance yet."
            val after = have - amount
            val runway = money.runway?.perDayKes?.takeIf { it > 0 }
            return buildString {
                append(if (after < 0) "No — you have KSh ${have.toInt()}, that's KSh ${(-after).toInt()} short." else "You can: KSh ${have.toInt()} now, KSh ${after.toInt()} after.")
                if (after >= 0 && runway != null) append(" At your usual KSh ${runway.toInt()} a day that lasts about ${(after / runway).toInt()} days.")
                if (money.week.spentKes + amount > money.week.budgetKes) append(" It takes you over this week's budget.")
            }
        }
        return null
    }

    /** Study the phone saw today (or, after midnight, last evening): the sittings it recorded. */
    fun studiedMinutes(ctx: JarvisContext): Long {
        val since = (if (ctx.now.hour < 5) ctx.now.minusDays(1) else ctx.now).toLocalDate().atStartOfDay(ctx.now.zone).toInstant().toEpochMilli()
        val nowMs = ctx.now.toInstant().toEpochMilli()
        val seen = ctx.sessions.filter { it.kind == com.jarvis.app.brain.SessionKind.STUDY && (it.end ?: nowMs) > since }
            .sumOf { ((it.end ?: nowMs) - maxOf(it.start, since)) / 60_000L }
        val revision = ctx.revision?.seen?.let { s -> ((s.end ?: nowMs) - s.start) / 60_000L } ?: 0L
        return maxOf(seen, revision)
    }

    private fun pastBed(now: ZonedDateTime, bed: LocalTime): Boolean {
        val t = now.toLocalTime()
        return if (bed.isAfter(LocalTime.of(18, 0))) t >= bed || t < LocalTime.of(5, 0) else t >= bed && t < LocalTime.of(5, 0)
    }

    private fun hm(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)

    private fun hm(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)
}
