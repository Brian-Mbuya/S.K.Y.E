package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * What the phone remembers of its own day (pre-LLM upgrade, 2026-09-21) —
 * the dataset a future model reasons over, and what the deterministic
 * engines learn from now. Five tables:
 *
 * - [EventRow]: one thing that happened — a place change, a reminder shown,
 *   a task done, a workout finished — with the context it happened in and,
 *   when there is one, its outcome.
 * - [TravelRow]: one trip between two named places, as the place log saw
 *   it, so "leave by" is his own history and not a guess.
 * - [InterventionRow]: one thing Jarvis is doing about one event — the
 *   class at 13:00, today's budget — with its state and how loud it has
 *   had to be. The screen, the notification and the alarm all read this row.
 * - [PlaceCandidateRow]: a Wi-Fi network seen somewhere for long enough to
 *   be worth a name, waiting for one tap.
 * - [WorkoutRow]: one gym session: what was done, what was skipped, how long.
 */
@Entity(tableName = "events")
data class EventRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Epoch millis. */
    val at: Long,
    /** One of [com.jarvis.app.brain.EventType]. */
    val type: String,
    /** The reminder, class, task, place or intervention this is about. */
    val refId: String?,
    /** A small JSON snapshot of the context — place, battery, state. */
    val context: String?,
    /** completed / snoozed / missed / skipped … once it is known. */
    val outcome: String?,
)

@Dao
interface EventDao {
    @Insert suspend fun put(row: EventRow): Long

    @Query("SELECT * FROM events WHERE at >= :sinceMillis ORDER BY at ASC")
    suspend fun since(sinceMillis: Long): List<EventRow>

    @Query("SELECT * FROM events WHERE type = :type AND at >= :sinceMillis ORDER BY at ASC")
    suspend fun ofType(type: String, sinceMillis: Long): List<EventRow>

    @Query("SELECT * FROM events WHERE refId = :refId ORDER BY at ASC")
    suspend fun about(refId: String): List<EventRow>

    @Query("SELECT COUNT(*) FROM events") suspend fun count(): Int

    @Query("DELETE FROM events WHERE at < :beforeMillis") suspend fun prune(beforeMillis: Long)
}

@Entity(tableName = "travel_history")
data class TravelRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fromPlace: String,
    val toPlace: String,
    val minutes: Int,
    /** Epoch millis, when the last reading at [fromPlace] was taken. */
    val departedAt: Long,
    /** 1 = Monday … 7 = Sunday, in the phone's zone. */
    val dayOfWeek: Int,
    val hour: Int,
)

@Dao
interface TravelDao {
    @Insert suspend fun put(row: TravelRow)

    @Query("SELECT * FROM travel_history WHERE fromPlace = :from AND toPlace = :to ORDER BY departedAt DESC LIMIT 60")
    suspend fun between(from: String, to: String): List<TravelRow>

    @Query("SELECT * FROM travel_history ORDER BY departedAt DESC LIMIT 400")
    suspend fun recent(): List<TravelRow>

    @Query("SELECT MAX(departedAt) FROM travel_history") suspend fun lastDepartedAt(): Long?
}

@Entity(tableName = "interventions")
data class InterventionRow(
    /** "class:COSC 434:2026-09-21", "budget:day:2026-09-21". */
    @PrimaryKey val id: String,
    /** CLASS / BUDGET / REMINDER / TASK. */
    val type: String,
    /** The class code, the reminder id, the budget period. */
    val eventId: String,
    /** The event's state as last computed — UPCOMING, PREPARE, LEAVE_NOW …; or the budget band. */
    val status: String,
    /** How loud Jarvis has had to be so far: 0 = nothing yet, 1..5. */
    val level: Int,
    /** Epoch millis; null when the event has no clock. */
    val startsAt: Long?,
    val leaveAt: Long?,
    val destination: String?,
    val currentPlace: String?,
    /** What he said, if anything: going / skipped / done / snoozed. */
    val response: String?,
    /** Epoch millis of the response. */
    val respondedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    /** The final word once the event is over: completed / missed / skipped / resolved. */
    val outcome: String?,
)

