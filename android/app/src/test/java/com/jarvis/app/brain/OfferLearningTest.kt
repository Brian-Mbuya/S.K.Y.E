package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual brain M3 (2026-10-09): "not now" teaches. Declines kept in a preferences file for three days
 * never reached anything; now they are events, and a band he keeps declining is not offered again.
 */
class OfferLearningTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 9, 13, 0, 0, 0, zone) // Friday, a free day in the fixture
    private val nowMs = now.toInstant().toEpochMilli()
    private val day = 86_400_000L

    private fun decided(kind: String, hour: Int, decision: String, daysAgo: Int, dayType: String = "free") =
        EventRow(
            at = nowMs - daysAgo * day, type = EventType.SUGGESTION_DECIDED, refId = kind,
            context = kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.json.JsonObject.serializer(),
                kotlinx.serialization.json.buildJsonObject {
                    OfferLearning.logged(kind, hour, dayType, decision, kind).forEach { (k, v) ->
                        when (v) {
                            is Number -> put(k, kotlinx.serialization.json.JsonPrimitive(v))
                            else -> put(k, kotlinx.serialization.json.JsonPrimitive(v?.toString()))
                        }
                    }
                },
            ),
            outcome = decision,
        )

    @Test
    fun `three declines of the gym at five, a take at seven - the gym moves to seven`() {
        val rows = listOf(decided("gym", 17, OfferLearning.DECLINED, 2), decided("gym", 17, OfferLearning.DECLINED, 5), decided("gym", 16, OfferLearning.DECLINED, 9), decided("gym", 19, OfferLearning.TAKEN, 3))
        val m = OfferLearning.model(rows, nowMs)
        assertTrue(m.avoid("gym", "free", 17))
        assertFalse("another kind of day is another record", m.avoid("gym", "weekend", 17))
        assertEquals(18, m.preferredHour("gym", "free"))

        val ctx = Fixtures.context(now, place = "HOME", bedtime = LocalTime.of(23, 45)).let { c -> c.copy(routine = c.routine.copy(gymDays = setOf(java.time.DayOfWeek.SATURDAY))) }
        val plain = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(lastGym = null)).single { it.kind == "gym" }
        assertEquals(17, plain.start.hour)
        val learned = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(lastGym = null, learned = m)).single { it.kind == "gym" }
        assertEquals(18, learned.start.hour)
        assertTrue(learned.why, learned.why.contains("the time you usually take it"))
    }

    @Test
    fun `too few answers change nothing, and old ones fade`() {
        val two = OfferLearning.model(listOf(decided("walk", 15, OfferLearning.DECLINED, 1), decided("walk", 15, OfferLearning.DECLINED, 2)), nowMs)
        assertFalse(two.avoid("walk", "free", 15))
        assertNull(two.preferredHour("walk", "free"))
        val old = OfferLearning.model((0 until 4).map { decided("walk", 15, OfferLearning.DECLINED, 60 + it) }, nowMs)
        assertFalse("four declines two months ago have lapsed", old.avoid("walk", "free", 15))
        val recent = OfferLearning.model((0 until 4).map { decided("walk", 15, OfferLearning.DECLINED, it) }, nowMs)
        assertTrue(recent.avoid("walk", "free", 15))
    }

    @Test
    fun `a decline everywhere is not offered anywhere it was declined`() {
        val m = OfferLearning.model((0 until 3).flatMap { listOf(decided("gym", 17, OfferLearning.DECLINED, it), decided("gym", 20, OfferLearning.DECLINED, it)) }, nowMs)
        val ctx = Fixtures.context(now, place = "HOME", bedtime = LocalTime.of(23, 45)).let { c -> c.copy(routine = c.routine.copy(gymDays = setOf(java.time.DayOfWeek.SATURDAY))) }
        val s = DayOptimizer.suggest(ctx, extra = DayOptimizer.Inputs(lastGym = null, learned = m))
        assertTrue(s.none { it.kind == "gym" && (it.start.hour / 3 == 5 || it.start.hour / 3 == 6) })
    }
}
