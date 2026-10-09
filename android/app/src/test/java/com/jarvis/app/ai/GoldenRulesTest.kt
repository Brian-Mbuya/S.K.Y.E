package com.jarvis.app.ai

import java.io.File
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The phone's rules on the shared golden set, with no model (dual brain M1, 2026-10-09): the lines
 * [MessageMind.candidates] decides alone, and how many of those it gets right. The floor is today's
 * count; the rules may only get better. What the model must decide is the rest — measured on the
 * phone by `DeviceBrainTest.goldenSet`.
 */
class GoldenRulesTest {
    private val dir = File("../../shared/evals/messages")
    private var saved: TimeZone? = null

    @Before
    fun zone() {
        // The rules read clocks in the phone's zone; the golden lines are Nairobi's.
        saved = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Nairobi"))
    }

    @After
    fun back() {
        saved?.let { TimeZone.setDefault(it) }
    }

    @Test
    fun `the rules decide what they can, and get it right`() {
        val cases = GoldenSet.parse(File(dir, "golden.jsonl").readText())
        val slots = GoldenSet.slots(File(dir, "timetable.json").readText())
        val zone = ZoneId.of("Africa/Nairobi")
        val decided = GoldenSet.Score()
        val all = GoldenSet.Score()
        val split = mutableMapOf("dev" to GoldenSet.Score(), "heldout" to GoldenSet.Score())
        for (c in cases) {
            val m = c.heard()
            val choice = MessageMind.candidates(m, slots)
            // No model here: a line the rules leave to the model is no reading.
            val out = if (choice.size == 1) MessageMind.reading(choice.single(), m, slots, zone) else null
            GoldenSet.score(c, out, 0, all)
            GoldenSet.score(c, out, 0, split.getValue(c.split))
            if (out != null) GoldenSet.score(c, out, 0, decided)
        }
        println("golden rules floor — decided alone: ${decided.line()}")
        println("golden rules floor — all (model cases as no reading): ${all.line()}")
        split.forEach { (k, s) -> println("golden rules floor — $k: ${s.line()}") }
        decided.misses.forEach { println("  rules wrong: $it") }
        // Today's numbers (2026-10-09): the floor. Raise them when the rules improve; never lower them.
        assertTrue("rules decided ${decided.n}, floor $DECIDED_FLOOR", decided.n >= DECIDED_FLOOR)
        assertTrue("rules right ${decided.kindRight}, floor $RIGHT_FLOOR", decided.kindRight >= RIGHT_FLOOR)
        assertTrue("rules wrong and confident ${decided.wrongConfident}, ceiling $WRONG_CEILING", decided.wrongConfident <= WRONG_CEILING)
    }

    companion object {
        const val DECIDED_FLOOR = 17
        const val RIGHT_FLOOR = 17
        const val WRONG_CEILING = 0
    }
}
