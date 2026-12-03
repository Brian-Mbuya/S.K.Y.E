package com.jarvis.app.brain

import com.jarvis.app.ai.Advisor
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One task tip for TASKS, from his own coursework and free time (Brian, 2026-11-29: "better task tips"; the coach's old
 * "finish what's carried over" was dropped on 13 Nov as a nag). Said only when something real is at stake: work due within
 * [HORIZON_H] hours, matched to a free stretch that fits it, or a pile of open to-dos. Pure.
 */
object TaskTips {
    const val HORIZON_H = 72L
    const val MIN_BLOCK_MIN = 60L
    const val PILE = 5

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

    fun tip(coursework: List<Coursework>, free: List<Advisor.Window>, openTodos: Int, now: ZonedDateTime): String? {
        val soon =
            coursework.filter { it.due != null }.map { it to it.due!!.atZone(now.zone) }
                .filter { (_, d) -> d.isAfter(now) && d.isBefore(now.plusHours(HORIZON_H)) }
                .minByOrNull { it.second }
        if (soon != null) {
            val (c, due) = soon
            val what = "${c.unit} ${c.label}".trim()
            val window = free.firstOrNull { it.minutes >= MIN_BLOCK_MIN && it.start.isBefore(due) }
            val hours = Duration.between(now, due).toHours()
            return if (window != null) {
                val use = minOf(window.minutes, 120L)
                "$what is due ${due.format(DAY)}. You're free ${window.start.format(CLOCK)}–${window.end.format(CLOCK)}: give it ${use / 60} h ${use % 60} min there, and start with the part you know."
                    .replace(" 0 min", "")
            } else {
                "$what is due in $hours h and there's no free hour before it. Start tonight with 25 minutes, or move something."
            }
        }
        // Only while there is day left to do it in (2026-12-03: "Do 25 minutes … now" at 01:14), and only with a deadline to name.
        if (openTodos >= PILE && now.hour in 7..20 && coursework.any { it.due != null }) return "$openTodos to-dos open. 25 minutes on the one with a deadline; the rest can wait."
        return null
    }
}
