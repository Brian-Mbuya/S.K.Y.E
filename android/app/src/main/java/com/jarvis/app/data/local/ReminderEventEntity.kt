package com.jarvis.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One cached reminder instant.
 *
 * This table is what actually fires notifications. The server expands
 * recurrence into instants and this is where they live; alarms are scheduled
 * from here, and rebuilt from here after a reboot or a timezone change. Nothing
 * on the firing path touches the network — see ADR 0005.
 *
 * [id] is the server's stable event id, so a re-sync of an unchanged semester
 * overwrites rows in place rather than creating new ones.
 */
@Entity(tableName = "reminder_events")
data class ReminderEventEntity(
    @PrimaryKey val id: String,
    val alarmId: Int,
    val kind: String,
    val channel: String,
    /** Epoch millis, UTC. */
    val fireAt: Long,
    val title: String,
    val body: String,
    val exact: Boolean,
    val deepLink: String,
)
