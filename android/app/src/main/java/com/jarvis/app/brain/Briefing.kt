package com.jarvis.app.brain

import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

/**
 * What Jarvis says out loud (2026-09-25: "make him more like fictional Jarvis" —
 * before the GPU, a voice). Fixed templates over the one context, no model: the
 * same day always sounds the same, and nothing is said that the phone did not
 * measure or the timetable does not hold. Written to be heard, not read: times
 * as "4 pm", codes letter by letter, money in shillings, a fact then its
 * consequence, and "sir", because that is how he is spoken to.
 */
object Briefing {
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

    /** After the wake alarm: the day ahead in a breath. */
    fun morning(ctx: JarvisContext): String = assemble(ctx, morningBody(ctx))

    /**
     * The brief around [body] (the day's facts, in the template's words or the model's): the greeting and the time, the
     * night, then [body], then what changes by the minute — the weather and the battery — always the code's own.
     */
    fun assemble(ctx: JarvisContext, body: String): String {
        val lines = mutableListOf(opening(ctx))
        sleep(ctx)?.let { lines += it }
        if (body.isNotBlank()) lines += body
        // The day's weather, said (2026-10-19): only from a forecast of the last six hours.
        ctx.weather?.takeIf { ctx.now.toInstant().toEpochMilli() - it.at in 0..6 * 60 * 60_000L }?.todayLine()?.let { lines += speakable("$it.") }
        battery(ctx, morning = true)?.let { lines += it }
        return lines.joinToString(" ")
    }

    /** "Good morning, sir. It's 6:32 am, Tuesday 6 October." — said by code, so the time is always the moment's. */
    fun opening(ctx: JarvisContext): String = "Good morning, sir. It's ${spokenTime(ctx.now.toLocalTime())}, ${ctx.now.format(DAY)}."

    /**
     * The day's facts that hold from before dawn to his alarm — his classes, tests coming, his money — and that
     * [com.jarvis.app.ai.BriefWriter] may say in its own words, nothing more. The night, the weather and the battery change
     * by the minute and are always said by [assemble].
     */
    fun morningBody(ctx: JarvisContext): String {
        val lines = mutableListOf<String>()
        lines += day(ctx)
        tests(ctx)?.let { lines += it }
        money(ctx)?.let { lines += it }
        // What Skye recommends (2026-11-03): the coach's lines, facts and all, for the writer to say in its own words.
        // Not the "still up" lines: their wake moves with the clock, and the brief is for the morning.
        lines += ctx.coach.filterNot { it.startsWith("No sleep yet") || it.startsWith("Still up") }.take(3)
        return lines.joinToString(" ")
    }

    /** When he asks ("status", or a hold on the ring): where things stand, now. */
    fun status(ctx: JarvisContext): String {
        val lines = mutableListOf("It's ${spokenTime(ctx.now.toLocalTime())}.")
        lines += next(ctx)
        battery(ctx, morning = false)?.let { lines += it }
        money(ctx)?.let { lines += it }
        return lines.joinToString(" ")
    }

    /** An alert, spoken in his earbuds: the title, then what it asks. */
    fun alert(title: String, body: String): String = listOf(title.trimEnd('.') + ".", body).filter { it.isNotBlank() }.joinToString(" ").let { speakable(it) }

    // --- the pieces -----------------------------------------------------------------------

    private fun today(ctx: JarvisContext) =
        ClassChanges.apply(ctx.slots, ctx.now.toLocalDate(), ctx.changes)
            .filter { it.weekday == ctx.now.dayOfWeek.value - 1 }
            .mapNotNull { s -> runCatching { LocalTime.parse(s.startTime) }.getOrNull()?.let { it to s } }
            .sortedBy { it.first }

    private fun day(ctx: JarvisContext): String {
        val ahead = today(ctx).filter { (start, _) -> start.isAfter(ctx.now.toLocalTime().minusMinutes(30)) }
        // A chat's event or his weekly block is not a class (2026-11-04: tonight's Rotaract, "We've got you covered", was
        // said as "One class today").
        val (others, classes) = ahead.partition { (_, s) -> s.id.startsWith("event:") || s.id.startsWith("weekly:") }
        val also = others.joinToString(" ") { (start, s) -> "${s.courseCode} at ${spokenTime(start)}" + (s.venue?.let { " in ${code(it)}" } ?: "") + "." }
        if (classes.isEmpty()) return "No classes today." + if (also.isBlank()) "" else " $also"
        val said = classes.joinToString(", then ") { (start, s) -> "${code(s.courseCode)} at ${spokenTime(start)}" + (s.venue?.let { " in ${code(it)}" } ?: "") }
        val count = if (classes.size == 1) "One class today" else "${classes.size} classes today"
        val leave = ctx.nextClass?.takeIf { it.leaveAt.isAfter(ctx.now) && it.code == classes.first().second.courseCode }?.let { " Leave by ${spokenTime(it.leaveAt.toLocalTime())} for the first." } ?: ""
        return "$count: $said.$leave" + if (also.isBlank()) "" else " $also"
    }

