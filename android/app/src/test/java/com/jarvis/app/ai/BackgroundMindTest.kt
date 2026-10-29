package com.jarvis.app.ai

import com.jarvis.app.brain.CheckIns
import com.jarvis.app.brain.Fixtures
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.ui.Telemetry
import com.jarvis.app.watch.WatchState
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-08: the model reads messages in the background; check-ins; the readings on the screen. */
class BackgroundMindTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 8, 23, 0, 0, 0, zone)

    @Test
    fun `the model gives a label, the rules give the rest, and a label the rules cannot back is not sure`() {
        assertEquals("event", MessageMind.label(" Event"))
        assertEquals("move", MessageMind.label("-> move"))
        assertNull(MessageMind.label("I am not sure"))
        val slots = listOf(CachedSlot("a", "c", "COSC 434", "SE", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"))
        val at = now.toInstant().toEpochMilli()
        val moved = MessageMind.reading("move", HeardMessage("1", "c", "EB1/CS/23", "Isaac", "434 lecturer says 2pm instead of 1 tomorrow", at, true, "FYI", ""), slots, zone)
        assertEquals("COSC 434", moved.unit)
        assertEquals("14:00", moved.time)
        assertEquals(0.6, moved.confidence, 0.0)
        val unsure = MessageMind.reading("move", HeardMessage("2", "c", "EB1/CS/23", "Isaac", "we move on guys", at, true, "FYI", ""), slots, zone)
        assertEquals(0.3, unsure.confidence, 0.0)
        val event = MessageMind.reading("event", HeardMessage("3", "c", "GDG Chuka Main", "Ann", "📷 Cyber Masterclass tonight at 8pm on Zoom", at, true, "FYI", ""), slots, zone)
        assertEquals("Cyber Masterclass", event.title)
        assertEquals("20:00", event.time)
    }

    @Test
    fun `the rules decide what they are sure of and hand the model only the rest`() {
        val slots = listOf("COSC 434" to 0, "COSC 451" to 4, "COSC 472" to 1, "COSC 435" to 2).map { (u, d) -> CachedSlot(u, "c", u, u, d, "13:00", "16:00", "BSL303", "Africa/Nairobi") }
        val at = now.toInstant().toEpochMilli()
        fun line(text: String, group: Boolean = true) = HeardMessage(text.hashCode().toString(), "c", if (group) "EB1/CS/23" else "Kevin", "Kevin", text, at, group, "FYI", "")
        assertEquals(listOf("cancel"), MessageMind.candidates(line("472 imeahirishwa hadi wiki ijayo"), slots))
        assertEquals(listOf("venue"), MessageMind.candidates(line("Tomorrow's 435 class will be in the new lab"), slots))
        assertEquals(listOf("move"), MessageMind.candidates(line("COSC 451 practical moved to 9am Friday"), slots))
        assertEquals(listOf("task"), MessageMind.candidates(line("Brian check the repo and fix the login bug"), slots))
        assertEquals(listOf("event", "fyi"), MessageMind.candidates(line("Webinar on cloud careers tomorrow 6pm via Zoom"), slots))
        // 2026-10-20: everything else is a speech act for the model, one-to-one lines too.
        assertEquals(listOf("question", "request", "favour"), MessageMind.candidates(line("Uko wapi bro?", group = false), slots))
        assertEquals(MessageMind.ACTS, MessageMind.candidates(line("They'll upgrade it once I pay and call them", group = false), slots))
        assertEquals(listOf("noise"), MessageMind.candidates(line("Sending file to +254 700 000000", group = false), slots))
        assertEquals("15:00", MessageMind.reading("move", line("The 1pm 434 class is now at 3pm"), slots, zone).time)
        assertEquals("event", MessageMind.label("I think it is a meeting"))
    }

    @Test
    fun `only a request aimed at him becomes a task, and its title is the deed, never the whole message`() {
        val slots = listOf(CachedSlot("a", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi"))
        val at = now.toInstant().toEpochMilli()
        fun line(text: String, group: Boolean = false, sender: String = "Kevin") = HeardMessage(text.hashCode().toString(), "c", if (group) "EB1/CS/23" else sender, sender, text, at, group, "FYI", "")
        // Today's lines that became tasks, shortened and changed: the act each is, and what it becomes.
        assertEquals("noise", MessageMind.reading("reply", line("Yes"), slots, zone).kind)
        assertEquals("fyi", MessageMind.reading("statement", line("Otieno hasn't paid yet, so I took the cheaper package"), slots, zone).kind)
        assertEquals("noise", MessageMind.reading("feeling", line("Ye pia, tumefanya sana inaboo 😂"), slots, zone).kind)
        assertEquals("ask", MessageMind.reading("question", line("Niongeze 50 ingine ikuwe 100 sasa?"), slots, zone).kind)
        assertEquals("fyi", MessageMind.reading("announcement", line("Prison visit: a day to connect and inspire", group = true), slots, zone).kind)
        // A model that calls a statement a request still makes no task: the rules find no deed in it.
        val wrong = MessageMind.reading("request", line("They'll upgrade it once I pay and call them"), slots, zone)
        assertEquals("ask", wrong.kind)
        assertNull(wrong.title)
        // A real one: the rules word the deed and keep who asked.
        val asked = MessageMind.reading("request", line("Can you send me the 451 notes tonight?"), slots, zone)
        assertEquals("task", asked.kind)
        assertEquals(0.6, asked.confidence, 0.0)
        assertTrue(asked.title!!.endsWith("— Kevin"))
        assertTrue(asked.title!!.contains("451 notes"))
        // Money or a favour is his to answer, not work on his list; an advert is noise.
        assertEquals("ask", MessageMind.reading("favour", line("Niaje, nikopeshe 500 nitakurudishia wiki ijayo"), slots, zone).kind)
        assertEquals("noise", MessageMind.reading("advert", line("Buy 1 get 1 free at Naivas this week!", sender = "Naivas"), slots, zone).kind)
        // A request to a group that does not name him is not his task.
        assertEquals("fyi", MessageMind.reading("request", line("Guys bring your laptops tomorrow", group = true), slots, zone).kind)
        // The model's own wording of a deed counts only when it is made of the line's words.
        val worded = MessageMind.reading("request", line("Bro nitumie notes za 451 nikiwa free"), slots, zone, deed = "Tuma notes za 451 — Kevin")
        assertEquals("task", worded.kind)
        assertEquals("Tuma notes za 451 — Kevin", worded.title)
        assertTrue(MessageMind.vouched("Tuma notes za 451", "Bro nitumie notes za 451 nikiwa free"))
        assertTrue(!MessageMind.vouched("Submit the project report to the lecturer", "Bro nitumie notes za 451 nikiwa free"))
    }

    @Test
    fun `the same words are the same line, whatever the emoji or spacing`() {
        assertTrue(MessageMind.sameWords("Prison Visit 🤝🏾 A day to connect", "prison visit — a day to connect!"))
        assertTrue(!MessageMind.sameWords("Prison Visit", "Prison Visit on Saturday"))
        assertTrue(!MessageMind.sameWords("😂😂", "🎉"))
        assertEquals("request", MessageMind.label("This is a task", MessageMind.ACTS))
        assertEquals("reply", MessageMind.label("reply", MessageMind.ACTS))
        assertEquals("feeling", MessageMind.label("a greeting", MessageMind.ACTS))
    }

    @Test
    fun `every unplaced line not yet read is waiting, at once`() {
        val at = now.toInstant().toEpochMilli()
        val msgs =
            listOf(
                HeardMessage("1", "c", "COSC 434 GROUP", "Isaac", "meeting moved to 8pm tomorrow", at - 30 * 60_000L, true, "FYI", ""),
                HeardMessage("2", "c", "COSC 434 GROUP", "Isaac", "lol", at - 31 * 60_000L, true, "FYI", ""),
                HeardMessage("3", "c", "COSC 434 GROUP", "Isaac", "class at 10 tomorrow", at - 32 * 60_000L, true, "CHANGE", "", via = "rules"),
                HeardMessage("4", "c", "COSC 434 GROUP", "Isaac", "deadline friday 5pm", at - 33 * 60_000L, true, "FYI", "", modelAsked = true),
            )
        // 2026-10-20: the phone's model reads every line the rules left unplaced ("lol" too: it says noise), and at once.
        assertEquals(listOf("1", "2"), MessageMind.waiting(msgs, at).map { it.id })
        assertEquals(listOf("1", "2"), MessageMind.waiting(msgs, at - 29 * 60_000L).map { it.id })
        val p = MessageMind.prompt(msgs[0], msgs[1])
        assertTrue(p.contains("Just before, Isaac said: \"lol\""))
        assertTrue(p.endsWith("\"meeting moved to 8pm tomorrow\" ->"))
    }

    @Test
    fun `did you do it - asked once after a habit, once after a task's due`() {
        val movie = RoutineItem("habit:watch_a_movie", "Watch a movie", now.withHour(21), now.withHour(22).withMinute(30), null)
        val cards = CheckIns.cards(now, listOf(movie), mapOf("COSC 464 CAT" to now.minusHours(2).toInstant().toEpochMilli()), emptySet())
        assertEquals(2, cards.size)
        assertEquals("Did you watch a movie?", cards[0].title)
        assertTrue(cards[1].title.startsWith("Done: COSC 464 CAT"))
        assertTrue(CheckIns.cards(now, listOf(movie), emptyMap(), cards.map { it.id }.toSet()).isEmpty())
    }

    @Test
    fun `the readings line and the week ahead`() {
        val w = Weather(0, 21.4, "partly cloudy", 14.0, 24.0, 70, 80, 13.0, 23.0, 20)
        val ctx = Fixtures.context(now, watch = WatchState(connected = true, stepsToday = 4210), slots = listOf(CachedSlot("f", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi")))
        assertEquals("21° · RAIN 70% · 4,210 STEPS", Telemetry.line(ctx, w))
        assertEquals("Likely — 70% chance of rain in the next 3 hours. Carry an umbrella. It's 21° now.", w.rainAnswer())
        val week = Telemetry.week(ctx)
        assertTrue(week.any { it.label == "TOMORROW" && it.classes.single().startsWith("07:00 COSC 451") })
    }
}
