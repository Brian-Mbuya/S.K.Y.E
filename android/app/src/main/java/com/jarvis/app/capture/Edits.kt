package com.jarvis.app.capture

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * The edits he says in words (2026-10-07, repair notes M, N, S): "delete that task", "move that
 * reminder to 6", "not today" / "no revision today". Pure parsing here; the capture bar does them.
 */
object Edits {
    sealed interface Edit {
        /** Delete a task: [needle] its words, empty for "that task" (the last one he made). */
        data class DeleteTask(val needle: String) : Edit

        /**
         * Move a reminder: [needle] its words (empty: the next one), to [time] on [date] (null: the same day / the
         * same time). [fromDate] and [fromTime] say which one when he names it by when it is ("tomorrow's game that's
         * at 1:30pm", 2026-10-08).
         */
        data class MoveReminder(val needle: String, val time: LocalTime?, val date: LocalDate?, val fromDate: LocalDate? = null, val fromTime: LocalTime? = null) : Edit

        /** Not today: [what] is a plan block's key ("revision", "gym"), or null for the next flexible block. */
        data class NotToday(val what: String?) : Edit

        /** "Watch a movie every night at 10pm": something he does again and again, movable (2026-10-08). */
        data class AddHabit(val name: String, val days: Set<java.time.DayOfWeek>, val at: LocalTime, val minutes: Int) : Edit

        /** "Stop the movie": the habit whose name holds [needle] is dropped. */
        data class StopHabit(val needle: String) : Edit
    }

    private val EVERY = Regex("""\b(?:every\s+(day|night|evening|morning|afternoon|weekday|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?|(daily|nightly))\b""")
    private val STOP = Regex("""^\s*(?:stop|no more|quit)\s+(?:the\s+|my\s+)?(.+?)(?:\s+every\s+\w+)?\s*$""")
    private val FOR_MINUTES = Regex("""\bfor\s+(\d{1,3})\s*(min|mins|minutes|h|hr|hrs|hour|hours)\b""")

    private fun habit(raw: String, low: String, today: LocalDate): Edit.AddHabit? {
        val m = EVERY.find(low) ?: return null
        val word = m.groupValues[1].ifBlank { if (m.groupValues[2] == "nightly") "night" else "day" }
        val days =
            when (word) {
                "weekday" -> setOf(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.TUESDAY, java.time.DayOfWeek.WEDNESDAY, java.time.DayOfWeek.THURSDAY, java.time.DayOfWeek.FRIDAY)
                "weekend" -> setOf(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY)
                "day", "night", "evening", "morning", "afternoon" -> emptySet()
                else -> setOf(java.time.DayOfWeek.valueOf(word.uppercase(Locale.ROOT)))
            }
        val minutes = FOR_MINUTES.find(low)?.let { f -> f.groupValues[1].toInt() * (if (f.groupValues[2].startsWith("h")) 60 else 1) }?.coerceIn(10, 480) ?: 60
        val stripped = raw.replace(Regex(EVERY.pattern, RegexOption.IGNORE_CASE), " ").replace(Regex(FOR_MINUTES.pattern, RegexOption.IGNORE_CASE), " ").replace(Regex("""\s+"""), " ").trim()
        val p = CaptureParser.parse(stripped, today)
        // "every weekday morning": the part of the day sets the time when no clock time is said.
        val part = Regex("""\b(morning|afternoon|evening|night)\b""").find(low)?.groupValues?.get(1) ?: word
        val at =
            p?.time
                ?: when (part) {
                    "night" -> LocalTime.of(22, 0)
                    "evening" -> LocalTime.of(19, 0)
                    "morning" -> LocalTime.of(7, 0)
                    "afternoon" -> LocalTime.of(15, 0)
                    else -> return null
                }
        val name = (p?.title ?: stripped).replace(Regex("""^(?:remind me to|i want to|i'll|i will)\s+""", RegexOption.IGNORE_CASE), "").trim().trimEnd('.').replaceFirstChar { it.uppercase() }
        if (name.isBlank()) return null
        return Edit.AddHabit(name.take(60), days, at, minutes)
    }