@Dao
interface InterventionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: InterventionRow)

    @Query("SELECT * FROM interventions WHERE id = :id") suspend fun byId(id: String): InterventionRow?

    /** Live ones: not yet given an outcome. */
    @Query("SELECT * FROM interventions WHERE outcome IS NULL ORDER BY createdAt ASC")
    suspend fun open(): List<InterventionRow>

    @Query("SELECT * FROM interventions WHERE updatedAt >= :sinceMillis ORDER BY updatedAt DESC")
    suspend fun since(sinceMillis: Long): List<InterventionRow>

    @Query("UPDATE interventions SET response = :response, respondedAt = :at, updatedAt = :at WHERE id = :id")
    suspend fun respond(id: String, response: String, at: Long)

    @Query("DELETE FROM interventions WHERE updatedAt < :beforeMillis AND outcome IS NOT NULL")
    suspend fun prune(beforeMillis: Long)

    /** Rows never answered and not touched since [beforeMillis] (2026-11-13: 40 of them back to 27 Oct, read on every build). */
    @Query("DELETE FROM interventions WHERE updatedAt < :beforeMillis AND outcome IS NULL")
    suspend fun pruneUnanswered(beforeMillis: Long)
}

@Entity(tableName = "place_candidates")
data class PlaceCandidateRow(
    /** The Wi-Fi name; the phone never sends it anywhere. */
    @PrimaryKey val ssid: String,
    val lat: Double?,
    val lon: Double?,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    /** Readings taken while on it, spread over at least [com.jarvis.app.brain.PlaceResolver.DWELL_MINUTES]. */
    val samples: Int,
    /** He said "not a place" — never ask again. */
    val declined: Boolean,
)

@Dao
interface PlaceCandidateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: PlaceCandidateRow)

    @Query("SELECT * FROM place_candidates WHERE ssid = :ssid") suspend fun byName(ssid: String): PlaceCandidateRow?

    @Query("SELECT * FROM place_candidates WHERE declined = 0 ORDER BY lastSeenAt DESC")
    suspend fun pending(): List<PlaceCandidateRow>

    /** Every network seen since [sinceMs], declined ones too: Settings can still name one he waved off. */
    @Query("SELECT * FROM place_candidates WHERE lastSeenAt >= :sinceMs ORDER BY lastSeenAt DESC")
    suspend fun seenSince(sinceMs: Long): List<PlaceCandidateRow>

    @Query("DELETE FROM place_candidates WHERE ssid = :ssid") suspend fun delete(ssid: String)
}

/** A change to the timetable a message announced; proposed until he taps. */
@Entity(tableName = "schedule_changes")
data class ScheduleChangeRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** "COSC 434" */
    val unit: String,
    /** A [com.jarvis.app.brain.ScheduleChange.Kind] name. */
    val kind: String,
    /** "2026-09-21" — the day it applies to. */
    val date: String,
    /** "14:00", for MOVED / EXTRA / ASSESSMENT. */
    val time: String?,
    val venue: String?,
    val source: String,
    val excerpt: String,
    val confidence: Double,
    /** proposed / accepted / ignored — or superseded (a later word replaced it) / expired (its class was over unanswered). */
    val status: String,
    val createdAt: Long,
    val decidedAt: Long?,
    /** "13:00" — when it ends, when the message gave a range (v10, 2026-09-28); else the class's own length. */
    val endTime: String? = null,
) {
    companion object {
        const val PROPOSED = "proposed"
        const val ACCEPTED = "accepted"
        const val IGNORED = "ignored"

        /** A later word about the same class and day replaced it before he answered (2026-09-25). */
        const val SUPERSEDED = "superseded"

        /** Its class came and went while it waited for an answer: history, not a card (2026-09-25). */
        const val EXPIRED = "expired"
    }
}

@Dao
interface ScheduleChangeDao {
    @Insert suspend fun put(row: ScheduleChangeRow): Long

    @Query("SELECT * FROM schedule_changes WHERE status = 'proposed' ORDER BY createdAt DESC")
    suspend fun proposed(): List<ScheduleChangeRow>

    @Query("SELECT * FROM schedule_changes WHERE status = 'accepted' AND date >= :fromDate ORDER BY date")
    suspend fun accepted(fromDate: String): List<ScheduleChangeRow>

    /** Every live word about this unit, kind and day — a later one can differ from the first. */
    @Query("SELECT * FROM schedule_changes WHERE unit = :unit AND kind = :kind AND date = :date AND status != 'ignored'")
    suspend fun allSame(unit: String, kind: String, date: String): List<ScheduleChangeRow>

