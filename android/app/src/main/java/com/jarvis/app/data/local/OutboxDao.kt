package com.jarvis.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(event: OutboxEvent)

    @Query("SELECT * FROM outbox_events ORDER BY createdAt ASC")
    suspend fun pending(): List<OutboxEvent>

    @Query("SELECT * FROM outbox_events ORDER BY createdAt ASC")
    fun observe(): Flow<List<OutboxEvent>>

    @Query("DELETE FROM outbox_events WHERE eventId = :eventId")
    suspend fun delete(eventId: String)
}
