package com.jarvis.app.notifications

import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ScheduleChange
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A class moved on the phone rings at its new time (2026-11-24: "COSC 428 Kesho 8am. Get ready to present" was applied,
 * yet the only ring was the Dell's "COSC 428 at 10:00" at 09:00 — the Dell's class rings come from the timetable and
 * never hear of a change read on the phone). For each accepted move or extra class today or tomorrow: a ring an hour
 * before its new start, made once; the Dell's ring for that unit on that day at another time is taken down. Exact code.
 */
object MovedClassRings {
    private const val LEAD_MIN = 60L

    /** "COSC 428 at 08:00 · SRP B01C". */
    fun title(c: ScheduleChangeRow, start: LocalTime): String = "${c.unit} at %02d:%02d".format(start.hour, start.minute) + (c.venue?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")

    suspend fun reconcile(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val db = app.container.database
        val dao = db.reminderDao()
        val moved =
            runCatching { db.scheduleChangeDao().accepted(today.toString()) }.getOrDefault(emptyList())
                .filter { (it.kind == ScheduleChange.Kind.MOVED.name || it.kind == ScheduleChange.Kind.EXTRA.name) && it.time != null }
                .filter { runCatching { LocalDate.parse(it.date) }.getOrNull()?.let { d -> !d.isBefore(today) && !d.isAfter(today.plusDays(1)) } == true }
        if (moved.isEmpty()) return
        val rings = runCatching { dao.all() }.getOrDefault(emptyList())
        for (c in moved) {
            val day = LocalDate.parse(c.date)
            val start = runCatching { LocalTime.parse(c.time) }.getOrNull() ?: continue
            val at = day.atTime(start).atZone(zone).minusMinutes(LEAD_MIN)
            val atMs = at.toInstant().toEpochMilli()
            val words = title(c, start)
            // The Dell's ring for this unit that day at another time is for a class that is not then any more.
            rings.filter { r ->
                r.id.startsWith("class_start:") && r.title.startsWith(c.unit, ignoreCase = true) &&
                    Instant.ofEpochMilli(r.fireAt).atZone(zone).toLocalDate() == day && kotlin.math.abs(r.fireAt - atMs) > 5 * 60_000L
            }.forEach { r -> runCatching { LocalReminders.remove(app.container, app, r) } }
            if (atMs <= nowMs) continue
            if (rings.any { it.title == words && kotlin.math.abs(it.fireAt - atMs) < 60_000L }) continue
            runCatching { LocalReminders.add(app.container, app, words, at) }
        }
    }
}
