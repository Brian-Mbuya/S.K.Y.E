package com.jarvis.app.control

import com.jarvis.app.capture.Command
import com.jarvis.app.capture.Commands
import com.jarvis.app.reasoning.JarvisTools
import com.jarvis.app.reasoning.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-11: app control — Jarvis's hands on the phone, every press one he asked for. */
class HandsTest {
    @Test
    fun `the phone's own buttons by word`() {
        assertEquals(Command.Phone("back"), Commands.parse("go back"))
        assertEquals(Command.Phone("home"), Commands.parse("Jarvis, home screen"))
        assertEquals(Command.Phone("lock"), Commands.parse("lock the phone"))
        assertEquals(Command.Phone("screenshot"), Commands.parse("take a screenshot"))
        assertEquals(Command.Phone("notifications"), Commands.parse("show notifications"))
        assertEquals(Command.Phone("recents"), Commands.parse("recent apps"))
        // "go home" is still directions home, as it always was.
        assertEquals(Command.Navigate("home"), Commands.parse("go home"))
    }

    @Test
    fun `tap, type, scroll and read`() {
        assertEquals(Command.Tap("send"), Commands.parse("tap send"))
        assertEquals(Command.Tap("next"), Commands.parse("press the next button"))
        // What he dictates is typed as he said it, capitals and all.
        assertEquals(Command.Type("I'm on my way, Kevin"), Commands.parse("type I'm on my way, Kevin"))
        assertEquals(Command.Scroll(true), Commands.parse("scroll down"))
        assertEquals(Command.Scroll(false), Commands.parse("scroll up"))
        assertEquals(Command.ReadScreen, Commands.parse("what's on my screen?"))
        assertEquals(Command.ReadScreen, Commands.parse("read the screen"))
    }

    @Test
    fun `a reply names the chat and keeps his words, a time in them included`() {
        assertEquals(Command.Reply("Kevin", "See you at 4pm"), Commands.parse("reply to Kevin: See you at 4pm"))
        assertEquals(Command.Reply("mum", "I'm home"), Commands.parse("tell mum that I'm home"))
        // Spoken, with no colon: the chat is found among those that wrote, when the reply is sent.
        assertEquals(Command.Reply("Kevin I'm on my way", ""), Commands.parse("reply to Kevin I'm on my way"))
        // A reminder about replying is still a reminder.
        assertTrue(Commands.parse("remind me to reply to kevin at 5") is Command.Capture)
    }

    @Test
    fun `what presses or types or sends is only proposed by a model, and a reply is always asked`() {
        val tools = JarvisTools.tools().associateBy { it.name }
        for (t in listOf("tap", "type_text", "reply")) {
            assertEquals(Tier.SENSITIVE, tools.getValue(t).tier)
            assertTrue(tools.getValue(t).confirm)
        }
        assertTrue("reply" in JarvisTools.ALWAYS_ASK)
        assertTrue("read_screen" in JarvisTools.UNTRUSTED_READS)
        for (c in listOf(Command.Phone("back"), Command.Tap("send"), Command.Type("hi"), Command.Scroll(true), Command.ReadScreen, Command.Reply("kevin", "hi"))) {
            assertEquals(c, Commands.fromJson(Commands.toJson(c)))
            assertEquals(c, JarvisTools.command(JarvisTools.of(c)!!))
        }
    }

    @Test
    fun `the button he meant, not a message that mentions it`() {
        val screen = listOf("Kevin", "I'll send it tonight, don't worry about the notes", "Send", "Attach", "Camera")
        assertEquals("Send", Screen.best("send", screen))
        assertEquals("Camera", Screen.best("camra", screen))
        assertNull(Screen.best("delete", screen))
    }

    @Test
    fun `a chat's name from its notification title`() {
        assertEquals("Kevin", Replies.chatOf("Kevin (2 messages)"))
        assertEquals("COSC 434 Class", Replies.chatOf("COSC 434 Class: Mary"))
        assertEquals("Mum", Replies.chatOf("Mum"))
    }

    @Test
    fun `spoken replies split where a chat's name ends`() {
        val names = listOf("Kevin Otieno", "COSC 434 Class", "Mum")
        assertEquals("Kevin Otieno" to "I'm on my way", Replies.split("Kevin I'm on my way", "", names))
        assertEquals("COSC 434 Class" to "I'll be late", Replies.split("cosc 434 class I'll be late", "", names))
        assertEquals("Mum" to "I'm home", Replies.split("Mum", "I'm home", names))
        assertNull(Replies.split("john hello", "", names))
    }
}
