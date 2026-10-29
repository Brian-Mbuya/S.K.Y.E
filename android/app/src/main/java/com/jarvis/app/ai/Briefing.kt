package com.jarvis.app.ai

import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.MemoryKind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the on-phone model reads before it answers (2026-10-07): Jarvis's picture of his
 * day, in short plain lines, not JSON. A small model reads sentences far better than
 * nested keys, and every line here is something the deterministic brain already knows:
 * the model adds words, never facts.
 *
 * It never leaves the phone, so it may say what the off-phone boundary ([com.jarvis.app.reasoning.Boundary])
 * keeps home: calendar titles, money, steps and sleep. Message text is not here; the model
 * reads that only through the `search_messages` tool, which marks the turn untrusted.
 */
object Briefing {
    private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    /** What a section is about: a question picks the sections it needs, and only those are read. */
    enum class Topic { NOW, NEXT, TODAY, TOMORROW, DEADLINES, TASKS, BODY, MONEY, NOTES, LEARNED, CALENDAR }

    /** Every section there is now, in order of use; a section with nothing to say is left out. */
    fun sections(ctx: JarvisContext, notes: List<String> = emptyList()): LinkedHashMap<Topic, String> {
        val zone = ctx.now.zone
        val out = LinkedHashMap<Topic, String>()
        fun put(t: Topic, s: String?) {
            if (!s.isNullOrBlank()) out[t] = s.trim()
        }
        put(Topic.NOW, section { now(ctx) })
        put(Topic.NEXT, section { next(ctx) })
        put(Topic.TODAY, section { today(ctx, zone) })
        put(Topic.TOMORROW, section { tomorrow(ctx, zone) })
        put(Topic.DEADLINES, section { deadlines(ctx, ctx.now.toLocalDate()) })
        put(Topic.TASKS, section { tasks(ctx) })
        put(Topic.BODY, section { body(ctx) })
        put(Topic.MONEY, section { money(ctx) })
        if (notes.isNotEmpty()) put(Topic.NOTES, "He told you to remember:\n" + notes.takeLast(12).joinToString("\n") { "- $it" })
        put(Topic.LEARNED, section { learned(ctx) })
        put(Topic.CALENDAR, section { calendar(ctx, zone) })
        return out
    }

    /**
     * The briefing, at most about [maxChars] characters. With [topics], only those sections
     * (and the clock line): a small model answers better, and far sooner, from five lines that
     * matter than from fifty that might.
     */
    fun of(ctx: JarvisContext, notes: List<String> = emptyList(), maxChars: Int = 2600, topics: Set<Topic>? = null): String {
        val all = sections(ctx, notes)
        val picked = if (topics.isNullOrEmpty()) all.values else all.filterKeys { it == Topic.NOW || it in topics }.values
        val text = StringBuilder()
        for (s in picked) {
            if (text.length + s.length + 2 > maxChars) break
            if (text.isNotEmpty()) text.append("\n\n")
            text.append(s)
        }
        return text.toString()
    }

    private fun tomorrow(ctx: JarvisContext, zone: ZoneId): String? {
        val day = ctx.now.toLocalDate().plusDays(1)
        val noon = day.atTime(12, 0).atZone(zone)
        val classes = com.jarvis.app.brain.ScheduleEngine.today(ctx.slots, noon)
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val reminders = ctx.reminders.filter { it.fireAt in dayStart until dayEnd }
        val events = ctx.calendar.filter { !it.start.withZoneSameInstant(zone).toLocalDate().isAfter(day) && it.end.withZoneSameInstant(zone).toLocalDate() >= day }
        val lines =
            classes.map { "- ${it.start.format(HM)}-${it.end.format(HM)} ${it.code}${it.venue?.let { v -> " in $v" }.orEmpty()}" } +
                reminders.map { "- reminder ${Instant.ofEpochMilli(it.fireAt).atZone(zone).format(HM)}: ${it.title}" } +
                events.map { "- ${if (it.allDay) "all day" else it.start.withZoneSameInstant(zone).format(HM)} ${it.title}" }
        // When he is free, worked out here (2026-10-11): asked "tukutane saa ngapi kesho?", the 4B
        // invented free hours; now it reads them.
        val busy =
            classes.map { it.start.toLocalTime() to it.end.toLocalTime() } +
                events.filter { !it.allDay && it.busy }.map { it.start.withZoneSameInstant(zone).toLocalTime() to it.end.withZoneSameInstant(zone).toLocalTime() }
        val freeLine = free(busy, java.time.LocalTime.of(8, 0), java.time.LocalTime.of(21, 0)).takeIf { it.isNotEmpty() }?.let { w ->
            "\nFree: " + w.joinToString(", ") { (a, b) -> "${a.format(HM)}-${b.format(HM)}" }
        }.orEmpty()
        return if (lines.isEmpty()) "Tomorrow (${day.format(DAY)}): no classes, reminders or events.$freeLine" else "Tomorrow (${day.format(DAY)}):\n" + lines.joinToString("\n") + freeLine
    }

