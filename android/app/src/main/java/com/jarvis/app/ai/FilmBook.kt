package com.jarvis.app.ai

import android.content.Context
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.FilmCooperation
import com.jarvis.app.brain.FilmHome
import com.jarvis.app.brain.FilmPick
import com.jarvis.app.brain.FilmSlots
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.Learner
import com.jarvis.app.brain.OfferLearning
import com.jarvis.app.brain.Questions
import com.jarvis.app.brain.ScheduleEngine
import com.jarvis.app.capture.Checklists
import com.jarvis.app.data.remote.FilmFeedbackIn
import com.jarvis.app.data.remote.FilmListIn
import com.jarvis.app.data.remote.FilmListItem
import com.jarvis.app.data.remote.FilmSlate
import com.jarvis.app.data.remote.FilmTitleOut
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The phone's side of the films (2026-11-04). The Dell's P4 searches and judges; this keeps the week's slate so a pick works
 * with the Dell off, sends his checklist (titles only), plans the week's slots ([FilmSlots]) and walks him through a slot
 * as Skye's questions: how are you, here's what I'd put on, how was it. Nothing here calls a model, and nothing rings:
 * a slot is one notice, and everything else waits on HOME.
 */
object FilmBook {
    private const val TAG = "JarvisFilms"
    private const val PREFS = "jarvis_films"
    private const val SYNC_MS = 6 * 60 * 60_000L
    private const val RETRY_MS = 60 * 60_000L
    const val MOOD = "film.mood:"
    const val PICK = "film.pick:"
    const val VERDICT = "film.verdict:"
    const val WHICH = "film.which:"
    private const val KIND = FilmCooperation.KIND
    const val NOT_NOW = "Not now"
    private val VERDICTS = mapOf("Loved it" to "loved", "It was fine" to "fine", "Not for me" to "nope")
    const val DIDNT = "Didn't watch it"
    private const val NOT_SURE = "Not sure"

    /** Asked from a little before the slot until this long after it. */
    private const val ASK_BEFORE_MIN = 10L
    private const val ASK_AFTER_MIN = 90L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val chosenSer = MapSerializer(String.serializer(), String.serializer())
    private val slotSer = ListSerializer(Saved.serializer())

    @kotlinx.serialization.Serializable
    data class Saved(val date: String, val start: String, val minutes: Int, val free: Boolean, val score: Double = 0.0) {
        val slot: FilmSlots.Slot? get() = runCatching { FilmSlots.Slot(LocalDate.parse(date), LocalTime.parse(start), minutes, free, score) }.getOrNull()
    }

    @kotlinx.serialization.Serializable
    data class Watching(val imdbId: String, val title: String, val top: String? = null, val from: Long, val minutes: Int, val mood: String? = null)

    @kotlinx.serialization.Serializable
    data class Sent(val imdbId: String, val verdict: String, val mood: String? = null, val eventId: String)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // --- the slate, kept ---------------------------------------------------------------------------------------------

    fun slate(context: Context): FilmSlate? =
        runCatching { prefs(context).getString("slate", null)?.let { json.decodeFromString(FilmSlate.serializer(), it) } }.getOrNull()

    private fun Set<String>.without(context: Context) = this + (prefs(context).getStringSet("seen", emptySet()) ?: emptySet())

    fun titles(context: Context): List<FilmPick.Title> {
        val s = slate(context) ?: return emptyList()
        val seen = s.watched.toSet().without(context)
        return s.titles.filter { it.imdbId !in seen }.map(::title)
    }

    internal fun keep(context: Context, got: FilmSlate) {
        prefs(context).edit().putString("slate", json.encodeToString(FilmSlate.serializer(), got)).apply()
    }

    internal fun keepPlan(context: Context, slots: List<FilmSlots.Slot>) {
        val saved = slots.map { Saved(it.date.toString(), it.start.toString(), it.minutes, it.freeDay, it.score) }
        prefs(context).edit().putString("plan", json.encodeToString(slotSer, saved)).apply()
    }

    private fun title(t: FilmTitleOut) = FilmPick.Title(t.imdbId, t.kind, t.title, t.year, t.runtimeMin, t.rating, t.traits, t.tone, t.pitch, t.onList, t.surprise)

    /** The lists his checklist tasks hold: a task named for films, its steps the titles. */
    fun listItems(context: Context): List<FilmListItem> =
        Checklists.titles(context).filter { FILM_LIST.containsMatchIn(it) }.flatMap { Checklists.of(context, it) }.map { FilmListItem(it.text, it.done) }