    /** Every word about this unit's day, in any state: what a new one repeats, replaces or contradicts. */
    @Query("SELECT * FROM schedule_changes WHERE unit = :unit AND date = :date ORDER BY createdAt")
    suspend fun about(unit: String, date: String): List<ScheduleChangeRow>

    /** Every word about one day, in any state: an event comes back under another name, from another group. */
    @Query("SELECT * FROM schedule_changes WHERE date = :date ORDER BY createdAt")
    suspend fun onDate(date: String): List<ScheduleChangeRow>

    /** Every word about a day from [fromDate] on, in any state — the cards and their history. */
    @Query("SELECT * FROM schedule_changes WHERE date >= :fromDate ORDER BY createdAt")
    suspend fun from(fromDate: String): List<ScheduleChangeRow>

    /** Proposals about days before [date]: their class is over, so they are history. */
    @Query("UPDATE schedule_changes SET status = 'expired', decidedAt = :at WHERE status = 'proposed' AND date < :date")
    suspend fun expireBefore(date: String, at: Long): Int

    @Query("SELECT * FROM schedule_changes WHERE id = :id") suspend fun byId(id: Long): ScheduleChangeRow?

    @Query("UPDATE schedule_changes SET unit = :unit WHERE id = :id")
    suspend fun rename(id: Long, unit: String)

    @Query("UPDATE schedule_changes SET status = :status, decidedAt = :at WHERE id = :id")
    suspend fun decide(id: Long, status: String, at: Long)

    @Query("DELETE FROM schedule_changes WHERE createdAt < :beforeMillis") suspend fun prune(beforeMillis: Long)

    /** Words about days long gone: kept a while for "what changed", then let go. */
    @Query("DELETE FROM schedule_changes WHERE date < :beforeDate") suspend fun pruneBefore(beforeDate: String)
}

@Entity(tableName = "workouts")
data class WorkoutRow(
    /** The date, "2026-09-21": one session a day. */
    @PrimaryKey val date: String,
    /** "Push", "Pull", "Legs + Core". */
    val name: String,
    val exerciseCount: Int,
    /** Comma-joined indices into the day's exercise list. */
    val completed: String,
    val skipped: String,
    /** Epoch millis; null until the first tick / the last one. */
    val startedAt: Long?,
    val endedAt: Long?,
)

@Dao
interface WorkoutDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: WorkoutRow)

    @Query("SELECT * FROM workouts WHERE date = :date") suspend fun byDate(date: String): WorkoutRow?

    @Query("SELECT * FROM workouts ORDER BY date DESC LIMIT :limit") suspend fun recent(limit: Int = 30): List<WorkoutRow>

    @Query("DELETE FROM workouts WHERE date < :beforeDate") suspend fun prune(beforeDate: String)
}


/**
 * Something to do at a place, or within a window (v10, 2026-09-28): "buy bread when in town",
 * "renew the ID this week", "print notes at the library before Friday". Kept on the phone only;
 * it surfaces when he arrives where it can be done, or as its window closes.
 */
@Entity(tableName = "errands")
data class ErrandRow(
    @PrimaryKey val id: String,
    val title: String,
    /** A place category (TOWN, LIBRARY, CAMPUS…) or a named spot; null when it is only a window. */
    val place: String?,
    /** Epoch millis the window opens and closes; null for "whenever I'm there". */
    val windowStart: Long?,
    val windowEnd: Long?,
    val createdAt: Long,
    val doneAt: Long?,
    /** When he last said "not now" to it: it stays quiet for a while after (its push is said once per place per day anyway). */
    val nudgedAt: Long?,
)

@Dao
interface ErrandDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: ErrandRow)

    @Query("SELECT * FROM errands WHERE doneAt IS NULL ORDER BY createdAt") suspend fun open(): List<ErrandRow>

    @Query("SELECT * FROM errands WHERE id = :id") suspend fun byId(id: String): ErrandRow?

    @Query("UPDATE errands SET doneAt = :at WHERE id = :id") suspend fun done(id: String, at: Long)

    @Query("UPDATE errands SET nudgedAt = :at WHERE id = :id") suspend fun nudged(id: String, at: Long)

    @Query("DELETE FROM errands WHERE id = :id") suspend fun delete(id: String)

    /** Done ones are kept a while for "what did I get done", then let go. */
    @Query("DELETE FROM errands WHERE doneAt IS NOT NULL AND doneAt < :beforeMillis") suspend fun prune(beforeMillis: Long)
}
