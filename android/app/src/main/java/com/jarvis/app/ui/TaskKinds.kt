package com.jarvis.app.ui

/**
 * What a task on the TASKS list is, as the tag on its card (2026-11-13, Brian: "some of these aren't even to dos, they
 * are reminders, events and tasks"). Read from what the card already says: a task with a person and a time is a meeting,
 * one with "due …" has a deadline, the rest are plain tasks. It is a label only; the task itself is unchanged. The
 * real typed task (its own time, its own alarm, its own editing) is the next piece of work.
 */
object TaskKinds {
    private val CLOCK = Regex("""\b\d{1,2}:\d{2}\b""")

    fun tag(title: String, meta: String): String {
        val m = meta.trim().lowercase()
        return when {
            m.startsWith("with ") && CLOCK.containsMatchIn(m) -> "MEET"
            m.startsWith("due ") -> "DUE"
            CLOCK.containsMatchIn(m) || CLOCK.containsMatchIn(title) -> "TIMED"
            else -> "TASK"
        }
    }
}
