package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model writes the words, code checks the facts (roadmap M6): nothing invented, nothing that matters dropped. */
class BriefCheckTest {
    private val facts = "2 classes today: C O S C 4 61 at 8 am in S R P R 4 oh 3, then C O S C 4 64 at 4 pm. C A T in C O S C 4 72 on Thursday. 1,240 shillings left; about 3 days at your usual pace."

    @Test
    fun `a rewrite that keeps every fact and adds none may be said`() {
        val text = "You have 2 classes today: C O S C 4 61 at 8 am in S R P R 4 oh 3, then C O S C 4 64 at 4 pm. The C A T in C O S C 4 72 is on Thursday, so do keep it in mind. You have 1,240 shillings left, about 3 days at your usual pace."
        assertNull(BriefCheck.refuse(facts, text))
    }

    @Test
    fun `an invented time, an invented name or a dropped number is refused`() {
        val invented = "2 classes today: C O S C 4 61 at 9 am in S R P R 4 oh 3, then C O S C 4 64 at 4 pm. C A T in C O S C 4 72 on Thursday. 1,240 shillings left; about 3 days."
        assertTrue(BriefCheck.refuse(facts, invented)!!.startsWith("a number not in the facts"))
        val named = "2 classes today: C O S C 4 61 at 8 am in S R P R 4 oh 3 with Doctor Mwangi, then C O S C 4 64 at 4 pm. C A T in C O S C 4 72 on Thursday. 1,240 shillings left; about 3 days."
        assertTrue(BriefCheck.refuse(facts, named)!!.startsWith("a name not in the facts"))
        val dropped = "Two classes today, the first at 8 am in S R P R 4 oh 3 and the second at 4 pm. A C A T on Thursday. About 3 days of money left at your usual pace."
        assertNotNull(BriefCheck.refuse(facts, dropped))
    }

    @Test
    fun `markup and quotes are cleaned before the check`() {
        assertEquals("Two classes today. Then a CAT.", BriefCheck.clean("\"**Two classes today.**\n- Then a CAT.\""))
        assertEquals("empty", BriefCheck.refuse(facts, ""))
    }
}
