package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * When each domain last came back from the server, and what happened.
 *
 * Recorded per domain rather than once globally because they fail
 * independently: the timetable can be hours old while the plan is current, and
 * "last sync 18 min ago" is a lie if it means "the freshest of nine things was
 * 18 minutes ago". The screen showing a stale plan should say the plan is
 * stale.
 *
 * [lastAttemptAt] and [lastSuccessAt] are separate on purpose. A run of failed
 * attempts is exactly the situation the user needs told about, and a single
 * "last sync" field cannot distinguish "nothing has changed" from "nothing has
 * worked" — which is the same failure that made the update checker say
 * "up to date" for weeks.
 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val domain: String,
    /** Epoch millis, 0 when it has never succeeded. */
    val lastSuccessAt: Long,
    val lastAttemptAt: Long,
    val lastError: String?,
    /** Consecutive failures since the last success. */
    val failures: Int,
)

object SyncDomain {
    const val PLAN = "plan"
    const val ACADEMIC = "academic"
    const val SEMESTER = "semester"
    const val REMINDERS = "reminders"
    const val OUTBOX = "outbox"
    // v5: the two reads the one screen makes.
    const val TASKS = "tasks"
    const val LEARNING = "learning"
}

@Dao
interface SyncStateDao {

    @Query("SELECT * FROM sync_state") suspend fun all(): List<SyncStateEntity>

    @Query("SELECT * FROM sync_state WHERE domain = :domain")
    suspend fun get(domain: String): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: SyncStateEntity)

    /** A domain came back. Clears the failure streak — it is a streak, not a total. */
    suspend fun recordSuccess(domain: String, at: Long) {
        put(
            SyncStateEntity(
                domain = domain,
                lastSuccessAt = at,
                lastAttemptAt = at,
                lastError = null,
                failures = 0,
            )
        )
    }

    /** A domain failed. The previous success time is kept: it is what the UI ages. */
    suspend fun recordFailure(domain: String, at: Long, error: String?) {
        val previous = get(domain)
        put(
            SyncStateEntity(
                domain = domain,
                lastSuccessAt = previous?.lastSuccessAt ?: 0L,
                lastAttemptAt = at,
                lastError = error?.take(300),
                failures = (previous?.failures ?: 0) + 1,
            )
        )
    }
}
