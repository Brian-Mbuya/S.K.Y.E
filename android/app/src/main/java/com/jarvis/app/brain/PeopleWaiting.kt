package com.jarvis.app.brain

import com.jarvis.app.data.local.HeardMessage

/**
 * Who earns a NEEDS YOU card (2026-10-22, Brian: "not every notifications need to be shown on the cards, like only task
 * making or event making or news making things that need my input … I am talking to Davis, not every message should be
 * plastered there … it should know and learn what seems urgent and important to me").
 *
 * A question in a chat is not, by itself, something Skye needs him for: he is usually already answering it in the chat.
 * A person gets a card only when
 *  - he has not answered them in the chat since (his own "You" line after theirs), and is not mid-conversation with
 *    them (his own line in the last [LIVE_MINUTES]); and
 *  - either what they ask is something Skye could put on his day — a time, a day, a meeting or deadline, or one of his
 *    units — or he has shown that this person matters to him: [urgency], learned from what he does with their cards.
 *
 * What he does is the lesson: "Open" on a card is a hit; "Done" without opening, or answering in the chat while the
 * card sat there, is a miss. The prior is one hit in four, so a new person needs a schedulable ask, and someone he
 * keeps opening comes through on any ask.
 */
object PeopleWaiting {
    const val LIVE_MINUTES = 30L

    /** At or above this, any ask from them is a card. */
    const val SHOW = 0.5

    /** What he has done with someone's cards so far. */
    data class Seen(val opens: Int = 0, val dones: Int = 0, val answeredInChat: Int = 0)

    /** How much this person's asks matter to him: a Beta mean with one hit in four as the prior. */
    fun urgency(s: Seen): Double = (s.opens + 1.0) / (s.opens + s.dones + s.answeredInChat + 4.0)

    private val TIME = Regex("""\b\d{1,2}(:\d{2})?\s?(am|pm)\b|\b\d{1,2}:\d{2}\b|\bsaa\s+\w+""", RegexOption.IGNORE_CASE)
    private val DAY = Regex("""\b(today|tonight|tomorrow|tmrw|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun|next week|this week|weekend)\b""", RegexOption.IGNORE_CASE)
    private val PLAN = Regex("""\b(free|meet|meeting|appointment|deadline|due|submit|cat)\b""", RegexOption.IGNORE_CASE)
    private val UNIT = Regex("""\b[A-Z]{3,4}\s?\d{3}\b""")
    private val BARE_UNIT = Regex("""\b\d{3}\b""")

    /** An ask Skye could make into something on his day: a time, a day, or one of his units. */
    fun schedulable(text: String, units: Collection<String> = emptyList()): Boolean {
        if (TIME.containsMatchIn(text) || DAY.containsMatchIn(text) || PLAN.containsMatchIn(text) || UNIT.containsMatchIn(text)) return true
        val numbers = units.mapNotNull { Regex("""\d{3}""").find(it)?.value }.toSet()
        return BARE_UNIT.findAll(text).any { it.value in numbers }
    }

    fun mine(m: HeardMessage): Boolean = m.sender.equals("You", true) || m.convoTitle.equals("You", true)

    /** He wrote in this chat after [at]: their ask is answered there. */
    fun answeredInChat(convo: List<HeardMessage>, at: Long): Boolean = convo.any { mine(it) && it.at > at }

    /** He wrote in this chat in the last [LIVE_MINUTES]: he is in the conversation, not waiting on Skye to show it. */
    fun live(convo: List<HeardMessage>, nowMs: Long): Boolean = convo.any { mine(it) && nowMs - it.at in 0..LIVE_MINUTES * 60_000L }

    /** Whether someone whose open asks are [asks] (oldest first) earns a card now. */
    fun needsHim(asks: List<HeardMessage>, convo: List<HeardMessage>, seen: Seen, nowMs: Long, units: Collection<String> = emptyList()): Boolean {
        val last = asks.lastOrNull() ?: return false
        if (answeredInChat(convo, last.at) || live(convo, nowMs)) return false
        return urgency(seen) >= SHOW || asks.any { schedulable(it.text, units) }
    }
}
