package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * What the P4 made of one of his days, kept on the phone (Brief v2, milestone 1, 2026-10-14).
 *
 * The Dell is switched on by hand and may be off for days, so the phone reads only its own copy: fetched on a sync
 * ([com.jarvis.app.ai.Nightly.fetch]), shown with the Dell off. [proposals] is the P4's guesses as JSON
 * ([com.jarvis.app.data.remote.ReflectProposal]); a guess is a question until he answers it.
 */
@Entity(tableName = "reflections")
data class ReflectionRow(
    /** "digest:YYYY-MM-DD", the outbox id the day went out under. */
    @PrimaryKey val digestId: String,
    /** YYYY-MM-DD. */
    val day: String,
    val summary: String,
    val proposals: String,
    /** When the Dell read it, ISO; the next fetch asks for what came after. */
    val processedAt: String,
    val model: String,
    val fetchedAt: Long,
)

@Dao
interface ReflectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(rows: List<ReflectionRow>)

    @Query("SELECT * FROM reflections ORDER BY day DESC LIMIT :n")
    suspend fun latest(n: Int): List<ReflectionRow>

    @Query("SELECT processedAt FROM reflections ORDER BY processedAt DESC LIMIT 1")
    suspend fun lastProcessed(): String?

    @Query("DELETE FROM reflections WHERE day < :before")
    suspend fun pruneBefore(before: String)
}
