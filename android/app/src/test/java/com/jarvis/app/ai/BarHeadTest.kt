package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bar's own model (2026-11-19): "gym" and "I want to watch a movie" were saved as tasks. These lines are NOT in the seed;
 * the head must read them from what it learned.
 */
class BarHeadTest {
    private val heads = BarHead.heads(emptyList())

    private fun sure(text: String, intent: String, activity: String? = null) {
        val r = BarHead.read(heads, text)
        assertEquals(text, intent, r.intent)
        assertTrue("$text: only ${r.sure}", r.sure >= BarHead.SURE)
        if (activity != null) assertEquals(text, activity, r.activity)
    }

    @Test
    fun `what he is doing is read as doing, with its kind`() {
        sure("I'm doing laundry", "doing", "chores")
        sure("playing fifa with my roommate", "doing", "gaming")
        sure("going for a jog", "doing", "gym")
        sure("cooking githeri", "doing", "chores")
        sure("studying for 464", "doing", "studying")
        sure("taking a nap now", "doing", "resting")
    }

    @Test
    fun `a film he wants is a film, at any hour`() {
        sure("can you suggest something to watch tonight", "film")
        sure("nataka movie", "film")
        sure("movie recommendations", "film")
    }

    @Test
    fun `tasks and plans with a time are not his doing`() {
        for (t in listOf("submit the 451 assignment friday", "call stacy at 6", "remind me to buy eggs", "running with stacy tomorrow 5:30")) {
            assertEquals(t, "other", BarHead.read(heads, t).intent)
        }
    }

    @Test
    fun `his correction wins over the seed`() {
        val mine = BarHead.heads(listOf(BarHead.Correction("gym", "other", null, 1L)))
        assertEquals("other", BarHead.read(mine, "gym").intent)
    }

    @Test
    fun `the head learned its seed, not just memorised it`() {
        val m = heads.first.manifest
        assertTrue("intent held-out ${m.seedRight}/${m.seedHeldOut}", m.seedRight * 10 >= m.seedHeldOut * 6)
    }
}
