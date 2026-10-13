package com.jarvis.app.ai

import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * "What time is it", answered from the phone's own clock (2026-10-09). It used to fall through
 * [Direct]'s branches to the web lookup: offline "No internet right now", online an encyclopedia
 * snippet; "what's today's date" read back the day's plan instead of the date. Only the bare
 * question matches — "what time is my next class" still reaches its own answer.
 */
object Clock {
    private val FILLER = Regex("""^(?:hey\s+)?(?:jarvis|skye)[,:]?\s+|[\s?.!]+$""")
    private val ASKS =
        listOf(
            // the time
            Regex("""^(?:what(?:'?s| is) the time|what time is it(?: now)?|the time|time|(?:ni )?saa ngapi(?: sasa)?)$"""),
            // the date
            Regex("""^(?:what(?:'?s| is) (?:the|today'?s) date|what date is it(?: today)?|today'?s date|date|(?:leo ni )?tarehe ngapi(?: leo)?)$"""),
            // the day
            Regex("""^(?:what day is it(?: today)?|what(?:'?s| is) the day(?: today)?|which day is it|(?:leo ni )?siku gani(?: leo)?)$"""),
        )

    /** "09:43 · Friday 9 Oct" when [question] asks only the time, the date or the day; else null. */
    fun answer(question: String, now: ZonedDateTime): String? {
        val q = question.trim().lowercase(Locale.ROOT).replace('’', '\'').replace(FILLER, "").replace(FILLER, "").trim()
        if (ASKS.none { it.matches(q) }) return null
        val day = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        val month = now.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        return "%02d:%02d · %s %d %s".format(now.hour, now.minute, day, now.dayOfMonth, month)
    }
}
