package com.jarvis.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

/**
 * Room is the app's single source of truth. Entities grow per feature.
 *
 * **Migrations keep his data (2026-09-25).** Until version [FIRST_KEPT] the
 * builder wiped the database whenever the schema moved, on the grounds that the
 * first sync after an update refills everything. That stopped being true when
 * the phone began to learn: the event log, travel history, interventions,
 * workouts, the M-Pesa ledger and the readings live only here, and nothing
 * refills them. So from [FIRST_KEPT] on:
 *
 * - every version's schema is exported to `app/schemas/` and kept in the repo
 *   (the Screens workflow commits what the compiler writes);
 * - every step up from [FIRST_KEPT] has its [Migration] in [MIGRATIONS], written
 *   against those exported schemas — `SchemaGuardTest` fails CI on a version
 *   bump without one, so a missing migration never reaches the phone;
 * - only a database still on a version before [FIRST_KEPT] is wiped on upgrade
 *   (no schema of those versions was kept to migrate from), and a downgrade is
 *   wiped.
 *
 * The first real migration brings `room-testing`'s MigrationTestHelper, run
 * under Robolectric against the exported schemas — this container has no device.
 */
@Database(
    entities =
        [
            OutboxEvent::class,
            ReminderEventEntity::class,
            CachedCourse::class,
            CachedSlot::class,
            CachedAssessment::class,
            CachedPlanItem::class,
            CachedSemester::class,
            SyncStateEntity::class,
            CachedUnit::class,
            CachedConversation::class,
            CachedCapability::class,
            CachedTask::class,
            LedgerRow::class,
            ReadingRow::class,
            DecisionRow::class,
            EventRow::class,
            TravelRow::class,
            InterventionRow::class,
            PlaceCandidateRow::class,
            WorkoutRow::class,
            ScheduleChangeRow::class,
        ],
    version = JarvisDatabase.VERSION,
    exportSchema = true,
)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao

    abstract fun reminderDao(): ReminderDao

    abstract fun academicDao(): AcademicDao

    abstract fun planDao(): PlanDao

    abstract fun syncStateDao(): SyncStateDao

    abstract fun survivalDao(): SurvivalDao

    abstract fun taskDao(): TaskDao

    abstract fun ledgerDao(): LedgerDao

    abstract fun readingDao(): ReadingDao

    abstract fun decisionDao(): DecisionDao

    abstract fun eventDao(): EventDao

    abstract fun travelDao(): TravelDao

    abstract fun interventionDao(): InterventionDao

    abstract fun placeCandidateDao(): PlaceCandidateDao

    abstract fun workoutDao(): WorkoutDao

    abstract fun scheduleChangeDao(): ScheduleChangeDao

    companion object {
        /** The schema version. Bumping it needs its migration in [MIGRATIONS] and its exported schema kept. */
        const val VERSION = 9

        /** The first version whose data is kept: every step from here up has a migration. */
        const val FIRST_KEPT = 9

        /** One per step since [FIRST_KEPT] — (v − 1 → v) — in order. */
        val MIGRATIONS: Array<Migration> = arrayOf()

        /** The versions still wiped on upgrade: those from before migrations were kept. */
        fun wipedFrom(): IntArray = (1 until FIRST_KEPT).toList().toIntArray()
    }
}