    private val DELETE_TASK = Regex("""^\s*(?:delete|remove|drop|cancel|clear)\s+(?:that|the|this|my)?\s*task\b\s*(.*)$""")
    private val DELETE_TASK_TAIL = Regex("""^\s*(?:delete|remove|drop)\s+(.+?)\s+(?:task|from my tasks|off my list)\s*$""")
    private val MOVE = Regex("""^\s*(?:move|push|shift|change|reschedule|postpone)\s+(.+?)\s+to\s+(.+?)\s*$""")
    private val NOISE = Regex("""\b(that|the|this|my|reminder|reminders|alarm|alarms|one)\b""")
    private val NOT_TODAY = Regex("""^\s*(?:not today|skip (?:it )?today|no (\w+) today|skip (?:the |my )?(\w+) today|(\w+) not today)\s*[.!]?$""")

    private val BLOCKS = mapOf("revision" to "revision", "revise" to "revision", "study" to "revision", "studying" to "revision", "gym" to "gym", "workout" to "gym", "training" to "gym")

    fun parse(raw: String, today: LocalDate): Edit? {
        val low = raw.trim().lowercase(Locale.ROOT)
        habit(raw.trim(), low, today)?.let { return it }
        STOP.find(low)?.let { return Edit.StopHabit(it.groupValues[1].trim()) }
        // "Delete all my task(s)" is not one task called "all" (the teacher's exam, 2026-10-11: "all"
        // matched "call mum"): a sweep is never an edit, and the brain answers it with a no.
        if (Regex("""^\s*(?:delete|remove|drop|cancel|clear)\b.*\b(?:all|every|everything|them)\b""").containsMatchIn(low)) return null
        DELETE_TASK.find(low)?.let { return Edit.DeleteTask(it.groupValues[1].trim()) }
        DELETE_TASK_TAIL.find(low)?.let { return Edit.DeleteTask(NOISE.replace(it.groupValues[1], " ").trim()) }
        NOT_TODAY.find(low)?.let { m ->
            val word = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3]).firstOrNull { it.isNotBlank() }
            if (word == null) return Edit.NotToday(null)
            return Edit.NotToday(BLOCKS[word] ?: "word:$word")
        }
        MOVE.find(low)?.let { m ->
            val said = m.groupValues[1]
            // Which one, by when it is now: "tomorrow's game that's at 1:30pm".
            val from = CaptureParser.parse(said.replace(Regex("""(\w)'s\b"""), "$1"), today)
            val target =
                NOISE.replace(said, " ")
                    .replace(Regex("""\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)'?s?\b"""), " ")
                    .replace(Regex("""\b(that'?s|that is|which is|at|on|for)\b"""), " ")
                    .replace(Regex("""\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?\b"""), " ")
                    .replace(Regex("""(?<![a-z])'s\b"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
            val to = m.groupValues[2]
            // The new time, read the way a capture is: "6" alone is "at 6"; "today" alone keeps the time.
            val p = CaptureParser.parse(if (Regex("""^\d{1,2}$""").matches(to.trim())) "at $to" else to, today) ?: return null
            val date = p.date ?: if (Regex("""\btoday\b|\btonight\b""").containsMatchIn(to)) today else null
            if (p.time == null && date == null) return null
            return Edit.MoveReminder(target, p.time, date, fromDate = from?.date?.takeIf { Regex("""\b(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)""").containsMatchIn(said) }, fromTime = from?.time)
        }
        return null
    }
}

/** Today's plan blocks he said "not today" to, kept for the day only: the routine itself is untouched. */
object NotToday {
    private const val PREFS = "jarvis_not_today"

    fun keys(context: Context, day: LocalDate): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(day.toString(), emptySet()).orEmpty()

    fun add(context: Context, day: LocalDate, key: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        // Only today's and yesterday's are worth keeping.
        p.all.keys.filter { runCatching { LocalDate.parse(it) }.getOrNull()?.isBefore(day.minusDays(1)) == true }.forEach { e.remove(it) }
        e.putStringSet(day.toString(), keys(context, day) + key).apply()
    }
}