    private val FILM_LIST = Regex("""(?i)\b(movies?|films?|series|shows?|watch ?list)\b""")

    /** His list to the Dell when it changed, and the slate back: at most every six hours, an hour after a failure. */
    suspend fun refresh(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        val p = prefs(app)
        if (nowMs - p.getLong("ok_at", 0L) < SYNC_MS || nowMs - p.getLong("tried_at", 0L) < RETRY_MS) return
        p.edit().putLong("tried_at", nowMs).apply()
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return
        val auth = "Bearer $token"
        val api = c.api(c.settings.baseUrl.first())
        val items = listItems(app)
        val chosen = chosen(app)
        val hash = (items.toString() + chosen).hashCode()
        runCatching {
            // A line the catalog did not know yet is asked about again: the first send may come before the first download.
            val unknown = slate(app)?.list.orEmpty().any { it.status == "unknown" } || slate(app) == null
            if (items.isNotEmpty() && (hash != p.getInt("list_hash", 0) || unknown)) {
                api.putFilmList(auth, FilmListIn(items, chosen))
                p.edit().putInt("list_hash", hash).apply()
            }
            val got = api.filmSlate(auth)
            keep(app, got)
            p.edit().putLong("ok_at", nowMs).apply()
            Log.i(TAG, "slate: ${got.titles.size} titles, judged ${got.status.judged}/${got.status.pool}")
        }.onFailure { Log.i(TAG, "slate: ${it.javaClass.simpleName}") }
    }

    /** Ask again at the next tick (his answer to "which one?" should not wait six hours). */
    private fun soon(context: Context) {
        prefs(context).edit().putLong("ok_at", 0L).putLong("tried_at", 0L).apply()
    }

    private fun chosen(context: Context): Map<String, String> =
        runCatching { prefs(context).getString("chosen", null)?.let { json.decodeFromString(chosenSer, it) } }.getOrNull().orEmpty()

    // --- the week's slots --------------------------------------------------------------------------------------------

    fun plan(context: Context): List<FilmSlots.Slot> =
        runCatching { prefs(context).getString("plan", null)?.let { json.decodeFromString(slotSer, it) } }.getOrNull().orEmpty().mapNotNull { it.slot }

    /** The next seven days read from the context: its classes and blocks, his calendar; the pattern from the class days he heard. */
    suspend fun replan(app: JarvisApp, ctx: JarvisContext, nowMs: Long) {
        val zone = ctx.now.zone
        val today = ctx.now.toLocalDate()
        val refs = runCatching { app.container.database.eventDao().ofType(EventType.CLASS_CONFIRMED, nowMs - 28L * 86_400_000L) }.getOrDefault(emptyList()).mapNotNull { it.refId }
        val rate = FilmSlots.classRate(FilmSlots.datesOf(refs), today)
        val days =
            (0L..6L).map { i ->
                val d = today.plusDays(i)
                val classes = runCatching { ScheduleEngine.today(ClassChanges.apply(ctx.slots, d, ctx.changes), d.atTime(LocalTime.NOON).atZone(zone)) }.getOrDefault(emptyList())
                val items =
                    // Today as the context replanned it: a raw plan still holds the gym he already did (2026-11-05: no offer on a free evening).
                    (if (i == 0L) ctx.routineToday else runCatching { RoutinePlanner.day(ctx.routine, ctx.slots, d, zone, today = today) }.getOrDefault(emptyList())) +
                        // An event from a chat is optional (a heads-up, "if you're going"): it does not take his evening from a film. A class does.
                        classes.filter { !it.optional }.map { RoutineItem("class:${it.code}", it.code, it.start, it.end, it.venue) } +
                        ctx.calendar.filter { it.busy && !it.allDay && it.start.toLocalDate() == d }.map { RoutineItem("calendar", it.title, it.start, it.end, null) }
                FilmSlots.Day(
                    d,
                    items,
                    classHeard = classes.any { !it.optional },
                    classRate = rate[d.dayOfWeek] ?: 0.0,
                    deadlineSoon = ctx.deadlines.any { a -> a.assessmentDate.take(10).let { it == d.toString() || it == d.plusDays(1).toString() } },
                )
            }
        val learned = learned(app, nowMs, zone, ctx)
        val slots =
            FilmSlots.plan(
                days,
                zone,
                ctx.now,
                done = doneDays(app),
                learned = learned,
            )
        // An offer already made today stays where it is until it is answered or its moment has gone; re-reading it every tick
        // would make a new offer each time. A class announced on top of it ends it.
        val held = offered(app, ctx.now)?.takeIf { FilmSlots.clashes(it, days.first()).not() }
        keepPlan(app, (listOfNotNull(held) + slots.filter { held == null || it.date != today }).sortedBy { it.date })
    }

