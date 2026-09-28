package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every prediction is judged against what happened, by its own kind (§5, §27). */
class PredictionLedgerTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 10, 6, h, m, 0, 0, zone)
    private fun ms(h: Int, m: Int) = at(h, m).toInstant().toEpochMilli()

    /** Write the ledger's entries as the worker would, into a growing log. */
    private fun write(log: MutableList<EventRow>, entries: List<LedgerEntry>, atMs: Long) {
        for (e in entries) log += EventRow(at = atMs + e.offsetMs, type = e.type, refId = e.refId, context = EventLog.json(e.context), outcome = null)
    }

    private val guessCampus = { Predictor.PlacePrediction("CAMPUS", 0.8, 6, listOf("6 of 7")) }

    @Test
    fun `a place guess is made, then judged on the next arrival`() {
        val log = mutableListOf<EventRow>()
        write(log, PredictionLedger.placeStep(log, previousPlace = "TOWN", place = "HOME", guess = guessCampus), ms(7, 0))
        assertEquals(EventType.PREDICTION_CREATED, log.single().type)
        assertEquals("CAMPUS", PredictionLedger.open(log, PredictionKind.PLACE)!!.refId)
        // Still at home: no verdict, no second guess.
        assertTrue(PredictionLedger.placeStep(log, "HOME", "HOME", guessCampus).isEmpty())
        // Arrived on campus: confirmed, and a new guess from there.
        write(log, PredictionLedger.placeStep(log, "HOME", "CAMPUS") { Predictor.PlacePrediction("HOME", 0.7, 5, emptyList()) }, ms(8, 0))
        assertEquals(listOf(EventType.PREDICTION_CREATED, EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_CREATED), log.map { it.type })
        // Went to town instead: wrong.
        write(log, PredictionLedger.placeStep(log, "CAMPUS", "TOWN") { null }, ms(12, 0))
        assertEquals(EventType.PREDICTION_WRONG, log.last().type)
        val acc = PredictionLedger.accuracy(log).single()
        assertEquals(PredictionKind.PLACE, acc.kind)
        assertEquals(1, acc.right)
        assertEquals(2, acc.total)
    }

    @Test
    fun `a guess that is where he already is, is no guess`() {
        assertTrue(PredictionLedger.placeStep(emptyList(), "TOWN", "CAMPUS", guessCampus).isEmpty())
    }

    @Test
    fun `old place rows with no kind are places`() {
        val old = EventRow(at = ms(7, 0), type = EventType.PREDICTION_CREATED, refId = "CAMPUS", context = EventLog.json(mapOf("from" to "HOME")), outcome = null)
        assertEquals(PredictionKind.PLACE, PredictionLedger.kindOf(old))
        assertEquals(old, PredictionLedger.open(listOf(old), PredictionKind.PLACE))
    }

    private val slot = CachedSlot("s", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", "Africa/Nairobi")
    private val habit = DepartureHabit(leadMinutes = 17, spreadMinutes = 2, samples = 4, scope = "COSC 464")

    private fun event(now: ZonedDateTime, place: String, departedAt: Long? = null) =
        ScheduleEngine.current(listOf(slot), now, place, now.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "HOSTEL" }, habitOf = { habit }, departedAtOf = { departedAt })!!

    @Test
    fun `a class's departure and arrival are predicted and judged in turn`() {
        val log = mutableListOf<EventRow>()
        // Get ready: the departure forecast (15:43, his habit) is written once.
        val prep = event(at(15, 20), "HOSTEL")
        write(log, PredictionLedger.classStep(prep, ClassState.PREPARE, log, ms(15, 20)), ms(15, 20))
        assertEquals(1, log.size)
        assertEquals(ms(15, 43), EventFields.long(log.single(), "expected"))
        assertTrue(PredictionLedger.classStep(prep, ClassState.LEAVE_NOW, log, ms(15, 40)).isEmpty())
        // He set off at 15:46: three minutes out, within tolerance — confirmed; the arrival is forecast.
        val going = event(at(15, 47), "TOWN", departedAt = ms(15, 46))
        write(log, PredictionLedger.classStep(going, ClassState.TRAVELLING, log, ms(15, 47)), ms(15, 47))
        val verdict = log.first { it.type == EventType.PREDICTION_CONFIRMED }
        assertEquals(3L, EventFields.long(verdict, "errorMin"))
        val arrival = log.last()
        assertEquals(PredictionKind.ARRIVAL, PredictionLedger.kindOf(arrival))
        assertEquals(ms(15, 56), EventFields.long(arrival, "expected"))
        // In the room at 16:14 by the place log: eighteen minutes out — wrong.
        write(log, PredictionLedger.classStep(going, ClassState.IN_CLASS, log, ms(16, 20), arrivedAt = ms(16, 14)), ms(16, 20))
        assertEquals(EventType.PREDICTION_WRONG, log.last().type)
        assertNull(PredictionLedger.open(log, PredictionKind.ARRIVAL, going.id))
        val acc = PredictionLedger.accuracy(log).associateBy { it.kind }
        assertEquals(1, acc.getValue(PredictionKind.DEPARTURE).right)
        assertEquals(0, acc.getValue(PredictionKind.ARRIVAL).right)
        assertEquals(18, acc.getValue(PredictionKind.ARRIVAL).meanErrorMinutes)
    }

    @Test
    fun `the next activity is guessed after a session and judged when the next begins`() {
        val log = mutableListOf<EventRow>()
        val cls = Session(SessionKind.CLASS, ms(14, 0), ms(16, 0), 0.8, Provenance.OBSERVED, emptyList())
        val home = ActivityForecast("TRAVEL→HOSTEL", 0.8, 5, listOf("5 of 5"), 10, 15)
        write(log, PredictionLedger.activityStep(log, cls) { home }, ms(16, 5))
        assertEquals("TRAVEL→HOSTEL", PredictionLedger.open(log, PredictionKind.ACTIVITY)!!.refId)
        // Same session still the latest: nothing new.
        assertTrue(PredictionLedger.activityStep(log, cls) { home }.isEmpty())
        // The trip home began: confirmed, and a guess from there.
        val trip = Session(SessionKind.TRAVEL, ms(16, 12), ms(16, 27), 0.6, Provenance.INFERRED, emptyList(), place = "HOSTEL")
        write(log, PredictionLedger.activityStep(log, trip) { ActivityForecast("GYM", 0.7, 5, emptyList(), 30, 60) }, ms(16, 30))
        assertEquals(EventType.PREDICTION_CONFIRMED, log[1].type)
        assertEquals("GYM", PredictionLedger.open(log, PredictionKind.ACTIVITY)!!.refId)
        // He studied instead: wrong.
        write(log, PredictionLedger.activityStep(log, Session(SessionKind.STUDY, ms(17, 0), null, 0.6, Provenance.OBSERVED, emptyList())) { null }, ms(17, 15))
        assertEquals(EventType.PREDICTION_WRONG, log.last().type)
        assertEquals(1, PredictionLedger.accuracy(log).single { it.kind == PredictionKind.ACTIVITY }.right)
    }

    @Test
    fun `no habit, no departure forecast — nothing is invented`() {
        val bare = ScheduleEngine.current(listOf(slot), at(15, 20), "HOSTEL", ms(15, 20), emptyList(), departurePlaceOf = { "HOSTEL" })!!
        assertTrue(PredictionLedger.classStep(bare, ClassState.PREPARE, emptyList(), ms(15, 20)).isEmpty())
    }
    @Test
    fun `whether he makes the class is forecast at get-ready and judged by the class's own outcome`() {
        val log = mutableListOf<EventRow>()
        val record = CommitmentRecord("COSC 464", attended = 6, missed = 2, skipped = 0, late = 0)
        val prep = ScheduleEngine.current(listOf(slot), at(15, 20), "HOSTEL", ms(15, 20), emptyList(), departurePlaceOf = { "HOSTEL" }, attendanceOf = { Forecasts.attendance(record) })!!
        write(log, PredictionLedger.classStep(prep, ClassState.PREPARE, log, ms(15, 20)), ms(15, 20))
        val made = log.single { PredictionLedger.kindOf(it) == PredictionKind.ATTENDANCE }
        assertEquals("attends", EventFields.string(made, "expected"))
        assertEquals(8L, EventFields.long(made, "samples"))
        // Written once, however many ticks see get-ready.
        assertTrue(PredictionLedger.classStep(prep, ClassState.LEAVE_NOW, log, ms(15, 40)).none { PredictionLedger.kindOf(rowOf(it)) == PredictionKind.ATTENDANCE })
        // No outcome yet: no verdict.
        assertTrue(PredictionLedger.attendanceVerdicts(log, emptyList()).isEmpty())
        // He missed it: the forecast was wrong, with its Brier term.
        val missed = EventRow(at = ms(16, 30), type = EventType.CLASS_STATE, refId = prep.id, context = null, outcome = "missed")
        write(log, PredictionLedger.attendanceVerdicts(log, listOf(missed)), ms(16, 30))
        val verdict = log.last()
        assertEquals(EventType.PREDICTION_WRONG, verdict.type)
        assertEquals("missed", EventFields.string(verdict, "actual"))
        assertTrue((EventFields.double(verdict, "brier") ?: 0.0) > 0.3)
        // Judged once.
        assertTrue(PredictionLedger.attendanceVerdicts(log, listOf(missed)).isEmpty())
    }

    @Test
    fun `a class he said never happened judges no attendance forecast`() {
        val made = EventRow(at = ms(15, 20), type = EventType.PREDICTION_CREATED, refId = "class:COSC 464:2026-10-06", context = EventLog.json(mapOf("kind" to PredictionKind.ATTENDANCE, "about" to "class:COSC 464:2026-10-06", "p" to 0.8, "expected" to "attends")), outcome = null)
        val cancelled = EventRow(at = ms(16, 0), type = EventType.CLASS_STATE, refId = "class:COSC 464:2026-10-06", context = null, outcome = "cancelled")
        assertTrue(PredictionLedger.attendanceVerdicts(listOf(made), listOf(cancelled)).isEmpty())
    }

    private fun rowOf(e: LedgerEntry) = EventRow(at = 0, type = e.type, refId = e.refId, context = EventLog.json(e.context), outcome = null)
}
