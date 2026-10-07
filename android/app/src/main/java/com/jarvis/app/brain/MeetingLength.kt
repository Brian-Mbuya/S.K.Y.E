package com.jarvis.app.brain

import java.time.Duration
import java.time.LocalTime

/**
 * How long a reminder's thing takes, for the planner's busy list (2026-10-07, repair notes M2). It
 * was 15 minutes for any reminder and 70 for one with a link, so revision could be planted in the
 * middle of a two-hour GDG session. Now: a range the words give ("8:30–10pm", "till 10"), else a
 * meeting, session, class or talk is 90 minutes and an online one with a link too; anything else
 * (call mum, a form) a quarter of an hour.
 */
object MeetingLength {
    private val RANGE = Regex("""(?i)\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\s*(?:-|–|to|till|until)\s*(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\b""")
    private val UNTIL = Regex("""(?i)\b(?:till|until|ends? at|to)\s+(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\b""")
    private val MEETING = Regex("""(?i)\b(meeting|session|class|lecture|talk|webinar|workshop|kickoff|kick-off|presentation|seminar|training|fellowship|service|game ?night)\b""")

    fun minutes(title: String, body: String = ""): Long {
        val words = "$title $body"
        RANGE.find(words)?.let { m ->
            val a = clock(m.groupValues[1], m.groupValues[2], m.groupValues[3].ifBlank { m.groupValues[6] })
            val b = clock(m.groupValues[4], m.groupValues[5], m.groupValues[6])
            if (a != null && b != null) {
                val d = Duration.between(a, b).toMinutes()
                if (d in 15..300) return d
            }
        }
        if (MEETING.containsMatchIn(words) || Links.find(title, body) != null) return 90L
        return 15L
    }

    /** "8", "30", "pm" → 20:30; a bare hour under 8 with no am/pm reads as the evening (a meeting at "7" is 19:00). */
    private fun clock(h: String, m: String, ampm: String): LocalTime? {
        var hour = h.toIntOrNull() ?: return null
        val minute = m.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        when (ampm.lowercase()) {
            "pm" -> if (hour < 12) hour += 12
            "am" -> if (hour == 12) hour = 0
            else -> if (hour in 1..7) hour += 12
        }
        return LocalTime.of(hour % 24, minute)
    }
}