    private fun doneDays(context: Context): Set<LocalDate> =
        prefs(context).getStringSet("done_days", emptySet()).orEmpty().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()

    private fun done(context: Context, date: String) {
        val p = prefs(context)
        p.edit().putStringSet("done_days", p.getStringSet("done_days", emptySet()).orEmpty() + date.take(10)).apply()
    }

    /** Today's offer once its moment has come. Past its moment with no answer, he is marked as having ignored it and it is over. */
    private fun offered(context: Context, now: ZonedDateTime): FilmSlots.Slot? {
        val slot = plan(context).firstOrNull { it.date == now.toLocalDate() } ?: return null
        if (slot.date in doneDays(context)) return null
        val at = slot.date.atTime(slot.start).atZone(now.zone)
        if (now.isBefore(at.minusMinutes(ASK_BEFORE_MIN))) return null
        if (now.isBefore(at.plusMinutes(ASK_AFTER_MIN))) return slot
        decided(context, slot.id, FilmCooperation.IGNORED)
        done(context, slot.id)
        return null
    }

    /** Skye's own record for the planner: his answers to past slots, and where he usually is at an hour on days like this. */
    private suspend fun learned(app: JarvisApp, nowMs: Long, zone: java.time.ZoneId, ctx: JarvisContext): FilmSlots.Learned {
        val dao = app.container.database.eventDao()
        val answers = runCatching { FilmCooperation.of(dao.ofType(EventType.SUGGESTION_DECIDED, nowMs - 90L * 86_400_000L), nowMs) }.getOrDefault(FilmCooperation(emptyMap(), FilmCooperation.Tally()))
        val moves = runCatching { dao.ofType(EventType.PLACE_CHANGED, nowMs - 28L * 86_400_000L) }.getOrDefault(emptyList())
        fun kind(d: LocalDate) = OfferLearning.dayType(d, ctx.slots)
        val home = FilmHome.rates(Learner.stays(moves, nowMs).filter { it.place == "HOME" }.map { it.from to it.to }, zone, ::kind)
        val facts = runCatching { Learner.facts(app) }.getOrNull()
        val said = Questions.answers(app)
        return FilmSlots.Learned(
            score = { d, h ->
                val type = kind(d)
                // Gaming is his own free time, so a film can have it (2026-11-05: keeping it clear left no evening at all). It only
                // counts a little against the hour, since he may well want the game.
                val stated = h in Questions.gamingHours(said, weekend = d.dayOfWeek.value >= 6)
                val doing =
                    when (facts?.at(type, h)?.value) {
                        Learner.Doing.RESTING -> 0.3
                        Learner.Doing.GAMING -> -0.1
                        Learner.Doing.STUDYING, Learner.Doing.CHORES -> -0.3
                        else -> 0.0
                    } + if (stated) -0.1 else 0.0
                1.5 * answers.at(type, h) + ((home(type, h) ?: 0.5) - 0.5) + doing
            },
            perWeek = answers.perWeek,
        )
    }

    /** What his body and week say right now, kept for a pick made with no context at hand. */
    private fun hints(context: Context, ctx: JarvisContext) {
        val night = ctx.sleepNights.lastOrNull()
        val short = night != null && night.minutes < 360 && !night.date.isBefore(ctx.now.toLocalDate().minusDays(1))
        val unwell = runCatching { com.jarvis.app.brain.HomeWhy.today(com.jarvis.app.brain.HomeWhy.answers(context), ctx.now.toLocalDate())?.why == com.jarvis.app.brain.HomeWhy.Reason.UNWELL }.getOrDefault(false)
        val d = ctx.now.toLocalDate()
        val due = ctx.deadlines.any { a -> (0L..1L).any { a.assessmentDate.take(10) == d.plusDays(it).toString() } }
        prefs(context).edit().putBoolean("tired", short || unwell).putBoolean("due", due).apply()
    }

