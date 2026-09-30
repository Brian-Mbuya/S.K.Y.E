package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The face is a picture the watch keeps (2026-09-25: "won't it just be a static
 * image on the watch"), so it says only what stays true all week: the week's
 * classes with their rooms, and the tests in it.
 */
class WatchFaceTest {
    private val zone = "Africa/Nairobi"

    /** Tuesday 6 October; the week runs Monday 5 to Sunday 11. */
    private val tuesday = LocalDate.of(2026, 10, 6)

    private fun slot(code: String, weekday: Int, start: String, venue: String) = CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, start.take(2).toInt().plus(2).toString().padStart(2, '0') + ":00", venue, zone)

    private val week =
        listOf(
            slot("COSC 461", 0, "08:00", "SRP R403"),
            slot("COSC 434", 0, "14:00", "SRP B01A"),
            slot("COSC 464", 1, "16:00", "SRP B01A"),
            slot("COSC 472", 3, "10:00", "BSR 403"),
            slot("COSC 461", 4, "08:00", "SRP R403"),
        )

    private fun change(unit: String, kind: ScheduleChange.Kind, date: String, time: String? = null, venue: String? = null) =
        ScheduleChangeRow(unit = unit, kind = kind.name, date = date, time = time, venue = venue, source = "CS 4th Years", excerpt = "", confidence = 0.9, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)

    @Test
    fun `the face is the week — each class once, the day named on its first`() {
        val face = WatchFace.model(week, emptyList(), emptyList(), tuesday)
        assertEquals("WEEK OF 05 OCT", face.week)
        assertEquals(
            listOf(
                FaceRow("MON", "08:00", "461", "SRP R403"),
                FaceRow("", "14:00", "434", "SRP B01A"),
                FaceRow("TUE", "16:00", "464", "SRP B01A"),
                FaceRow("THU", "10:00", "472", "BSR 403"),
                FaceRow("FRI", "08:00", "461", "SRP R403"),
            ),
            face.rows,
        )
        assertEquals("the same face all week: Sunday draws what Tuesday drew", face, WatchFace.model(week, emptyList(), emptyList(), LocalDate.of(2026, 10, 11)))
        assertEquals("a new week, a new face", "WEEK OF 12 OCT", WatchFace.model(week, emptyList(), emptyList(), LocalDate.of(2026, 10, 12)).week)
    }

    @Test
    fun `what he accepted is on it — the new room, the moved class, the extra one, the cancelled one gone`() {
        val accepted =
            listOf(
                change("COSC 472", ScheduleChange.Kind.VENUE, "2026-10-08", venue = "SGT1"),
                change("COSC 464", ScheduleChange.Kind.CANCELLED, "2026-10-06"),
                change("COSC 434", ScheduleChange.Kind.MOVED, "2026-10-05", time = "07:20", venue = "LAB 4"),
                change("COSC 451", ScheduleChange.Kind.EXTRA, "2026-10-09", time = "11:00", venue = "LT 2"),
            )
        val slots = week + slot("COSC 451", 2, "09:00", "LT 1")
        val rows = WatchFace.model(slots, accepted, emptyList(), tuesday).rows
        assertEquals(FaceRow("MON", "07:20", "434", "LAB 4"), rows[0])
        assertEquals(FaceRow("", "08:00", "461", "SRP R403"), rows[1])
        assertTrue("cancelled", rows.none { it.unit == "464" })
        assertEquals(FaceRow("THU", "10:00", "472", "SGT1"), rows.single { it.unit == "472" })
        assertEquals(FaceRow("", "11:00", "451", "LT 2"), rows.last())
    }

    @Test
    fun `the week's tests are marked on their class and said at the foot`() {
        val tests =
            listOf(
                CachedAssessment("a1", "COSC 472", "CAT", null, "2026-10-08", "10:00", null),
                CachedAssessment("a2", "COSC 434", "Assignment", null, "2026-10-07", null, null), // a deadline, not a sitting
                CachedAssessment("a3", "COSC 461", "Exam", null, "2026-10-19", "08:00", null), // not this week
            )
        val face = WatchFace.model(week, emptyList(), tests, tuesday)
        assertEquals(listOf("CAT 472 · THU 10:00"), face.tests)
        assertTrue(face.rows.single { it.unit == "472" }.test)
        assertEquals(1, face.rows.count { it.test })
    }

    @Test
    fun `events he added are not classes — they never reach the wrist`() {
        val accepted =
            listOf(
                change("GDG", ScheduleChange.Kind.EVENT, "2026-10-08", time = "20:30", venue = "Online"),
                change("PRACTICAL", ScheduleChange.Kind.EVENT, "2026-10-11", time = "00:00", venue = "Engineering drawing room"),
            )
        val rows = WatchFace.model(week, accepted, emptyList(), tuesday).rows
        assertTrue("no event leaks onto the face", rows.none { it.unit == "GDG" || it.unit == "PRACTICAL" })
        assertTrue("and nothing is drawn at midnight", rows.none { it.time == "00:00" })
        assertEquals("the real classes are untouched", week.size, rows.size)
    }

    @Test
    fun `units keep their prefix when they do not all share one`() {
        val mixed = week + slot("MATH 201", 2, "11:00", "LT 1")
        val units = WatchFace.model(mixed, emptyList(), emptyList(), tuesday).rows.map { it.unit }
        assertEquals(listOf("COSC 461", "COSC 434", "COSC 464", "MATH 201", "COSC 472", "COSC 461"), units)
    }

    @Test
    fun `an empty timetable is an empty week, and the corner he chose is kept`() {
        val face = WatchFace.model(emptyList(), emptyList(), emptyList(), tuesday, ClockCorner.BOTTOM_RIGHT)
        assertTrue(face.rows.isEmpty())
        assertEquals(ClockCorner.BOTTOM_RIGHT, face.corner)
    }

    @Test
    fun `the context's model is the same week`() {
        val now = ZonedDateTime.of(2026, 10, 6, 14, 30, 0, 0, ZoneId.of(zone))
        assertEquals(WatchFace.model(week, emptyList(), emptyList(), tuesday), WatchFace.model(Fixtures.context(now, slots = week)))
    }
}
