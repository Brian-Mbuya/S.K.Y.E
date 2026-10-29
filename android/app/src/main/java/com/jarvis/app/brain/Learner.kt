package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.UsageMark
import com.jarvis.app.sensors.UsageWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Skye learns him from his own data, and asks only where the data leaves a gap (2026-10-13, Brian: "stop doing stuff
 * for skye, train it to use my data to know what i want, even ask questions if there's gaps in the data … the sensors
 * and the questions should be enough"). The same evening he had to say Hillside was for studying because it was coded
 * nowhere; Skye should have seen him there with notes open, or asked him once.
 *
 * Three steps, all on the phone:
 *
 *  - **observe** ([observe]): three weeks of where he stayed (the place log) and what was in front of him there (the
 *    phone's usage events), summed per place and, at home, per kind of day and part of the day;
 *  - **learn** ([facts]): what each place is for and what each recurring stretch at home is, from his answers first
 *    (stated), then from the apps (inferred: half the time in study apps is studying, half in games is gaming), then his
 *    "why are you home" answers when two agree;
 *  - **ask** ([gaps]): what keeps happening and is still unexplained becomes one of Skye's questions, the most hours
 *    first. His answer is kept as a fact and read at once.
 *
 * What it changes: a place he studies at counts as a study place ([StudyPlaces]), never "free"; stretches he games or
 * rests in are kept clear of offers; "why are you home" guesses from what he does then. Nothing is assumed: a
 * pattern needs three weeks of him, and a new phone starts empty and fills itself.
 */
object Learner {
    /** What a place is for. */
    enum class Purpose(val said: String) {
        STUDY("Studying"),
        TRAINING("Training"),
        FRIENDS("Hanging out"),
        WORK("Work or a club"),
        ERRANDS("Errands"),
        OTHER("Something else"),
        ;

        companion object {
            fun of(said: String): Purpose? = entries.firstOrNull { it.said == said }
        }
    }

    /** What a recurring stretch at home is. */
    enum class Doing(val said: String) {
        GAMING("Gaming"),
        STUDYING("Studying"),
        RESTING("Resting"),
        CHORES("Cooking and chores"),
        VARIES("It varies"),
        ;

        companion object {
            fun of(said: String): Doing? = entries.firstOrNull { it.said == said }
        }
    }

    /** The parts of the day a stretch at home is read in. */
    enum class Band(val said: String, val hours: IntRange) {
        MORNING("mornings", 8..11),
        AFTERNOON("afternoons", 12..16),
        EVENING("evenings", 17..20),
        LATE("late nights", 21..23),
        ;

        companion object {
            fun of(hour: Int): Band? = entries.firstOrNull { hour in it.hours }
        }
    }

    /** A stay at one place, from the place log. */
    data class Stay(val place: String, val from: Long, val to: Long)

    /** A place he keeps going to: on how many days, how long in all, what was in front of him (category → minutes). */
    @Serializable
    data class PlaceSeen(val place: String, val days: Int, val minutes: Int, val focus: Map<String, Int>, val band: String)

    /** Home, on a kind of day ("weekend" / "classday" / "free"), in a part of it: on how many of how many days, and the apps. */
    @Serializable
    data class BandSeen(val dayType: String, val band: String, val days: Int, val of: Int, val minutes: Int, val focus: Map<String, Int>)

    @Serializable
    data class Seen(val at: Long, val places: List<PlaceSeen> = emptyList(), val bands: List<BandSeen> = emptyList())

    /** One thing Skye knows about him, and how. */
    data class Fact<T>(val value: T, val stated: Boolean, val why: String)

    data class Facts(
        val places: Map<String, Fact<Purpose>> = emptyMap(),
        /** Key: "dayType|BAND". */
        val bands: Map<String, Fact<Doing>> = emptyMap(),
    ) {
        val studyPlaces: Set<String> get() = places.filterValues { it.value == Purpose.STUDY }.keys

        /** The hours on [dayType] he games or rests in at home: kept clear of offers. */
        fun keepFree(dayType: String): Set<Int> =
            bands.filter { (k, f) -> k.startsWith("$dayType|") && f.value in setOf(Doing.GAMING, Doing.RESTING) }
                .keys.flatMap { Band.valueOf(it.substringAfter('|')).hours }.toSet()

        fun at(dayType: String, hour: Int): Fact<Doing>? = Band.of(hour)?.let { bands["$dayType|${it.name}"] }
    }

    // --- observe ---------------------------------------------------------------------------------

    /** A stay must be this long to count, and a place seen on this many days to be a pattern. */
    const val STAY_MINUTES = 30L
    const val PLACE_DAYS = 2

    /** At home this long in a part of the day makes that day count; this many such days make a pattern. */
    const val BAND_MINUTES = 90L
    const val BAND_DAYS = 3

    /** Three weeks of him. */
    const val WINDOW_DAYS = 21L

    /** Places that say what they are by name are not asked about; [World] knows them. */
    fun selfExplained(place: String): Boolean =
        StudyPlaces.ALL.any { PlaceCapabilities.samePlace(place, it) } || World.kind(place) != null || place.equals("UNKNOWN", ignoreCase = true)

    /** The stays in [changes] (oldest first or not), each to the next change or [nowMs]. */
    fun stays(changes: List<EventRow>, nowMs: Long): List<Stay> {
        val c = changes.filter { it.type == EventType.PLACE_CHANGED && !it.refId.isNullOrBlank() }.sortedBy { it.at }
        return c.mapIndexed { i, e -> Stay(e.refId!!.uppercase(Locale.ROOT), e.at, c.getOrNull(i + 1)?.at ?: nowMs) }
    }

    /** What an app is, for learning: game, study, social, other; the launcher and nothing are not counted. */
    fun category(pkg: String): String? =
        when (AttentionModel.focusOf(pkg)) {
            AppFocus.GAME -> "game"
            AppFocus.STUDY -> "study"
            AppFocus.SOCIAL, AppFocus.VIDEO -> "social"
            AppFocus.JARVIS, AppFocus.NONE -> null
            else -> "other"
        }

    /** Minutes in front per category between [from] and [to]. */
    fun focus(marks: List<UsageMark>, from: Long, to: Long): Map<String, Int> =
        UsageWindow.millisByPackage(marks, from, to).entries
            .mapNotNull { (pkg, ms) -> category(pkg)?.let { it to ms } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, v) -> (v.sum() / 60_000L).toInt() }

    private fun add(a: Map<String, Int>, b: Map<String, Int>) = (a.keys + b.keys).associateWith { (a[it] ?: 0) + (b[it] ?: 0) }

    /**
     * The three weeks summed: each place outside home he stayed at for [STAY_MINUTES]+, and home per kind of day and
     * part of the day. [dayType] names a date's kind ([OfferLearning.dayType]).
     */
    fun observe(stays: List<Stay>, marks: List<UsageMark>, nowMs: Long, zone: ZoneId, dayType: (LocalDate) -> String): Seen {
        val since = nowMs - WINDOW_DAYS * 86_400_000L
        val recent = stays.filter { it.to > since }
        val places =
            recent.filter { (it.to - it.from) >= STAY_MINUTES * 60_000L && !PlaceCapabilities.samePlace(it.place, "HOME") && !PlaceCapabilities.samePlace(it.place, "HOSTEL") }
                .groupBy { it.place }
                .map { (place, ss) ->
                    val days = ss.map { Instant.ofEpochMilli(it.from).atZone(zone).toLocalDate() }.distinct().size
                    val minutes = ss.sumOf { (it.to - it.from) / 60_000L }.toInt()
                    val bands = ss.mapNotNull { Band.of(Instant.ofEpochMilli(it.from).atZone(zone).hour) }.groupingBy { it }.eachCount()
                    PlaceSeen(place, days, minutes, ss.fold(emptyMap()) { acc, s -> add(acc, focus(marks, s.from, s.to)) }, bands.maxByOrNull { it.value }?.key?.name ?: "")
                }
                .filter { it.days >= PLACE_DAYS }
                .sortedByDescending { it.minutes }
        // Home: each day of the window, each part of it.
        val home = recent.filter { PlaceCapabilities.samePlace(it.place, "HOME") || PlaceCapabilities.samePlace(it.place, "HOSTEL") }
        val first = Instant.ofEpochMilli(since).atZone(zone).toLocalDate().plusDays(1)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val days = generateSequence(first) { it.plusDays(1) }.takeWhile { it.isBefore(today) }.toList()
        val bands = mutableListOf<BandSeen>()
        for ((type, ofType) in days.groupBy(dayType)) {
            for (band in Band.entries) {
                var hit = 0
                var minutes = 0L
                var f = emptyMap<String, Int>()
                for (d in ofType) {
                    val from = d.atTime(band.hours.first, 0).atZone(zone).toInstant().toEpochMilli()
                    val to = d.atTime(band.hours.last, 59).atZone(zone).toInstant().toEpochMilli()
                    val overlaps = home.mapNotNull { s -> (maxOf(s.from, from) to minOf(s.to, to)).takeIf { it.second > it.first } }
                    val at = overlaps.sumOf { it.second - it.first }
                    if (at >= BAND_MINUTES * 60_000L) {
                        hit++
                        minutes += at / 60_000L
                        overlaps.forEach { (a, b) -> f = add(f, focus(marks, a, b)) }
                    }
                }
                if (hit >= BAND_DAYS) bands += BandSeen(type, band.name, hit, ofType.size, minutes.toInt(), f)
            }
        }
        return Seen(nowMs, places, bands.sortedByDescending { it.minutes })
    }

    // --- learn -----------------------------------------------------------------------------------

    const val PLACE_Q = "learn.place."
    const val BAND_Q = "learn.band."

    private fun share(focus: Map<String, Int>, key: String): Double = focus.values.sum().takeIf { it >= 30 }?.let { (focus[key] ?: 0).toDouble() / it } ?: 0.0

    /**
     * What Skye knows: his answers first; then the apps (half the time in study apps at a place is studying there;
     * at home, half in games is gaming, 40% in study apps studying); then two "why are you home" answers that agree.
     */
    fun facts(seen: Seen?, answers: Map<String, Questions.Answer>, homeWhy: List<HomeWhy.Answer> = emptyList()): Facts {
        val places = mutableMapOf<String, Fact<Purpose>>()
        answers.filterKeys { it.startsWith(PLACE_Q) }.forEach { (id, a) ->
            Purpose.of(a.values.firstOrNull().orEmpty())?.let { places[id.removePrefix(PLACE_Q)] = Fact(it, true, "you said so") }
        }
        seen?.places?.forEach { p ->
            if (p.place in places) return@forEach
            if (share(p.focus, "study") >= 0.5) places[p.place] = Fact(Purpose.STUDY, false, "study apps ${p.focus["study"]} of ${p.focus.values.sum()} min there")
        }
        val bands = mutableMapOf<String, Fact<Doing>>()
        answers.filterKeys { it.startsWith(BAND_Q) }.forEach { (id, a) ->
            Doing.of(a.values.firstOrNull().orEmpty())?.let { bands[id.removePrefix(BAND_Q)] = Fact(it, true, "you said so") }
        }
        // "Why are you home": the same answer twice in the same part of the same kind of day.
        homeWhy.mapNotNull { a -> a.why?.let { w -> Band.of(a.hour)?.let { b -> "${a.dayType}|${b.name}" to w } } }
            .groupingBy { it }.eachCount().filterValues { it >= 2 }
            .forEach { (kw, n) ->
                val (key, why) = kw
                val doing = when (why) { HomeWhy.Reason.GAMING -> Doing.GAMING; HomeWhy.Reason.STUDYING -> Doing.STUDYING; HomeWhy.Reason.RESTING -> Doing.RESTING; else -> null }
                if (doing != null && key !in bands) bands[key] = Fact(doing, true, "you said ${doing.said.lowercase(Locale.ROOT)} $n times")
            }
        seen?.bands?.forEach { b ->
            val key = "${b.dayType}|${b.band}"
            if (key in bands) return@forEach
            when {
                share(b.focus, "game") >= 0.5 -> bands[key] = Fact(Doing.GAMING, false, "games ${b.focus["game"]} of ${b.focus.values.sum()} min on the phone then")
                share(b.focus, "study") >= 0.4 -> bands[key] = Fact(Doing.STUDYING, false, "study apps ${b.focus["study"]} of ${b.focus.values.sum()} min then")
            }
        }
        return Facts(places, bands)
    }

    // --- ask -------------------------------------------------------------------------------------

    private fun hm(minutes: Int) = if (minutes >= 60) "${minutes / 60} h" + (if (minutes % 60 >= 10) " ${minutes % 60} min" else "") else "$minutes min"

    private fun dayWords(type: String) = when (type) { "weekend" -> "weekend"; "classday" -> "class-day"; else -> "free-day" }

    /** What keeps happening and is still unexplained, as Skye's questions: most hours first. */
    fun gaps(seen: Seen?, facts: Facts): List<Questions.Question> {
        seen ?: return emptyList()
        val out = mutableListOf<Pair<Int, Questions.Question>>()
        for (p in seen.places) {
            if (p.place in facts.places || selfExplained(p.place)) continue
            val name = p.place.lowercase(Locale.ROOT).replace('_', ' ').split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            val band = runCatching { Band.valueOf(p.band).said }.getOrNull()
            out += p.minutes to Questions.Question(
                PLACE_Q + p.place,
                "You've spent ${hm(p.minutes)} at $name over ${p.days} days" + (band?.let { ", mostly $it" } ?: "") + ". What do you do there?",
                "So Skye knows what you're doing when you're there, and never calls it free time.",
                Questions.Kind.ONE,
                Purpose.entries.map { it.said },
            )
        }
        for (b in seen.bands) {
            val key = "${b.dayType}|${b.band}"
            if (key in facts.bands) continue
            val band = Band.valueOf(b.band)
            out += b.minutes to Questions.Question(
                BAND_Q + key,
                "Most ${dayWords(b.dayType)} ${band.said} (%02d:00–%02d:00) you're home: ${b.days} of the last ${b.of}. What is that time usually?".format(band.hours.first, band.hours.last + 1),
                "So Skye plans around it instead of guessing.",
                Questions.Kind.ONE,
                Doing.entries.map { it.said },
            )
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    // --- on the phone ----------------------------------------------------------------------------

    private const val PREFS = "skye_learner"
    private val json = Json { ignoreUnknownKeys = true }

    fun seen(context: Context): Seen? =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("seen", null)?.let { json.decodeFromString(Seen.serializer(), it) } }.getOrNull()

    @Volatile private var cached: Pair<Long, Facts>? = null

    /** What Skye knows now: his answers read at once, the observations as of the last look (kept a minute). */
    fun facts(context: Context): Facts {
        val now = System.currentTimeMillis()
        cached?.takeIf { now - it.first in 0..60_000L }?.let { return it.second }
        val f = runCatching { facts(seen(context), Questions.answers(context), HomeWhy.answers(context)) }.getOrDefault(Facts())
        StudyPlaces.learned = f.studyPlaces
        cached = now to f
        return f
    }

    /** An answer came in: read again next time. */
    fun forget() {
        cached = null
    }

    /** How often the three weeks are read again. */
    private const val EVERY_MS = 6 * 60 * 60_000L

    /** From the worker: read the place log and the usage events again, at most every six hours. */
    suspend fun refresh(context: Context, db: com.jarvis.app.data.local.JarvisDatabase, slots: List<CachedSlot>, now: ZonedDateTime) {
        val nowMs = now.toInstant().toEpochMilli()
        if ((seen(context)?.at ?: 0L) > nowMs - EVERY_MS) return
        val from = nowMs - WINDOW_DAYS * 86_400_000L
        val changes = runCatching { db.eventDao().ofType(EventType.PLACE_CHANGED, from - 86_400_000L) }.getOrDefault(emptyList())
        val marks = com.jarvis.app.sensors.Sensors.usageMarksBetween(context, from, nowMs).orEmpty()
        val seen = observe(stays(changes, nowMs), marks, nowMs, now.zone) { OfferLearning.dayType(it, slots) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("seen", json.encodeToString(Seen.serializer(), seen)).apply()
        forget()
        facts(context)
    }

    /** Skye's own questions for now, from the gaps; with the P4's guess first where last night's read made one. */
    fun questions(context: Context): List<Questions.Question> =
        runCatching { gaps(seen(context), facts(context)).map { q -> withGuess(q, com.jarvis.app.ai.Nightly.guessFor(context, q.id)) } }.getOrDefault(emptyList())

    /** The question with a guess: said, and its answer first. A guess is never a fact until he picks it. */
    fun withGuess(q: Questions.Question, guess: com.jarvis.app.data.remote.ReflectProposal?): Questions.Question {
        guess ?: return q
        if (guess.value !in q.options) return q
        val because = guess.because.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
        val ask = q.ask.replace(Regex("""\s*(What (?:do you do there|is that time usually)\?)$"""), " Skye's guess: ${guess.value.lowercase(Locale.ROOT)}$because. $1")
        return q.copy(ask = ask, options = listOf(guess.value) + (q.options - guess.value))
    }
}
