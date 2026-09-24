package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.InterventionRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole loop on one Tuesday, reproducible from a timeline (§1, §6, §8, §27):
 *
 *     perceive → understand → predict → plan → act → observe → learn → judge
 *
 * Four past Tuesdays say he sets off for the 16:00 about 17 minutes before.
 * Today the heads-up comes three minutes early for it; he is in a game, so it
 * is held (owed, not lost); when he leaves the game it is said; he sets off;
 * the log calls the alert acted-on and the departure forecast confirmed — and
 * the next forecast is built from a longer history.
 */
class LoopTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun tue(week: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 9, 1, h, m, 0, 0, zone).plusWeeks(week.toLong())
    private val today = 5
    private fun at(h: Int, m: Int) = tue(today, h, m)
    private fun ms(h: Int, m: Int) = at(h, m).toInstant().toEpochMilli()
    private val slot = CachedSlot("s", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", "Africa/Nairobi")

    private val log = mutableListOf<EventRow>()

    private fun record(type: String, ref: String?, at: Long, ctx: Map<String, Any?> = emptyMap(), outcome: String? = null) {
        log += EventRow(at = at, type = type, refId = ref, context = EventLog.json(ctx).takeIf { ctx.isNotEmpty() }, outcome = outcome)
    }

    private fun assessment(activity: Activity = Activity.UNKNOWN, movement: Movement = Movement.STATIONARY, basis: Provenance = Provenance.INFERRED) =
        Assessment(
            Assessed(movement, 0.8, basis),
            Assessed(SleepState.AWAKE, 0.7, Provenance.INFERRED),
            Assessed(activity, 0.7, Provenance.INFERRED),
            Assessed(Availability.AVAILABLE, 0.6, Provenance.INFERRED),
        )

    private fun attention(screenOn: Boolean, app: String?, a: Assessment, now: Long) =
        AttentionModel.read(AttentionInputs(now, a, screenOn, now, DeviceSignals(foregroundApp = app)))

    @Test
    fun `a Tuesday through the loop`() {
        // --- the past: four Tuesdays he set off 15:40, 15:43, 15:42, 15:45 ----------------------
        for ((week, minute) in listOf(40, 43, 42, 45).withIndex()) {
            val start = tue(week, 16, 0)
            record(EventType.CLASS_STATE, "class:COSC 464:${start.toLocalDate()}", tue(week, 15, minute).toInstant().toEpochMilli(), mapOf("state" to "TRAVELLING", "start" to start.toInstant().toEpochMilli()))
        }

        // --- predict: his habit, from the log ------------------------------------------------
        val departures = Forecasts.departures(log) { EventFields.long(it, "start")?.let { s -> java.time.Instant.ofEpochMilli(s).atZone(zone) } }
        val habit = Forecasts.habit(departures, "COSC 464", at(16, 0))!!
        assertEquals(17, habit.leadMinutes)

        // --- plan: the heads-up comes forward by his slip; the leave time is still the plan ----
        fun event(now: ZonedDateTime, place: String, departed: Long? = null) =
            ScheduleEngine.current(listOf(slot), now, place, now.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "HOSTEL" }, habitOf = { habit }, departedAtOf = { departed })!!
        val at1517 = event(at(15, 17), "HOSTEL")
        assertEquals(ClassState.PREPARE, at1517.state)
        assertEquals("15:40", at1517.leaveAt.toLocalTime().toString())
        val prepare = InterventionEngine.forClass(at1517, "HOSTEL", at(15, 17))!!
        assertTrue(prepare.body.contains("You usually set off at 15:43"))
        // The departure forecast is written into the ledger as the state is entered.
        PredictionLedger.classStep(at1517, ClassState.PREPARE, log, ms(15, 17)).forEach { record(it.type, it.refId, ms(15, 17) + it.offsetMs, it.context) }

        // --- act, 15:17: he is in a game — the heads-up is held, and owed ----------------------
        val gaming = attention(true, "com.supercell.clashofclans", assessment(), ms(15, 17))
        assertEquals(AttentionState.MILDLY_OCCUPIED, gaming.value)
        val first = InterventionEngine.reconcile(prepare, null, at(15, 17))
        val held = Deliveries.decide(first, owed = false) { Policy.decide(Deliveries.proposal(prepare, assessment()), gaming) }
        assertFalse(held.notify)
        assertEquals(EventType.INTERVENTION_DEFERRED, held.record)
        record(EventType.INTERVENTION_DEFERRED, prepare.id, ms(15, 17), mapOf("status" to "PREPARE", "attention" to gaming.value.name))
        val row: InterventionRow = first.row

        // --- act, 15:30: out of the game — nothing new to reconcile, but it is owed: said now ----
        val browsing = attention(true, "com.android.chrome", assessment(), ms(15, 30))
        val at1530 = InterventionEngine.forClass(event(at(15, 30), "HOSTEL"), "HOSTEL", at(15, 30))!!
        val again = InterventionEngine.reconcile(at1530, row, at(15, 30))
        assertFalse("reconcile alone would have lost it", again.notify)
        val owed = Deliveries.owed(log.filter { it.refId == prepare.id }, "PREPARE")
        assertTrue(owed)
        val said = Deliveries.decide(again, owed) { Policy.decide(Deliveries.proposal(at1530, assessment()), browsing) }
        assertTrue(said.notify)
        record(EventType.INTERVENTION_SHOWN, prepare.id, ms(15, 30), mapOf("status" to "PREPARE", "attention" to browsing.value.name))

        // --- observe, 15:41: he set off ----------------------------------------------------------
        record(EventType.CLASS_STATE, prepare.id, ms(15, 41), mapOf("state" to "TRAVELLING", "start" to ms(16, 0)))
        val going = event(at(15, 42), "TOWN", departed = ms(15, 41))
        assertEquals(ClassState.TRAVELLING, going.state)
        PredictionLedger.classStep(going, ClassState.TRAVELLING, log, ms(15, 42)).forEach { record(it.type, it.refId, ms(15, 42) + it.offsetMs, it.context) }

        // --- learn: the alert is an experiment with a result; the forecast is judged -------------
        val episode = ResponseModel.episodes(log, zone, ms(16, 30)).single { it.id == prepare.id }
        assertEquals(Outcome.ACTED, episode.outcome)
        assertEquals("AVAILABLE", episode.attention)
        assertEquals(11 * 60_000L, episode.latencyMs)
        val accuracy = PredictionLedger.accuracy(log).single { it.kind == PredictionKind.DEPARTURE }
        assertEquals(1, accuracy.right)
        assertTrue(going.body().contains("There about 15:51"))

        // --- update: the next Tuesday's habit rests on five departures ---------------------------
        val next = Forecasts.habit(Forecasts.departures(log) { EventFields.long(it, "start")?.let { s -> java.time.Instant.ofEpochMilli(s).atZone(zone) } }, "COSC 464", tue(6, 16, 0))!!
        assertEquals(5, next.samples)
    }

    private fun ClassEvent.body(): String = InterventionEngine.forClass(this, "TOWN", start.minusMinutes(18))!!.body
}
