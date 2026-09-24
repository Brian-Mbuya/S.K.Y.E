package com.jarvis.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The command language without a model: predictable, closed, and it never steals a reminder (§25, §26). */
class CommandsTest {
    private fun p(s: String) = Commands.parse(s)

    @Test
    fun `what's next, snooze, done`() {
        assertEquals(Command.WhatsNext, p("what's next"))
        assertEquals(Command.WhatsNext, p("Jarvis, what is next?"))
        assertEquals(Command.WhatsNext, p("next"))
        assertEquals(Command.Snooze, p("snooze"))
        assertEquals(Command.Snooze, p("not now"))
        assertEquals(Command.Done, p("Done."))
        assertEquals(Command.Done, p("I'm going"))
    }

    @Test
    fun `timers in the ways people say them`() {
        assertEquals(Command.Timer(20), p("start timer 20"))
        assertEquals(Command.Timer(20), p("timer 20"))
        assertEquals(Command.Timer(25), p("25 min timer"))
        assertEquals(Command.Timer(60), p("set a timer for 1 hour"))
        assertEquals(Command.Timer(45), p("timer for 45 minutes please"))
    }

    @Test
    fun `the gym, the watch, the music`() {
        assertEquals(Command.Gym(true), p("start gym"))
        assertEquals(Command.Gym(true), p("log workout"))
        assertEquals(Command.Gym(false), p("gym done"))
        assertEquals(Command.Gym(false), p("finish workout"))
        assertEquals(Command.FindWatch, p("find my watch"))
        assertEquals(Command.FindWatch, p("where's my watch?"))
        assertEquals(Command.Media("pause"), p("pause music"))
        assertEquals(Command.Media("next"), p("skip song"))
    }

    @Test
    fun `opening an app and going somewhere`() {
        assertEquals(Command.OpenApp("whatsapp"), p("open WhatsApp"))
        assertEquals(Command.OpenApp("m-pesa"), p("launch the M-Pesa app"))
        assertEquals(Command.Navigate("home"), p("take me home"))
        assertEquals(Command.Navigate("home"), p("go home"))
        assertEquals(Command.Navigate("campus"), p("directions to campus"))
        assertEquals(Command.Navigate("library"), p("navigate to the library"))
    }

    @Test
    fun `a date or a time makes it something to remember — reminders are untouched`() {
        for (line in listOf("remind me to open whatsapp at 5pm", "open the report tomorrow", "wake me up at 6", "gym tomorrow at 7", "buy milk", "take me to the doctor on friday", "COSC 451 CAT on Thursday")) {
            assertEquals(line, Command.Capture(line), p(line))
        }
        // "start" alone, or "start timer" with no length, is not a command.
        assertEquals(Command.Capture("start timer"), p("start timer"))
    }

    @Test
    fun `the structured form round-trips, and refuses what is not on the list`() {
        val all = listOf(Command.WhatsNext, Command.Snooze, Command.Done, Command.FindWatch, Command.Timer(20), Command.Gym(true), Command.Gym(false), Command.OpenApp("maps"), Command.Navigate("home"), Command.Media("pause"), Command.Capture("buy milk"))
        for (c in all) assertEquals(c, Commands.fromJson(Commands.toJson(c)))
        fun json(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
        assertNull(Commands.fromJson(json("""{"command":"send_money","to":"x","amount":500}""")))
        assertNull(Commands.fromJson(json("""{"command":"timer","minutes":100000}""")))
        assertNull(Commands.fromJson(json("""{"command":"media","key":"format_phone"}""")))
        // A model cannot claim a tier: the runner reads it off the command.
        assertEquals(CommandTier.DEVICE, Commands.fromJson(json("""{"command":"open_app","query":"maps","tier":"READ"}"""))!!.tier)
    }

    @Test
    fun `app names match forgivingly but not wildly`() {
        val apps = listOf("WhatsApp", "WhatsApp Business", "Maps", "M-PESA", "Gmail", "Google")
        assertEquals("WhatsApp", Commands.bestMatch("whatsapp", apps))
        assertEquals("WhatsApp", Commands.bestMatch("whatsap", apps))
        assertEquals("M-PESA", Commands.bestMatch("m-pesa", apps))
        assertEquals("Gmail", Commands.bestMatch("gmial", apps))
        assertNull(Commands.bestMatch("spotify", apps))
    }
}
