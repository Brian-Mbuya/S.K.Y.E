package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.util.Locale

/**
 * No fixed timetable (2026-11-03). Brian: "remove the static timetable coz most classes are decided through whatsapp
 * nowadays … classes are different". His classes are announced in the class group (EB1/CS/23), usually the day before.
 *
 * The Dell's weekly slots stay as the catalogue of his units (code, title, usual room) for reading messages; a slot is a
 * class on its day only when that day's class was heard: someone in the group confirmed it ([EventType.CLASS_CONFIRMED],
 * "class:UNIT:date"), or a message he accepted (or the class group's word, [Trust.classGroup]) moved, re-roomed or
 * cancelled it. An extra class needs no slot at all ([ClassChanges.apply]). Nothing else is a class: no block, no alarm,
 * no plan bent round it.
 */
object Announced {
    /** The class group: its word on his classes is the timetable now. */
    private val CLASS_GROUP = Regex("""(?i)\beb1\s*/\s*cs\s*/\s*23\b""")

    fun isClassGroup(source: String?): Boolean = source != null && CLASS_GROUP.containsMatchIn(source)

    /** [week] read from Room, for the readers outside the context build (the worker's venue learning, a fix near class). */
    suspend fun load(db: com.jarvis.app.data.local.JarvisDatabase, today: LocalDate, nowMs: Long): List<CachedSlot> {
        val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
        val confirmed = runCatching { db.eventDao().ofType(EventType.CLASS_CONFIRMED, nowMs - 7L * 86_400_000L) }.getOrDefault(emptyList()).mapNotNull { it.refId }
        val accepted = runCatching { db.scheduleChangeDao().accepted(today.toString()) }.getOrDefault(emptyList())
        return week(slots, today, heard(confirmed, accepted))
    }

    /** "class:COSC 428:2026-11-04" for every class day the group or an accepted change spoke of. */
    fun heard(confirmedRefs: Collection<String>, accepted: List<ScheduleChangeRow>): Set<String> =
        (confirmedRefs + accepted.filter { it.status == ScheduleChangeRow.ACCEPTED }.map { "class:${it.unit}:${it.date}" })
            .map { it.uppercase(Locale.ROOT) }
            .toSet()

    /**
     * The coming week ([today] to six days on, one date per weekday) as weekly slots: a timetable slot is kept only if
     * its date in that week was [heard]. A chat's events and his weekly blocks are not the timetable and pass through.
     */
    fun week(slots: List<CachedSlot>, today: LocalDate, heard: Set<String>): List<CachedSlot> =
        slots.filter { s ->
            if (s.id.startsWith("event:") || s.id.startsWith("weekly:") || s.id.startsWith("extra:")) return@filter true
            val date = (0L..6L).map { today.plusDays(it) }.firstOrNull { it.dayOfWeek.value - 1 == s.weekday } ?: return@filter false
            "class:${s.courseCode}:$date".uppercase(Locale.ROOT) in heard
        }
}
