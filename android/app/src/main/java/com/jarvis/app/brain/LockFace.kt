package com.jarvis.app.brain

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What Jarvis's lock-screen picture says (2026-09-25: "can we also customize the
 * lock screen?"). Android lets no app replace the lock screen; it does let one
 * set the lock screen's wallpaper, and the phone draws its own clock and
 * notifications over it. So, like the watch face, the picture carries only what
 * stays true until it is redrawn — today's classes with their rooms (changes he
 * accepted included), tomorrow's first, and the week's tests — and it is redrawn
 * only when one of those changes: a new day, a new room.
 */
data class LockFace(
    /** "TUE 06 OCT". */
    val day: String,
    /** Today's classes, in order: "08:00", "COSC 461", "SRP R403". */
    val today: List<FaceRow>,
    /** "08:00 COSC 461 · SRP R403" — the first class of the next day that has one, with its day when not tomorrow. */
    val next: String?,
    /** The week's tests: "CAT 472 · THU 10:00". */
    val tests: List<String>,
)

object LockFaces {
    private val DAY = DateTimeFormatter.ofPattern("EEE dd MMM", Locale.ENGLISH)
    private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)

    fun model(ctx: JarvisContext): LockFace = model(ctx.slots, ctx.changes, ctx.deadlines, ctx.now.toLocalDate())

    fun model(
        slots: List<com.jarvis.app.data.local.CachedSlot>,
        changes: List<com.jarvis.app.data.local.ScheduleChangeRow>,
        deadlines: List<com.jarvis.app.data.local.CachedAssessment>,
        today: LocalDate,
    ): LockFace {
        // The week's picture already knows how to say a class and a test; the lock screen says the same.
        val week = WatchFace.model(slots, changes, deadlines, today)
        fun classes(day: LocalDate) =
            ClassChanges.apply(slots, day, changes)
                .filter { it.weekday == day.dayOfWeek.value - 1 }
                .sortedBy { runCatching { LocalTime.parse(it.startTime) }.getOrNull() ?: LocalTime.MIDNIGHT }
        val sittings = deadlines.filter { WatchFace.isTest(it.kind) && it.assessmentDate == today.toString() }.map { it.courseCode.trim().uppercase() }.toSet()
        val rows =
            classes(today).map { s ->
                FaceRow(
                    day = "",
                    time = s.startTime.take(5),
                    unit = s.courseCode.trim().uppercase(),
                    venue = s.venue?.replace('_', ' ')?.trim()?.uppercase().orEmpty(),
                    test = s.courseCode.trim().uppercase() in sittings,
                )
            }
        val next =
            (1L..7L).asSequence().map { today.plusDays(it) }.firstNotNullOfOrNull { day ->
                classes(day).firstOrNull()?.let { s ->
                    val label = if (day == today.plusDays(1)) "TOMORROW" else day.format(WEEKDAY).uppercase()
                    "$label ${s.startTime.take(5)} ${s.courseCode.trim().uppercase()}" + (s.venue?.let { " · ${it.uppercase()}" } ?: "")
                }
            }
        return LockFace(day = today.format(DAY).uppercase(), today = rows, next = next, tests = week.tests)
    }
}