    /** The stretches of an hour or more between [from] and [to] that nothing in [busy] covers. */
    fun free(busy: List<Pair<java.time.LocalTime, java.time.LocalTime>>, from: java.time.LocalTime, to: java.time.LocalTime, minMinutes: Long = 60): List<Pair<java.time.LocalTime, java.time.LocalTime>> {
        val out = mutableListOf<Pair<java.time.LocalTime, java.time.LocalTime>>()
        var at = from
        for ((s, e) in busy.filter { it.second.isAfter(it.first) }.sortedBy { it.first }) {
            if (!e.isAfter(at)) continue
            if (s.isAfter(at) && java.time.Duration.between(at, minOf(s, to)).toMinutes() >= minMinutes) out += at to minOf(s, to)
            if (e.isAfter(at)) at = e
            if (!at.isBefore(to)) break
        }
        if (at.isBefore(to) && java.time.Duration.between(at, to).toMinutes() >= minMinutes) out += at to to
        return out
    }

    private inline fun section(block: () -> String?): String? = runCatching(block).getOrNull()

    /** "At church: no revision, gym or errands here." — what the place he is at rules out. */
    private object PlaceCapabilitiesLine {
        fun of(kind: String): String? {
            val no =
                listOf(com.jarvis.app.brain.Doing.STUDY to "revision", com.jarvis.app.brain.Doing.GYM to "gym", com.jarvis.app.brain.Doing.ERRANDS to "errands")
                    .filter { (d, _) -> com.jarvis.app.brain.PlaceCapabilities.forbids(kind, d) }
                    .map { it.second }
            return if (no.isEmpty()) null else "At ${kind.lowercase().replace('_', ' ')}: no ${no.joinToString(", ")} here."
        }
    }

    private fun now(ctx: JarvisContext): String {
        val parts = mutableListOf("Now: ${ctx.now.format(DAY)}, ${ctx.now.format(HM)}.")
        // Spoken to him, and never a place it cannot stand behind (2026-10-29, 17:07: "He is at home … reads him as
        // travelling … no gym here" while he was across town). On the move, only a place confirmed in the last ten
        // minutes is said; otherwise it says it is not sure.
        val a = ctx.assessment
        val moving = a.activity.value == com.jarvis.app.brain.Activity.TRAVELLING
        val fresh = ctx.placeAt?.let { ctx.now.toInstant().toEpochMilli() - it <= 10 * 60_000L } == true
        val place = ctx.place?.takeIf { !moving || fresh }
        parts += place?.let { "You're at ${it.lowercase().replace('_', ' ')}." } ?: if (moving) "Not sure where you are: you seem to be on the move." else "Not sure where you are right now."
        parts += "Skye reads you as ${a.activity.value.name.lowercase().replace('_', ' ')}, ${a.availability.value.name.lowercase().replace('_', ' ')}."
        ctx.situation?.occupiedBy?.let { parts += "Right now: $it." }
        // What being there means, as a person would put it (2026-10-11, World): "At church: most likely
        // in the Sunday service; the phone keeps quiet; lunch usually follows."
        if (place != null) {
            ctx.situation?.let { s -> com.jarvis.app.brain.World.read(s)?.let { parts += it.line } }
            ctx.situation?.placeKind?.let { k -> PlaceCapabilitiesLine.of(k)?.let { parts += it } }
        }
        if (ctx.unreadable.isNotEmpty()) parts += "Couldn't read your ${ctx.unreadable.joinToString(", ")} just now: don't say there are none."
        ctx.battery?.let { parts += "Phone battery ${it.pct}%${if (it.charging) ", charging" else ""}." }
        ctx.screenOnMinutes?.let { parts += "Screen on $it min today." }
        // The world beyond his day, when it touches it (2026-10-12): "should I go to class tomorrow?" reads the strike.
        NewsBook.strike?.let { parts += "In the news: \"${it.title}\" (${it.source}) — a lecturers' strike; a class may not run." }
        return parts.joinToString(" ")
    }

