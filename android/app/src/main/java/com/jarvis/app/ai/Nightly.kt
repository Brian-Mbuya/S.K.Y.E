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
import com.jarvis.app.data.remote.ReflectOut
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
 * Skye's night on the P4 (2026-10-13, Brian: "i hope skye is using the p4, cause its currently idle, does it even
 * process my stuff"). Once a morning the phone sends yesterday as a digest built from its own sensors ([digest]):
 * where he was and what he had open there, the long stretches at home, steps, pulse, sleep, how many messages each
 * chat sent, what Skye already knows and what it cannot explain. The P4 (`POST /learning/reflect`) says the day back
 * and proposes what to learn; Python on the Dell keeps only what the digest backs.
 *
 * What comes back: the day in a few sentences, a card in the morning ([notice]); and its guesses, which become
 * Skye's questions with the guess first ([guessFor]) — a guess is never a fact until he answers.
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
    ): ReflectIn {
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val stays =
            Learner.stays(changes, to).mapNotNull { s -> Learner.Stay(s.place, maxOf(s.from, from), minOf(s.to, to)).takeIf { it.to - it.from >= STAY_MINUTES * 60_000L } }
        fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(HM)
        val out =
            stays.filter { !PlaceCapabilities.samePlace(it.place, "HOME") && !PlaceCapabilities.samePlace(it.place, "HOSTEL") }.map { s ->
                ReflectStay(s.place, clock(s.from), clock(s.to), ((s.to - s.from) / 60_000L).toInt(), Learner.focus(marks, s.from, s.to))
            }
        val home = stays.filter { PlaceCapabilities.samePlace(it.place, "HOME") || PlaceCapabilities.samePlace(it.place, "HOSTEL") }
        val bands =
            Learner.Band.entries.mapNotNull { b ->
                val a = day.atTime(b.hours.first, 0).atZone(zone).toInstant().toEpochMilli()
                val z = day.atTime(b.hours.last, 59).atZone(zone).toInstant().toEpochMilli()
                val parts = home.mapNotNull { s -> (maxOf(s.from, a) to minOf(s.to, z)).takeIf { it.second > it.first } }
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
            chats = chats.entries.sortedByDescending { it.value }.take(12).associate { it.key.take(60) to it.value },
            known = known,
            open = open.take(12),
        )
    }

    /** Skye's question ids as the Dell's keys: "learn.place.KINGS" → "place:KINGS". */
    fun keyOf(questionId: String): String? =
        when {
            questionId.startsWith(Learner.PLACE_Q) -> "place:" + questionId.removePrefix(Learner.PLACE_Q)
            questionId.startsWith(Learner.BAND_Q) -> "band:" + questionId.removePrefix(Learner.BAND_Q)
            else -> null
        }

    fun read(context: Context): Read? =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("read", null)?.let { json.decodeFromString(Read.serializer(), it) } }.getOrNull()

    /** The P4's guess for one of Skye's questions, from the last night's read. */
    fun guessFor(context: Context, questionId: String): ReflectProposal? = keyOf(questionId)?.let { k -> read(context)?.proposals?.firstOrNull { it.key == k } }

    /** How long between tries when the Dell is off. */
    private const val RETRY_MS = 30 * 60_000L

    /**
     * From the worker: once a morning (04:00–12:00), yesterday to the P4. Offline or the model off, it tries again in
     * half an hour; a read is kept for the day it is about.
     */
    suspend fun run(app: JarvisApp, now: ZonedDateTime, slots: List<com.jarvis.app.data.local.CachedSlot>) {
        if (now.hour !in 4..11) return
        val yesterday = now.toLocalDate().minusDays(1)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (read(app)?.day == yesterday.toString()) return
        val nowMs = now.toInstant().toEpochMilli()
        if (nowMs - prefs.getLong("tried", 0L) < RETRY_MS) return
        prefs.edit().putLong("tried", nowMs).apply()
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return
        val zone = now.zone
        val from = yesterday.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val changes = runCatching { c.database.eventDao().ofType(EventType.PLACE_CHANGED, from - 86_400_000L) }.getOrDefault(emptyList()).filter { it.at < to }
        val marks = com.jarvis.app.sensors.Sensors.usageMarksBetween(app, from, to).orEmpty()
        val bodyLog = com.jarvis.app.sensors.BodyLog
        val steps =
            runCatching {
                BodySense.steps(bodyLog.watchSteps(app, yesterday), BodySense.phoneHourly(bodyLog.phoneSamples(app), yesterday, zone))?.total
            }.getOrNull()
        val night = runCatching { BodySense.nights(bodyLog.nights(app, "watch"), emptyList(), bodyLog.nights(app, "phone")).lastOrNull { it.date == yesterday } }.getOrNull()
        val chats = runCatching { c.messages.since(from).filter { it.at < to }.groupingBy { it.convoTitle }.eachCount() }.getOrDefault(emptyMap())
        val facts = Learner.facts(app)
        val open = Learner.questions(app).mapNotNull { keyOf(it.id) }
        val body =
            digest(
                yesterday, zone, changes, marks, OfferLearning.dayType(yesterday, slots), steps, bodyLog.restingOn(app, yesterday),
                BodySense.median(bodyLog.restingBefore(app, yesterday).takeLast(14)), bodyLog.pulse(app, yesterday), night?.minutes, chats, facts, open,
            )
        val out: ReflectOut = runCatching { c.api(c.settings.baseUrl.first()).reflect("Bearer $token", body) }.getOrNull() ?: return
        if (out.why != null && out.summary.isBlank() && out.proposals.isEmpty()) return
        val read = Read(yesterday.toString(), nowMs, out.summary, out.proposals)
        prefs.edit().putString("read", json.encodeToString(Read.serializer(), read)).apply()
        Learner.forget()
    }

    /** The morning card: yesterday, as Skye saw it, once he is up, until noon. */
    fun notice(read: Read?, now: ZonedDateTime, awake: Boolean, inClass: Boolean): BodySense.Notice? {
        read ?: return null
        if (!awake || inClass || now.hour !in 5..11 || read.summary.isBlank() || read.day != now.toLocalDate().minusDays(1).toString()) return null
        return BodySense.Notice("day:${read.day}", "Yesterday, as Skye saw it", read.summary, "read on the Dell's P4 from your phone's sensors; every number checked against them")
    }
}
