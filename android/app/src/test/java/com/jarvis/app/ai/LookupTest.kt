package com.jarvis.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-12, the robot on the emulator: every look-up typed in the bar ("browse the internet for chuka
 * university", "look up Kenya") arrives as "tell me about …", and the "me" in it read as a personal question,
 * so each one got the help line instead of the web. Personal words count only in what is looked up.
 */
class LookupTest {
    @Test
    fun `a look-up from the bar goes to the web`() {
        for (q in listOf("tell me about kenya", "tell me about chuka university", "who is the president of Kenya", "look up docker", "search for COSC 434 past papers")) {
            assertTrue(q, Direct.isLookup(q))
        }
    }

    @Test
    fun `what goes to the web is the thing itself`() {
        // "about kenya" brought back KeePass.
        org.junit.Assert.assertEquals("kenya", PhoneMind.webQuery("tell me about kenya"))
        org.junit.Assert.assertEquals("chuka university", PhoneMind.webQuery("tell me about chuka university"))
        org.junit.Assert.assertEquals("the president of Kenya", PhoneMind.webQuery("who is the president of Kenya").let { "the $it" })
        // And an answer that names nothing asked is not the answer.
        assertFalse(BrainTools.about("KeePass Password Safe is a free and open-source password manager", "about kenya"))
        assertTrue(BrainTools.about("Kenya, officially the Republic of Kenya, is a country in East Africa", "kenya"))
    }

    @Test
    fun `his own day never goes to the web`() {
        for (q in listOf("what is my next class", "tell me about my day", "what do I have tomorrow", "when is my CAT")) {
            assertFalse(q, Direct.isLookup(q))
        }
    }
}
