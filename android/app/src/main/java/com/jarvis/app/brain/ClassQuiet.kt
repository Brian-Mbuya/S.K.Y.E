package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * In class, the phone makes no sound (2026-09-25: "make sure not to ring when in
 * class … just buzz since I'm always wearing it"). Everything that would ring or
 * chime is said on the wrist instead and kept, silently, in the shade.
 *
 * "In class" is the class state machine or the fused reading saying so; for the
 * places that fire without a context (a reminder's alarm), it is today's
 * timetable — with the changes he accepted, less a class he said he is skipping.
 */
object ClassQuiet {
    /** A class window, epoch millis. */
    data class Window(val from: Long, val until: Long)

    /** A reading this sure that he is in class is enough. */
    const val SURE = 0.55

    /** He is in class by the context the worker decides from. */
    fun inClass(ctx: JarvisContext): Boolean =
        ctx.nextClass?.state == ClassState.IN_CLASS ||
            (ctx.assessment.activity.value == Activity.IN_CLASS && ctx.assessment.activity.confidence >= SURE)

    /**
     * Today's classes as windows, as he will live them: the timetable with what
     * he accepted (a moved class, a cancellation, an extra one), less [skipped]
     * (the ids of classes he said he is not going to).
     */
    fun windows(slots: List<CachedSlot>, changes: List<ScheduleChangeRow>, day: LocalDate, zone: ZoneId, skipped: Set<String> = emptySet()): List<Window> =
        ClassChanges.apply(slots, day, changes)
            // Events are not classes (2026-09-30): a club meeting or a practical he added
            // must not put the phone "in class" and hold his reminders silent — that was
            // silencing alarms during a midnight "PRACTICAL" and every evening event.
            .filter { it.weekday == day.dayOfWeek.value - 1 && it.id !in skipped && !it.id.startsWith("event:") }
            .mapNotNull { s ->
                val start = runCatching { LocalTime.parse(s.startTime) }.getOrNull() ?: return@mapNotNull null
                val end = runCatching { LocalTime.parse(s.endTime) }.getOrNull() ?: return@mapNotNull null
                if (!end.isAfter(start)) return@mapNotNull null
                Window(day.atTime(start).atZone(zone).toInstant().toEpochMilli(), day.atTime(end).atZone(zone).toInstant().toEpochMilli())
            }
            .sortedBy { it.from }

    fun inClass(windows: List<Window>, nowMs: Long): Boolean = windows.any { nowMs >= it.from && nowMs < it.until }
}
