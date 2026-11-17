package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One record of what Skye did (2026-11-16, Brian: "make Skye seem like one controlling everything", and "a proper way
 * for expression" without a voice). Until now each part acted in its own corner — the planner pinned a task, the class
 * reader applied a change, class mode silenced the phone — and nothing said so in one place, so she read as separate
 * features that happened to share a screen.
 *
 * Every act is one [EventType.SKYE_ACTED] row carrying the sentence she says about it, in the first person, built here
 * from the facts by code (never a model: it cannot invent a time), the sense it came from, and what Undo means for it.
 * His Undo is an [EventType.SKYE_UNDONE] row: the act leaves the list, and it is the plainest label he can give — "that
 * was wrong".
 *
 * Pure: rows in, lines out.
 */
object SkyeLog {
    const val FROM_PLAN = "PLAN"
    const val FROM_MESSAGES = "MESSAGES"
    const val FROM_BODY = "BODY"
    const val FROM_MONEY = "MONEY"
    const val FROM_PLACE = "PLACE"

    /** An act stays her line on HOME this long; after that she is calm again. */
    const val RECENT_MS = 2 * 60 * 60_000L

    data class Entry(
        /** What it was about, stable across re-plans: "plan:<task id>", "change:<row id>". */
        val id: String,
        val at: Long,
        /** "I planned the 434 assignment for 15:00. Due tomorrow." */
        val line: String,
        val from: String,
        /** What Undo does, or null when there is nothing to take back: "plan:<task id>", "change:<row id>". */
        val undo: String? = null,
    ) {
        fun clock(zone: ZoneId): String = Instant.ofEpochMilli(at).atZone(zone).let { "%02d:%02d".format(it.hour, it.minute) }
    }

    // --- her sentences ---------------------------------------------------------------------------------------------

    private fun hm(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)

    private fun sentence(why: String): String =
        why.trim().trimEnd('.').takeIf { it.isNotBlank() }?.let { " " + it.replaceFirstChar { c -> c.uppercase() } + "." }.orEmpty()

    /** A task given a time today. [moved]: it had another slot before (a class was announced over it). */
    fun planned(title: String, start: ZonedDateTime, why: String, moved: Boolean = false): String =
        (if (moved) "I moved $title to ${hm(start)}." else "I planned $title for ${hm(start)}.") + sentence(why)

    /** A class change applied without asking, from someone whose word he has always taken ([Trust]). */
    fun applied(kind: String, unit: String, day: String, time: String?, venue: String?, who: String): String {
        val by = if (who.isBlank() || who == "someone") "The class group said so." else "$who said so."
        return when (kind) {
            "CANCELLED" -> "I took $unit off $day. $by"
            "MOVED" -> "I moved $unit to ${listOfNotNull(time, day).joinToString(" on ")}. $by"
            "VENUE" -> "I changed $unit's room to ${venue ?: "the new one"}. $by"
            else -> "I added $unit on ${listOfNotNull(day, time).joinToString(" at ")}. $by"
        }
    }

    /** Class mode ([com.jarvis.app.notifications.ClassMode]): the ringer is hers to switch, and she says so. */
    const val SILENCED = "I put your phone on vibrate. You're in class."
    const val RINGING = "Your phone rings again. Class is over."

    /** "Cap today" taken: the day's spending limit she worked out, now in force. */
    fun capped(kes: Double): String = "I capped today at KSh ${kes.toInt()}, as you asked. The pace alerts follow it."

    /** "Bed early" taken: tonight's bed pulled forward, wind-down with it. */
    fun bedEarlier(at: java.time.LocalTime): String = "I pulled tonight's bed to %02d:%02d, as you asked. Wind-down moves with it.".format(at.hour, at.minute)

    // --- the list ---------------------------------------------------------------------------------------------------

    /**
     * What she did on [day], newest first. An act undone after it was made is gone; the same thing acted on twice (a
     * task planned, then moved) is its latest line only.
     */
    fun of(rows: List<EventRow>, day: LocalDate, zone: ZoneId): List<Entry> {
        val today = rows.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == day }
        val undoneAt = today.filter { it.type == EventType.SKYE_UNDONE && it.refId != null }.groupBy { it.refId!! }.mapValues { (_, v) -> v.maxOf { it.at } }
        return today
            .filter { it.type == EventType.SKYE_ACTED && it.refId != null }
            .mapNotNull { r ->
                val line = EventFields.string(r, "line")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Entry(r.refId!!, r.at, line, EventFields.string(r, "from") ?: FROM_PLAN, EventFields.string(r, "undo"))
            }
            .filter { e -> (undoneAt[e.id] ?: Long.MIN_VALUE) < e.at }
            .groupBy { it.id }
            .map { (_, v) -> v.maxBy { it.at } }
            .sortedByDescending { it.at }
    }

    /** The act that is still her line on HOME, if she did something in the last two hours. */
    fun recent(entries: List<Entry>, nowMs: Long): Entry? = entries.firstOrNull { nowMs - it.at in 0..RECENT_MS }
}

/**
 * How Skye is, shown on the ring (2026-11-16, the Expression board: "the ring is her face"). Four states he can tell
 * apart at a glance, each one changing what he would do: nothing; glance at what she did; answer her; treat what is
 * next as a guess. Drawn still — a looping ring cost a fifth of a core in September.
 */
enum class SkyeMood {
    /** Nothing needs him and she has done nothing lately. */
    CALM,

    /** She did something in the last two hours ([SkyeLog.recent]): teal. */
    ACTED,

    /** A decision is waiting on him: amber. */
    NEEDS_YOU,

    /** What is next is not confirmed: a dashed violet ring. */
    UNSURE;

    companion object {
        /** A decision outranks an act, an act outranks doubt: the ring says the thing he should look at first. */
        fun of(decisions: Int, pressing: Boolean, actedRecently: Boolean, nextUnconfirmed: Boolean): SkyeMood =
            when {
                pressing || decisions > 0 -> NEEDS_YOU
                actedRecently -> ACTED
                nextUnconfirmed -> UNSURE
                else -> CALM
            }
    }
}
