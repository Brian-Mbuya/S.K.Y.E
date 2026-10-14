package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * What the P4 proposes Skye learn about him, kept on the phone (Brief v2, milestone 3, 2026-10-14).
 *
 * A hypothesis on one of Skye's open questions ([key] "band:classday|LATE", "place:KINGS") with a value from its closed
 * list: offered first on the question ([com.jarvis.app.ai.Nightly.guessFor]), never a fact. His answer goes back to the
 * Dell and comes back here as [status] confirmed or rejected. Past [reviewAt] it steers nothing, so weeks of the Dell
 * off never pass old conclusions off as fresh.
 */
@Entity(tableName = "records")
data class RecordRow(
    @PrimaryKey val id: String,
    /** The reading it came from: "digest:YYYY-MM-DD" or "week:YYYY-MM-DD". */
    val source: String,
    val key: String,
    /** "routine" (a week's pattern) or "preference" (a day's guess). */
    val kind: String,
    /** One line: "Kings: Hanging out (games 55 min)". */
    val claim: String,
    val value: String?,
    /** proposed | confirmed | rejected. */
    val status: String,
    /** Epoch ms after which it steers nothing. */
    val reviewAt: Long,
    /** When the Dell last changed it, ISO; the next fetch asks for what changed after. */
    val updatedAt: String,
    val model: String,
    val fetchedAt: Long,
)

@Dao
interface RecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(rows: List<RecordRow>)

    /** The guesses that may still steer: proposed and not past review, a week's pattern before a day's, newest first. */
    @Query("SELECT * FROM records WHERE status = 'proposed' AND reviewAt > :nowMs ORDER BY CASE kind WHEN 'routine' THEN 0 ELSE 1 END, updatedAt DESC")
    suspend fun active(nowMs: Long): List<RecordRow>

    @Query("SELECT updatedAt FROM records ORDER BY updatedAt DESC LIMIT 1")
    suspend fun lastUpdated(): String?

    @Query("DELETE FROM records WHERE reviewAt < :before")
    suspend fun pruneBefore(before: Long)
}
