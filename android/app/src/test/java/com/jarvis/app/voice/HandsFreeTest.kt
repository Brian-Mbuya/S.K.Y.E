package com.jarvis.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2026-10-11, Brian: "app and voice control … like a good British butler". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HandsFreeTest {
    private fun said(vararg words: Pair<String, Double>) =
        """{"result":[${words.joinToString(",") { (w, c) -> """{"word":"$w","conf":$c,"start":0.1,"end":0.5}""" }}],"text":"${words.joinToString(" ") { it.first }}"}"""

    @Test
    fun `his name, said clearly, wakes Jarvis`() {
        assertTrue(WakeWord.woke(said("jarvis" to 1.0)))
        assertTrue(WakeWord.woke(said("hey" to 0.9, "jarvis" to 0.88)))
    }

    @Test
    fun `a mumble that only sounds like it does not`() {
        assertFalse(WakeWord.woke(said("jarvis" to 0.41)))
        assertFalse(WakeWord.woke("""{"text":""}"""))
        assertFalse(WakeWord.woke(said("[unk]" to 1.0)))
        assertFalse(WakeWord.woke(null))
        assertFalse(WakeWord.woke("not json"))
    }

    @Test
    fun `jarvis at the end of a long sentence is talk about him, not a call`() {
        assertFalse(WakeWord.woke(said("[unk]" to 1.0, "[unk]" to 1.0, "[unk]" to 1.0, "[unk]" to 1.0, "jarvis" to 1.0)))
    }

    @Test
    fun `yes and no as he says them`() {
        assertEquals(true, VoiceService.Answer.yesNo("yes please"))
        assertEquals(true, VoiceService.Answer.yesNo("Go ahead"))
        assertEquals(false, VoiceService.Answer.yesNo("no"))
        assertEquals(false, VoiceService.Answer.yesNo("don't"))
        // "No, please don't" is a no, whatever "please" says.
        assertEquals(false, VoiceService.Answer.yesNo("no please don't"))
        assertEquals(null, VoiceService.Answer.yesNo("what's the weather"))
        assertEquals(null, VoiceService.Answer.yesNo(null))
    }
}
