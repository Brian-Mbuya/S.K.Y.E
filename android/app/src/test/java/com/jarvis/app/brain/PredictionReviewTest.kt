package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual brain M2 (2026-10-09): a kind of prediction wrong three times running is reviewed and put on
 * probation; it steers nothing until it is right twice running.
 */
class PredictionReviewTest {
    private var t = 1_791_500_000_000L

    private fun row(type: String, kind: String, ctx: String = "") =
        EventRow(at = (t + 60_000L).also { t = it }, type = type, refId = kind, context = """{"kind":"$kind"$ctx}""", outcome = null)

    private fun wrongPlace(predicted: String, actual: String) = row(EventType.PREDICTION_WRONG, PredictionKind.PLACE, ""","predicted":"$predicted","actual":"$actual"""")

    @Test
    fun `three wrong in a row raise one review, with what they have in common`() {
        val log = mutableListOf(row(EventType.PREDICTION_CONFIRMED, PredictionKind.PLACE), wrongPlace("LIBRARY", "TOWN"), wrongPlace("LIBRARY", "TOWN"))
        assertTrue(PredictionReview.due(log).isEmpty())
        log += wrongPlace("LIBRARY", "HOME")
        val (kind, since) = PredictionReview.due(log).single()
        assertEquals(PredictionKind.PLACE, kind)
        val f = PredictionReview.review(log, kind, since)
        assertEquals("predicted library, it was town (2 of 3)", f.text)
        // Reviewed: not raised again for the same streak.
        log += row(EventType.PREDICTION_REVIEWED, PredictionKind.PLACE)
        assertTrue(PredictionReview.due(log).isEmpty())
    }

    @Test
    fun `a departure review says how far off, a sign that means late`() {
        val log = listOf(15, 12, 20).map { row(EventType.PREDICTION_WRONG, PredictionKind.DEPARTURE, ""","errorMin":$it""") }
        val (kind, since) = PredictionReview.due(log).single()
        assertEquals("you set off about 15 min later than predicted, 3 times running", PredictionReview.review(log, kind, since).text)
    }

    @Test
    fun `on probation until right twice running`() {
        val log = mutableListOf(wrongPlace("A", "B"), wrongPlace("A", "B"), wrongPlace("A", "B"), row(EventType.PREDICTION_REVIEWED, PredictionKind.PLACE))
        assertEquals(setOf(PredictionKind.PLACE), PredictionReview.onProbation(log))
        log += row(EventType.PREDICTION_CONFIRMED, PredictionKind.PLACE)
        log += wrongPlace("A", "B")
        log += row(EventType.PREDICTION_CONFIRMED, PredictionKind.PLACE)
        assertEquals(setOf(PredictionKind.PLACE), PredictionReview.onProbation(log))
        log += row(EventType.PREDICTION_CONFIRMED, PredictionKind.PLACE)
        assertTrue(PredictionReview.onProbation(log).isEmpty())
    }

    @Test
    fun `a place guess on probation offers nothing`() {
        val zone = ZoneId.of("Africa/Nairobi")
        val now = ZonedDateTime.of(2026, 10, 9, 13, 0, 0, 0, zone)
        val ctx = Fixtures.context(now, place = "HOME", bedtime = LocalTime.of(23, 45), nextPlace = Predictor.PlacePrediction("TOWN", 0.6, 9, emptyList(), when_ = "on weekday afternoons"))
        val inputs = DayOptimizer.Inputs(lastGym = now.toLocalDate())
        assertTrue(DayOptimizer.suggest(ctx, extra = inputs).any { it.kind == "place" })
        assertTrue(DayOptimizer.suggest(ctx.copy(probation = setOf(PredictionKind.PLACE)), extra = inputs).none { it.kind == "place" })
    }
}
