package com.jarvis.app.brain

import com.jarvis.app.ai.ChatContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Edit video for publicity — +254 743 125012" on HOME, TODAY and BODY (2026-11-03). */
class TaskTitlesTest {
    @Test
    fun `a message task never keeps a number or a link`() {
        assertEquals("Edit video for publicity", TaskTitles.clean("Edit video for publicity — +254 743 125012"))
        assertEquals("Fill the form", TaskTitles.clean("Fill the form https://forms.gle/CYcukXH1yRrv"))
        assertEquals("Send notes to Kevin", TaskTitles.clean("Send notes to Kevin"))
    }

    @Test
    fun `a task shown loses only the sender's number on its end`() {
        assertEquals("Edit video for publicity", TaskTitles.shown("Edit video for publicity — +254 743 125012"))
        assertEquals("Call 0712 345 678 about rent", TaskTitles.shown("Call 0712 345 678 about rent"))
    }

    @Test
    fun `a phone number is no name`() {
        assertTrue(ChatContext.isNumber("+254 743 125012"))
        assertTrue(!ChatContext.isNumber("Kevin"))
    }
}
