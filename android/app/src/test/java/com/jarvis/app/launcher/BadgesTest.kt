package com.jarvis.app.launcher

import com.jarvis.app.launcher.Badges.Posted
import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers on the icons (2026-09-25): what waits in the shade, per app. */
class BadgesTest {
    @Test
    fun `each waiting notification counts once, or for the number it stands for`() {
        val shade =
            listOf(
                Posted("com.whatsapp", groupSummary = false, ongoing = false, clearable = true), // EB1/CS/23
                Posted("com.whatsapp", groupSummary = false, ongoing = false, clearable = true, number = 3), // a chat with three
                Posted("com.whatsapp", groupSummary = true, ongoing = false, clearable = true, number = 4), // the roll-up
                Posted("com.google.android.gm", groupSummary = true, ongoing = false, clearable = true, number = 2), // a summary alone
                Posted("com.spotify.music", groupSummary = false, ongoing = true, clearable = false), // playing: not waiting
                Posted("com.android.systemui", groupSummary = false, ongoing = false, clearable = false), // cannot be cleared
            )
        assertEquals(mapOf("com.whatsapp" to 4, "com.google.android.gm" to 2), Badges.count(shade))
        assertEquals(emptyMap<String, Int>(), Badges.count(emptyList()))
    }

    @Test
    fun `the label is the number, capped, or nothing`() {
        assertEquals("", Badges.label(0))
        assertEquals("7", Badges.label(7))
        assertEquals("99+", Badges.label(140))
    }

    @Test
    fun `what is published is what the icons read, and losing access clears it`() {
        Badges.publish(listOf(Posted("com.whatsapp", groupSummary = false, ongoing = false, clearable = true)))
        assertEquals(mapOf("com.whatsapp" to 1), Badges.counts.value)
        Badges.clear()
        assertEquals(emptyMap<String, Int>(), Badges.counts.value)
    }
}
