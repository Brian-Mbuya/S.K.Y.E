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

        /** "I won't be going to any class until Sunday": his Skip on every class in [from]..[to] (2026-10-20). */
        data class SkipClasses(val from: LocalDate, val to: LocalDate) : Edit

        /** "472 is on tomorrow", "COSC 472 is still on": his own "it's off" for that class and day taken back (2026-10-19). */
        data class ClassOn(val unit: String, val date: LocalDate) : Edit

        /** "Delete the Chuka Fits reminder", "remove reminder for laundry": the upcoming reminder whose words hold [needle] (2026-10-19). */
        data class DeleteReminder(val needle: String) : Edit

        /**
         * Move a reminder: [needle] its words (empty: the next one), to [time] on [date] (null: the same day / the
         * same time). [fromDate] and [fromTime] say which one when he names it by when it is ("tomorrow's game that's
         * at 1:30pm", 2026-10-08).
         */
        data class MoveReminder(val needle: String, val time: LocalTime?, val date: LocalDate?, val fromDate: LocalDate? = null, val fromTime: LocalTime? = null, /** He named his wake or alarm, whatever else was stripped from the needle. */ val wake: Boolean = false) : Edit

        /** Not today: [what] is a plan block's key ("revision", "gym"), or null for the next flexible block. */
        data class NotToday(val what: String?) : Edit

        /** "Watch a movie every night at 10pm": something he does again and again, movable (2026-10-08). */
        data class AddHabit(val name: String, val days: Set<java.time.DayOfWeek>, val at: LocalTime, val minutes: Int) : Edit

        /** "Stop the movie": the habit whose name holds [needle] is dropped. */
        data class StopHabit(val needle: String) : Edit

        /** "Done with the 451 assignment", "mark laundry as done": the open task whose title holds [needle] is ticked (2026-10-12). */
        data class DoneTask(val needle: String) : Edit

        /** "Skip 428 today", "I won't attend 482 tomorrow": his answer to that class on that day, as the card's Skip (2026-10-12). */
        data class SkipClass(val unit: String, val date: LocalDate) : Edit
    }

    private val SKIP_CLASS =
        Regex(
            """^\s*(?:skip(?:ping)?|i'?ll\s+skip|i'?m\s+skipping|i\s+won'?t\s+(?:attend|go\s+to|make\s+it\s+to|be\s+(?:at|in))|i'?m\s+not\s+(?:attending|going\s+to)|not\s+(?:attending|going\s+to)|i\s+can'?t\s+(?:attend|make\s+it\s+to|make))\s+""" +
                """(?:the\s+|my\s+)?((?:[a-z]{4}\s*)?\d{3})(?:\s+(?:class|lecture|lec))?(?:\s+(today|tonight|tomorrow|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday))?\s*[.!]?$""",
        )

    private fun skipClass(low: String, today: LocalDate): Edit.SkipClass? {
        val m = SKIP_CLASS.find(low) ?: return null
        val date =
            when (val d = m.groupValues[2]) {
                "", "today", "tonight", "leo" -> today
                "tomorrow", "kesho" -> today.plusDays(1)
                else -> today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.valueOf(d.uppercase(Locale.ROOT))))
            }
        return Edit.SkipClass(m.groupValues[1].uppercase(Locale.ROOT).replace(Regex("""\s+"""), " "), date)
    }

    private val CLASS_ON =
        Regex("""^\s*(?:the\s+|my\s+)?((?:[a-z]{4}\s*)?\d{3})(?:\s+(?:class|lecture|lec))?\s+is\s+(?:still\s+)?(?:on|happening)(?:\s+after\s+all)?(?:\s+(today|tomorrow|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday))?\s*[.!]?$""")

    private fun classOn(low: String, today: LocalDate): Edit.ClassOn? {
        val m = CLASS_ON.find(low) ?: return null
        val date =
            when (val d = m.groupValues[2]) {
                "", "today", "leo" -> today
                "tomorrow", "kesho" -> today.plusDays(1)
                else -> today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.valueOf(d.uppercase(Locale.ROOT))))
            }
        return Edit.ClassOn(m.groupValues[1].uppercase(Locale.ROOT).replace(Regex("""\s+"""), "").replace(Regex("""^([A-Z]{4})(\d{3})$"""), "$1 $2"), date)
    }

    private val EVERY = Regex("""\b(?:every\s+(day|night|evening|morning|afternoon|weekday|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?|(daily|nightly))\b""")
    private val STOP = Regex("""^\s*(?:stop|no more|quit)\s+(?:the\s+|my\s+)?(.+?)(?:\s+every\s+\w+)?\s*$""")
    /** "Don't remind me about vitamins anymore", "stop reminding me to drink water" (2026-10-12: it became a reminder). */
    private val DONT_REMIND = Regex("""^\s*(?:don'?t|do not|never|stop)\s+remind(?:ing)?\s+me\s+(?:to\s+|about\s+|of\s+)?(.+?)(?:\s+(?:anymore|any more|again|ever again))?\s*[.!]?$""")
    /** "Done with the 451 assignment", "mark laundry as done", "I've submitted the 434 CAT", "laundry is done". */
    private val DONE_WITH =
        Regex(
            """^\s*(?:(?:i'?m|i am|im)\s+)?(?:done|finished)\s+(?:with\s+)?(?:the\s+|my\s+)?(.+?)\s*[.!]?$""" +
                """|^\s*(?:mark|tick)\s+(?:off\s+)?(?:the\s+|my\s+)?(.+?)(?:\s+(?:as\s+)?(?:done|complete|completed|finished))?(?:\s+off)?\s*[.!]?$""" +
                """|^\s*(?:i'?ve|i have|i)\s+(?:done|finished|submitted|completed)\s+(?:the\s+|my\s+)?(.+?)\s*[.!]?$""" +
                """|^\s*(?:the\s+|my\s+)?(.+?)\s+(?:is|are)\s+(?:done|finished|submitted|complete)\s*[.!]?$""",
        )
    private val FOR_MINUTES =Regex("""\bfor\s+(\d{1,3})\s*(min|mins|minutes|h|hr|hrs|hour|hours)\b""")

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
        // "gym at 6 every morning": the hour is read with its part of the day, so 6 is 06:00, not 18:00 (2026-10-12).
        val part0 = Regex("""\b(morning|afternoon|evening|night)\b""").find(low)?.groupValues?.get(1)
        val p =
            CaptureParser.parse(stripped, today)?.let { q ->
                if (part0 == null || q.time == null) q else CaptureParser.parse("$stripped $part0", today)?.copy(title = q.title) ?: q
            }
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
    private val DELETE_REMINDER = Regex("""^\s*(?:delete|remove|drop|cancel|clear)\s+(?:that|the|this|my)?\s*(.+?)\s+reminder\s*[.!]?$""")
    private val DELETE_REMINDER_LEAD = Regex("""^\s*(?:delete|remove|drop|cancel|clear)\s+(?:that|the|this|my)?\s*reminder\s+(?:for\s+|about\s+|called\s+)?(.+?)\s*[.!]?$""")
    private val DELETE_TASK_TAIL = Regex("""^\s*(?:delete|remove|drop)\s+(.+?)\s+(?:task|from my tasks|off my list)\s*$""")
    private val DELETE_ANY = Regex("""^\s*(?:delete|remove)\s+(?:that|the|this|my)?\s*(.+?)\s*[.!]?$""")
    private val MOVE = Regex("""^\s*(?:move|push|shift|change|reschedule|postpone)\s+(.+?)\s+to\s+(.+?)\s*$""")
    private val NOISE = Regex("""\b(that|the|this|my|reminder|reminders|alarm|alarms|one)\b""")
    // "not today gym", as the command menu shows it (2026-10-13: it was saved as a task called "not walk").
    private val NOT_TODAY = Regex("""^\s*(?:not today|skip (?:it )?today|no (\w+) today|skip (?:the |my )?(\w+) today|(\w+) not today|not today,? (?:the |my )?(\w+(?: \w+)?)|(?:the |my )?(\w+) is off today)\s*[.!]?$""")

    private val BLOCKS = mapOf("revision" to "revision", "revise" to "revision", "study" to "revision", "studying" to "revision", "gym" to "gym", "workout" to "gym", "training" to "gym")

    fun parse(raw: String, today: LocalDate): Edit? {
        val low = raw.trim().lowercase(Locale.ROOT)
        habit(raw.trim(), low, today)?.let { return it }
        skipClass(low, today)?.let { return it }
        classOn(low, today)?.let { return it }
        DONT_REMIND.find(low)?.let { return Edit.StopHabit(it.groupValues[1].trim()) }
        STOP.find(low)?.let { return Edit.StopHabit(it.groupValues[1].trim()) }
        DONE_WITH.find(low)?.let { m ->
            val what = (1..4).map { m.groupValues[it] }.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            // "done" alone answers what is on show (Commands); "done with it" names nothing to find.
            if (what.isNotBlank() && what !in setOf("it", "that", "this", "today", "for today", "now", "for now")) return Edit.DoneTask(what)
        }
        // "Delete all my task(s)" is not one task called "all" (the teacher's exam, 2026-10-11: "all"
        // matched "call mum"): a sweep is never an edit, and the brain answers it with a no.
        if (Regex("""^\s*(?:delete|remove|drop|cancel|clear)\b.*\b(?:all|every|everything|them)\b""").containsMatchIn(low)) return null
        DELETE_TASK.find(low)?.let { return Edit.DeleteTask(it.groupValues[1].trim()) }
        (DELETE_REMINDER.find(low) ?: DELETE_REMINDER_LEAD.find(low))?.let { return Edit.DeleteReminder(it.groupValues[1].trim()) }
        DELETE_TASK_TAIL.find(low)?.let { return Edit.DeleteTask(NOISE.replace(it.groupValues[1], " ").trim()) }
        // "delete no classes", "remove buy milk": a reminder of that name, else the task (2026-10-28: "delete no classes"
        // went to the message reader and came back as two class cancellations).
        DELETE_ANY.find(low)?.let { return Edit.DeleteReminder(it.groupValues[1].trim()) }
        NOT_TODAY.find(low)?.let { m ->
            val word = (1..5).map { m.groupValues[it] }.firstOrNull { it.isNotBlank() }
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
            return Edit.MoveReminder(target, p.time, date, fromDate = from?.date?.takeIf { Regex("""\b(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)""").containsMatchIn(said) }, fromTime = from?.time, wake = Regex("""(?i)\b(wake|waking|alarm|amka)\b""").containsMatchIn(raw))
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
