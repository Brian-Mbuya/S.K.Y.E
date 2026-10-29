package com.jarvis.app.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Brief v2, voice polish (2026-10-14). Done when: "alerts never play on a speaker, and a spoken brief contains no symbols
 * read aloud".
 */
class SayFormTest {
    private val symbols = Regex("""[·•|—–→%°&+/()\[\]{}#*~^<>=@$€£\p{So}]""")

    @Test
    fun `a line for the screen is said with no symbol read out`() {
        assertEquals("C O S C 4 28, 8 am to 10 am, S R P 1 oh 1", SayForm.of("COSC 428 · 08:00–10:00 · SRP 101"))
        assertEquals("Battery 6 percent, charge before 9 pm", SayForm.of("Battery 6% — charge before 21:00"))
        assertEquals("24 degrees, rain 96 percent in 3 h", SayForm.of("24° · rain 96% in 3 h"))
        assertEquals("1,810 shillings of 1,500 shillings, over by 310 shillings", SayForm.of("KSh 1,810 of KSh 1,500 · over by KSh 310"))
        assertEquals("Leave 6:41 pm, then Weekly Fellowship at B S R 3 oh 2", SayForm.of("Leave 18:41 → Weekly Fellowship at BSR 302"))
        assertEquals("Good morning. Prep and the GDG sessions", SayForm.of("Good morning 🌅. Prep & the GDG sessions"))
        assertEquals("Isaac Kahura, its captain", SayForm.of("Isaac Kahura (its_captain)").replace("_", " "))
    }

    @Test
    fun `a whole morning brief has no symbol left`() {
        val brief =
            "Good morning, sir. 07:00–10:00 COSC 451 · BSL303 (leave by 06:45). Then 13:00–16:00 COSC 435. " +
                "Money: KSh 18 on M-Pesa, ~1 day at KSh 515/day. Sleep 6h43 — short & late. Rain 60% → take an umbrella ☔."
        val said = SayForm.of(brief)
        assertFalse(said, symbols.containsMatchIn(said))
        assertTrue(said, "7 am to 10 am" in said && "6:45 am" in said && "60 percent" in said)
    }

    @Test
    fun `a private alert goes only to earphones, never a speaker or a car`() {
        val wired = 4 to null
        val a2dp = 8
        val speaker = 2 to null // the phone's own, always listed and never what plays with earphones in
        val earbuds = a2dp to SayForm.WEARABLE_HEADSET_CLASS
        val headphones = a2dp to SayForm.HEADPHONES_CLASS
        assertTrue(SayForm.private(listOf(speaker, wired)))
        assertTrue(SayForm.private(listOf(speaker, earbuds)))
        assertTrue(SayForm.private(listOf(speaker, headphones)))
        assertTrue(SayForm.private(listOf(speaker, SayForm.BLE_HEADSET to null)))
        // A Bluetooth speaker (0x0414), a car (0x0420), a hands-free kit, or a device that will not say: out loud.
        assertFalse(SayForm.private(listOf(speaker, a2dp to 0x0414)))
        assertFalse(SayForm.private(listOf(speaker, a2dp to 0x0420)))
        assertFalse(SayForm.private(listOf(speaker, a2dp to SayForm.HANDSFREE_CLASS)))
        assertFalse(SayForm.private(listOf(speaker, a2dp to null)))
        // Earphones in, but a speaker also connected takes the sound: not private.
        assertFalse(SayForm.private(listOf(speaker, wired, a2dp to 0x0414)))
        assertFalse(SayForm.private(listOf(speaker)))
    }
}
