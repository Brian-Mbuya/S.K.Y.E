package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Where the watch draws its own clock on a custom face — the face keeps that corner clear. */
enum class ClockCorner {
    TOP_RIGHT,
    BOTTOM_RIGHT,
}

/** One class on the face; the day is named on its first class only, as a timetable prints it. */
data class FaceRow(
    /** "MON" on the day's first class, "" after it. */
    val day: String,
    /** "08:00". */
    val time: String,
    /** "461" — or "COSC 461" when his units do not all share one prefix. */
    val unit: String,
    /** "SRP R403", as the timetable or an accepted change says. */
    val venue: String,
    /** A CAT, exam, test or quiz in this unit on this day. */
    val test: Boolean = false,
)

/**
 * What a Jarvis watch face says (v2, 2026-09-25).
 *
 * Brian: "won't it just be a static image on the watch". It is: oraimo's custom
 * dial keeps the picture until another is shared and draws only its own clock
 * over it (top right or bottom right — he chooses there, and [corner] follows).
 * So the face carries what stays true all week — the week's classes with their
 * rooms, as he accepted any change, and the tests in it. Anything live (the
 * battery, "leave now", money, an alert) goes stale on a picture; it reaches the
 * wrist as a notification instead. A new face is only drawn when the week, the
 * timetable or an accepted change makes the old one wrong.
 */
data class FaceModel(
    /** "WEEK OF 05 OCT" — so a face shared last week says so. */
    val week: String,
    /** The week's classes, Monday first. */
    val rows: List<FaceRow>,
    /** The week's tests, one short line each: "CAT 472 · THU 10:00". */
    val tests: List<String>,
    val corner: ClockCorner = ClockCorner.TOP_RIGHT,
)

object WatchFace {
    const val WIDTH = 240
    const val HEIGHT = 296

    /** What counts as a test on the face (an assignment is a deadline, not a sitting). */
    private val TESTS = setOf("cat", "exam", "test", "quiz")

    fun isTest(kind: String): Boolean = kind.trim().lowercase() in TESTS

    private fun parsed(time: String): LocalTime? = runCatching { LocalTime.parse(time) }.getOrNull()

    private val WEEK = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val CODE = Regex("""^([A-Za-z]+)\s*-?\s*(\d+[A-Za-z]?)$""")

    fun model(ctx: JarvisContext, corner: ClockCorner = ClockCorner.TOP_RIGHT): FaceModel = model(ctx.slots, ctx.changes, ctx.deadlines, ctx.now.toLocalDate(), corner)

    fun model(
        slots: List<com.jarvis.app.data.local.CachedSlot>,
        changes: List<com.jarvis.app.data.local.ScheduleChangeRow>,
        deadlines: List<com.jarvis.app.data.local.CachedAssessment>,
        today: LocalDate,
        corner: ClockCorner = ClockCorner.TOP_RIGHT,
    ): FaceModel {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val days = (0L..6L).map { monday.plusDays(it) }
        val week = days.associateWith { day ->
            // The day as he will live it: the timetable with what he accepted (a room, a time, a
            // cancellation, an extra class) — the same rule as every other surface.
            ClassChanges.apply(slots, day, changes)
                .filter { it.weekday == day.dayOfWeek.value - 1 }
                // Classes only (2026-09-25). An event he added — a club meeting, a practical, a
                // talk — belongs on the home timeline, not baked onto the wrist; and an item with
                // no real start must never render as a midnight "class" (the "PRACTICAL — ENGINEE
                // 00:00" junk, 2026-09-30).
                .filter { !it.id.startsWith("event:") && parsed(it.startTime) != null }
                .sortedBy { parsed(it.startTime) ?: LocalTime.MIDNIGHT }
        }
        val tests =
            deadlines
                .filter { isTest(it.kind) }
                .mapNotNull { a -> runCatching { LocalDate.parse(a.assessmentDate) }.getOrNull()?.let { it to a } }
                .filter { (date, _) -> date in days }
                .sortedWith(compareBy({ it.first }, { it.second.dueTime ?: "" }))
        // "461" reads faster than "COSC 461" on a wrist — when every unit is COSC, say only the number.
        val prefixes = week.values.flatten().mapNotNull { CODE.matchEntire(it.courseCode.trim())?.groupValues?.get(1)?.uppercase() }.toSet()
        fun unit(code: String): String {
            val m = CODE.matchEntire(code.trim()) ?: return code.trim().uppercase().take(10)
            return if (prefixes.size == 1) m.groupValues[2].uppercase() else "${m.groupValues[1].uppercase()} ${m.groupValues[2].uppercase()}"
        }
        val rows =
            days.flatMap { day ->
                week[day].orEmpty().mapIndexed { i, s ->
                    FaceRow(
                        day = if (i == 0) day.format(DAY).uppercase() else "",
                        time = s.startTime.take(5),
                        unit = unit(s.courseCode),
                        venue = s.venue?.replace('_', ' ')?.trim()?.uppercase()?.take(10).orEmpty(),
                        test = tests.any { (date, a) -> date == day && a.courseCode.equals(s.courseCode, ignoreCase = true) },
                    )
                }
            }
        val testLines =
            tests.map { (date, a) ->
                val at = listOfNotNull(date.format(DAY).uppercase(), a.dueTime?.take(5)).joinToString(" ")
                "${a.kind.uppercase().take(5)} ${unit(a.courseCode)} · $at"
            }
        return FaceModel(week = "WEEK OF ${monday.format(WEEK).uppercase()}", rows = rows, tests = testLines, corner = corner)
    }
}
