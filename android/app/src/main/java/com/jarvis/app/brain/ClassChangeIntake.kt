package com.jarvis.app.brain

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.sensors.SensorWorker
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A message arrived: does it change the timetable? This runs [ClassChanges] over the
 * notification's title and text against the units the phone knows. It then reads what the
 * word *means* ([Consequence.intake]):
 *  - news becomes a proposal;
 *  - the same news again is dropped;
 *  - a correction replaces the open card it corrects;
 *  - a word about a class that is already over, or that he does not have that day, is only
 *    said back in HEARD.
 *
 * The worker then turns proposals into cards and notifications with Accept / Ignore, as loud
 * as their class is near. The message text is read here and not kept. Only the one sentence
 * that said so is stored, as the excerpt on the card.
 */
object ClassChangeIntake {
    private const val TAG = "jarvis.changes"

    /** What became of one word: the change, what it meant, and its row when it became a card. */
    data class Proposed(val change: ScheduleChange, val intake: Consequence.Intake, val id: Long?) {
        /** A card waits on him because of it. */
        val carded: Boolean
            get() = id != null && intake.keep

        /** The HEARD line: what was read, then what Jarvis did with it. */
        fun line(today: LocalDate): String {
            val head = change.headline(today).removeSuffix("?")
            val against = intake.against
            return when (intake.outcome) {
                Consequence.Outcome.NEW -> head
                Consequence.Outcome.SUPERSEDES -> head + (against?.let { " — replaces “${Consequence.said(it)}”" } ?: "")
                Consequence.Outcome.CONTRADICTS_ACCEPTED -> head + (against?.let { " — you accepted “${Consequence.said(it)}”" } ?: "")
                Consequence.Outcome.DUPLICATE -> "$head — already heard"
                Consequence.Outcome.RESTATES -> "$head — as planned"
                Consequence.Outcome.OVER -> "$head — already over"
                Consequence.Outcome.NOT_HIS -> "$head — ${intake.reading.why.firstOrNull() ?: "not a class of his"}"
            }
        }
    }

    suspend fun handle(app: JarvisApp, title: String, text: String, today: LocalDate = LocalDate.now(), nowMs: Long = System.currentTimeMillis()): Proposed? {
        val db = app.container.database
        // No timetable yet (a new term, a reset Dell): the units he takes still name his classes, so a message about one is
        // still read (2026-10-27, ChatGPT's review: an empty timetable made this return before detecting anything). Their
        // usual days are unknown, so only what the message itself dates is placed.
        val timetable =
            runCatching { db.academicDao().slots() }.getOrDefault(emptyList()).ifEmpty {
                runCatching { db.academicDao().courses() }.getOrDefault(emptyList()).map { c ->
                    com.jarvis.app.data.local.CachedSlot("unit:${c.code}", c.id, c.code, c.title, -1, "00:00", "00:00", null, java.time.ZoneId.systemDefault().id)
                }
            }
        if (timetable.isEmpty()) return null
        val accepted = runCatching { db.scheduleChangeDao().accepted(today.toString()) }.getOrDefault(emptyList())
        val slots = ClassChanges.withExtras(timetable, accepted, today)
        val change = ClassChanges.detect(title, text, slots, today) ?: return null
        return propose(app, change, nowMs)
    }

    /**
     * Once per build: the last day's group lines read again by the class reader, each on its own day (2026-11-24: "COSC 428
     * Kesho 8am. Get ready to present…" and "Cosc 464 cat 2nd dec" were read by the old rules the same evening the
     * reader learnt them). What is already on record is not proposed twice ([Consequence.intake]).
     */
    suspend fun catchUp(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        val prefs = app.getSharedPreferences("jarvis_class_catchup", android.content.Context.MODE_PRIVATE)
        val build = com.jarvis.app.BuildConfig.VERSION_CODE
        if (prefs.getInt("caught_up", -1) == build) return
        prefs.edit().putInt("caught_up", build).apply()
        val lines = runCatching { app.container.messages.since(nowMs - 24 * 3_600_000L) }.getOrDefault(emptyList()).filter { it.group }
        for (m in lines) {
            val day = Instant.ofEpochMilli(m.at).atZone(ZoneId.systemDefault()).toLocalDate()
            runCatching { handle(app, m.convoTitle, m.text, day, nowMs) }
        }
    }