    private fun next(ctx: JarvisContext): String? {
        // None left today: the next class day's first, as HOME lists it with its changes (device audit D7: "when is my next
        // class" on a Tuesday afternoon said "no more classes today" and not Wednesday's 10:00).
        val c =
            ctx.nextClass ?: return runCatching {
                com.jarvis.app.ui.Headlines.upcoming(ctx).firstOrNull { it.kind == com.jarvis.app.ui.Commitment.Kind.CLASS && it.start.isAfter(ctx.now) }
            }.getOrNull()?.let { n -> "Next class: ${n.title} ${n.start.format(DAY)} at ${n.start.format(HM)}${n.venue?.let { " in $it" }.orEmpty()}." }
        val leave = c.start.minusMinutes((c.travel.minutes + c.marginMinutes).toLong())
        val venue = c.venue?.let { " in $it" }.orEmpty()
        val day = if (c.start.toLocalDate() == ctx.now.toLocalDate()) "today" else c.start.format(DAY)
        return "Next class: ${c.code} $day at ${c.start.format(HM)}$venue; leave by ${leave.format(HM)} (${c.travel.minutes} min walk)."
    }

    private fun today(ctx: JarvisContext, zone: ZoneId): String? {
        val items = ctx.routineToday.filter { it.end?.isAfter(ctx.now) ?: it.start.isAfter(ctx.now.minusMinutes(30)) }
        val reminders = ctx.reminders.filter { it.fireAt > ctx.now.toInstant().toEpochMilli() && it.fireAt < ctx.now.plusHours(36).toInstant().toEpochMilli() }
        if (items.isEmpty() && reminders.isEmpty()) return "Nothing else planned for the rest of today."
        val lines = mutableListOf<String>()
        items.take(10).forEach { lines += "- ${it.start.format(HM)} ${it.title}${it.place?.let { p -> " (${p.lowercase()})" }.orEmpty()}" }
        reminders.take(6).forEach {
            val at = Instant.ofEpochMilli(it.fireAt).atZone(zone)
            val day = if (at.toLocalDate() == ctx.now.toLocalDate()) "" else "${at.format(DAY)} "
            lines += "- reminder $day${at.format(HM)}: ${it.title}"
        }
        return "Plan for today (and reminders):\n" + lines.joinToString("\n")
    }

    private fun deadlines(ctx: JarvisContext, today: LocalDate): String? {
        val soon = ctx.deadlines.mapNotNull { d -> runCatching { LocalDate.parse(d.assessmentDate) }.getOrNull()?.let { it to d } }
            .filter { (date, _) -> !date.isBefore(today) && date.isBefore(today.plusDays(22)) }
            .sortedBy { it.first }
        val work = ctx.coursework.filter { it.due == null || !it.due.toLocalDate().isBefore(today) }
        if (soon.isEmpty() && work.isEmpty()) return null
        // "(in 23 days)" said outright (2026-10-11): the 4B read "CAT due Tue 3 Nov" as tomorrow's.
        val lines = soon.take(6).map { (date, d) -> "- ${d.courseCode} ${d.title ?: d.kind} due ${date.format(DAY)}${d.dueTime?.let { " $it" }.orEmpty()} (${away(date, today)})" } +
            work.take(4).map { "- ${it.title}${it.due?.let { d -> " due ${d.format(DAY)} (${away(d.toLocalDate(), today)})" } ?: " (no due date)"}" }
        return "Deadlines and coursework:\n" + lines.distinct().joinToString("\n")
    }