    /** One worker tick. Each part is its own failure: none may hold up the tick. */
    suspend fun tick(app: JarvisApp, ctx: JarvisContext, nowMs: Long, inClass: Boolean) {
        runCatching { hints(app, ctx) }
        runCatching { flush(app) }
        runCatching { flushDecided(app, ctx.now.zone, ctx.slots) }
        refresh(app, nowMs)
        runCatching { replan(app, ctx, nowMs) }.onFailure { Log.w(TAG, "plan: ${it.javaClass.simpleName}") }
        runCatching { notice(app, ctx.now, inClass, ctx.assessment.asleep) }
    }

    private suspend fun flush(app: JarvisApp) {
        val p = prefs(app)
        val raw = p.getString("to_send", null) ?: return
        val outgoing = runCatching { json.decodeFromString(ListSerializer(Sent.serializer()), raw) }.getOrDefault(emptyList())
        outgoing.forEach { app.container.outbox.queueFilmFeedback(FilmFeedbackIn(it.eventId, it.imdbId, it.verdict, it.mood)) }
        p.edit().remove("to_send").apply()
    }

    /** His takes and turn-downs into the event log, where [OfferLearning] reads them and the next plan moves. */
    private suspend fun flushDecided(app: JarvisApp, zone: java.time.ZoneId, slots: List<com.jarvis.app.data.local.CachedSlot>) {
        val p = prefs(app)
        val raw = p.getStringSet("decided", emptySet()).orEmpty()
        for (line in raw) {
            val (id, decision) = line.split('|').takeIf { it.size == 2 } ?: continue
            val day = runCatching { LocalDate.parse(id.substringBefore('@')) }.getOrNull() ?: continue
            val hour = runCatching { LocalTime.parse(id.substringAfter('@')).hour }.getOrNull() ?: continue
            val fields = OfferLearning.logged(KIND, hour, OfferLearning.dayType(day, slots), decision, id)
            com.jarvis.app.brain.EventLog.record(app.container.database, EventType.SUGGESTION_DECIDED, KIND, fields, outcome = decision)
        }
        if (raw.isNotEmpty()) p.edit().remove("decided").apply()
    }

    private fun decided(context: Context, slot: String, decision: String) {
        val p = prefs(context)
        p.edit().putStringSet("decided", p.getStringSet("decided", emptySet()).orEmpty() + "$slot|$decision").apply()
    }

    private fun send(context: Context, imdbId: String, verdict: String, mood: String?) {
        val p = prefs(context)
        val so = runCatching { json.decodeFromString(ListSerializer(Sent.serializer()), p.getString("to_send", "[]")!!) }.getOrDefault(emptyList())
        p.edit().putString("to_send", json.encodeToString(ListSerializer(Sent.serializer()), so + Sent(imdbId, verdict, mood, UUID.randomUUID().toString()))).apply()
    }

    private fun due(context: Context, now: ZonedDateTime): FilmSlots.Slot? =
        plan(context).firstOrNull { s ->
            val at = s.date.atTime(s.start).atZone(now.zone)
            !now.isBefore(at.minusMinutes(ASK_BEFORE_MIN)) && now.isBefore(at.plusMinutes(ASK_AFTER_MIN))
        }

    /** The one notice for a slot: never in class or asleep, once. The question itself waits on HOME either way. */
    private fun notice(context: Context, now: ZonedDateTime, inClass: Boolean, asleep: Boolean) {
        val slot = due(context, now) ?: return
        val p = prefs(context)
        if (inClass || asleep || titles(context).isEmpty() || p.getString("noticed", null) == slot.id) return
        p.edit().putString("noticed", slot.id).apply()
        com.jarvis.app.notifications.FilmNotifier.show(context, slot)
    }

    // --- his answers ---------------------------------------------------------------------------------------------------

