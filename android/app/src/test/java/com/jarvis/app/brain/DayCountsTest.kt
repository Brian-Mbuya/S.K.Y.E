package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** Yesterday in numbers for the Dell (2026-11-03): what the week review could not measure. */
class DayCountsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 11, 2)
    private fun at(h: Int, m: Int = 0, day: LocalDate = monday) = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun e(type: String, h: Int, ref: String? = null, outcome: String? = null, ctx: String? = null, day: LocalDate = monday) =
        EventRow(at = at(h, 0, day), type = type, refId = ref, context = ctx, outcome = outcome)

    @Test
    fun `offers, blocks and alarms are counted for that day only, an alarm inside a class counted twice`() {
        val events =
            listOf(
                e(EventType.INTERVENTION_SHOWN, 9, "suggest:gym:17"), e(EventType.INTERVENTION_SHOWN, 11, "suggest:study:428"),
                e(EventType.INTERVENTION_SHOWN, 12, "suggest:walk"), e(EventType.INTERVENTION_SHOWN, 13, "class:COSC 472:2026-11-02"),
                e(EventType.SUGGESTION_DECIDED, 9, "gym", OfferLearning.TAKEN), e(EventType.SUGGESTION_DECIDED, 11, "study", OfferLearning.DECLINED),
                e(EventType.BLOCK_JUDGED, 20, "revision", "not_seen"), e(EventType.CHORE_DONE, 18, "laundry"),
                e(EventType.RHYTHM_ADJUST, 15, "move:gym", "moved"),
                e(EventType.REMINDER_SHOWN, 10, "r1", ctx = """{"mode":"alarm"}"""), e(EventType.REMINDER_SHOWN, 16, "r2", ctx = """{"mode":"alarm"}"""),
                e(EventType.REMINDER_SHOWN, 16, "find", ctx = """{"mode":"find"}"""),
                e(EventType.SUGGESTION_DECIDED, 9, "gym", OfferLearning.TAKEN, day = monday.plusDays(1)),
            )
        val c = DayCounts.count(events, monday, zone, classes = listOf(at(14) to at(17)))
        assertEquals(3, c.offersMade)
        assertEquals(1, c.offersTaken)
        assertEquals(1, c.offersDeclined)
        assertEquals(1, c.offersIgnored)
        assertEquals(1, c.blocksDone)
        assertEquals(1, c.blocksSkipped)
        assertEquals(1, c.blocksMoved)
        assertEquals(2, c.alarmsRung)
        assertEquals(1, c.alarmsInClass)
        assertEquals(1, DayCounts.features(monday, c)["alarms_in_class"])
    }
}
