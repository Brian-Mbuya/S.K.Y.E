package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Something asked of him in a one-to-one chat, with a day to have it done by (2026-10-29, Brian: "this wasn't registered
 * as a task"). Angie wrote "be ready kukuwa na hio doh by kesho" ("be ready to have that money by tomorrow"): Gemma read
 * it as news and the Dell was off, so nothing was made. [ChatPlans] only looks for a meeting at a time; this is the rule for
 * the rest: an ask to him (be ready, make sure, bring, pay, send, don't forget, in English, Swahili or Sheng) about money or
 * a thing, with a day it is due. Pure: the caller makes the task, with the line as its origin.
 */
object ChatAsks {
    data class Ask(val title: String, val due: LocalDate)

    private val ASKED =
        Regex(
            """\b(be ready|uwe ready|kuwa ready|make sure|hakikisha|remember to|kumbuka|don'?t forget|usisahau|bring|leta|send me|nitumie|tuma|pay|lipa|have (?:the|that|it)|kuwa na|kukuwa na|uwe na)\b""",
        )
    private val MONEY = Regex("""\b(doh|doe|pesa|money|cash|chapaa|mullah|ganji|thao|kakitu|fare|rent|contribution|mchango|ksh|kes|bob)\b""")
    private val WEEKDAYS = DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT) } + DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT).take(3) }
    private val DAY_WORD = Regex("""\b(?:by|before|on|ifikapo|kabla ya)?\s*(kesho kutwa|kesho|tomorrow|tmrw|today|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun)\b""")

    /** The ask in [text] from [who], said on [said], or null when it is not one. */
    fun read(text: String, who: String, said: LocalDate): Ask? {
        val low = text.lowercase(Locale.ROOT)
        if (!ASKED.containsMatchIn(low) || low.trim().endsWith("?")) return null
        val day = DAY_WORD.find(low)?.groupValues?.get(1) ?: return null
        val due =
            when (day) {
                "kesho kutwa" -> said.plusDays(2)
                "kesho", "tomorrow", "tmrw" -> said.plusDays(1)
                "today", "leo" -> said
                else -> said.with(TemporalAdjusters.next(WEEKDAYS.getValue(day)))
            }
        val name = who.trim().ifBlank { "them" }
        val title = if (MONEY.containsMatchIn(low)) "Have the money ready for $name" else return null
        return Ask(title, due)
    }
}
