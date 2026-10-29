package com.jarvis.app.data.sync

/**
 * A Dell with nothing is a reset Dell, not an empty week (2026-10-27: the Windows reinstall lost its database, and the
 * phone's next sync would have replaced his timetable, CATs, tasks and class alarms with nothing). The phone keeps its
 * own copy whenever the Dell answers with none of what the phone holds.
 */
object EmptyDell {
    /** Keep the phone's rows: the Dell sent none and the phone has some. */
    fun keepLocal(serverCount: Int, localCount: Int): Boolean = serverCount == 0 && localCount > 0
}
