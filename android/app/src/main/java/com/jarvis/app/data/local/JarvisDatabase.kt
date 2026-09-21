package com.jarvis.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Room is the app's single source of truth. Entities grow per feature.
 *
 * **On destructive migration.** The builder still falls back to wiping this
 * database when the schema moves, which looks wrong for a store whose whole
 * job is surviving the server. It is a deliberate trade for now: a hand-written
 * migration that does not exactly match the entities does not degrade, it
 * throws on first open and the app will not start — and the only way to verify
 * one is to run it on a device, which CI cannot do.
 *
 * The trade is acceptable because of *when* a schema change lands. The schema
 * only moves when a new APK is installed, and the APK arrives over the air from
 * the Dell — so the user was necessarily online moments before, and the first
 * sync after launch refills everything. The case this cache exists for (the
 * Dell is dead) cannot coincide with the case that empties it (an update
 * downloaded from the Dell).
 *
 * Real migrations are still owed, and should land with the first instrumented
 * test that can prove one.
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
    version = 9,
    exportSchema = false,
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
}