    /** The question a film owes him now, before anything else Skye might ask: a verdict, a slot's mood, then its pick. */
    fun question(context: Context, now: ZonedDateTime): Questions.Question? {
        val answered = Questions.answers(context).keys
        watching(context)?.let { w ->
            if (now.toInstant().toEpochMilli() >= w.from + w.minutes * 60_000L && VERDICT + w.imdbId !in answered) {
                return Questions.Question(VERDICT + w.imdbId, "How was ${w.title}?", "Your answer is what teaches Skye your taste.", Questions.Kind.ONE, VERDICTS.keys.toList() + DIDNT)
            }
        }
        val slot = onDemand(context, now) ?: due(context, now) ?: return null
        if (titles(context).isEmpty() || MOOD + slot.id in answered && PICK + slot.id in answered) return null
        val mood = prefs(context).getString("mood:${slot.id}", null)?.let { FilmPick.Mood.of(it) }
        if (mood != null) return pickQuestion(context, slot, mood)
        if (MOOD + slot.id in answered) return null
        return Questions.Question(MOOD + slot.id, "Time to watch something. How are you?", "You've got ${hours(slot.minutes)} free. Skye picks for the mood you're in.", Questions.Kind.ONE, FilmPick.Mood.entries.map { it.said } + NOT_NOW)
    }

    // --- a film when he asks for one ---------------------------------------------------------------------------------

    private const val NOW_SLOT = "now_slot"

    /** He asked for a film (the bar, or [com.jarvis.app.brain.Adapt] easing the day off): a slot of its own, now. */
    fun askNow(context: Context, now: ZonedDateTime, minutes: Int = minutesUntilBed(now), mood: FilmPick.Mood? = null): FilmSlots.Slot {
        val slot = FilmSlots.Slot(now.toLocalDate(), now.toLocalTime().withSecond(0).withNano(0), minutes, false)
        prefs(context).edit().putString(NOW_SLOT, json.encodeToString(Saved.serializer(), Saved(slot.date.toString(), slot.start.toString(), minutes, false))).apply()
        if (mood != null) prefs(context).edit().putString("mood:${slot.id}", mood.said).apply()
        return slot
    }

    /** The slot he asked for, while it is fresh (an hour and a half) and not yet answered. */
    private fun onDemand(context: Context, now: ZonedDateTime): FilmSlots.Slot? {
        val slot = runCatching { prefs(context).getString(NOW_SLOT, null)?.let { json.decodeFromString(Saved.serializer(), it).slot } }.getOrNull() ?: return null
        val at = slot.date.atTime(slot.start).atZone(now.zone)
        return slot.takeIf { now.isBefore(at.plusMinutes(ASK_AFTER_MIN)) && PICK + it.id !in Questions.answers(context).keys }
    }

    /** Minutes from [now] until a film must end for his 23:00 bed (2026-11-03 target): 45 to 180. */
    fun minutesUntilBed(now: ZonedDateTime): Int {
        val bed = now.toLocalDate().atTime(23, 0).atZone(now.zone)
        val left = java.time.Duration.between(now, bed).toMinutes().toInt() - 10
        return left.coerceIn(45, 180)
    }

    /** A mood in his words ("sad", "wreck me", "I'm happy"), or null. */
    fun moodIn(text: String): FilmPick.Mood? {
        val low = text.lowercase(java.util.Locale.ROOT)
        FilmPick.Mood.entries.firstOrNull { low.contains(it.said.lowercase(java.util.Locale.ROOT)) }?.let { return it }
        return when {
            Regex("""\b(cry|wreck|devastat|emotional|heartbreak)""").containsMatchIn(low) -> FilmPick.Mood.WRECK_ME
            Regex("""\b(sad|down|depress|low)\b""").containsMatchIn(low) -> FilmPick.Mood.DEPRESSED
            Regex("""\b(lonely|alone)\b""").containsMatchIn(low) -> FilmPick.Mood.LONELY
            Regex("""\b(happy|good mood|great)\b""").containsMatchIn(low) -> FilmPick.Mood.HAPPY
            Regex("""\b(motivat|inspir|pumped)""").containsMatchIn(low) -> FilmPick.Mood.MOTIVATED
            else -> null
        }
    }

