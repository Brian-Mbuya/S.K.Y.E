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

        /** Move a reminder: [needle] its words (empty: the next one), to [time] on [date] (null: same day). */
        data class MoveReminder(val needle: String, val time: LocalTime, val date: LocalDate?) : Edit

        /** Not today: [what] is a plan block's key ("revision", "gym"), or null for the next flexible block. */
        data class NotToday(val what: String?) : Edit
    }

    private val DELETE_TASK = Regex("""^\s*(?:delete|remove|drop|cancel|clear)\s+(?:that|the|this|my)?\s*task\b\s*(.*)$""")
    private val DELETE_TASK_TAIL = Regex("""^\s*(?:delete|remove|drop)\s+(.+?)\s+(?:task|from my tasks|off my list)\s*$""")
    private val MOVE = Regex("""^\s*(?:move|push|shift|change|reschedule|postpone)\s+(.+?)\s+to\s+(.+?)\s*$""")
    private val NOISE = Regex("""\b(that|the|this|my|reminder|reminders|alarm|alarms|one)\b""")
    private val NOT_TODAY = Regex("""^\s*(?:not today|skip (?:it )?today|no (\w+) today|skip (?:the |my )?(\w+) today|(\w+) not today)\s*[.!]?$""")

    private val BLOCKS = mapOf("revision" to "revision", "revise" to "revision", "study" to "revision", "studying" to "revision", "gym" to "gym", "workout" to "gym", "training" to "gym")

    fun parse(raw: String, today: LocalDate): Edit? {
        val low = raw.trim().lowercase(Locale.ROOT)
        DELETE_TASK.find(low)?.let { return Edit.DeleteTask(it.groupValues[1].trim()) }
        DELETE_TASK_TAIL.find(low)?.let { return Edit.DeleteTask(NOISE.replace(it.groupValues[1], " ").trim()) }
        NOT_TODAY.find(low)?.let { m ->
            val word = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3]).firstOrNull { it.isNotBlank() }
            if (word == null) return Edit.NotToday(null)
            return BLOCKS[word]?.let { Edit.NotToday(it) }
        }
        MOVE.find(low)?.let { m ->
            val target = NOISE.replace(m.groupValues[1], " ").replace(Regex("""\s+"""), " ").trim()
            val to = m.groupValues[2]
            // The new time, read the way a capture is: "6" alone is "at 6".
            val p = CaptureParser.parse(if (Regex("""^\d{1,2}$""").matches(to.trim())) "at $to" else to, today) ?: return null
            val time = p.time ?: return null
            return Edit.MoveReminder(target, time, p.date)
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