    /** How far a day is, in words a small model cannot misread. */
    fun away(day: LocalDate, today: LocalDate): String =
        when (val n = java.time.temporal.ChronoUnit.DAYS.between(today, day)) {
            0L -> "today"
            1L -> "tomorrow"
            else -> if (n < 0) "${-n} days ago" else "in $n days"
        }

    private fun tasks(ctx: JarvisContext): String? {
        val open = ctx.tasks.filter { it.status == "pending" }
        if (open.isEmpty()) return null
        return "Open tasks:\n" + open.take(8).joinToString("\n") { t -> "- ${t.title}" + (t.detail?.takeIf { it.startsWith("due ") }?.let { " ($it)" } ?: "") }
    }

    private fun body(ctx: JarvisContext): String? {
        val parts = mutableListOf<String>()
        ctx.watch.stepsToday?.let { parts += "$it steps today" }
        ctx.freshHeartRate?.let { parts += "heart rate $it" }
        ctx.sleepNights.takeLast(3).takeIf { it.isNotEmpty() }?.let { nights ->
            parts += "sleep: " + nights.joinToString("; ") { "${it.date.format(DAY)} ${it.bed.format(HM)}-${it.wake.format(HM)} (${it.minutes / 60}h${it.minutes % 60}m)" }
        }
        ctx.wake?.let { parts += "planned wake ${it.format(HM)}" }
        ctx.bedtime?.let { parts += "planned bed ${it.format(HM)}" }
        ctx.workout?.let { parts += "today's workout ${it.name}" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Body: ", postfix = ".")
    }

    private fun money(ctx: JarvisContext): String? {
        val m = ctx.money ?: return null
        val parts = mutableListOf<String>()
        m.position.balanceKes?.let { parts += "M-Pesa balance KSh ${it.toInt()}" }
        if (m.position.fulizaOutstandingKes > 0) parts += "Fuliza owed KSh ${m.position.fulizaOutstandingKes.toInt()}"
        parts += "spent today KSh ${m.today.spentKes.toInt()} of ${m.today.budgetKes.toInt()}"
        parts += "this week KSh ${m.week.spentKes.toInt()} of ${m.week.budgetKes.toInt()}" +
            if (m.week.spentKes > m.week.budgetKes) " (KSh ${(m.week.spentKes - m.week.budgetKes).toInt()} over the week's budget)" else ""
        m.runway?.let { parts += "money lasts about ${it.days.toInt()} days at his usual pace" }
        return parts.joinToString(", ", prefix = "Money: ", postfix = ".")
    }

    private fun learned(ctx: JarvisContext): String? {
        val lines = mutableListOf<String>()
        ctx.nextPlace?.takeIf { com.jarvis.app.brain.PredictionKind.PLACE !in ctx.probation }?.let { lines += "- likely next place: ${it.place.lowercase()} (${(it.confidence * 100).toInt()}% from ${it.samples} times)" }
        ctx.nextActivity?.takeIf { com.jarvis.app.brain.PredictionKind.ACTIVITY !in ctx.probation }?.let { lines += "- likely next: ${it.token.lowercase()} (${(it.confidence * 100).toInt()}%)" }
        ctx.gymHabit?.bestHour?.let { lines += "- usually gyms around $it:00" }
        ctx.revisionHabit?.bestHour?.let { lines += "- usually revises around $it:00" }
        ctx.memory.filter { it.kind == MemoryKind.PATTERN || it.kind == MemoryKind.PREFERENCE }
            .sortedByDescending { it.confidence }
            .take(8)
            .forEach { lines += "- ${it.statement}" }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "What Skye has learned about him:\n")
    }

    private fun calendar(ctx: JarvisContext, zone: ZoneId): String? {
        val end = ctx.now.plusDays(3)
        val events = ctx.calendar.filter { it.end.isAfter(ctx.now) && it.start.isBefore(end) }.sortedBy { it.start }
        if (events.isEmpty()) return null
        return "Calendar (next 3 days):\n" + events.take(6).joinToString("\n") { e ->
            val s: ZonedDateTime = e.start.withZoneSameInstant(zone)
            "- ${s.format(DAY)}${if (e.allDay) "" else " " + s.format(HM)} ${e.title}${e.location?.let { " @ $it" }.orEmpty()}"
        }
    }
}
