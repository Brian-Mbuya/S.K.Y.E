package com.jarvis.app.brain

import com.jarvis.app.di.AppContainer
import java.io.PrintWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.IsoFields

/**
 * His months as numbers, for his ECCU exhibition slides (2026-12-03, Brian: "use my data … you've got 3 months of data"):
 * `adb shell dumpsys activity service com.jarvis.app/.watch.WatchLinkService export`. Over USB only, like [Dump], and only
 * counts and sums by day or week: no message words, no names, no M-Pesa codes, no places by coordinates. Each table starts
 * with a line "## name.csv" so the output splits into files.
 */
object Export {
    private const val DAYS = 120L

    suspend fun write(c: AppContainer, out: PrintWriter, now: ZonedDateTime = ZonedDateTime.now()) {
        val zone = now.zone
        val nowMs = now.toInstant().toEpochMilli()
        val since = nowMs - DAYS * 86_400_000L
        val db = c.database
        fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        fun week(ms: Long): String = day(ms).let { "%d-W%02d".format(it.get(IsoFields.WEEK_BASED_YEAR), it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)) }

        // Money by day: what went out, what came in, and how much of it was small buys.
        runCatching {
            val rows = db.ledgerDao().since(since)
            out.println("## daily_money.csv")
            out.println("date,spent_kes,received_kes,payments,small_buys_under_100")
            rows.groupBy { day(it.at) }.toSortedMap().forEach { (d, rs) ->
                val outRows = rs.filter { it.direction == "out" }
                out.println("$d,${outRows.sumOf { it.amountKes }.toLong()},${rs.filter { it.direction == "in" }.sumOf { it.amountKes }.toLong()},${outRows.size},${outRows.count { it.amountKes < 100 }}")
            }
        }

        // The gym: the days he trained and how much of the session he did.
        runCatching {
            out.println("## gym_days.csv")
            out.println("date,workout,exercises,done")
            db.workoutDao().recent(200).filter { runCatching { LocalDate.parse(it.date) }.getOrNull()?.isAfter(now.toLocalDate().minusDays(DAYS)) == true }
                .sortedBy { it.date }
                .forEach { w -> out.println("${w.date},${w.name.replace(',', ' ')},${w.exerciseCount},${w.completed.split(',').count { it.isNotBlank() }}") }
        }

        // Where his days went, in hours by kind of place (home, campus, library, gym …), from the place log.
        runCatching {
            val changes = db.eventDao().ofType(EventType.PLACE_CHANGED, since).filter { it.refId != null }.sortedBy { it.at }
            val hours = sortedMapOf<LocalDate, MutableMap<String, Double>>()
            changes.zipWithNext().forEach { (a, b) ->
                val h = ((b.at - a.at) / 3_600_000.0).coerceAtMost(16.0)
                hours.getOrPut(day(a.at)) { mutableMapOf() }.merge(a.refId!!.uppercase(), h, Double::plus)
            }
            val kinds = hours.values.flatMap { it.keys }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8).map { it.key }
            out.println("## place_hours.csv")
            out.println("date," + kinds.joinToString(",") { it.lowercase() })
            hours.forEach { (d, m) -> out.println("$d," + kinds.joinToString(",") { "%.1f".format(m[it] ?: 0.0) }) }
        }

        // What Skye did each week: lines read, class changes, tasks made and thrown away, offers taken and declined.
        runCatching {
            val events = db.eventDao().since(since)
            out.println("## weekly_skye.csv")
            out.println("week,messages_read,class_changes,tasks_made,tasks_deleted,offers_taken,offers_declined,films_taken,outings_taken,gym_offers_taken,reminders_rung")
            events.groupBy { week(it.at) }.toSortedMap().forEach { (w, es) ->
                fun n(type: String) = es.count { it.type == type }
                val decided = es.filter { it.type == EventType.SUGGESTION_DECIDED }
                fun taken(kind: String?) = decided.count { (kind == null || EventFields.string(it, "kind") == kind) && EventFields.string(it, "decision") == "taken" }
                out.println(
                    "$w,${n(EventType.MESSAGE_READ)},${n(EventType.SCHEDULE_CHANGE)},${n(EventType.TASK_CREATED)},${es.count { it.type == EventType.TASK_SKIPPED && it.outcome == "deleted" }}," +
                        "${taken(null)},${decided.count { EventFields.string(it, "decision") == "declined" }},${taken("film")},${taken("outing")},${taken("gym")},${n(EventType.REMINDER_SHOWN)}",
                )
            }
        }

        // His verdicts on Skye's readings of his messages, by week: right, wrong, not useful.
        runCatching {
            out.println("## weekly_labels.csv")
            out.println("week,right,wrong,not_useful")
            c.labels.labels().filter { it.at >= since }.groupBy { week(it.at) }.toSortedMap().forEach { (w, ls) ->
                out.println("$w,${ls.count { it.verdict == com.jarvis.app.ai.LabelBook.RIGHT }},${ls.count { it.verdict == com.jarvis.app.ai.LabelBook.WRONG }},${ls.count { it.verdict == com.jarvis.app.ai.LabelBook.NOT_USEFUL }}")
            }
        }

        // Sleep, as the phone and watch read it, for the nights the context keeps.
        runCatching {
            val ctx = c.context.build(now)
            out.println("## sleep_nights.csv")
            out.println("date,hours")
            ctx.sleepNights.sortedBy { it.date }.forEach { out.println("${it.date},${"%.2f".format(it.minutes / 60.0)}") }
        }
        out.println("## end")
    }
}
