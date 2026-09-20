package com.jarvis.app.ui

import com.jarvis.app.data.remote.LearningLogDto

/**
 * The day's log, folded for reading.
 *
 * The proactive tick runs every few minutes and logs a decision each time —
 * most of them "nothing worth saying". That is the right thing to record (a
 * quiet day must be visibly a decision, not a crash) and the wrong thing to
 * print twelve times in a row. Consecutive silences fold into one line that
 * says how often he checked and over what span; anything he actually said,
 * or that was answered, stays a line of its own. Pure, so it is tested on the
 * JVM; rows arrive newest first and leave newest first.
 */
sealed interface LogEntry {
    val key: String

    /** A row worth its own line: spoken, answered, or a lone silence. */
    data class One(val row: LearningLogDto) : LogEntry {
        override val key: String
            get() = "log-" + row.id
    }

    /** A run of silences. [firstAt] is the earliest, [lastAt] the latest (ISO). */
    data class Quiet(
        val count: Int,
        val firstAt: String,
        val lastAt: String,
        val gates: Map<String, Int>,
        val ids: List<String>,
    ) : LogEntry {
        override val key: String
            get() = "quiet-" + ids.first()
    }
}

/** Fold consecutive silences. A run of one stays a plain row. */
fun digestLog(rows: List<LearningLogDto>): List<LogEntry> {
    val out = mutableListOf<LogEntry>()
    var run = mutableListOf<LearningLogDto>()

    fun flush() {
        when (run.size) {
            0 -> Unit
            1 -> out += LogEntry.One(run.single())
            else ->
                out +=
                    LogEntry.Quiet(
                        count = run.size,
                        // Newest first: the last of the run is the earliest.
                        firstAt = run.last().at,
                        lastAt = run.first().at,
                        gates = run.groupingBy { it.suppressedBy ?: "quiet" }.eachCount(),
                        ids = run.map { it.id },
                    )
        }
        run = mutableListOf()
    }

    for (row in rows) {
        val silent = !row.spoke && row.response == null && row.withheldAction == null
        if (silent) run += row
        else {
            flush()
            out += LogEntry.One(row)
        }
    }
    flush()
    return out
}

/** The one line for a folded run. Fixed wording; no model writes it. */
fun quietLine(entry: LogEntry.Quiet): String {
    val span =
        if (entry.firstAt == entry.lastAt) logTime(entry.firstAt)
        else "${logTime(entry.firstAt)}–${logTime(entry.lastAt)}"
    val dominant = entry.gates.maxByOrNull { it.value }?.key ?: "no_candidates"
    val why =
        when (dominant) {
            "no_candidates" -> "nothing worth saying"
            "quiet_hours" -> "night, so stayed quiet"
            "cooldown", "repeat_cooldown" -> "had spoken recently"
            "daily_cap" -> "enough for one day"
            "low_confidence" -> "not sure enough to speak"
            "driving" -> "you were moving"
            "do_not_disturb" -> "do not disturb was on"
            else -> dominant.replace('_', ' ')
        }
    return "Checked ${entry.count} times ($span) — $why."
}
