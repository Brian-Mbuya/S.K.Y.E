package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface ReminderDao {

    @Query("SELECT * FROM reminder_events ORDER BY fireAt")
    suspend fun all(): List<ReminderEventEntity>

    @Query("SELECT * FROM reminder_events WHERE fireAt >= :fromMillis ORDER BY fireAt")
    suspend fun upcoming(fromMillis: Long): List<ReminderEventEntity>

    /**
     * Reminders still to fire *today*, for the number shown on Today.
     *
     * `upcoming()` returns every cached instance a recurrence rule expands to,
     * which is how the screen came to announce 46 reminders when the user has a
     * handful of rules. That expansion exists so alarms survive the server
     * going away — it is an offline-survival implementation detail and has no
     * business being read as a count of anything.
     */
    @Query("SELECT * FROM reminder_events WHERE id = :id")
    suspend fun byId(id: String): ReminderEventEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(events: List<ReminderEventEntity>)

    @Query("DELETE FROM reminder_events WHERE id NOT IN (:keepIds)")
    suspend fun deleteMissing(keepIds: List<String>)

    @Query("DELETE FROM reminder_events")
    suspend fun clear()

    @Query("DELETE FROM reminder_events WHERE fireAt < :beforeMillis")
    suspend fun deleteFired(beforeMillis: Long)

    @Query("DELETE FROM reminder_events WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * Replace the whole window in one transaction, returning the rows that
     * disappeared so their alarms can be cancelled.
     *
     * The server's window is the complete truth for its horizon: an event that
     * is no longer in it — a deleted class, a moved deadline — must have its
     * alarm cancelled, or the phone keeps firing a reminder for a class that
     * no longer exists.
     */
    @Transaction
    suspend fun replaceWindow(events: List<ReminderEventEntity>, clientEventIds: Set<String> = emptySet()): List<ReminderEventEntity> {
        val incoming = events.associateBy { it.id }
        val current = all()
        // A reminder typed on the phone is armed here first (v5: the alarm
        // clock cannot wait for the Dell). It stays until the window carries
        // the server's copy of it — by its event id, or (an older Dell) the
        // same words in the same minute — and only then does the local row
        // give way, so there is never a moment with no alarm and never two.
        val kept = current.filter { row -> row.id.startsWith(LOCAL_PREFIX) && !carried(row, events, clientEventIds) }
        val keepIds = events.map { it.id } + kept.map { it.id }
        val removed = current.filterNot { it.id in incoming || it in kept }
        if (keepIds.isEmpty()) clear() else deleteMissing(keepIds)
        upsert(events)
        return removed
    }

    companion object {
        /** The id prefix of a reminder armed on the phone before the Dell has it. */
        const val LOCAL_PREFIX = "local:"

        /** Whether the Dell's window already holds the phone's [row] (device audit D2: words alone let two alarms ring). */
        fun carried(row: ReminderEventEntity, events: List<ReminderEventEntity>, clientEventIds: Set<String>): Boolean =
            row.id.removePrefix(LOCAL_PREFIX) in clientEventIds ||
                events.any { it.kind == "reminder" && it.title == row.title.take(80) && kotlin.math.abs(it.fireAt - row.fireAt) < 60_000L }
    }
}
