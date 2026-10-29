package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.notifications.AlarmTrail
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * "I missed this" (2026-10-19, Brian's pack, brief 01 D): the last seven days of events and alarms that have passed,
 * each with when Skye heard of it, what it made of it, and what kept it from him. An event read off a chat is
 * evidence, not a booking: one he never added says "you didn't add it" (expired, unconfirmed), which is a different
 * thing from one he added and missed. Read-only; it changes nothing.
 */
object MissedAudit {
    data class Item(val at: Long, val title: String, val line: String)

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    /** Events from chats over the last week, and alarms that did not reach him, latest first. */
    fun items(changes: List<ScheduleChangeRow>, trails: List<AlarmTrail.Alarm>, today: LocalDate, nowMs: Long, zone: ZoneId): List<Item> {
        fun hm(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { "%s %02d:%02d".format(DAY.format(it), it.hour, it.minute) }
        val out = mutableListOf<Item>()
        val week = today.minusDays(7)
        // One line per event (a post heard in two chats is one event): the most decided word about it wins.
        val events =
            changes.filter { it.kind == ScheduleChange.Kind.EVENT.name }
                .filter { runCatching { LocalDate.parse(it.date) }.getOrNull()?.let { d -> !d.isBefore(week) && !d.isAfter(today) } == true }
                .groupBy { "${it.unit.lowercase(Locale.ROOT)}|${it.date}" }
                .values.map { same -> same.firstOrNull { it.status == ScheduleChangeRow.ACCEPTED } ?: same.maxBy { it.createdAt } }
        for (e in events) {
            val day = LocalDate.parse(e.date)
            val start = e.time?.let { runCatching { day.atTime(java.time.LocalTime.parse(it)) }.getOrNull() } ?: day.atTime(23, 59)
            val startMs = start.atZone(zone).toInstant().toEpochMilli()
            if (startMs > nowMs) continue
            val verdict =
                when (e.status) {
                    ScheduleChangeRow.ACCEPTED -> "you added it; it was on your day"
                    ScheduleChangeRow.PROPOSED, ScheduleChangeRow.EXPIRED -> "asked as \"Add …?\" and never added (unconfirmed, not a missed booking)"
                    ScheduleChangeRow.IGNORED -> "you ignored it"
                    ScheduleChangeRow.SUPERSEDED -> "a later message replaced it"
                    else -> e.status
                }
            val time = e.time?.let { " $it" } ?: " (no time in the post)"
            out += Item(startMs, e.unit, "${e.unit} · ${DAY.format(day)}$time${e.venue?.let { " · $it" } ?: ""} — heard ${hm(e.createdAt)} from ${e.source.substringBefore(" · ")}; $verdict")
        }
        // Alarms that did not reach him: never armed, no permission to show, or rang unanswered.
        val bad = setOf(AlarmTrail.NOT_ARMED, AlarmTrail.NO_PERMISSION, AlarmTrail.MISSED, AlarmTrail.CLOCK_MISSING)
        for (a in trails) {
            if (a.due <= 0 || a.due > nowMs || a.due < week.atStartOfDay(zone).toInstant().toEpochMilli()) continue
            val why = a.steps.lastOrNull { it.step in bad } ?: continue
            val fired = a.steps.any { it.step == AlarmTrail.FIRED }
            out += Item(a.due, a.title, "${a.title.ifBlank { "Alarm" }} · ${hm(a.due)} — ${why.step}${if (why.detail.isNotBlank()) " (${why.detail})" else ""}" + if (!fired && why.step != AlarmTrail.CLOCK_MISSING) "; it never fired" else "")
        }
        return out.sortedByDescending { it.at }
    }
}
