package com.jarvis.app.ai

import android.content.Context
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.BodySense
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.Learner
import com.jarvis.app.brain.OfferLearning
import com.jarvis.app.brain.PlaceCapabilities
import com.jarvis.app.brain.Questions
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.remote.ReflectHome
import com.jarvis.app.data.remote.ReflectIn
import com.jarvis.app.data.remote.ReflectProposal
import com.jarvis.app.data.remote.ReflectStay
import com.jarvis.app.sensors.UsageMark
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Skye's days on the P4 (2026-10-13, Brian: "i hope skye is using the p4, cause its currently idle, does it even
 * process my stuff"). Each finished day becomes a digest built from the phone's own sensors ([digest]): where he was
 * and what he had open there, the long stretches at home, steps, pulse, sleep, how many messages each chat sent, what
 * Skye already knows and what it cannot explain. The P4 says the day back and proposes what to learn; Python on the
 * Dell keeps only what the digest backs.
 *
 * Durable from 14 Oct (Brief v2, milestone 1): the day is queued in the outbox ([run]), the Dell reads its backlog
 * when it is on, the phone fetches what was read into Room ([fetch]) and uses only that copy. What comes back: the day
 * in a few sentences, a card when it arrives ([notice]); and its guesses, which become Skye's questions with the guess
 * first ([guessFor]) — a guess is never a fact until he answers. The live read and the 3-hourly read are gone (his
 * answer: "drop the live every 3 hours. Use the queue alone").
 */
object Nightly {
    @Serializable
    data class Read(val day: String, val at: Long, val summary: String = "", val proposals: List<ReflectProposal> = emptyList())

    private const val PREFS = "skye_nightly"
    private val json = Json { ignoreUnknownKeys = true }
    private val HM = DateTimeFormatter.ofPattern("HH:mm")

    /** A stay shorter than this is passing through. */
    private const val STAY_MINUTES = 20L

