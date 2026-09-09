package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * The rest of what the phone should still know with the Dell switched off.
 *
 * The plan, timetable, semester and reminders answer "what am I doing". These
 * three answer the questions that come immediately after — what are my units
 * worth, what did we last talk about, and what can Jarvis actually do right now
 * — which are the difference between a degraded assistant and a read-only
 * calendar.
 *
 * All three are summaries rather than full records. A survival node does not
 * need every message ever sent; it needs enough to say something true, and a
 * copy small enough that keeping it current is never the reason a sync fails.
 */
@Entity(tableName = "cached_units")
data class CachedUnit(
    @PrimaryKey val id: String,
    val code: String,
    val title: String,
    val semester: String,
    val materialsCount: Int,
    val questionsCount: Int,
    /** Analytics only run on verified rows, so this is the number that matters. */
    val verifiedQuestions: Int,
    val attempts: Int,
    val accuracy: Double?,
)

/**
 * A conversation, as a heading rather than a transcript.
 *
 * "What did we talk about on Tuesday" is answerable offline from this; the
 * messages themselves are not cached, because a full local mirror of the
 * conversation log is a different feature with a different privacy question,
 * and this one is only meant to stop the app going blank.
 */
@Entity(tableName = "cached_conversations")
data class CachedConversation(
    @PrimaryKey val id: String,
    val title: String?,
    val messageCount: Int,
    /** Epoch millis, 0 when the server sent nothing parseable. */
    val updatedAt: Long,
)

/**
 * What Jarvis could do as of the last sync.
 *
 * Cached because the honest offline answer to "can you remind me at 6?" depends
 * on it. Phase 7B separated *registered* from *usable* precisely so absence
 * would not be read as impossibility, and that distinction has to survive the
 * server going away or the app will start guessing again.
 */
@Entity(tableName = "cached_capabilities")
data class CachedCapability(
    @PrimaryKey val name: String,
    /** available / degraded / unavailable / unknown. */
    val status: String,
    val reason: String?,
    val observedAt: Long,
)

@Dao
interface SurvivalDao {

    @Query("SELECT * FROM cached_units ORDER BY code") suspend fun units(): List<CachedUnit>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putUnits(rows: List<CachedUnit>)

    @Query("DELETE FROM cached_units") suspend fun clearUnits()

    /** Whole-table replace: a unit dropped on the server must vanish here too. */
    @Transaction
    suspend fun replaceUnits(rows: List<CachedUnit>) {
        clearUnits()
        putUnits(rows)
    }

    @Query("SELECT * FROM cached_conversations ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun conversations(limit: Int = 20): List<CachedConversation>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putConversations(rows: List<CachedConversation>)

    /**
     * Keep only the most recent few.
     *
     * Bounded on purpose: an unbounded local mirror of every conversation grows
     * without anyone deciding it should, and the survival case only ever needs
     * the recent end of it.
     */
    @Query(
        "DELETE FROM cached_conversations WHERE id NOT IN " +
            "(SELECT id FROM cached_conversations ORDER BY updatedAt DESC LIMIT :keep)"
    )
    suspend fun pruneConversations(keep: Int)

    @Query("SELECT * FROM cached_capabilities ORDER BY name")
    suspend fun capabilities(): List<CachedCapability>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCapabilities(rows: List<CachedCapability>)

    @Query("DELETE FROM cached_capabilities") suspend fun clearCapabilities()

    @Transaction
    suspend fun replaceCapabilities(rows: List<CachedCapability>) {
        clearCapabilities()
        putCapabilities(rows)
    }
}
