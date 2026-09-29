package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A day is stretches with a beginning and an end, not isolated events (§10). */
class SessionsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun t(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 10, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    private fun ev(at: Long, type: String, ref: String?, ctx: Map<String, Any?> = emptyMap(), outcome: String? = null) =
        EventRow(at = at, type = type, refId = ref, context = EventLog.json(ctx).takeIf { ctx.isNotEmpty() }, outcome = outcome)

    private fun inputs(
        events: List<EventRow> = emptyList(),
        travel: List<TravelRow> = emptyList(),
        workouts: List<WorkoutRow> = emptyList(),
        nights: List<SleepNight> = emptyList(),
        screen: List<Pair<Long, Boolean>> = emptyList(),
        study: List<Pair<Long, Int>> = emptyList(),
        slots: List<CachedSlot> = emptyList(),
    ) = SessionInputs(t(8, 22, 0), zone, events, travel, workouts, nights, screen, study, slots)

    @Test
    fun `the watch's night is observed sleep, across midnight`() {
        val s = Sessions.sleep(inputs(nights = listOf(SleepNight(LocalDate.of(2026, 10, 7), LocalTime.of(23, 40), LocalTime.of(6, 50), 430)))).single()
        assertEquals(Provenance.OBSERVED, s.basis)
        assertEquals(t(6, 23, 40), s.start)
        assertEquals(t(7, 6, 50), s.end)
        assertEquals(430, s.minutes)
    }

    @Test
    fun `without the watch, the long dark stretch of the night is inferred sleep`() {
        val screen = listOf(t(6, 22, 0) to true, t(6, 23, 30) to true, t(6, 23, 45) to false, t(7, 3, 0) to false, t(7, 6, 55) to true, t(7, 7, 10) to true)
        val s = Sessions.sleep(inputs(screen = screen)).single()
        assertEquals(Provenance.INFERRED, s.basis)
        assertTrue(s.confidence < 0.6)
        assertEquals(t(6, 23, 30), s.start)
        assertEquals(t(7, 6, 55), s.end)
        // An afternoon away from the phone is not a night.
        assertTrue(Sessions.sleep(inputs(screen = listOf(t(7, 12, 0) to true, t(7, 16, 0) to true))).isEmpty())
    }

    @Test
    fun `the watch's night wins over the screen's guess for the same night`() {
        val screen = listOf(t(6, 23, 30) to true, t(7, 6, 55) to true)
        val nights = listOf(SleepNight(LocalDate.of(2026, 10, 7), LocalTime.of(23, 40), LocalTime.of(6, 50), 430))
        assertEquals(listOf(Provenance.OBSERVED), Sessions.sleep(inputs(nights = nights, screen = screen)).map { it.basis })
    }

    @Test
    fun `a trip from the place log has a departure and an arrival`() {
        val trip = TravelRow(fromPlace = "HOSTEL", toPlace = "CAMPUS", minutes = 14, departedAt = t(8, 7, 40), dayOfWeek = 4, hour = 7)
        val s = Sessions.travel(inputs(travel = listOf(trip))).single()
        assertEquals("TRAVEL→CAMPUS", s.token)
        assertEquals(listOf("departed", "arrived"), s.phases.map { it.name })
        assertEquals(t(8, 7, 54), s.end)
    }

    @Test
    fun `an attended class is a session, a missed one is not`() {
        val slots = listOf(CachedSlot("s", "c", "COSC 434", "DS", 3, "13:00", "16:00", "SRP R403", "Africa/Nairobi"))
        val id = "class:COSC 434:2026-10-08"
        val events =
            listOf(
                ev(t(8, 12, 5), EventType.CLASS_STATE, id, mapOf("state" to "PREPARE", "place" to "HOSTEL")),
                ev(t(8, 12, 30), EventType.CLASS_STATE, id, mapOf("state" to "TRAVELLING", "place" to "TOWN")),
                ev(t(8, 13, 0), EventType.CLASS_STATE, id, mapOf("state" to "IN_CLASS", "place" to "LECTURE_HALL"), outcome = "in_class"),
                ev(t(1, 13, 20), EventType.CLASS_STATE, "class:COSC 434:2026-10-01", mapOf("state" to "MISSED", "place" to "HOSTEL"), outcome = "missed"),
            )
        val s = Sessions.classes(inputs(events = events, slots = slots)).single()
        assertEquals(t(8, 13, 0), s.start)
        assertEquals(t(8, 16, 0), s.end)
        assertEquals(Provenance.OBSERVED, s.basis)
        assertEquals(listOf("prepare", "travelling", "in_class"), s.phases.map { it.name })
    }

    @Test
    fun `a gym session reads arrived, started, exercises with rest, finished, left`() {
        val date = "2026-10-08"
        val w = WorkoutRow(date, "Push", 3, "0,1", "2", t(8, 17, 5), t(8, 17, 50))
        val events =
            listOf(
                ev(t(8, 16, 58), EventType.ARRIVED_PLACE, "GYM"),
                ev(t(8, 17, 5), EventType.GYM_EXERCISE, date, mapOf("exercise" to "Bench press"), outcome = "done"),
                ev(t(8, 17, 20), EventType.GYM_EXERCISE, date, mapOf("exercise" to "Shoulder press"), outcome = "done"),
                ev(t(8, 17, 50), EventType.GYM_EXERCISE, date, mapOf("exercise" to "Dips"), outcome = "skipped"),
                ev(t(8, 18, 2), EventType.LEFT_PLACE, "GYM"),
            )
        val s = Sessions.gym(inputs(events = events, workouts = listOf(w))).single()
        assertEquals(Provenance.OBSERVED, s.basis)
        assertEquals(listOf("arrived", "started", "exercise", "rest", "exercise", "rest", "skipped", "finished", "left"), s.phases.map { it.name })
        assertEquals(45, s.minutes)
    }

    @Test
    fun `a gym block the sensors confirmed without a tick is inferred, open while it is fresh, closed once quiet`() {
        val events = listOf(ev(t(8, 6, 20), EventType.INTERVENTION_STATE, "routine:gym:2026-10-08", mapOf("state" to "STARTED"), outcome = "in_progress"))
        val fresh = Sessions.gym(SessionInputs(t(8, 7, 0), zone, events, emptyList(), emptyList())).single()
        assertEquals(Provenance.INFERRED, fresh.basis)
        assertNull(fresh.end)
        // At 22:00 nothing has been heard from it since 06:20: it ended a quarter-hour after (2026-09-29).
        val late = Sessions.gym(inputs(events = events)).single()
        assertEquals(t(8, 6, 35), late.end)
    }

    @Test
    fun `a ticked session never finished with a tap goes quiet after its last tick, not never`() {
        val date = "2026-10-08"
        val w = WorkoutRow(date, "Push", 5, "0", "", t(8, 10, 32), null)
        val events = listOf(ev(t(8, 10, 40), EventType.GYM_EXERCISE, date, mapOf("exercise" to "Bench press"), outcome = "done"))
        // An hour on, it may still be going.
        assertNull(Sessions.gym(SessionInputs(t(8, 11, 40), zone, events, emptyList(), listOf(w))).single().end)
        // By the evening it is over: 15 minutes after the last tick, and it says it was never finished.
        val s = Sessions.gym(inputs(events = events, workouts = listOf(w))).single()
        assertEquals(t(8, 10, 55), s.end)
        assertEquals("went quiet", s.phases.last().name)
    }

    @Test
    fun `study apps for most of an hour, and a long library stay, are study`() {
        val study = listOf(t(8, 19, 0) to 25, t(8, 19, 30) to 28, t(8, 20, 0) to 4)
        val s = Sessions.study(inputs(study = study)).single()
        assertEquals(t(8, 18, 30), s.start)
        assertEquals(t(8, 19, 30), s.end)
        assertEquals(Provenance.OBSERVED, s.basis)
        val lib = listOf(ev(t(8, 10, 0), EventType.PLACE_CHANGED, "LIBRARY"), ev(t(8, 11, 20), EventType.PLACE_CHANGED, "CAMPUS"))
        val l = Sessions.study(inputs(events = lib)).single()
        assertEquals(Provenance.INFERRED, l.basis)
        assertEquals(80, l.minutes)
        // A quick stop at the library is not study.
        assertTrue(Sessions.study(inputs(events = listOf(ev(t(8, 10, 0), EventType.PLACE_CHANGED, "LIBRARY"), ev(t(8, 10, 10), EventType.PLACE_CHANGED, "CAMPUS")))).isEmpty())
    }

    @Test
    fun `two library hours stay one sitting through a flicker and a study app`() {
        // Friday (2026-09-28 report): library at 10:00, the phone says campus at 10:40 for ten minutes,
        // library again until 12:05; he had his notes app open 11:00–11:30.
        val lib =
            listOf(
                ev(t(8, 10, 0), EventType.PLACE_CHANGED, "LIBRARY"),
                ev(t(8, 10, 40), EventType.PLACE_CHANGED, "CAMPUS"),
                ev(t(8, 10, 50), EventType.PLACE_CHANGED, "LIBRARY"),
                ev(t(8, 12, 5), EventType.PLACE_CHANGED, "HOSTEL"),
            )
        val s = Sessions.study(inputs(events = lib, study = listOf(t(8, 11, 30) to 26))).single()
        assertEquals(t(8, 10, 0), s.start)
        assertEquals(t(8, 12, 5), s.end)
        assertEquals("the phone saw it, not only the place", Provenance.OBSERVED, s.basis)
        assertEquals("LIBRARY", s.place)
        // A real break (he left for an hour) is two sittings, or one when the second is too short to count.
        val away = lib.take(2) + listOf(ev(t(8, 11, 40), EventType.PLACE_CHANGED, "LIBRARY"), ev(t(8, 12, 30), EventType.PLACE_CHANGED, "HOSTEL"))
        assertEquals(2, Sessions.study(inputs(events = away)).size)
    }

    @Test
    fun `next activity is learned from his own sequence, with when and how long`() {
        // Five weekday evenings: class, then the trip to the hostel 10 min later, then the gym.
        val sessions = mutableListOf<Session>()
        for (d in listOf(1, 2, 5, 6, 7)) {
            sessions += Session(SessionKind.CLASS, t(d, 14, 0), t(d, 16, 0), 0.8, Provenance.OBSERVED, emptyList(), ref = "class:X:$d")
            sessions += Session(SessionKind.TRAVEL, t(d, 16, 10), t(d, 16, 25), 0.6, Provenance.INFERRED, emptyList(), place = "HOSTEL", from = "CAMPUS")
            sessions += Session(SessionKind.GYM, t(d, 17, 0), t(d, 18, 0), 0.9, Provenance.OBSERVED, emptyList())
        }
        val now = ZonedDateTime.of(2026, 10, 8, 16, 5, 0, 0, zone)
        val todayClass = Session(SessionKind.CLASS, t(8, 14, 0), t(8, 16, 0), 0.8, Provenance.OBSERVED, emptyList())
        val f = NextActivity.predict(sessions + todayClass, now)!!
        assertEquals("TRAVEL→HOSTEL", f.token)
        assertEquals(10, f.startsAfterMinutes)
        assertEquals(15, f.durationMinutes)
        assertTrue(f.why.single().startsWith("5 of 5 times after class"))
        // Too little history says nothing.
        assertNull(NextActivity.predict(sessions.take(3) + todayClass, now))
    }
}
