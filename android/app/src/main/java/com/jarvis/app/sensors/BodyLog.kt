package com.jarvis.app.sensors

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime

/**
 * What the body sensors said, kept across restarts (2026-10-09): the watch's steps by hour and pulse
 * log (overheard from the oraimo app's sync, gone from memory when the process restarts), the phone's
 * own step counter as it was sampled, the nights the watch staged, and each day's sitting pulse so
 * "unusual" means unusual for him. A few days only; nothing here leaves the phone.
 */
object BodyLog {
    private const val PREFS = "jarvis_body"
    private const val KEEP_DAYS = 14L

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ints(raw: String?, size: Int): IntArray? =
        raw?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == size }?.toIntArray()

    // --- the watch's steps by hour --------------------------------------------------------------

    fun putWatchSteps(context: Context, day: LocalDate, hourly: IntArray) {
        if (hourly.size != 24) return
        prefs(context).edit().putString("ws:$day", hourly.joinToString(",")).apply()
        prune(context, day)
    }

    fun watchSteps(context: Context, day: LocalDate): IntArray? = ints(prefs(context).getString("ws:$day", null), 24)

    // --- the watch's pulse log ------------------------------------------------------------------

    /** A quarter of [day]'s pulse log (72 readings five minutes apart, 0 where none). */
    fun putPulse(context: Context, day: LocalDate, quarter: Int, bpm: IntArray) {
        if (quarter !in 0..3 || bpm.size != 72) return
        val all = pulseArray(context, day) ?: IntArray(288)
        bpm.copyInto(all, quarter * 72)
        prefs(context).edit().putString("pl:$day", all.joinToString(",")).apply()
    }

    private fun pulseArray(context: Context, day: LocalDate): IntArray? = ints(prefs(context).getString("pl:$day", null), 288)

    /**
     * One live reading from the watch, kept in its day's five-minute slot — the higher one when two land in the
     * same slot, so a peak is not lost (2026-10-10: the pulse log held only what oraimo's own sync passed on,
     * and on a day it did not, the gym hour had no pulse at all).
     */
    fun pulseSample(context: Context, atMs: Long, bpm: Int) {
        if (bpm !in 30..230) return
        val at = java.time.Instant.ofEpochMilli(atMs).atZone(java.time.ZoneId.systemDefault())
        val day = at.toLocalDate()
        val all = pulseArray(context, day) ?: IntArray(288)
        val slot = (at.hour * 60 + at.minute) / 5
        all[slot] = maxOf(all[slot], bpm)
        prefs(context).edit().putString("pl:$day", all.joinToString(",")).apply()
    }

    /** [day]'s readings, oldest first, as (minute of the day, bpm). */
    fun pulse(context: Context, day: LocalDate): List<Pair<Int, Int>> =
        pulseArray(context, day)?.withIndex()?.filter { it.value in 30..230 }?.map { it.index * 5 to it.value }.orEmpty()

    // --- the phone's step counter ---------------------------------------------------------------

    /** One reading of the phone's counter (steps since boot). The last two days are kept. */
    fun phoneSample(context: Context, atMs: Long, count: Long) {
        val keepFrom = atMs - 2 * 24 * 60 * 60_000L
        val kept = phoneSamples(context).filter { it.first >= keepFrom } + (atMs to count)
        prefs(context).edit().putString("ps", kept.takeLast(400).joinToString(";") { "${it.first}:${it.second}" }).apply()
    }

    fun phoneSamples(context: Context): List<Pair<Long, Long>> = samples(context, "ps")

    /**
     * One reading of the watch's own live counter (FEE1, steps since its midnight; 2026-10-09 on his watch:
     * 8,340 steps · 6,922 m · 484 kcal while the phone had 4,624). The last two days are kept, read like the
     * phone's: its midnight reset is a drop, and a drop counts as all new steps.
     */
    fun watchSample(context: Context, atMs: Long, count: Long) {
        val keepFrom = atMs - 2 * 24 * 60 * 60_000L
        val kept = samples(context, "wsl").filter { it.first >= keepFrom } + (atMs to count)
        prefs(context).edit().putString("wsl", kept.takeLast(400).joinToString(";") { "${it.first}:${it.second}" }).apply()
    }

    fun watchSamples(context: Context): List<Pair<Long, Long>> = samples(context, "wsl")

    private fun samples(context: Context, key: String): List<Pair<Long, Long>> =
        prefs(context).getString(key, null)?.split(';')?.mapNotNull { s ->
            val (t, c) = s.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            (t.toLongOrNull() ?: return@mapNotNull null) to (c.toLongOrNull() ?: return@mapNotNull null)
        }.orEmpty()

    // --- nights ---------------------------------------------------------------------------------

    fun putNight(context: Context, source: String, night: SleepNight) {
        prefs(context).edit().putString("n:$source:${night.date}", "${night.bed}|${night.wake}|${night.minutes}").apply()
    }

    /** The nights [source] ("watch" or "phone") recorded, oldest first. */
    fun nights(context: Context, source: String): List<SleepNight> =
        prefs(context).all.entries.filter { it.key.startsWith("n:$source:") }.mapNotNull { (k, v) ->
            val date = runCatching { LocalDate.parse(k.substringAfterLast(':')) }.getOrNull() ?: return@mapNotNull null
            val p = (v as? String)?.split('|')?.takeIf { it.size == 3 } ?: return@mapNotNull null
            runCatching { SleepNight(date, LocalTime.parse(p[0]), LocalTime.parse(p[1]), p[2].toInt()) }.getOrNull()
        }.sortedBy { it.date }

    // --- his usual ------------------------------------------------------------------------------

    fun putResting(context: Context, day: LocalDate, bpm: Int) {
        prefs(context).edit().putInt("rest:$day", bpm).apply()
    }

    /** [day]'s sitting pulse, when it was read. */
    fun restingOn(context: Context, day: LocalDate): Int? = prefs(context).getInt("rest:$day", -1).takeIf { it > 0 }

    /** Sitting pulse by day, the days before [before]. */
    fun restingBefore(context: Context, before: LocalDate): List<Int> =
        prefs(context).all.entries.filter { it.key.startsWith("rest:") }.mapNotNull { (k, v) ->
            val d = runCatching { LocalDate.parse(k.removePrefix("rest:")) }.getOrNull() ?: return@mapNotNull null
            (v as? Int)?.takeIf { d.isBefore(before) }
        }

    private fun prune(context: Context, today: LocalDate) {
        val p = prefs(context)
        val old = p.all.keys.filter { k ->
            val date = k.substringAfterLast(':').let { runCatching { LocalDate.parse(it) }.getOrNull() }
            date != null && date.isBefore(today.minusDays(KEEP_DAYS))
        }
        if (old.isNotEmpty()) p.edit().apply { old.forEach { remove(it) } }.apply()
    }
}
