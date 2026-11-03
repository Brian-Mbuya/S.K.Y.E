package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * The day each open task was first seen (2026-11-03, for [Coach]'s "finish what's carried over"). A task row keeps only the
 * last sync's time, so its age is kept here: the day its [EventType.TASK_CREATED] says, else the first day it was seen open.
 */
object TaskAges {
    private const val PREFS = "jarvis_task_ages"

    fun firstSeen(context: Context, tasks: List<CachedTask>, created: List<EventRow>, now: ZonedDateTime): List<Pair<String, LocalDate>> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = now.toLocalDate()
        val made = created.mapNotNull { e -> EventFields.string(e, "title")?.let { it to Instant.ofEpochMilli(e.at).atZone(now.zone).toLocalDate() } }
        val edit = p.edit()
        val out =
            tasks.map { t ->
                val kept = p.getString(t.id, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val said = made.filter { it.first.equals(t.title, ignoreCase = true) }.minOfOrNull { it.second }
                val first = listOfNotNull(kept, said, today).min()
                if (kept != first) edit.putString(t.id, first.toString())
                t.title to first
            }
        // Done or deleted tasks are let go.
        p.all.keys.filter { k -> tasks.none { it.id == k } }.forEach { edit.remove(it) }
        edit.apply()
        return out
    }
}
