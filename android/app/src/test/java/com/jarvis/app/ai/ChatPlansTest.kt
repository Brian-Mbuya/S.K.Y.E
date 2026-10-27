package com.jarvis.app.ai

import com.jarvis.app.data.local.HeardMessage
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plans agreed in a one-to-one chat (2026-10-27), checked on the phone as on the Dell: made-up chats like Peggy's. */
class ChatPlansTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 27, 21, 40, 0, 0, zone)

    private fun line(hhmm: String, who: String, text: String): HeardMessage {
        val (h, m) = hhmm.split(":").map { it.toInt() }
        val at = now.withHour(h).withMinute(m).toInstant().toEpochMilli()
        return HeardMessage(id = "$hhmm$who", convo = "peggy", convoTitle = "Peggy", sender = who, text = text, at = at, group = false, kind = "FYI", summary = "")
    }

    private val peggy =
        listOf(
            line("20:57", "You", "Uko home saa ngapi?"),
            line("21:02", "Peggy", "Morning hours"),
            line("21:03", "Peggy", "Ju afterwards me hukuja kwa Linda"),
            line("21:22", "You", "Nice, then I'll pass by at around 9am for breakfast"),
            line("21:35", "Peggy", "Who wakes up at nine"),
        )

    @Test
    fun `the Peggy breakfast is a task for tomorrow at nine`() {
        val read = ChatPlans.Read(has_plan = true, clock = "09:00", day = "today", title = "Breakfast at Peggy's", evidence = "Nice, then I'll pass by at around 9am for breakfast", confidence = 0.9)
        val plan = ChatPlans.vouch(read, "Peggy", peggy, now)
        assertNotNull(plan)
        assertEquals(ZonedDateTime.of(2026, 10, 28, 9, 0, 0, 0, zone), plan!!.at)
        assertEquals("Breakfast at Peggy's", plan.title)
    }

    @Test
    fun `her lines alone still make the visit, titled only with what they back`() {
        val hers = peggy.filter { it.sender == "Peggy" }
        val plan = ChatPlans.vouch(ChatPlans.Read(true, "09:00", "", "Breakfast at Peggy's", "", 0.8), "Peggy", hers, now)!!
        assertEquals("See Peggy", plan.title)
        assertEquals(9, plan.at.hour)
    }

    @Test
    fun `a time the lines never say, a guess, or no plan makes nothing`() {
        assertNull(ChatPlans.vouch(ChatPlans.Read(true, "16:00", "", "Meet", "", 0.99), "Tom", listOf(line("16:00", "Tom", "Uko na time kesho?")), now))
        assertNull(ChatPlans.vouch(ChatPlans.Read(true, "09:00", "", "See", "", 0.3), "Peggy", peggy, now))
        assertNull(ChatPlans.vouch(ChatPlans.Read(false, "09:00", "", "See", "", 0.9), "Peggy", peggy, now))
    }

    @Test
    fun `swahili time and kesho`() {
        val kevin = listOf(line("19:00", "Kevin", "Bro uko free kesho jioni?"), line("19:05", "Kevin", "Tukutane Stage saa kumi na mbili"))
        val plan = ChatPlans.vouch(ChatPlans.Read(true, "18:00", "", "Meet at Stage", "", 0.9), "Kevin", kevin, now)!!
        assertEquals(ZonedDateTime.of(2026, 10, 28, 18, 0, 0, 0, zone), plan.at)
        assertEquals("Meet at Stage", plan.title)
    }

    @Test
    fun `Gemma's reply is read leniently from its first JSON object`() {
        val r = ChatPlans.parse("Sure! {\"has_plan\": true, \"clock\": \"09:00\", \"day\": \"\", \"title\": \"See Peggy\", \"evidence\": \"Who wakes up at nine\", \"confidence\": 0.8} hope that helps")
        assertNotNull(r)
        assertTrue(r!!.has_plan)
        assertNull(ChatPlans.parse("no json here"))
    }

    @Test
    fun `hours said reads digits, words and swahili`() {
        assertTrue(9 in ChatPlans.hoursSaid("around 9am"))
        assertTrue(9 in ChatPlans.hoursSaid("who wakes up at nine"))
        assertTrue(18 in ChatPlans.hoursSaid("saa kumi na mbili jioni"))
    }
}
