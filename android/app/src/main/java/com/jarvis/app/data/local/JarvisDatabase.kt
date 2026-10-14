package com.jarvis.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
            ErrandRow::class,
            ReflectionRow::class,
            RecordRow::class,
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

    abstract fun errandDao(): ErrandDao

    abstract fun reflectionDao(): ReflectionDao

    abstract fun recordDao(): RecordDao

    companion object {
        /** The schema version. Bumping it needs its migration in [MIGRATIONS] and its exported schema kept. */
        const val VERSION = 12

        /** The first version whose data is kept: every step from here up has a migration. */
        const val FIRST_KEPT = 9

        /**
         * 9 → 10 (2026-09-28): a class change keeps its end ("10:00 AM – 1:00 PM" is three
         * hours, not the two an extra class was assumed to last), and errands — things to
         * do at a place or within a window — get their table. Both only add; nothing kept
         * is touched. The SQL is Room's own for these entities, checked in CI against the
         * exported schemas by MigrationTest.
         */
        val MIGRATION_9_10 =
            object : Migration(9, 10) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `schedule_changes` ADD COLUMN `endTime` TEXT")
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `errands` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `place` TEXT, `windowStart` INTEGER, " +
                            "`windowEnd` INTEGER, `createdAt` INTEGER NOT NULL, `doneAt` INTEGER, `nudgedAt` INTEGER, PRIMARY KEY(`id`))",
                    )
                }
            }

        /**
         * 10 → 11 (2026-10-14, Brief v2 milestone 1): what the P4 made of each of his days, kept on the phone so it
         * shows with the Dell off. Only adds.
         */
        val MIGRATION_10_11 =
            object : Migration(10, 11) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `reflections` (`digestId` TEXT NOT NULL, `day` TEXT NOT NULL, `summary` TEXT NOT NULL, " +
                            "`proposals` TEXT NOT NULL, `processedAt` TEXT NOT NULL, `model` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`digestId`))",
                    )
                }
            }

        /**
         * 11 → 12 (2026-10-14, Brief v2 milestone 3): what the P4 proposes Skye learn, as records with a review date, so a
         * guess past it steers nothing. Only adds.
         */
        val MIGRATION_11_12 =
            object : Migration(11, 12) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `records` (`id` TEXT NOT NULL, `source` TEXT NOT NULL, `key` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                            "`claim` TEXT NOT NULL, `value` TEXT, `status` TEXT NOT NULL, `reviewAt` INTEGER NOT NULL, `updatedAt` TEXT NOT NULL, " +
                            "`model` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    )
                }
            }

        /** One per step since [FIRST_KEPT] — (v − 1 → v) — in order. */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)

        /** The versions still wiped on upgrade: those from before migrations were kept. */
        fun wipedFrom(): IntArray = (1 until FIRST_KEPT).toList().toIntArray()
    }
}