    /**
     * "I want to watch a movie", at any hour (2026-11-19: it was saved as the task "Watch a movie"). The picks for his mood
     * and the time he has before bed, said at once; the same picks wait on HOME to be tapped, which starts it and later asks
     * how it was (his verdict teaches the slate).
     */
    fun onDemandAnswer(context: Context, now: ZonedDateTime, text: String): String {
        val mood = moodIn(text)
        val minutes = minutesUntilBed(now)
        val late = now.hour >= 22 || now.hour < 5
        if (titles(context).isEmpty()) {
            val synced = prefs(context).getLong("ok_at", 0L)
            return "I can't pick yet: your film list hasn't reached the phone" + (if (synced == 0L) " (the Dell has never sent it)." else ".") +
                " It comes from the Dell, so it needs Tailscale on. I'll ask again when it lands."
        }
        askNow(context, now, minutes, mood)
        val picks = picks(context, mood ?: FilmPick.Mood.OKAY, minutes).take(3)
        if (picks.isEmpty()) return "Nothing on your list fits ${hours(minutes)} before bed. Try a shorter one tomorrow evening."
        val head =
            if (late) "It's late, so something short (${hours(minutes)}) before you sleep:"
            else "You've got ${hours(minutes)} before bed. " + (mood?.let { "For ${it.said.lowercase(java.util.Locale.ROOT)}:" } ?: "Here's what I'd put on:")
        return head + "\n" + picks.joinToString("\n") { p -> "- **${p.title.title}**" + listOfNotNull(p.title.year?.toString(), p.fits, "%.1f".format(p.title.rating)).joinToString(" · ", " · ") } +
            "\n^ Tap one on HOME to start it. Say a mood (\"wreck me\", \"I'm down\") for different picks."
    }

    private fun hours(minutes: Int) = if (minutes >= 60) "${minutes / 60} h" + (if (minutes % 60 >= 10) " ${minutes % 60} min" else "") else "$minutes min"

    private fun moment(context: Context, mood: FilmPick.Mood, minutes: Int): FilmPick.Moment {
        val p = prefs(context)
        return FilmPick.Moment(mood, minutes, tired = p.getBoolean("tired", false), deadlineSoon = p.getBoolean("due", false), lastTop = p.getString("last_top", null))
    }

    /** The picks for this mood and this much time; the Dell may be off. */
    fun picks(context: Context, mood: FilmPick.Mood, minutes: Int): List<FilmPick.Pick> =
        FilmPick.pick(titles(context), slate(context)?.taste.orEmpty(), moment(context, mood, minutes))

    private fun pickQuestion(context: Context, slot: FilmSlots.Slot, mood: FilmPick.Mood): Questions.Question? {
        val picks = picks(context, mood, slot.minutes)
        if (picks.isEmpty()) return null
        val detail = picks.joinToString("\n\n") { describe(it) }
        return Questions.Question(PICK + slot.id, "${mood.said}: here's what I'd put on", detail, Questions.Kind.ONE, picks.map { it.title.title } + NOT_NOW)
    }

