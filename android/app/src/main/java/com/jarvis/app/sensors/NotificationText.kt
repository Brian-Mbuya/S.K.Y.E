package com.jarvis.app.sensors

/**
 * What a messaging app posts that is not a message (2026-09-29). Pure, so it is tested on
 * the JVM: the roll-ups ("5 new messages"), the housekeeping ("Checking for new messages"),
 * and calls — WhatsApp posts "Calling…", "Ringing…", "Incoming voice call", "Missed video
 * call" under the caller's name, and those were read into HEARD as things people said.
 */
object NotificationText {
    private val ROLL_UP = Regex("""\d+ new messages( from \d+ chats)?""")
    private val CALL = Regex("""(calling|ringing|connecting|reconnecting)(…|\.\.\.)?|(incoming|ongoing|missed) (voice |video |group )?(voice |video )?call.*|\d+ missed (voice |video )?calls?""")

    fun nothingToRead(text: String): Boolean {
        val low = text.trim().lowercase()
        return low.matches(ROLL_UP) ||
            low.startsWith("checking for new messages") ||
            low.matches(CALL) ||
            low == "this message was deleted" ||
            low.startsWith("waiting for this message")
    }
}
