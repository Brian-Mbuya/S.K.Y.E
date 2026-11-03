package com.jarvis.app.ui

import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.crossOff
import com.jarvis.app.data.local.CachedCourse
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.Routine
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Brian's spec §5, step 3: one status per thing in his days, and its own category. A past time alone is never "missed". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ResolveTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wednesday = LocalDate.of(2026, 10, 28)

    private fun slot(code: String, start: String, end: String) = CachedSlot("$code-2", "c-$code", code, code, 2, start, end, "SRP B01C", zone.id)

    private val slots = listOf(slot("COSC 428", "10:00", "13:00"), slot("COSC 435", "13:00", "16:00"), slot("COSC 464", "16:00", "19:00"))

    private fun resolved(hour: Int, announced: Boolean = true, setup: suspend (AppContainer) -> Unit = {}): List<ResolvedCommitment> =
        runBlocking {
            val c = AppContainer(ApplicationProvider.getApplicationContext())
            c.sensors.setRoutineJson(Routine.jarvisPlan().toJson())
            c.database.academicDao().replaceAll(slots.map { CachedCourse(it.courseId, it.courseCode, it.courseCode, "Y4S1", null) }, slots, emptyList())
            // The class group's word the evening before: the only way a class is on his day now (2026-11-03).
            if (announced) com.jarvis.app.brain.announce(c.database, slots, wednesday, zone)
            setup(c)
            CommitmentRepository(c).once(wednesday, wednesday.plusDays(1), wednesday.atTime(hour, 0).atZone(zone))
        }

    private fun List<ResolvedCommitment>.cls(code: String) = first { it.kind == Commitment.Kind.CLASS && it.title == code }

    @Test
    fun `before they start, announced classes are confirmed by the group and they are school`() {
        val r = resolved(8)
        val c = r.cls("COSC 428")
        assertEquals(CommitStatus.CONFIRMED, c.status)
        assertEquals(Category.SCHOOL, c.category)
        assertEquals("confirmed in the group", c.why)
    }

    @Test
    fun `a timetable class the group never announced is not on his day`() {
        val r = resolved(8, announced = false)
        assertTrue(r.toString(), r.none { it.kind == Commitment.Kind.CLASS })
    }

    @Test
    fun `past with no evidence is unconfirmed, never missed`() {
        val r = resolved(20)
        assertEquals(CommitStatus.UNCONFIRMED, r.cls("COSC 428").status)
        assertTrue(r.none { it.why.contains("missed", ignoreCase = true) })
    }

    @Test
    fun `his cancel beats the timetable, and being there completes it`() {
        val r =
            resolved(20) { c ->
                crossOff(c.database, "COSC 435", wednesday.toString(), 1L)
                EventLog.record(c.database, EventType.CLASS_STATE, "class:COSC 464:$wednesday", mapOf("state" to "DONE"), outcome = "completed", at = wednesday.atTime(18, 0).atZone(zone).toInstant().toEpochMilli())
            }
        assertEquals(CommitStatus.CANCELLED, r.cls("COSC 435").status)
        assertEquals("you said it is off", r.cls("COSC 435").why)
        assertEquals(CommitStatus.COMPLETED, r.cls("COSC 464").status)
    }

    @Test
    fun `nothing defaults to school - reminders, routine and the days ahead`() {
        val r =
            resolved(8) { c ->
                val at = wednesday.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
                c.database.reminderDao().upsert(listOf(ReminderEventEntity("local:r1", 1, "reminder", "reminders", at, "Call mum", "Reminder", true, "jarvis://today")))
                c.database.reminderDao().upsert(listOf(ReminderEventEntity("local:r2", 1, "reminder", "reminders", at + 60_000, "COSC 451 notes", "Reminder", true, "jarvis://today")))
            }
        val mum = r.first { it.title == "Call mum" }
        assertEquals(CommitStatus.CONFIRMED, mum.status)
        assertEquals(Category.OTHER, mum.category)
        assertEquals(Category.SCHOOL, r.first { it.title == "COSC 451 notes" }.category)
        val blocks = r.filter { it.kind == Commitment.Kind.ROUTINE }
        assertTrue(blocks.toString(), blocks.isNotEmpty() && blocks.all { it.category == Category.ROUTINE })
        // Ahead is predicted; gone by with nothing to show is unconfirmed (breakfast 07:15 at 08:00).
        assertTrue(blocks.all { if (it.start.toLocalTime().hour >= 8 || it.start.toLocalDate() != wednesday) it.status == CommitStatus.PREDICTED else it.status == CommitStatus.UNCONFIRMED })
        // Thursday has no class: no gym or revision block, only offers.
        assertTrue(r.none { it.id.startsWith("routine:gym:2026-10-29") || it.id.startsWith("routine:revision:2026-10-29") })
    }
}
