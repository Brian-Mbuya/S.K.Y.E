package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * The semester, cached on the device.
 *
 * Today must answer "what units, what's next, what's due" with no network — the
 * Phase 2 exit gate is airplane mode after one sync. These three tables are how.
 * They are a cache, not a source of truth: the server owns the data, and a sync
 * replaces each table wholesale.
 */
@Entity(tableName = "cached_courses")
data class CachedCourse(
    @PrimaryKey val id: String,
    val code: String,
    val title: String,
    val semester: String,
    val lecturer: String?,
)

@Entity(tableName = "cached_slots")
data class CachedSlot(
    @PrimaryKey val id: String,
    val courseId: String,
    val courseCode: String,
    val courseTitle: String,
    val weekday: Int,
    /** "HH:mm" local to [tz]. */
    val startTime: String,
    val endTime: String,
    val venue: String?,
    val tz: String,
)

@Entity(tableName = "cached_assessments")
data class CachedAssessment(
    @PrimaryKey val id: String,
    val courseCode: String,
    val kind: String,
    val title: String?,
    /** ISO date, "yyyy-MM-dd". */
    val assessmentDate: String,
    val dueTime: String?,
    val weight: Double?,
)

@Dao
interface AcademicDao {

    @Query("SELECT * FROM cached_courses ORDER BY code")
    suspend fun courses(): List<CachedCourse>

    @Query("SELECT * FROM cached_slots ORDER BY weekday, startTime")
    suspend fun slots(): List<CachedSlot>

    @Query("SELECT * FROM cached_assessments ORDER BY assessmentDate")
    suspend fun assessments(): List<CachedAssessment>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putCourses(rows: List<CachedCourse>)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putSlots(rows: List<CachedSlot>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAssessments(rows: List<CachedAssessment>)

    @Query("DELETE FROM cached_courses") suspend fun clearCourses()

    @Query("DELETE FROM cached_slots") suspend fun clearSlots()

    @Query("DELETE FROM cached_assessments") suspend fun clearAssessments()

    /** Whole-table replace: a unit deleted on the server must vanish here too. */
    @Transaction
    suspend fun replaceAll(
        courses: List<CachedCourse>,
        slots: List<CachedSlot>,
        assessments: List<CachedAssessment>,
    ) {
        clearCourses()
        clearSlots()
        clearAssessments()
        putCourses(courses)
        putSlots(slots)
        putAssessments(assessments)
    }
}
