package com.jarvis.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 15 Oct brief: a replayed notification is one message; the same words sent again later are two. */
class MessageIdsTest {
    private val t = 1_800_000_000_000L

    @Test
    fun `a line keeps its id when re-posted and gets a new one when sent again later`() {
        // WhatsApp re-posts the conversation with the same line and its own time: one message.
        assertEquals(MessageMemory.idOf("gdg core team", "Isaac", "ok", t), MessageMemory.idOf("gdg core team", "Isaac", "ok", t + 20_000L))
        // "ok" again three minutes later is a second message, not a duplicate.
        assertNotEquals(MessageMemory.idOf("gdg core team", "Isaac", "ok", t), MessageMemory.idOf("gdg core team", "Isaac", "ok", t + 3 * 60_000L))
        // Same words from someone else, or in another chat: another message.
        assertNotEquals(MessageMemory.idOf("gdg core team", "Isaac", "ok", t), MessageMemory.idOf("gdg core team", "Mel", "ok", t))
        assertNotEquals(MessageMemory.idOf("gdg core team", "Isaac", "ok", t), MessageMemory.idOf("eb1/cs/23", "Isaac", "ok", t))
    }
}
