package com.jarvis.app.brain

import com.jarvis.app.data.local.HeardMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** NEEDS YOU holds only the people who need him (2026-10-22: "I am talking to Davis, not every message should be plastered there"). */
class PeopleWaitingTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    private fun davis(text: String, agoMin: Long) = HeardMessage("d$agoMin", "davis", "Davis", null, text, now - agoMin * min, false, "ASK", "")

    private fun me(text: String, agoMin: Long) = HeardMessage("m$agoMin", "davis", "Davis", "You", text, now - agoMin * min, false, "FYI", "")

    private val units = listOf("COSC 434", "COSC 428")

    @Test
    fun aChatHesInIsNoCard() {
        val asks = listOf(davis("Uko wapi bro?", 5), davis("Unaenda library leo?", 2))
        val convo = asks + me("Niko hostel", 4)
        assertFalse(PeopleWaiting.needsHim(asks, convo, PeopleWaiting.Seen(), now, units))
    }

    @Test
    fun aQuestionHeAnsweredInTheChatIsNoCard() {
        val asks = listOf(davis("Are we meeting at 4pm?", 120))
        assertFalse(PeopleWaiting.needsHim(asks, asks + me("Yes", 90), PeopleWaiting.Seen(), now, units))
    }

    @Test
    fun smallTalkFromANewPersonIsNoCard() {
        val asks = listOf(davis("How are you?", 60), davis("Ulienda?", 50))
        assertFalse(PeopleWaiting.needsHim(asks, asks, PeopleWaiting.Seen(), now, units))
    }

    @Test
    fun anAskSkyeCouldPlanIsACard() {
        listOf("Are we meeting at 4pm?", "Can you send the 434 notes?", "Uko free kesho?", "When is the COSC 428 CAT due?").forEach { t ->
            val asks = listOf(davis(t, 60))
            assertTrue(t, PeopleWaiting.needsHim(asks, asks, PeopleWaiting.Seen(), now, units))
        }
    }

    @Test
    fun someoneHeKeepsOpeningComesThroughOnAnyAsk() {
        val asks = listOf(davis("How are you?", 60))
        assertTrue(PeopleWaiting.needsHim(asks, asks, PeopleWaiting.Seen(opens = 3), now, units))
        // ...and someone he keeps dismissing needs a plannable ask again.
        assertFalse(PeopleWaiting.needsHim(asks, asks, PeopleWaiting.Seen(opens = 3, dones = 4), now, units))
    }

    @Test
    fun urgencyStartsLowAndLearns() {
        assertEquals(0.25, PeopleWaiting.urgency(PeopleWaiting.Seen()), 1e-9)
        assertTrue(PeopleWaiting.urgency(PeopleWaiting.Seen(opens = 1)) < PeopleWaiting.SHOW)
        assertTrue(PeopleWaiting.urgency(PeopleWaiting.Seen(opens = 2)) >= PeopleWaiting.SHOW)
        assertTrue(PeopleWaiting.urgency(PeopleWaiting.Seen(opens = 2, answeredInChat = 2)) < PeopleWaiting.SHOW)
    }
}
