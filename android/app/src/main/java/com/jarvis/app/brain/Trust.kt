package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.ScheduleChangeRow

/**
 * Acting on what Jarvis is sure of, with an undo (2026-10-08, Brian: "automation … fully optimize
 * my day"). A class change from someone whose every earlier word on his classes he took — three or
 * more accepted, none ignored or undone — is applied at once instead of waiting on a card; he is
 * told it was applied, by whom, and can undo it. One undo (an ignore) and that person is back to
 * cards. Events and assessments always stay cards: they are his to choose.
 */
object Trust {
    /** Accepted class changes from one person before their word is applied by itself. */
    const val MIN_ACCEPTED = 3

    /** How sure the reading itself must be (a unit named in the message, not inferred). */
    const val MIN_CONFIDENCE = 0.75

    private val APPLIES = setOf(ScheduleChange.Kind.MOVED, ScheduleChange.Kind.CANCELLED, ScheduleChange.Kind.VENUE, ScheduleChange.Kind.EXTRA)

    /** [sender]'s record on his classes: (accepted, ignored or undone). */
    fun record(sender: String, rows: List<ScheduleChangeRow>): Pair<Int, Int> {
        val theirs = rows.filter { it.kind != ScheduleChange.Kind.EVENT.name && Consequence.who(it.source).equals(sender, ignoreCase = true) }
        return theirs.count { it.status == ScheduleChangeRow.ACCEPTED } to theirs.count { it.status == ScheduleChangeRow.IGNORED }
    }

    fun trusted(sender: String, rows: List<ScheduleChangeRow>): Boolean {
        if (sender == "someone") return false
        val (accepted, ignored) = record(sender, rows)
        return accepted >= MIN_ACCEPTED && ignored == 0
    }

    /** Whether [change], read as [outcome], is applied without asking. */
    fun applies(change: ScheduleChange, outcome: Consequence.Outcome, rows: List<ScheduleChangeRow>): Boolean =
        change.kind in APPLIES &&
            change.confidence >= MIN_CONFIDENCE &&
            outcome in setOf(Consequence.Outcome.NEW, Consequence.Outcome.SUPERSEDES) &&
            // The class group is where his classes are decided now (2026-11-03, no fixed timetable): a class named
            // there with its unit is on his day at once, with the undo, whoever posted it — until he undoes one of theirs.
            ((Announced.isClassGroup(change.source) && record(Consequence.who(change.source), rows).second == 0) || trusted(Consequence.who(change.source), rows))

    // --- which accepted rows Jarvis applied itself, for the "applied — undo" card ------------------

    private const val PREFS = "jarvis_auto_applied"
    private const val KEEP_MS = 2L * 24 * 60 * 60_000L

    fun markApplied(context: Context, id: Long, nowMs: Long = System.currentTimeMillis()) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(id.toString(), nowMs).apply()

    fun applied(context: Context, nowMs: Long = System.currentTimeMillis()): Set<Long> =
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
                .mapNotNull { (k, v) -> (v as? Long)?.takeIf { nowMs - it <= KEEP_MS }?.let { k.toLongOrNull() } }
                .toSet()
        }.getOrDefault(emptySet())

    fun forget(context: Context, id: Long) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(id.toString()).apply()
}
