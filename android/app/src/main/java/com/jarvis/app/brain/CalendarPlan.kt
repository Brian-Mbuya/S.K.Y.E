package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * What Skye keeps in his own Google calendar (2026-11-05, Brian: "Connect Skye to the calendar then, for actual read and
 * write access for stuff past the current week"). Pure: the phone side ([com.jarvis.app.control.CalendarMirror]) reads
 * the rows and does the writes.
 *
 * Skye writes only what it knows as fact: the classes the group announced (this week, as changed or cancelled) and the
 * CATs, assignments and exams with a date. Never a chat's event, a guess or a plan block. Every event it writes carries
 * a `#skye <key>` line, so it only ever edits or removes its own, and:
 * - an event he edited (time or title differs from what Skye last wrote) is his from then on: never touched again;
 * - an event of Skye's he deleted is not put back;
 * - an event of his own that already holds the same unit on that day is not written twice;
 * - what is over is history: never moved or removed.
 */
object CalendarPlan {
    const val TAG = "#skye "

    /** What Skye wants in his calendar. [unit] is for spotting his own copy of the same thing. */
    data class Want(
        val key: String,
        val title: String,
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        val allDay: Boolean,
        val location: String?,
        val busy: Boolean,
        val unit: String,
    )

    /** One of Skye's events as the calendar has it now. All-day times are UTC midnights, as Android stores them. */
    data class Have(val eventId: Long, val key: String, val title: String, val startMs: Long, val endMs: Long)

    /** What Skye last wrote for a key: if the event no longer matches it, he changed it. */
    data class Written(val title: String, val startMs: Long, val endMs: Long)

    sealed class Op {
        data class Insert(val want: Want) : Op()
        data class Update(val eventId: Long, val want: Want) : Op()
        data class Delete(val eventId: Long, val key: String) : Op()
        /** He edited or deleted Skye's event: the key is his now, never written again. */
        data class Hands(val key: String, val why: String) : Op()
    }

    fun startMs(w: Want): Long = if (w.allDay) w.start.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else w.start.toInstant().toEpochMilli()

    fun endMs(w: Want): Long = if (w.allDay) w.start.toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() else w.end.toInstant().toEpochMilli()

    fun written(w: Want) = Written(w.title, startMs(w), endMs(w))

    /** The description line that marks an event as Skye's. */
    fun keyIn(description: String?): String? = description?.lineSequence()?.map { it.trim() }?.firstOrNull { it.startsWith(TAG) }?.removePrefix(TAG)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The week's announced classes (today to six days on) and every dated piece of coursework up to [horizonDays] ahead.
     * [slots] are the announced ones ([Announced.week]); [changes] the accepted changes.
     */
    fun wants(
        slots: List<CachedSlot>,
        changes: List<ScheduleChangeRow>,
        coursework: List<Coursework>,
        now: ZonedDateTime,
        horizonDays: Long = 180,
    ): List<Want> {
        val today = now.toLocalDate()
        val zone = now.zone
        val classes =
            (0L..6L).flatMap { plus ->
                val day = today.plusDays(plus)
                runCatching { ClassChanges.resolveDay(slots, day, changes) }.getOrDefault(emptyList())
                    .filterNot { it.cancelled || it.slot.id.startsWith("event:") || it.slot.id.startsWith("weekly:") }
                    .mapNotNull { r -> classWant(r.slot, day, zone) }
            }
        val work =
            coursework.mapNotNull { cw ->
                val due = cw.due ?: return@mapNotNull null
                val day = due.toLocalDate()
                if (day.isBefore(today) || day.isAfter(today.plusDays(horizonDays))) return@mapNotNull null
                val key = "work:" + (cw.assessmentId ?: cw.taskId ?: "${cw.unit}:${cw.label}")
                val time = due.toLocalTime()
                val dateOnly = time == LocalTime.MIDNIGHT || time == LocalTime.of(23, 59)
                val at = due.atZone(zone)
                when {
                    dateOnly -> Want(key, if (cw.isCat) cw.title else "${cw.title} due", day.atStartOfDay(zone), day.plusDays(1).atStartOfDay(zone), true, null, busy = false, unit = cw.unit)
                    // A CAT is sat: an hour from when it is set. An assignment is handed in: the half hour before it is due.
                    cw.isCat -> Want(key, cw.title, at, at.plusHours(1), false, null, busy = true, unit = cw.unit)
                    else -> Want(key, "${cw.title} due", at.minusMinutes(30), at, false, null, busy = false, unit = cw.unit)
                }
            }
        return (classes + work).filter { it.end.isAfter(now) }.distinctBy { it.key }.sortedBy { it.start }
    }

    private fun classWant(slot: CachedSlot, day: LocalDate, fallback: ZoneId): Want? {
        val zone = runCatching { ZoneId.of(slot.tz) }.getOrDefault(fallback)
        val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: return null
        val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull()?.takeIf { it.isAfter(start) } ?: start.plusHours(1)
        val title = listOf(slot.courseCode, slot.courseTitle).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        return Want("class:${slot.courseCode}:$day", title, day.atTime(start).atZone(zone), day.atTime(end).atZone(zone), false, slot.venue?.takeIf { it.isNotBlank() }, busy = true, unit = slot.courseCode)
    }

    /**
     * The writes that bring his calendar to [wants]. [haves] are Skye's events from a day back on; [memory] what Skye last
     * wrote per key; [his] the keys he took over; [own] his own events (not Skye's) over the same stretch.
     */
    fun plan(
        wants: List<Want>,
        haves: List<Have>,
        memory: Map<String, Written>,
        his: Set<String>,
        own: List<CalendarEvent>,
        now: ZonedDateTime,
    ): List<Op> {
        val nowMs = now.toInstant().toEpochMilli()
        val ops = mutableListOf<Op>()
        val byKey = haves.groupBy { it.key }
        val wanted = wants.map { it.key }.toSet()
        fun edited(h: Have): Boolean = memory[h.key]?.let { m -> m.title != h.title || m.startMs != h.startMs || m.endMs != h.endMs } ?: false
        for (w in wants) {
            if (w.key in his) continue
            val mine = byKey[w.key].orEmpty()
            val h = mine.firstOrNull()
            // A second copy of the same key (a sync hiccup) goes, unless he changed it.
            mine.drop(1).filterNot { edited(it) }.forEach { ops += Op.Delete(it.eventId, it.key) }
            when {
                h == null && memory.containsKey(w.key) -> ops += Op.Hands(w.key, "deleted")
                h == null -> if (!ownCopy(w, own)) ops += Op.Insert(w)
                edited(h) -> ops += Op.Hands(w.key, "edited")
                h.title != w.title || h.startMs != startMs(w) || h.endMs != endMs(w) -> ops += Op.Update(h.eventId, w)
            }
        }
        // Skye's events nothing wants now (a class cancelled, a CAT dropped): gone, if still to come and still as written.
        for (h in haves) {
            if (h.key in wanted || h.key in his) continue
            if (h.startMs <= nowMs) continue
            if (edited(h)) {
                ops += Op.Hands(h.key, "edited")
                continue
            }
            ops += Op.Delete(h.eventId, h.key)
        }
        return ops
    }

    /** His own event on the same day naming the same unit (and, if timed, overlapping it): writing ours would double it. */
    fun ownCopy(w: Want, own: List<CalendarEvent>): Boolean {
        val unit = squash(w.unit)
        if (unit.isBlank()) return false
        // He writes "464 cat" as often as "COSC 464": the code's number alone names the unit too.
        val number = w.unit.filter { it.isDigit() }.takeIf { it.length >= 3 }?.let { Regex("(?<!\\d)$it(?!\\d)") }
        return own.any { e ->
            if (!squash(e.title).contains(unit) && number?.containsMatchIn(e.title) != true) return@any false
            if (e.start.withZoneSameInstant(w.start.zone).toLocalDate() != w.start.toLocalDate()) return@any false
            w.allDay || e.allDay || (e.start.isBefore(w.end) && e.end.isAfter(w.start))
        }
    }

    private fun squash(s: String): String = s.uppercase().filter { it.isLetterOrDigit() }
}
