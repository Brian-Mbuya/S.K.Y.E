package com.jarvis.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

/** Room is the app's single source of truth. Entities grow per feature. */
@Database(entities = [OutboxEvent::class], version = 1, exportSchema = false)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
}