    /** Title, year, length, tone, rating, why, and the pitch the P4 wrote without seeing the ending. */
    fun describe(p: FilmPick.Pick): String {
        val t = p.title
        val head = listOfNotNull(t.title, t.year?.toString(), p.fits, t.tone, "%.1f".format(t.rating)).joinToString(" · ")
        return listOf(head, p.why, t.pitch).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** "Which one did you mean?" for a line of his list where the bar turns on the answer. */
    fun whichQuestions(context: Context): List<Questions.Question> {
        val done = chosen(context).keys
        return slate(context)?.list.orEmpty().filter { it.status == "ask" && it.text !in done && it.choices.isNotEmpty() }.map { l ->
            Questions.Question(WHICH + l.text, "Which “${l.text}” on your list?", "It only counts if it's rated 7.5 or above, so it matters which.", Questions.Kind.ONE, l.choices.map { it.label } + NOT_SURE)
        }
    }

    /** Called with every answer to a question of ours. */
    fun answered(context: Context, id: String, values: List<String>, nowMs: Long = System.currentTimeMillis()) {
        val v = values.firstOrNull().orEmpty()
        val p = prefs(context)
        when {
            id.startsWith(MOOD) -> {
                val slot = id.removePrefix(MOOD)
                if (FilmPick.Mood.of(v) != null) p.edit().putString("mood:$slot", v).apply() else decline(context, slot)
            }
            id.startsWith(PICK) -> {
                val slot = id.removePrefix(PICK)
                val mood = p.getString("mood:$slot", null)
                val hit = titles(context).firstOrNull { it.title == v }
                if (hit != null) {
                    start(context, hit, mood, nowMs)
                    decided(context, slot, OfferLearning.TAKEN)
                    done(context, slot)
                } else {
                    decline(context, slot)
                }
            }
            id.startsWith(VERDICT) -> {
                val w = watching(context)
                val imdbId = id.removePrefix(VERDICT)
                VERDICTS[v]?.let { send(context, imdbId, it, w?.mood) }
                // Not watched after all: back on the slate.
                if (v == DIDNT) p.edit().putStringSet("seen", (p.getStringSet("seen", emptySet()) ?: emptySet()) - imdbId).apply()
                p.edit().remove("watching").apply()
            }
            id.startsWith(WHICH) -> {
                val text = id.removePrefix(WHICH)
                val line = slate(context)?.list.orEmpty().firstOrNull { it.text == text }
                val hit = line?.choices?.firstOrNull { it.label == v }?.imdbId
                if (hit != null) p.edit().putString("chosen", json.encodeToString(chosenSer, chosen(context) + (text to hit))).apply()
                soon(context)
            }
        }
    }

    private fun decline(context: Context, slot: String) {
        val p = prefs(context)
        decided(context, slot, OfferLearning.DECLINED)
        done(context, slot)
    }

    fun watching(context: Context): Watching? =
        runCatching { prefs(context).getString("watching", null)?.let { json.decodeFromString(Watching.serializer(), it) } }.getOrNull()

    /** He is watching it: off the slate at once, and asked about when it should be over. A series gets a sitting's length. */
    fun start(context: Context, t: FilmPick.Title, mood: String?, nowMs: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val minutes = if (t.series) 180 else t.runtimeMin ?: 120
        p.edit()
            .putString("watching", json.encodeToString(Watching.serializer(), Watching(t.imdbId, t.title, t.top, nowMs, minutes, mood)))
            .putStringSet("seen", (p.getStringSet("seen", emptySet()) ?: emptySet()) + t.imdbId)
            .putString("last_top", t.top)
            .apply()
        send(context, t.imdbId, "watching", mood)
    }

    /** For the adb dump: release builds keep their data private, and this is how an offer's absence gets explained. */
    fun lines(context: Context): List<String> {
        val p = prefs(context)
        val s = slate(context)
        return listOf("slate ${s?.titles?.size ?: 0} titles · read ${s?.status?.judged ?: 0}/${s?.status?.pool ?: 0} · usable now ${titles(context).size} · synced ${p.getLong("ok_at", 0L)}") +
            plan(context).map { "offer ${it.id} up to ${it.minutes} min · score ${"%.2f".format(it.score)} · free day ${it.freeDay}" } +
            listOf("answered days ${doneDays(context).sorted()} · noticed ${p.getString("noticed", null)} · watching ${watching(context)?.title}")
    }

    // --- what HOME shows ---------------------------------------------------------------------------------------------

    /** "16:00 · Love Through a Prism": what is ready on a day with a slot still ahead; null any other time. */
    fun today(context: Context, now: ZonedDateTime): String? {
        val slot = plan(context).firstOrNull { it.date == now.toLocalDate() && now.toLocalTime().isBefore(it.start) } ?: return null
        val best = picks(context, FilmPick.Mood.OKAY, slot.minutes).firstOrNull() ?: return null
        return "${slot.start} · ${best.title.title}"
    }

    /**
     * Today's film slot still ahead and the best pick for it, for the free-time offer on HOME and TASKS (2026-12-01, Brian:
     * "movie recommendation during free time" — [today] had lost its only screen with the old HUD, so a slot reached him
     * only as a notice at its minute). Null once he answered it or there is none.
     */
    fun offerToday(context: Context, now: ZonedDateTime): Pair<FilmSlots.Slot, FilmPick.Pick>? {
        val decided = prefs(context).getStringSet("decided", emptySet()).orEmpty().map { it.substringBefore('|') }.toSet() + doneDays(context).map { it.toString() }
        val slot = plan(context).firstOrNull { it.date == now.toLocalDate() && now.toLocalTime().isBefore(it.start.plusMinutes(30)) && it.id !in decided && it.date.toString() !in decided } ?: return null
        val best = picks(context, FilmPick.Mood.OKAY, slot.minutes).firstOrNull() ?: return null
        return slot to best
    }

    /** His take or turn-down of a slot offered on HOME or TASKS: learned like a notice's answer ([FilmCooperation]). */
    fun answerOffer(context: Context, slotId: String, taken: Boolean) = decided(context, slotId, if (taken) OfferLearning.TAKEN else OfferLearning.DECLINED)

    /** The worker wakes for the slot itself, so the notice is on time and not at the next tick. */
    fun ticks(context: Context, now: ZonedDateTime): List<ZonedDateTime> =
        plan(context).map { it.date.atTime(it.start).atZone(now.zone) }.filter { it.isAfter(now) }.take(1)
}