    /**
     * Read [change] against what is on record, and keep it as a proposal when it is news.
     * A change worked out elsewhere comes in here too (a listing read line by line, the
     * Dell's reading, an event poster), so every proposal passes the same checks and is one
     * kind of row.
     */
    suspend fun propose(app: JarvisApp, change: ScheduleChange, nowMs: Long = System.currentTimeMillis()): Proposed {
        val db = app.container.database
        val dao = db.scheduleChangeDao()
        val now = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val timetable = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val same =
            runCatching {
                val day = change.date.toString()
                // An event is checked against the whole day's events: its name can differ, the event cannot.
                if (change.kind == ScheduleChange.Kind.EVENT) dao.onDate(day) else dao.about(change.unit, day)
            }.getOrDefault(emptyList())
        val accepted = runCatching { dao.accepted(change.date.toString()) }.getOrDefault(emptyList()).filter { it.date == change.date.toString() }
        val intake = Consequence.intake(change, timetable, accepted, same, now)
        val id =
            if (intake.keep) {
                dao.put(
                    ScheduleChangeRow(
                        unit = change.unit,
                        kind = change.kind.name,
                        date = change.date.toString(),
                        time = change.time?.toString(),
                        venue = change.venue,
                        source = change.source,
                        excerpt = change.excerpt,
                        confidence = change.confidence,
                        status = ScheduleChangeRow.PROPOSED,
                        createdAt = nowMs,
                        decidedAt = null,
                        endTime = change.end?.toString(),
                    ),
                )
            } else null
        // A correction takes the card it corrects away; so does "as usual" after "moved".
        for (old in intake.supersede) runCatching { dao.decide(old, ScheduleChangeRow.SUPERSEDED, nowMs) }
        // From someone whose every word on his classes he took: applied now, with an undo ([Trust]).
        val record = runCatching { dao.from(now.toLocalDate().minusDays(60).toString()) }.getOrDefault(emptyList())
        val applied = id != null && Trust.applies(change, intake.outcome, record)
        if (applied && id != null) {
            runCatching { dao.decide(id, ScheduleChangeRow.ACCEPTED, nowMs) }
            settle(db, id, nowMs)
            Trust.markApplied(app, id, nowMs)
            // In her words, on the one list of what she did ([SkyeLog]); Undo there is the same undo as the card's.
            val dayWord = change.date.let { d -> "${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}" }
            EventLog.record(
                db, EventType.SKYE_ACTED, "change:$id",
                mapOf(
                    "line" to SkyeLog.applied(change.kind.name, change.unit, dayWord, change.time?.toString(), change.venue, Consequence.who(change.source)),
                    "from" to SkyeLog.FROM_MESSAGES,
                    "undo" to "change:$id",
                ),
                outcome = "acted",
                at = nowMs,
            )
        }
        // Every word is on record with what it meant: "why did Jarvis not tell me" is answerable.
        val r = intake.reading
        EventLog.record(
            db,
            EventType.SCHEDULE_CHANGE,
            id?.let { "change:$it" },
            mapOf(
                "unit" to change.unit, "kind" to change.kind.name, "date" to change.date.toString(), "confidence" to r.confidence,
                "relevance" to r.relevance.name, "horizon" to r.horizon.name, "urgency" to r.urgency.name, "surface" to r.surface.name,
                "supersedes" to intake.supersede.joinToString(",").ifBlank { null }, "why" to r.why.joinToString("; "),
            ),
            outcome = if (applied) "applied" else intake.outcome.name.lowercase(),
            at = nowMs,
        )
        Log.i(TAG, "${change.kind} for ${change.unit} on ${change.date} from ${change.source}: ${intake.outcome} (${r.why.joinToString("; ")})")
        if (id != null || intake.supersede.isNotEmpty()) SensorWorker.enqueue(app)
        return Proposed(change, intake, id)
    }

    /**
     * Proposals whose class came and went unanswered: history, not cards. This takes those
     * about days gone, then today's whose class is over. It returns how many.
     */
    suspend fun expire(db: JarvisDatabase, now: ZonedDateTime): Int {
        val dao = db.scheduleChangeDao()
        val nowMs = now.toInstant().toEpochMilli()
        var expired = runCatching { dao.expireBefore(now.toLocalDate().toString(), nowMs) }.getOrDefault(0)
        val timetable = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val accepted = runCatching { dao.accepted(now.toLocalDate().toString()) }.getOrDefault(emptyList())
        for (row in runCatching { dao.proposed() }.getOrDefault(emptyList()).filter { it.date == now.toLocalDate().toString() }) {
            val change = ClassChanges.fromRow(row) ?: continue
            if (Consequence.assess(change, timetable, accepted, now).horizon == Consequence.Horizon.OVER) {
                runCatching { dao.decide(row.id, ScheduleChangeRow.EXPIRED, nowMs) }
                expired++
            }
        }
        return expired
    }

