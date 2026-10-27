package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * A task as the phone last saw it (v5).
 *
 * Tasks are one of the four commitments and the one list on the screen reads
 * local-first, so they live in Room like the timetable does. A tick is written
 * here before it is sent, and the next sync overwrites the row with whatever
 * the server settled on.
 */
@Entity(tableName = "cached_tasks")
data class CachedTask(
    @PrimaryKey val id: String,
    val title: String,
    val detail: String?,
    val status: String,
    /** Epoch millis of the sync that wrote the row; newest first in the list. */
    val seenAt: Long,
)

@Dao
interface TaskDao {
    @Query("SELECT * FROM cached_tasks WHERE status = 'pending' ORDER BY seenAt DESC, title")
    suspend fun pending(): List<CachedTask>

    @Query("SELECT * FROM cached_tasks")
    suspend fun all(): List<CachedTask>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(rows: List<CachedTask>)

    @Query("UPDATE cached_tasks SET status = :status WHERE id = :id")
    suspend fun setStatus(id: String, status: String)

    @Query("DELETE FROM cached_tasks") suspend fun clear()

    /** A task made here, numbered by the Dell: the row takes the Dell's id, so the next tick or skip names it (2026-10-27). */
    @Query("UPDATE cached_tasks SET id = :serverId WHERE id = :localId")
    suspend fun renumber(localId: String, serverId: String)

    /** Whole-table replace: a task completed elsewhere must vanish here too. */
    @Transaction
    suspend fun replaceAll(rows: List<CachedTask>) {
        clear()
        put(rows)
    }
}
