package com.jarvis.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A local mutation queued for sync. Every event has a client-generated [eventId]
 * (UUID) so the backend can apply it idempotently (ON CONFLICT DO NOTHING).
 */
@Entity(tableName = "outbox_events")
data class OutboxEvent(
    @PrimaryKey val eventId: String,
    val type: String,
    val payload: String,
    val createdAt: Long,
)
