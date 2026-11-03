package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.JarvisDatabase
import java.time.LocalDate
import java.time.ZoneId

/**
 * The class group's word, the evening before (2026-11-03: classes are on only once EB1/CS/23 says so): [date]'s timetable
 * classes confirmed at 20:00 the day before, as [MessageIntake] records a confirmation.
 */
suspend fun announce(db: JarvisDatabase, slots: List<CachedSlot>, date: LocalDate, zone: ZoneId = ZoneId.of("Africa/Nairobi")) {
    val at = date.minusDays(1).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
    for (s in slots.filter { it.weekday == date.dayOfWeek.value - 1 }) {
        EventLog.record(db, EventType.CLASS_CONFIRMED, "class:${s.courseCode}:$date", mapOf("by" to "Silvia", "in" to "EB1/CS/23"), at = at)
    }
}
