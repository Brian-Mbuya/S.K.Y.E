package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * The plan, on the phone.
 *
 * Non-negotiable 7 says the Dell is unreliable and anything that matters needs
 * an on-device fallback. The planner is the centre of the app, so a plan that
 * only exists on the server means a dead Dell turns Jarvis from an assistant
 * into a loading spinner — which is worse than a paper timetable, because a
 * paper timetable is never "temporarily unavailable".
 *
 * Instants are stored as epoch millis rather than strings. The Phase 7 bug
 * where a 07:00+03:00 block was read back as 07:00Z came from letting a
 * timezone survive a round trip through text; an instant has no such ambiguity.
 */
@Entity(tableName = "cached_plan_items")
data class CachedPlanItem(
    @PrimaryKey val id: String,
    /** ISO date of the plan this block belongs to, "yyyy-MM-dd". */
    val planDate: String,
    val title: String,
    val kind: String,
    /** Epoch millis, UTC. */
    val startAt: Long,
    val endAt: Long,
    val minutes: Int,
    val status: String,
    val locked: Boolean,
    /** The planner's own reasons, newline-joined. Rendered, never rewritten. */
    val reasons: String,
    val courseId: String?,
)

/** The semester, cached so "week 5 of 15" survives the server going away. */
@Entity(tableName = "cached_semesters")
data class CachedSemester(
    @PrimaryKey val id: String,
    val label: String,
    val startsOn: String?,
    val endsOn: String?,
    val isCurrent: Boolean,
)

@Dao
interface PlanDao {

    @Query("SELECT * FROM cached_plan_items WHERE planDate = :day ORDER BY startAt")
    suspend fun itemsFor(day: String): List<CachedPlanItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putItems(rows: List<CachedPlanItem>)

    @Query("DELETE FROM cached_plan_items WHERE planDate = :day")
    suspend fun clearDay(day: String)

    /**
     * Replace one day's blocks.
     *
     * Scoped to the day rather than the whole table: a block the server
     * dropped must vanish, but yesterday's record is the only evidence of what
     * was actually planned then, and a plan nobody kept cannot be explained
     * afterwards.
     */
    @Transaction
    suspend fun replaceDay(day: String, rows: List<CachedPlanItem>) {
        clearDay(day)
        putItems(rows)
    }

    @Query("DELETE FROM cached_plan_items WHERE planDate < :day")
    suspend fun prune(day: String)

    @Query("SELECT * FROM cached_semesters") suspend fun semesters(): List<CachedSemester>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSemesters(rows: List<CachedSemester>)

    @Query("DELETE FROM cached_semesters") suspend fun clearSemesters()

    @Transaction
    suspend fun replaceSemesters(rows: List<CachedSemester>) {
        clearSemesters()
        putSemesters(rows)
    }
}
