package com.jarvis.app.sensors

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calls and roll-ups are not messages (2026-09-29: "Osborne: Calling…" sat in HEARD). */
class NotificationTextTest {
    @Test
    fun `a call is nothing to read, whatever WhatsApp calls it`() {
        listOf(
            "Calling…", "Ringing…", "Calling...", "Incoming voice call", "Incoming video call", "Ongoing voice call",
            "Missed voice call", "Missed video call", "2 missed voice calls", "Incoming group video call", "Reconnecting…",
        ).forEach { assertTrue(it, NotificationText.nothingToRead(it)) }
    }

    @Test
    fun `roll-ups and housekeeping are nothing to read`() {
        listOf("5 new messages", "12 new messages from 3 chats", "Checking for new messages", "This message was deleted", "Waiting for this message. This may take a while.")
            .forEach { assertTrue(it, NotificationText.nothingToRead(it)) }
    }

    @Test
    fun `a message that mentions a call is still a message`() {
        listOf(
            "Calling everyone for the COSC 434 meeting at 8",
            "No 1pm class cosc 434",
            "I missed the call, class is at 2",
            "Ringing the lecturer now about the CAT",
        ).forEach { assertFalse(it, NotificationText.nothingToRead(it)) }
    }
}
