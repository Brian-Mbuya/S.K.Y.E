package com.jarvis.app.ui

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.data.remote.LearningLogDto
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence at the top of the screen is arithmetic over the commitments.
 * These pin the wording: it is what Brian reads every day, and it must be
 * right with the Dell switched off.
 */
class HeadlineTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")

    // Sunday 20 September 2026, 10:26.
    private val sunday = ZonedDateTime.of(2026, 9, 20, 10, 26, 0, 0, nairobi)

    private fun slot(weekday: Int, start: String, end: String, code: String, venue: String?) =
        CachedSlot(
            id = "$code-$weekday",
            courseId = code,
            courseCode = code,
            courseTitle = code,
            weekday = weekday,
            startTime = start,
            endTime = end,
            venue = venue,
            tz = "Africa/Nairobi",
        )

    private val week =
        listOf(
            slot(0, "13:00", "16:00", "COSC 434", "SRP R403"),
            slot(1, "07:00", "10:00", "COSC 472", "BSR401"),
            slot(4, "07:00", "10:00", "COSC 451", "BSL303"),
        )

    private fun reminder(at: ZonedDateTime, title: String) =
        ReminderEventEntity(
            id = title,
            alarmId = 1,
            kind = "reminder",
            channel = "reminders",
            fireAt = at.toInstant().toEpochMilli(),
            title = title,
            body = "",
            exact = false,
            deepLink = "",
        )

    @Test
    fun `a sunday says what tomorrow is`() {
        val h = Headlines.compose(Headlines.upcoming(week, emptyList(), emptyList(), sunday), sunday, "HOSTEL")
        assertEquals("Tomorrow: COSC 434 at 13:00.", h.sentence)
        assertEquals("At SRP R403. Leave by 12:40.", h.consequence)
        assertFalse(h.live)
    }

    @Test
    fun `on campus there is no trip to make`() {
        val monday = sunday.plusDays(1).withHour(11)
        val h = Headlines.compose(Headlines.upcoming(week, emptyList(), emptyList(), monday), monday, "LIBRARY")
        assertEquals("COSC 434 at 13:00.", h.sentence)
        assertEquals("At SRP R403.", h.consequence)
    }

    @Test
    fun `with the routine the evening has a shape and never says nothing`() {
        val evening = sunday.withHour(20).withMinute(33)
        val h = Headlines.compose(Headlines.upcoming(week, emptyList(), emptyList(), evening, com.jarvis.app.sensors.Routine()), evening, "HOME")
        assertEquals("Wind down at 21:30.", h.sentence)
        assertEquals("Phone down, tomorrow ready. Then sleep at 22:10.", h.consequence)
    }

    @Test
    fun `the class alarms the dell arms are not rows`() {
        val classAlarm =
            ReminderEventEntity(
                id = "class", alarmId = 2, kind = "class_start", channel = "classes",
                fireAt = sunday.plusDays(1).withHour(12).withMinute(0).toInstant().toEpochMilli(),
                title = "COSC 434 at 13:00", body = "", exact = true, deepLink = "",
            )
        assertTrue(Headlines.reminders(listOf(classAlarm), sunday).isEmpty())
        assertEquals(1, Headlines.reminders(listOf(reminder(sunday.withHour(19).withMinute(0), "Call mum")), sunday).size)
    }

    @Test
    fun `a class in progress is the one live state`() {
        val monday = sunday.plusDays(1).withHour(14)
        val h = Headlines.compose(Headlines.upcoming(week, emptyList(), emptyList(), monday), monday, "LECTURE_HALL")
        assertEquals("COSC 434 now, until 16:00.", h.sentence)
        assertTrue(h.live)
    }

    @Test
    fun `a reminder sooner than the class wins`() {
        val call = reminder(sunday.withHour(19).withMinute(0), "Call mum")
        val h = Headlines.compose(Headlines.upcoming(week, listOf(call), emptyList(), sunday), sunday, null)
        assertEquals("“Call mum” at 19:00.", h.sentence)
        assertEquals("", h.consequence)
    }

    @Test
    fun `a deadline with no time is due at the end of its day`() {
        val cat = CachedAssessment(
            id = "cat",
            courseCode = "COSC 451",
            kind = "CAT",
            title = null,
            assessmentDate = "2026-09-20",
            dueTime = null,
            weight = null,
        )
        val h = Headlines.compose(Headlines.upcoming(emptyList(), emptyList(), listOf(cat), sunday), sunday, null)
        assertEquals("COSC 451 CAT due at 23:59.", h.sentence)
        assertEquals("Due 23:59.", h.consequence)
    }

    @Test
    fun `an empty calendar is a calm sentence not an error`() {
        val h = Headlines.compose(emptyList(), sunday, null)
        assertEquals("Nothing planned.", h.sentence)
    }

    @Test
    fun `the kicker is the day the time and the place`() {
        assertEquals("SUNDAY · 10:26 · HOSTEL", Headlines.kicker(sunday, "HOSTEL"))
        assertEquals("SUNDAY · 10:26", Headlines.kicker(sunday, null))
        assertEquals("SUNDAY · 10:26 · LECTURE HALL", Headlines.kicker(sunday, "LECTURE_HALL"))
    }

    @Test
    fun `days inside the week are named and a far date is dated`() {
        assertEquals("Tuesday 07:00", Headlines.whenLabel(sunday.plusDays(2).withHour(7).withMinute(0), sunday))
        assertEquals("3 Oct 09:00", Headlines.whenLabel(ZonedDateTime.of(2026, 10, 3, 9, 0, 0, 0, nairobi), sunday))
    }

    private fun spoke(at: ZonedDateTime, action: String = "CHARGE_NOW") =
        LearningLogDto(id = "$action-${at.toEpochSecond()}", at = at.toOffsetDateTime().toString(), action = action, spoke = true)

    private fun silent(at: ZonedDateTime) =
        LearningLogDto(id = "s-${at.toEpochSecond()}", at = at.toOffsetDateTime().toString(), action = "DO_NOTHING", spoke = false)

    @Test
    fun `the jarvis line counts what was said not what was checked`() {
        val log = listOf(silent(sunday.minusMinutes(5)), spoke(sunday.withHour(9).withMinute(59)), silent(sunday.minusHours(2)))
        assertEquals("Quiet so far — one thing said today, at 09:59.", Headlines.jarvisLine(log, sunday, null))
        val two = log + spoke(sunday.withHour(10).withMinute(5), "UNPLUG")
        assertEquals("Two things said today, the last at 10:05.", Headlines.jarvisLine(two, sunday, null))
        assertEquals("Quiet so far — nothing has needed you today.", Headlines.jarvisLine(listOf(silent(sunday)), sunday, null))
    }

    @Test
    fun `yesterday's nudge is not today's`() {
        val log = listOf(spoke(sunday.minusDays(1)))
        assertEquals("Quiet so far — nothing has needed you today.", Headlines.jarvisLine(log, sunday, null))
    }

    @Test
    fun `an unreachable dell is said plainly`() {
        assertEquals("Jarvis hasn't checked in yet.", Headlines.jarvisLine(null, sunday, null))
        val heard = sunday.minusHours(1).toInstant().toEpochMilli()
        assertEquals("Can't reach Jarvis — last heard at 09:26.", Headlines.jarvisLine(null, sunday, heard))
    }

    // --- the card, and what each section shows --------------------------------------

    private val routine = com.jarvis.app.sensors.Routine()

    @Test
    fun `the card counts down inside the hour and names the time beyond it`() {
        val monday = sunday.plusDays(1).withHour(12).withMinute(26)
        val card = Headlines.nextUp(Headlines.upcoming(week, emptyList(), emptyList(), monday), monday, "HOSTEL")
        assertEquals("NEXT UP", card.label)
        assertEquals("COSC 434", card.title)
        assertEquals("in 34 min", card.whenText)
        assertEquals("SRP R403 · 13:00–16:00", card.meta)
        assertEquals("At SRP R403. Leave by 12:40.", card.consequence)
        assertFalse(card.live)
        assertEquals("at 13:00", Headlines.countdown(monday.withHour(13).withMinute(0), monday.withHour(9)))
        assertEquals("tomorrow 13:00", Headlines.countdown(monday.withHour(13).withMinute(0), sunday))
        assertEquals("Friday 07:00", Headlines.countdown(sunday.plusDays(5).withHour(7).withMinute(0), sunday))
    }

    @Test
    fun `the gym in progress is live and names its first exercises`() {
        val monday = sunday.plusDays(1).withHour(6).withMinute(20)
        val card = Headlines.nextUp(Headlines.upcoming(week, emptyList(), emptyList(), monday, routine), monday, "GYM")
        assertEquals("NOW", card.label)
        assertEquals("Gym — Push", card.title)
        assertEquals("until 07:00", card.whenText)
        assertTrue(card.live)
        assertTrue(card.consequence, card.consequence.startsWith("Bench press, incline dumbbell press and 3 more."))
    }

    @Test
    fun `tomorrow shows its classes and its workout but not its breakfast`() {
        val all = Headlines.upcoming(week, emptyList(), emptyList(), sunday, routine)
        val tomorrow = Headlines.tomorrow(all, sunday)
        assertEquals(listOf("Gym — Push", "Revision", "COSC 434"), tomorrow.map { it.title })
        assertEquals(listOf("Bench press", "Incline dumbbell press", "Seated dumbbell shoulder press", "Lateral raises", "Low-cable overhead triceps extension"), tomorrow.first().exercises)
    }

    @Test
    fun `ahead is deadlines and reminders only — friday's class is the timetable, not news`() {
        val cat = CachedAssessment(id = "cat", courseCode = "COSC 451", kind = "CAT", title = null, assessmentDate = "2026-09-24", dueTime = "14:00", weight = null)
        val far = CachedAssessment(id = "exam", courseCode = "COSC 434", kind = "Exam", title = null, assessmentDate = "2026-11-20", dueTime = null, weight = null)
        val call = reminder(sunday.plusDays(4).withHour(19).withMinute(0), "Call mum")
        val all = Headlines.upcoming(week, listOf(call), listOf(cat, far), sunday, routine)
        val ahead = Headlines.ahead(all, sunday)
        assertEquals(listOf("COSC 451 CAT", "Call mum"), ahead.map { it.title })
        assertEquals("in 4 days", Headlines.inDays(ahead.last().start, sunday))
        assertTrue(Headlines.today(all, sunday).none { it.kind == Commitment.Kind.CLASS })
    }

    @Test
    fun `a class that ended today is next week's`() {
        val mondayEvening = sunday.plusDays(1).withHour(17)
        val next = Headlines.classes(listOf(week[0]), mondayEvening).single()
        assertEquals(mondayEvening.plusWeeks(1).toLocalDate(), next.start.toLocalDate())
    }
}
