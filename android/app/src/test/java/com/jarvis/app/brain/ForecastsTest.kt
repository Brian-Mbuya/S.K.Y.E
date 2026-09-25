package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.WorkoutRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Forecasts from what the log holds (§5): each is PREDICTED, carries its
 * samples, says nothing on thin evidence, and changes when Jarvis speaks —
 * never a fact (§6).
 */
class ForecastsTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    // Tuesdays in September–October 2026, COSC 464 at 16:00.
    private fun tue(week: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 9, 1, h, m, 0, 0, zone).plusWeeks(week.toLong())

    private fun state(id: String, state: String, at: ZonedDateTime, outcome: String? = null, start: ZonedDateTime? = null) =
        EventRow(at = at.toInstant().toEpochMilli(), type = EventType.CLASS_STATE, refId = id, context = EventLog.json(mapOf("state" to state, "start" to start?.toInstant()?.toEpochMilli())), outcome = outcome)

    private fun startOf(row: EventRow) = EventFields.long(row, "start")?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }

    /** Four Tuesdays he set off for the 16:00 at 15:40, 15:43, 15:42, 15:45. */
    private fun tuesdays(): List<EventRow> =
        listOf(40, 43, 42, 45).mapIndexed { week, minute ->
            val start = tue(week, 16, 0)
            state("class:COSC 464:${start.toLocalDate()}", "TRAVELLING", tue(week, 15, minute), start = start)
        }

    @Test
    fun `his departures are read off the class log`() {
        val d = Forecasts.departures(tuesdays(), ::startOf)
        assertEquals(listOf(20, 17, 18, 15), d.map { it.leadMinutes })
        assertEquals("COSC 464", d.first().code)
    }

    @Test
    fun `the habit is this class first, and says nothing on thin evidence`() {
        val d = Forecasts.departures(tuesdays(), ::startOf)
        val h = Forecasts.habit(d, "COSC 464", tue(5, 16, 0))!!
        assertEquals(17, h.leadMinutes) // median of 15, 17, 18, 20
        assertEquals("COSC 464", h.scope)
        assertEquals(4, h.samples)
        assertEquals(1, h.spreadMinutes)
        // Another unit on the same Tuesday slot backs off to the slot.
        assertEquals("Tuesdays around 16:00", Forecasts.habit(d, "COSC 435", tue(5, 16, 0))!!.scope)
        assertNull(Forecasts.habit(d.take(2), "COSC 464", tue(5, 16, 0)))
    }

    private fun slot(start: String = "16:00") = CachedSlot("s", "c", "COSC 464", "E-com", 1, start, "18:00", "SRP B01A", "Africa/Nairobi")

    private fun event(now: ZonedDateTime, habit: DepartureHabit?, place: String = "HOSTEL", departedAt: Long? = null) =
        ScheduleEngine.current(
            listOf(slot()), now, place, now.toInstant().toEpochMilli(), emptyList(),
            departurePlaceOf = { "HOSTEL" }, habitOf = { habit }, departedAtOf = { departedAt },
        )!!

    private val lateHabit = DepartureHabit(leadMinutes = 17, spreadMinutes = 2, samples = 4, scope = "COSC 464")

    @Test
    fun `a habitual late start brings the heads-up forward, and leaves the plan alone`() {
        // Hostel → campus defaults to 10 min, margin 10: leave by 15:40. He usually sets off at 15:43.
        val plain = event(tue(5, 12, 0), null)
        val habitual = event(tue(5, 12, 0), lateHabit)
        assertEquals(plain.leaveAt, habitual.leaveAt)
        assertEquals("15:40", habitual.leaveAt.toLocalTime().toString())
        assertEquals(3, habitual.slipMinutes)
        assertEquals(plain.prepareAt.minusMinutes(3), habitual.prepareAt)
        assertEquals("15:43", habitual.usualDeparture!!.toLocalTime().toString())
        assertNull("17 min lead covers a 10 min trip", habitual.lateAtUsualMinutes)
        // The state machine uses the same heads-up: at 15:18 (before plain prepare 15:20) it is already PREPARE.
        assertEquals(ClassState.UPCOMING, event(tue(5, 15, 18), null).state)
        assertEquals(ClassState.PREPARE, event(tue(5, 15, 18), lateHabit).state)
    }

    @Test
    fun `the slip is capped and needs a real habit`() {
        assertEquals(0, Forecasts.slipMinutes(null, 10, 10))
        assertEquals(0, Forecasts.slipMinutes(lateHabit.copy(samples = 2), 10, 10))
        assertEquals(Forecasts.MAX_SLIP_MINUTES, Forecasts.slipMinutes(lateHabit.copy(leadMinutes = 0), 30, 10))
        assertEquals(0, Forecasts.slipMinutes(lateHabit.copy(leadMinutes = 40), 10, 10))
    }

    @Test
    fun `the get-ready says his habit, and when it would make him late`() {
        val iv = InterventionEngine.forClass(event(tue(5, 15, 18), lateHabit), "HOSTEL", tue(5, 15, 18))!!
        assertTrue(iv.body, iv.body.contains("You usually set off at 15:43."))
        val lateOne = lateHabit.copy(leadMinutes = 7)
        val ev = event(tue(5, 15, 10), lateOne)
        assertEquals(3, ev.lateAtUsualMinutes)
        assertTrue(InterventionEngine.forClass(ev, "HOSTEL", tue(5, 15, 10))!!.body.contains("3 min late for this"))
    }

    @Test
    fun `past his usual time and still home, the same alert gets louder`() {
        // He usually leaves 40 min early (15:20); by 15:27 he has not; the plan's "leave now" is 15:40.
        val early = lateHabit.copy(leadMinutes = 40, spreadMinutes = 3)
        val at1527 = event(tue(5, 15, 27), early)
        assertEquals(ClassState.PREPARE, at1527.state)
        assertTrue(InterventionEngine.usualPassed(at1527, tue(5, 15, 27)))
        val iv = InterventionEngine.forClass(at1527, "HOSTEL", tue(5, 15, 27))!!
        assertEquals(2, iv.level)
        assertTrue(iv.title.startsWith("Past your usual time"))
        // Within his scatter it is not passed yet…
        assertFalse(InterventionEngine.usualPassed(event(tue(5, 15, 23), early), tue(5, 15, 23)))
        // …and with "leave now" under ten minutes off, that alert covers it.
        assertFalse(InterventionEngine.usualPassed(event(tue(5, 15, 36), early.copy(leadMinutes = 30)), tue(5, 15, 36)))
        // The moment itself is an exact tick: usual 15:20 + 5 min of grace.
        assertTrue(ScheduleEngine.ticks(event(tue(5, 12, 0), early), tue(5, 12, 0)).any { it.toLocalTime().toString() == "15:25" })
    }

    @Test
    fun `on the way, the card says when he will get there`() {
        val left = tue(5, 15, 48).toInstant().toEpochMilli()
        val ev = event(tue(5, 15, 52), lateHabit, place = "TOWN", departedAt = left)
        assertEquals(ClassState.TRAVELLING, ev.state)
        val eta = Forecasts.arrival(ev, ev.departedAt)!!
        assertEquals(Provenance.PREDICTED, eta.basis)
        assertEquals("15:58", eta.value.toLocalTime().toString())
        assertTrue(InterventionEngine.forClass(ev, "TOWN", tue(5, 15, 52))!!.body.contains("There about 15:58."))
        val lateLeft = event(tue(5, 15, 56), lateHabit, place = "TOWN", departedAt = tue(5, 15, 55).toInstant().toEpochMilli())
        assertTrue(InterventionEngine.forClass(lateLeft, "TOWN", tue(5, 15, 56))!!.body.contains("5 min after it starts"))
    }

    @Test
    fun `attendance is a prediction from the unit's own record`() {
        val rows = mutableListOf<EventRow>()
        for (week in 0..4) {
            val id = "class:COSC 464:${tue(week, 16, 0).toLocalDate()}"
            when (week) {
                0 -> rows += state(id, "MISSED", tue(week, 16, 20), outcome = "missed")
                1 -> {
                    rows += state(id, "RUNNING_LATE", tue(week, 15, 50))
                    rows += state(id, "IN_CLASS", tue(week, 16, 5), outcome = "in_class")
                }
                else -> rows += state(id, "IN_CLASS", tue(week, 16, 0), outcome = "in_class")
            }
        }
        rows += state("class:COSC 435:2026-09-02", "MISSED", tue(0, 11, 0), outcome = "missed") // another unit
        val record = Forecasts.record(rows, "COSC 464")
        assertEquals(CommitmentRecord("COSC 464", attended = 4, missed = 1, skipped = 0, late = 1), record)
        val p = Forecasts.attendance(record)!!
        assertEquals(Provenance.PREDICTED, p.basis)
        assertEquals(5.0 / 7.0, p.value, 1e-9)
        assertTrue(p.why.contains("late to 1 of those"))
        assertNull(Forecasts.attendance(record.copy(attended = 1, missed = 1)))
    }

    @Test
    fun `the gym block's record — started, delay, length, best hour`() {
        val rows = mutableListOf<EventRow>()
        val workouts = mutableListOf<WorkoutRow>()
        for (d in 1..8) {
            val date = "2026-09-%02d".format(d)
            val early = d % 2 == 0
            val planned = ZonedDateTime.of(2026, 9, d, if (early) 6 else 17, 0, 0, 0, zone).toInstant().toEpochMilli()
            val started = !early || d == 2
            rows += EventRow(at = planned, type = EventType.INTERVENTION_STATE, refId = "routine:gym:$date", context = EventLog.json(mapOf("state" to "DUE", "start" to planned)), outcome = null)
            rows += EventRow(at = planned + 3_600_000L, type = EventType.INTERVENTION_STATE, refId = "routine:gym:$date", context = EventLog.json(mapOf("state" to if (started) "STARTED" else "MISSED")), outcome = if (started) "in_progress" else "missed")
            if (started) workouts += WorkoutRow(date, "Push", 5, "0,1,2,3,4", "", planned + 12 * 60_000L, planned + 72 * 60_000L)
        }
        val gym = Forecasts.routine(rows, workouts, zone)!!
        assertEquals(5, gym.started)
        assertEquals(3, gym.missed)
        assertEquals(12, gym.startDelayMinutes)
        assertEquals(60, gym.durationMinutes)
        assertEquals(17, gym.bestHour)
        assertTrue(Forecasts.summary(emptyList(), emptyList(), gym).single().contains("best at 17:00"))
    }

    @Test
    fun `confidence grows with samples, shrinks with scatter, and is never certainty`() {
        assertTrue(Forecasts.confidence(12, 3) > Forecasts.confidence(4, 3))
        assertTrue(Forecasts.confidence(12, 3) > Forecasts.confidence(12, 15))
        assertTrue(Forecasts.confidence(1000, 0) <= 0.95)
        assertEquals(1, Forecasts.mad(listOf(15, 17, 18, 20)))
    }

    @Test
    fun `a departure is when he started moving, not when a tick noticed`() {
        val tick = tue(5, 15, 45).toInstant().toEpochMilli()
        val stillHome = tue(5, 15, 30).toInstant().toEpochMilli()
        val walking = tue(5, 15, 41).toInstant().toEpochMilli()
        assertEquals(walking to "motion", Forecasts.leftAt(tick, stillHome, "WALKING" to walking))
        // Motion before the last tick that still had him at home was a walk round the house.
        assertEquals(tick to "tick", Forecasts.leftAt(tick, stillHome, "WALKING" to tue(5, 15, 20).toInstant().toEpochMilli()))
        // Standing still is not leaving; and no motion reading at all leaves the tick.
        assertEquals(tick to "tick", Forecasts.leftAt(tick, stillHome, "STATIONARY" to walking))
        assertEquals(tick to "tick", Forecasts.leftAt(tick, stillHome, null))
        // The habit reads the refined time where a row has it, the tick where it does not.
        val start = tue(5, 16, 0)
        val refined = EventRow(at = tick, type = EventType.CLASS_STATE, refId = "class:COSC 464:${start.toLocalDate()}", context = EventLog.json(mapOf("state" to "TRAVELLING", "start" to start.toInstant().toEpochMilli(), "leftAt" to walking)), outcome = null)
        assertEquals(19, Forecasts.departures(listOf(refined)) { startOf(it) }.single().leadMinutes)
        assertEquals(15, Forecasts.departures(listOf(refined.copy(context = EventLog.json(mapOf("state" to "TRAVELLING", "start" to start.toInstant().toEpochMilli()))))) { startOf(it) }.single().leadMinutes)
    }
}
