package com.jarvis.app.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The last half hour means the last half hour (2026-09-24: it meant "since about 03:00"). */
class UsageWindowTest {
    private val min = 60_000L
    private val end = 1_800_000_000_000L
    private val start = end - 30 * min
    private fun at(minBeforeEnd: Long) = end - minBeforeEnd * min
    private fun resumed(pkg: String, m: Long) = UsageMark(at(m), pkg, front = true)
    private fun paused(pkg: String, m: Long) = UsageMark(at(m), pkg, front = false)
    private fun off(m: Long) = UsageMark(at(m), null, front = false)

    @Test
    fun `only time inside the window counts, however long the app was open before it`() {
        // Drive since 3 h ago, still in front: the window holds 30 minutes of it, not 180.
        val marks = listOf(resumed("com.google.android.apps.docs", 180))
        assertEquals(mapOf("com.google.android.apps.docs" to 30 * min), UsageWindow.millisByPackage(marks, start, end))
    }

    @Test
    fun `a switch splits the window, a screen-off ends it, and a late pause changes nothing`() {
        val marks =
            listOf(
                resumed("com.whatsapp", 40), // 10 of its minutes fall inside
                paused("com.whatsapp", 20),
                resumed("com.google.android.apps.docs", 20),
                paused("com.whatsapp", 19), // arrives after the next resume: ignored
                off(5),
            )
        assertEquals(
            mapOf("com.whatsapp" to 10 * min, "com.google.android.apps.docs" to 15 * min),
            UsageWindow.millisByPackage(marks, start, end),
        )
    }

    @Test
    fun `a missed pause cannot run on for hours`() {
        // The pause of the first app never arrived; the next resume closes it.
        val marks = listOf(resumed("com.supercell.clashofclans", 25), resumed("com.jarvis.app", 10))
        assertEquals(mapOf("com.supercell.clashofclans" to 15 * min, "com.jarvis.app" to 10 * min), UsageWindow.millisByPackage(marks, start, end))
        assertEquals("com.jarvis.app", UsageWindow.lastInFront(marks, start, end))
    }

    @Test
    fun `nothing in the window is nothing`() {
        val marks = listOf(resumed("com.whatsapp", 90), paused("com.whatsapp", 60))
        assertEquals(emptyMap<String, Long>(), UsageWindow.millisByPackage(marks, start, end))
        assertNull(UsageWindow.lastInFront(marks, start, end))
    }

    @Test
    fun `Jarvis is the launcher, not a study app, and video counts as social`() {
        assertEquals("other", Sensors.categoryOf("com.jarvis.app"))
        assertEquals("study", Sensors.categoryOf("com.google.android.apps.docs"))
        assertEquals("social", Sensors.categoryOf("com.google.android.youtube"))
        assertEquals("social", Sensors.categoryOf("com.whatsapp"))
        assertEquals("other", Sensors.categoryOf("com.supercell.clashofclans"))
    }

    @Test
    fun `the app in front now is the one in the last minute, however long ago it opened`() {
        // A game opened 40 minutes ago and still going: the old ten-minute look saw nothing.
        val marks = listOf(resumed("com.supercell.clashofclans", 40))
        assertEquals("com.supercell.clashofclans", UsageWindow.lastInFront(marks, end - min, end))
        // The screen went off two minutes ago: nothing is in front.
        assertNull(UsageWindow.lastInFront(marks + off(2), end - min, end))
    }
}
