package com.jarvis.app.brain

/**
 * A meeting link riding in a reminder's words (2026-09-23). The Dell keeps
 * only a reminder's text, so an online class's Meet link travels inside it:
 * the alarm offers Join, the screen and the watch show the words without it.
 * Pure Kotlin.
 */
object Links {
    private val ANY = Regex("""https?://\S+""")
    private val TRAILING = Regex("""\s*·?\s*https?://\S+""")

    /** The first link in any of [texts], or null. */
    fun find(vararg texts: String?): String? =
        texts.filterNotNull().firstNotNullOfOrNull { ANY.find(it)?.value?.trimEnd('.', ',', ')') }

    /** The words without the link. */
    fun strip(title: String): String = title.replace(TRAILING, "").trim().ifBlank { title }

    private val ONLINE = Regex("""(?i)\b(online|zoom|google\s*meet|meet\.google|teams|webex|virtual|e-?learning)\b|https?://""")

    /** A venue that is a call, not a room (repair notes M4, 2026-10-08: "online means no travel"). */
    fun online(venue: String?): Boolean = venue != null && ONLINE.containsMatchIn(venue)

    /**
     * Nothing to travel to (2026-11-16: "COSC 482 group meeting 22:00, leave 21:47 for campus" — a call). A call, or
     * an event from a chat that names no place and starts when campus is shut (20:00–06:00): Skye does not invent a
     * trip for it. A class, or anything with a room, is never guessed at.
     */
    fun noTrip(venue: String?, start: java.time.ZonedDateTime, optional: Boolean): Boolean =
        online(venue) || (optional && venue.isNullOrBlank() && (start.hour >= 20 || start.hour < 6))
}