    /**
     * Events read before 2026-10-08 were filed under their group's name ("Gamenights that are Kool"); the
     * poster itself, still in the message memory, names the event ("Movie Night"). Renamed once found.
     */
    suspend fun renameFromPosters(app: JarvisApp, today: LocalDate, nowMs: Long) {
        val dao = app.container.database.scheduleChangeDao()
        val rows = runCatching { dao.from(today.minusDays(1).toString()) }.getOrDefault(emptyList()).filter { it.kind == ScheduleChange.Kind.EVENT.name && Consequence.namedForChat(it) }
        if (rows.isEmpty()) return
        val heard = runCatching { app.container.messages.since(nowMs - 10L * 24 * 60 * 60_000L) }.getOrDefault(emptyList())
        for (r in rows) {
            val poster = posterFor(r, heard, ZoneId.systemDefault()) ?: continue
            val name = MessageText.headline(poster.text) ?: continue
            runCatching { dao.rename(r.id, name) }
        }
    }

    /**
     * The post that names event [r]: in its chat, with a name, and backed by the event itself — its room, or its own
     * time (2026-11-03: "Jose turn off pls", the newest line in the fellowship chat, renamed the 16:30 meeting it had
     * nothing to do with, and it showed on TODAY with "leave 16:17"). A line that says neither is chat, not the poster.
     */
    fun posterFor(r: ScheduleChangeRow, heard: List<com.jarvis.app.data.local.HeardMessage>, zone: ZoneId): com.jarvis.app.data.local.HeardMessage? {
        val chat = Consequence.chatOf(r.source)
        val venue = r.venue?.let { ClassChanges.eventVenue(it) }?.takeUnless { it.equals("Online", ignoreCase = true) }
        val time = r.time?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() }
        if (venue == null && time == null) return null
        return heard.lastOrNull { m ->
            val sent = Instant.ofEpochMilli(m.at).atZone(zone).toLocalDateTime()
            val backed = (venue != null && m.text.contains(venue.substringBefore(","), ignoreCase = true)) || (time != null && ChatRead.clock(m.text, sent) == time)
            (m.convoTitle.take(40).equals(chat, ignoreCase = true) || m.convo == chat.lowercase()) && backed && MessageText.headline(m.text) != null
        }
    }

    /**
     * He accepted [id]: a word about the same class and day that it contradicts, whether
     * accepted or still open, is superseded now, so the day bends one way and not two.
     */
    suspend fun settle(db: JarvisDatabase, id: Long, nowMs: Long) {
        val dao = db.scheduleChangeDao()
        val row = runCatching { dao.byId(id) }.getOrNull() ?: return
        for (other in runCatching { dao.about(row.unit, row.date) }.getOrDefault(emptyList())) {
            if ((other.status == ScheduleChangeRow.ACCEPTED || other.status == ScheduleChangeRow.PROPOSED) && Consequence.conflicts(row, other)) {
                runCatching { dao.decide(other.id, ScheduleChangeRow.SUPERSEDED, nowMs) }
            }
        }
    }

    /**
     * Undo on a cancelled, moved or online class (roadmap M2): the accepted change [id] is taken back, so the day reads
     * the timetable again everywhere — ring, TODAY, WEEK, the alarms — at the next build. False when it was not accepted.
     */
    suspend fun undo(db: JarvisDatabase, id: Long, nowMs: Long): Boolean {
        val dao = db.scheduleChangeDao()
        val row = runCatching { dao.byId(id) }.getOrNull()?.takeIf { it.status == ScheduleChangeRow.ACCEPTED } ?: return false
        dao.decide(row.id, ScheduleChangeRow.IGNORED, nowMs)
        EventLog.record(db, EventType.SCHEDULE_CHANGE, "change:${row.id}", mapOf("unit" to row.unit, "kind" to row.kind, "date" to row.date, "via" to "him"), outcome = "undone", at = nowMs)
        return true
    }

    /**
     * He answered one word about an event, Add or Ignore: the same event's other words — another name,
     * another group ([Consequence.sameEvent]) — close with it rather than asking again.
     */
    suspend fun closeTwins(db: JarvisDatabase, id: Long, nowMs: Long) {
        val dao = db.scheduleChangeDao()
        val row = runCatching { dao.byId(id) }.getOrNull() ?: return
        if (row.kind != ScheduleChange.Kind.EVENT.name) return
        for (other in runCatching { dao.onDate(row.date) }.getOrDefault(emptyList())) {
            if (other.status == ScheduleChangeRow.PROPOSED && Consequence.sameEvent(row, other)) {
                runCatching { dao.decide(other.id, ScheduleChangeRow.SUPERSEDED, nowMs) }
            }
        }
    }
}
