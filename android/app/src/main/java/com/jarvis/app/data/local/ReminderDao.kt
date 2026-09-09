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
    @Query(
        "SELECT COUNT(*) FROM reminder_events WHERE fireAt >= :fromMillis AND fireAt < :endOfDay"
    )
    suspend fun pendingToday(fromMillis: Long, endOfDay: Long): Int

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
    suspend fun replaceWindow(events: List<ReminderEventEntity>): List<ReminderEventEntity> {
        val incoming = events.associateBy { it.id }
        val removed = all().filterNot { it.id in incoming }
        if (events.isEmpty()) clear() else deleteMissing(events.map { it.id })
        upsert(events)
        return removed
    }
}