    private fun next(ctx: JarvisContext): String {
        val c = ctx.nextClass
        return when {
            c == null -> "Nothing on the timetable ahead."
            c.state == ClassState.IN_CLASS -> "You're in ${code(c.code)} until ${spokenTime(c.end.toLocalTime())}."
            c.start.isAfter(ctx.now) -> {
                val mins = java.time.Duration.between(ctx.now, c.leaveAt).toMinutes()
                val leave = if (mins > 0) " Leave by ${spokenTime(c.leaveAt.toLocalTime())}, in $mins minutes." else " You should be on your way."
                "Next, ${code(c.code)} at ${spokenTime(c.start.toLocalTime())}" + (c.venue?.let { " in ${code(it)}" } ?: "") + "." + leave
            }
            else -> "Nothing more on the timetable today."
        }
    }

    private fun tests(ctx: JarvisContext): String? {
        val soon =
            ctx.deadlines
                .filter { WatchFace.isTest(it.kind) }
                .mapNotNull { a -> runCatching { java.time.LocalDate.parse(a.assessmentDate) }.getOrNull()?.let { it to a } }
                .filter { (d, _) -> !d.isBefore(ctx.now.toLocalDate()) && !d.isAfter(ctx.now.toLocalDate().plusDays(3)) }
                .sortedBy { it.first }
        if (soon.isEmpty()) return null
        return soon.joinToString(" ") { (d, a) ->
            val whenSaid =
                when (d) {
                    ctx.now.toLocalDate() -> "today"
                    ctx.now.toLocalDate().plusDays(1) -> "tomorrow"
                    else -> "on ${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)}"
                }
            "${a.kind.uppercase().let { if (it == "CAT") "C A T" else it.lowercase() }} in ${code(a.courseCode)} $whenSaid."
        }
    }

    private fun battery(ctx: JarvisContext, morning: Boolean): String? {
        val b = ctx.battery ?: return null
        return when {
            b.charging -> null
            b.pct <= 20 -> "Phone at ${b.pct} percent. Charge it before you go."
            morning && b.pct < 50 -> "Phone at ${b.pct} percent; worth charging while you get ready."
            else -> null
        }
    }

    private fun money(ctx: JarvisContext): String? {
        val r = ctx.money?.runway ?: return null
        if (r.haveKes <= 0 || r.days.isInfinite()) return null
        val days = floor(r.days).toInt()
        return "${shillings(r.haveKes)} left; about $days ${if (days == 1) "day" else "days"} at your usual pace."
    }

    private fun sleep(ctx: JarvisContext): String? {
        val night =
            ctx.sessions
                .filter { it.kind == SessionKind.SLEEP && it.end != null }
                .maxByOrNull { it.end!! }
                ?.takeIf { ctx.now.toInstant().toEpochMilli() - it.end!! < 3 * 60 * 60_000L } ?: return null
        val minutes = ((night.end!! - night.start) / 60_000L).toInt()
        if (minutes < 60) return null
        val h = minutes / 60
        val m = minutes % 60
        return "You slept $h ${if (h == 1) "hour" else "hours"}" + (if (m >= 5) " $m." else ".")
    }

    // --- said, not read ------------------------------------------------------------------

    /** "4 pm", "7:40 am", "midday". */
    fun spokenTime(t: LocalTime): String {
        if (t.hour == 12 && t.minute == 0) return "midday"
        val h = if (t.hour % 12 == 0) 12 else t.hour % 12
        val suffix = if (t.hour < 12) "am" else "pm"
        return if (t.minute == 0) "$h $suffix" else "$h:${"%02d".format(t.minute)} $suffix"
    }

    /**
     * "COSC 461" → "C O S C 4 61", "SGT1" → "S G T 1", "B01A" → "B oh 1 A": the letters one by one, the number as people
     * say a unit or a room (2026-10-22, Brian: "the voice is too robotic" — every digit spelled out was half of it).
     */
    fun code(raw: String): String {
        val s = raw.trim().uppercase().replace('_', ' ')
        if (!s.any { it.isDigit() }) return raw.trim()
        return s.split(' ').filter { it.isNotBlank() }.joinToString(" ") { part ->
            Regex("""[A-Z]+|\d+|[^A-Z\d]+""").findAll(part).joinToString(" ") { m ->
                val run = m.value
                when {
                    run[0].isLetter() -> run.toCharArray().joinToString(" ")
                    run[0].isDigit() -> number(run)
                    else -> run
                }
            }
        }
    }

    /** "461" → "4 61" (four sixty-one), "403" → "4 oh 3", "01" → "oh 1", "12" stays: a code's number, said. */
    private fun number(d: String): String =
        when {
            d.length == 3 -> d[0] + " " + if (d[1] == '0') "oh ${d[2]}" else d.substring(1)
            d.length == 2 && d[0] == '0' -> "oh ${d[1]}"
            else -> d
        }

    /** "KSh 1,240" → "1,240 shillings". */
    fun shillings(kes: Double): String = "%,d shillings".format(Locale.ENGLISH, kes.toLong())

    /** A line written for the screen, said as well as it can be: unit codes letter by letter, "KSh" as shillings. */
    fun speakable(text: String): String =
        text.replace(Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")) { m -> spokenTime(LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())) }
            .replace(Regex("""\b([A-Z]{2,5})\s?-?\s?(\d{1,4}[A-Z]?)\b""")) { m -> code(m.value) }
            .replace(Regex("""KSh\s?([\d,]+)""")) { m -> "${m.groupValues[1]} shillings" }
            .replace(" · ", ", ")
            .replace(" — ", ", ")
}
