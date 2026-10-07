package com.jarvis.app.brain

import java.util.Locale
import kotlin.math.abs

/**
 * When two reminders read off messages are one event (2026-10-07, repair notes Milestone 4 / O).
 * The meeting path used to dedupe only on the exact words within 30 minutes, so "Group meeting
 * (online) at 20:30" and "Online meeting at 20:30" from two groups rang twice.
 *
 * Same event: the same time (±45 min) and either the same link, or the same distinctive words, or
 * — when neither title says more than "meeting / session / online" — both generic. Two different
 * links are two meetings, whatever they are called.
 */
object EventIdentity {
    const val SAME_WINDOW_MS = 45 * 60_000L

    private val GENERIC = setOf("meeting", "meetings", "session", "class", "call", "talk", "event", "online", "virtual", "group", "webinar", "lecture", "zoom", "meet", "google", "teams", "link", "join")
    private val STOP = setOf("at", "the", "a", "an", "for", "on", "in", "of", "to", "and", "with", "today", "tomorrow", "tonight", "pm", "am", "is", "will", "be", "our", "this", "by")
    private val TIME = Regex("""\b\d{1,2}([:.]\d{2})?\s*(am|pm)?\b""")

    fun words(title: String): Set<String> =
        Links.strip(title).lowercase(Locale.ROOT).replace(TIME, " ")
            .split(Regex("""[^a-z0-9]+""")).filter { it.length > 1 && it !in STOP }.toSet()

    fun link(title: String): String? = MessageIntel.LINK.find(title)?.value?.lowercase(Locale.ROOT)?.substringBefore('#')?.substringBefore('?')

    fun same(aTitle: String, aAtMs: Long, bTitle: String, bAtMs: Long): Boolean {
        if (abs(aAtMs - bAtMs) > SAME_WINDOW_MS) return false
        val la = link(aTitle)
        val lb = link(bTitle)
        if (la != null && lb != null) return la == lb
        val wa = words(aTitle)
        val wb = words(bTitle)
        val sa = wa - GENERIC
        val sb = wb - GENERIC
        if (sa.isEmpty() || sb.isEmpty()) return sa.isEmpty() && sb.isEmpty() && wa.any { it in GENERIC } && wb.any { it in GENERIC }
        val overlap = (sa intersect sb).size.toDouble() / (sa union sb).size
        return overlap >= 0.34
    }
}
