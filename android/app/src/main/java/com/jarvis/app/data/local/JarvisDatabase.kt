package com.jarvis.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

/** Room is the app's single source of truth. Entities grow per feature. */
@Database(
    entities =
        [
            OutboxEvent::class,
            ReminderEventEntity::class,
            CachedCourse::class,
            CachedSlot::class,
            CachedAssessment::class,
        ],
    version = 3,
    exportSchema = false,
)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao

    abstract fun reminderDao(): ReminderDao

    abstract fun academicDao(): AcademicDao
}