    /** The day's stays and home stretches, the body, the chats and what Skye knows: the digest, from data in hand. */
    fun digest(
        day: LocalDate,
        zone: ZoneId,
        changes: List<EventRow>,
        marks: List<UsageMark>,
        dayType: String,
        steps: Int?,
        resting: Int?,
        usualResting: Int?,
        pulse: List<Pair<Int, Int>>,
        sleepMinutes: Int?,
        chats: Map<String, Int>,
        facts: Learner.Facts,
        open: List<String>,
        untilMs: Long? = null,
        asleep: List<Pair<Long, Long>> = emptyList(),
        ticks: List<Long> = emptyList(),
    ): ReflectIn {
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = untilMs ?: day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val stays =
            Learner.stays(changes, to).mapNotNull { s -> Learner.Stay(s.place, maxOf(s.from, from), minOf(s.to, to)).takeIf { it.to - it.from >= STAY_MINUTES * 60_000L } }
        fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(HM)
        val out =
            stays.filter { !PlaceCapabilities.samePlace(it.place, "HOME") && !PlaceCapabilities.samePlace(it.place, "HOSTEL") }.map { s ->
                ReflectStay(s.place, clock(s.from), clock(s.to), ((s.to - s.from) / 60_000L).toInt(), Learner.focus(marks, s.from, s.to), peakIn(pulse, s.from, s.to, zone))
            }
        val home = stays.filter { PlaceCapabilities.samePlace(it.place, "HOME") || PlaceCapabilities.samePlace(it.place, "HOSTEL") }
        val bands =
            Learner.Band.entries.mapNotNull { b ->
                val a = day.atTime(b.hours.first, 0).atZone(zone).toInstant().toEpochMilli()
                val z = day.atTime(b.hours.last, 59).atZone(zone).toInstant().toEpochMilli()
                // Awake at home only (2026-10-14: a Saturday morning "at home 2 h 37 min, little on the phone" was his
                // sleep until 09:49, and the P4 guessed "Studying").
                val parts = home.mapNotNull { s -> (maxOf(s.from, a) to minOf(s.to, z)).takeIf { it.second > it.first } }.flatMap { awake(it, asleep) }
                val minutes = parts.sumOf { it.second - it.first } / 60_000L
                if (minutes < Learner.BAND_MINUTES) return@mapNotNull null
                val apps = parts.fold(emptyMap<String, Int>()) { acc, (p, q) -> Learner.focus(marks, p, q).let { f -> (acc.keys + f.keys).associateWith { (acc[it] ?: 0) + (f[it] ?: 0) } } }
                ReflectHome("$dayType|${b.name}", minutes.toInt(), apps)
            }
        val known =
            facts.places.mapKeys { "place:${it.key}" }.mapValues { it.value.value.said } +
                facts.bands.mapKeys { "band:${it.key}" }.mapValues { it.value.value.said }
        return ReflectIn(
            day = day.format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.ENGLISH)),
            stays = out.take(40),
            home = bands,
            steps = steps,
            restingPulse = resting,
            usualResting = usualResting,
            peakPulse = pulse.maxOfOrNull { it.second },
            sleepMinutes = sleepMinutes,
            // People and groups only: JTL's 216 bundle texts on 13 Oct were not a conversation (2026-10-14).
            chats = chats.entries.filterNot { com.jarvis.app.brain.MessageText.service(it.key) }.sortedByDescending { it.value }.take(12).associate { it.key.take(60) to it.value },
            known = known,
            // Only what this day can speak to: a place he stayed at, a home block of this kind of day (2026-10-14: a
            // Saturday's home mornings were offered as "band:classday|MORNING" and the P4 took them).
            quiet = holes(ticks, from, to).map { (a, z) -> "${clock(a)}–${clock(z)}" },
            open = open.filter { k -> (k.startsWith("place:") && out.any { "place:${it.place}" == k }) || (k.startsWith("band:") && bands.any { "band:${it.key}" == k }) }.take(12),
        )
    }

    /** The highest pulse in [from, to) of the day's log (minute of the day, bpm), or null. */
    internal fun peakIn(pulse: List<Pair<Int, Int>>, from: Long, to: Long, zone: ZoneId): Int? {
        fun minute(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { it.hour * 60 + it.minute }
        val a = minute(from)
        val z = minute(to - 1)
        return pulse.filter { (m, _) -> m in a..z }.maxOfOrNull { it.second }
    }

    /** A stretch this long with no background tick is a hole in the day (HiOS holds work back; Brief v2, tick gaps). */
    const val HOLE_MS = 45 * 60_000L

    /** The holes between [from] and [to]: no tick for [HOLE_MS] or more, the day's edges included. */
    fun holes(ticks: List<Long>, from: Long, to: Long): List<Pair<Long, Long>> {
        if (ticks.isEmpty()) return emptyList()
        val points = listOf(from) + ticks.filter { it in from until to }.sorted() + listOf(to)
        return points.zipWithNext().filter { (a, b) -> b - a >= HOLE_MS }
    }

    /** [part] less the hours he slept: the pieces of it he was awake for. */
    internal fun awake(part: Pair<Long, Long>, asleep: List<Pair<Long, Long>>): List<Pair<Long, Long>> =
        asleep.sortedBy { it.first }.fold(listOf(part)) { pieces, (s, e) ->
            pieces.flatMap { (a, z) -> listOf(a to minOf(z, s), maxOf(a, e) to z).filter { it.second > it.first } }
        }

    /** A night as the hours it covered: [SleepNight.date] is the morning it ended, so a bedtime after the wake was the evening before. */
    internal fun span(n: com.jarvis.app.sensors.SleepNight, zone: ZoneId): Pair<Long, Long> {
        val wake = n.date.atTime(n.wake).atZone(zone).toInstant().toEpochMilli()
        val bed = (if (n.bed <= n.wake) n.date else n.date.minusDays(1)).atTime(n.bed).atZone(zone).toInstant().toEpochMilli()
        return bed to wake
    }

    /** Skye's question ids as the Dell's keys: "learn.place.KINGS" → "place:KINGS". */
    fun keyOf(questionId: String): String? =
        when {
            questionId.startsWith(Learner.PLACE_Q) -> "place:" + questionId.removePrefix(Learner.PLACE_Q)
            questionId.startsWith(Learner.BAND_Q) -> "band:" + questionId.removePrefix(Learner.BAND_Q)
            else -> null
        }

    // --- what came back, kept on the phone ------------------------------------------------------

    /** The last fortnight of reads, newest day first: read from Room by [load], so callers need no database. */
    @Volatile var recent: List<Read> = emptyList()
        private set

    private val proposalsSer = kotlinx.serialization.builtins.ListSerializer(ReflectProposal.serializer())

    fun readOf(row: com.jarvis.app.data.local.ReflectionRow): Read =
        Read(row.day, row.fetchedAt, row.summary, runCatching { json.decodeFromString(proposalsSer, row.proposals) }.getOrDefault(emptyList()))

    /** The P4's records that may still steer (proposed, not past review), a week's pattern first (milestone 3). */
    @Volatile var guesses: List<com.jarvis.app.data.local.RecordRow> = emptyList()
        private set

    /** The phone's own copy into memory; called at the start of each context build and after a fetch. */
    suspend fun load(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        recent = runCatching { app.container.database.reflectionDao().latest(14).map(::readOf) }.getOrDefault(recent)
        guesses = runCatching { app.container.database.recordDao().active(nowMs) }.getOrDefault(guesses)
    }

    /** The newest read the phone has, or null. */
    fun read(@Suppress("UNUSED_PARAMETER") context: Context): Read? = recent.firstOrNull()

    /**
     * The P4's guess for one of Skye's questions: its record that may still steer (a week's pattern before a day's), or
     * before records existed a day's proposal of the last [GUESS_DAYS]. A guess, never a fact; past its review date,
     * nothing (Brief v2: "If the Dell is off for two weeks, the phone must not act on old conclusions as if fresh").
     */
    fun guessFor(@Suppress("UNUSED_PARAMETER") context: Context, questionId: String, today: LocalDate = LocalDate.now()): ReflectProposal? =
        keyOf(questionId)?.let { k -> guessOf(k, guesses, recent, today) }

    /** How long a day's proposal from before records may still be offered. */
    const val GUESS_DAYS = 14L

    internal fun guessOf(key: String, records: List<com.jarvis.app.data.local.RecordRow>, reads: List<Read>, today: LocalDate): ReflectProposal? {
        records.firstOrNull { it.key == key && it.value != null }?.let { r ->
            val because = Regex("""\(([^()]*)\)$""").find(r.claim)?.groupValues?.get(1).orEmpty()
            return ReflectProposal(r.key, r.value!!, because)
        }
        if (records.any { it.key == key }) return null
        return reads.filter { runCatching { !LocalDate.parse(it.day).isBefore(today.minusDays(GUESS_DAYS)) }.getOrDefault(false) }
            .flatMap { it.proposals }.firstOrNull { it.key == key }
    }

    // --- the queue: each finished day, however long the Dell is off ------------------------------

    /** How far back a day not yet queued is still built: the phone's usage events reach back about a week. */
    const val QUEUE_BACK_DAYS = 7L

    /** How often the phone asks the Dell what it has read. */
    private const val FETCH_MS = 30 * 60_000L

    /** Kept on the phone 12 weeks, like the Dell's digests (his answer, 14 Oct). */
    private const val KEEP_DAYS = 84L

    /** The days to queue: finished ones up to [QUEUE_BACK_DAYS] back, oldest first, minus those already queued. */
    fun toQueue(today: LocalDate, queued: (LocalDate) -> Boolean): List<LocalDate> =
        (QUEUE_BACK_DAYS downTo 1L).map { today.minusDays(it) }.filterNot(queued)

    /**
     * From the worker (Brief v2, milestone 1). Each finished day goes into the outbox as `digest:YYYY-MM-DD`, built from
     * what the phone holds, whether or not the Dell is on: the outbox keeps it until the Dell takes it, and the Dell reads
     * the backlog on start and every six hours. No live call, nothing waits on the P4. Every half hour the phone asks
     * what has been read since its last fetch and keeps it ([fetch]).
     */
    suspend fun run(app: JarvisApp, now: ZonedDateTime, slots: List<com.jarvis.app.data.local.CachedSlot>) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (day in toQueue(now.toLocalDate()) { prefs.getBoolean("queued:$it", false) }) {
            val body = runCatching { build(app, day, now.zone, slots) }.getOrNull() ?: continue
            app.container.outbox.queueDigest(com.jarvis.app.data.remote.DigestIn("digest:$day", body))
            prefs.edit().putBoolean("queued:$day", true).apply()
        }
        val nowMs = now.toInstant().toEpochMilli()
        if (nowMs - prefs.getLong("fetched", 0L) >= FETCH_MS && fetch(app, now.toLocalDate())) prefs.edit().putLong("fetched", nowMs).apply()
    }

    /** What the Dell has read since the newest the phone keeps, into Room. False when the Dell did not answer. */
    suspend fun fetch(app: JarvisApp, today: LocalDate = LocalDate.now()): Boolean {
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return false
        // The teacher's lessons first, on their own (2026-11-25 audit: the Dell graded 60–100 lines a day, yet the phone
        // held 0 lessons — they were fetched only after the reflections call, and that call failing returned first).
        fetchLessons(app, token)
        val dao = c.database.reflectionDao()
        val since = runCatching { dao.lastProcessed() }.getOrNull()
        val got = runCatching { c.api(c.settings.baseUrl.first()).reflections("Bearer $token", since) }.getOrNull() ?: return false
        val now = System.currentTimeMillis()
        if (got.isNotEmpty()) {
            dao.put(got.map { r -> com.jarvis.app.data.local.ReflectionRow(r.digestId, r.day, r.summary, json.encodeToString(proposalsSer, r.proposals), r.processedAt, r.model, now) })
            Learner.forget()
        }
        runCatching { dao.pruneBefore(today.minusDays(KEEP_DAYS).toString()) }
        // The records (milestone 3): what changed since the newest the phone keeps, his answers included.
        runCatching {
            val records = c.database.recordDao()
            val changed = c.api(c.settings.baseUrl.first()).records("Bearer $token", records.lastUpdated())
            if (changed.isNotEmpty()) {
                records.put(changed.map { r -> com.jarvis.app.data.local.RecordRow(r.id, r.source, r.key, r.kind, r.claim, r.value, r.status, isoMs(r.reviewAt), r.updatedAt, r.model, now) })
                Learner.forget()
            }
            records.pruneBefore(now - KEEP_DAYS * 86_400_000L)
        }
        // What the P4 is doing, for HOME's rail (2026-10-19): read-only on the Dell.
        runCatching { P4State.keep(app, c.api(c.settings.baseUrl.first()).p4("Bearer $token")) }
        // The news that could change his day (2026-10-20): for the brief, his messages and his tasks.
        runCatching { WorldNow.keep(app, c.api(c.settings.baseUrl.first()).worldNews("Bearer $token")) }
        load(app)
        return true
    }

    private suspend fun fetchLessons(app: JarvisApp, token: String) {
        val c = app.container
        // The teacher's corrections of the phone's model (2026-10-15), since the newest the phone keeps.
        runCatching {
            val got = c.api(c.settings.baseUrl.first()).lessons("Bearer $token", c.lessons.since())
            // Candidates are lessons; every disagreement, silver too, is a question to him, not a verdict (roadmap M5):
            // his answer is gold and outranks the P4 from then on.
            val kept = got.filter { it.tier != "silver" }
            c.lessons.add(kept.map { l -> LessonBook.Lesson(l.lineId, l.conversation, l.text, l.phoneKind, l.kind, l.checkedAt) }, got.maxOfOrNull { it.checkedAt })
            android.util.Log.i("jarvis.lessons", "fetched ${got.size}, kept ${kept.size}")
            got.takeLast(5).forEach { l -> HeadAsks.note(app, HeadAsks.Disagreement(l.lineId, l.text, l.phoneKind, l.kind, isoMs(l.checkedAt).takeIf { it > 0 } ?: System.currentTimeMillis())) }
        }.onFailure { android.util.Log.i("jarvis.lessons", "not fetched: ${it.javaClass.simpleName} ${it.message}") }
    }

    private fun isoMs(iso: String): Long = runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrDefault(0L)

    /** [day] as the phone's sensors saw it: the digest that goes to the P4. */
    suspend fun build(app: JarvisApp, day: LocalDate, zone: ZoneId, slots: List<com.jarvis.app.data.local.CachedSlot>): ReflectIn {
        val c = app.container
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val untilMs = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val changes = runCatching { c.database.eventDao().ofType(EventType.PLACE_CHANGED, from - 86_400_000L) }.getOrDefault(emptyList()).filter { it.at < untilMs }
        val marks = com.jarvis.app.sensors.Sensors.usageMarksBetween(app, from, untilMs).orEmpty()
        val bodyLog = com.jarvis.app.sensors.BodyLog
        val steps =
            runCatching { BodySense.steps(bodyLog.watchSteps(app, day), BodySense.phoneHourly(bodyLog.phoneSamples(app), day, zone))?.total }.getOrNull()
        val nights = runCatching { BodySense.nights(bodyLog.nights(app, "watch"), emptyList(), bodyLog.nights(app, "phone")) }.getOrDefault(emptyList())
        val night = nights.lastOrNull { it.date == day }
        // The night that ended this morning and the one that began tonight.
        val asleep = nights.filter { it.date == day || it.date == day.plusDays(1) }.map { span(it, zone) }
        val chats = runCatching { c.messages.since(from).filter { it.at < untilMs }.groupingBy { it.convoTitle }.eachCount() }.getOrDefault(emptyMap())
        val open = Learner.questions(app).mapNotNull { keyOf(it.id) }
        return digest(
            day, zone, changes, marks, OfferLearning.dayType(day, slots), steps, bodyLog.restingOn(app, day),
            BodySense.median(bodyLog.restingBefore(app, day).takeLast(14)), bodyLog.pulse(app, day), night?.minutes, chats, Learner.facts(app), open,
            untilMs = untilMs, asleep = asleep,
            ticks = runCatching { c.database.readingDao().since("extra", from).map { it.at }.filter { it < untilMs } }.getOrDefault(emptyList()),
        )
    }

    /**
     * A day as the P4 read it, once, when it arrives: the Dell may read Monday on Thursday, so any of the last three
     * days, in the daytime, while he is up and not in class.
     */
    fun notice(read: Read?, now: ZonedDateTime, awake: Boolean, inClass: Boolean): BodySense.Notice? {
        read ?: return null
        val day = runCatching { LocalDate.parse(read.day) }.getOrNull() ?: return null
        val today = now.toLocalDate()
        if (!awake || inClass || now.hour !in 6..21 || read.summary.isBlank() || day.isBefore(today.minusDays(3)) || !day.isBefore(today)) return null
        val name = if (day == today.minusDays(1)) "Yesterday" else day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        return BodySense.Notice("day:${read.day}", "$name, as Skye saw it", read.summary, "read on the Dell's P4 from your phone's sensors; every number checked against them")
    }
}
