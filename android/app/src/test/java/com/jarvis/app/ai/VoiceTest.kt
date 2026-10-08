package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is said back out loud (2026-10-08): the screen's words without its marks. */
class VoiceTest {
    @Test
    fun `list marks and arrows are not read out, money is said in words`() {
        val said = Voice.speakable("→ Revise COSC 434 — the CAT is Thursday\n· Gym — you usually train at 17:30\n· Sleep")
        assertEquals("Revise COSC 434 , the CAT is Thursday. Gym , you usually train at 17:30. Sleep", said)
        assertEquals("You have 1,240 shillings left", Voice.speakable("You have KSh 1,240 left"))
        assertTrue(Voice.speakable("a\nb\nc\nd\ne\nf").split(". ").size == 4)
    }
}
