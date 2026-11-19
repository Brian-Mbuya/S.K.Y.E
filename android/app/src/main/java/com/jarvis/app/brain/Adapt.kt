package com.jarvis.app.brain

import java.time.Duration
import java.time.ZonedDateTime

/**
 * Skye reads the day he is actually having and bends the plan to it (2026-11-19, Brian: "right now I'm home, ignored
 * everything in my tasks, instead of trying to adapt to that and offering an indoor activity like a movie … noo, revise this
 * revise that"). Until now a slot he let pass was asked about one by one and the rest of the day stayed as planned.
 *
 * Here the whole afternoon is read at once: how many planned slots went by today with nothing done, where he is and for how
 * long, what he told Skye ("resting", "gaming", "not feeling well"), a short night, the hour. When those say the plan is not
 * the day he is having, Skye eases off: the work that can wait goes to tomorrow's daytime (never deleted), what is due within
 * a day stays with its cost said plainly, and in the evening an indoor thing is offered instead (a film from his list when it
 * is ready). Said once a day, in her words, with Undo. Pure: the same day gives the same reading.
 */
object Adapt {
    /** Slots let pass today before the plan is read as not his day. */
    const val IGNORED_ENOUGH = 2

    /** Home this long in the day counts as "staying in". */
    const val HOME_HOURS = 3L

    /** Work due within this many hours is never eased off. */
    const val KEEP_DUE_HOURS = 24L

    /** A film is offered in these hours only (it must end before his 23:00 target). */
    val FILM_HOURS = 17..21

    enum class Mood { RESTING, GAMING, UNWELL, BUSY, STUDYING, NONE }

    data class Slot(val id: String, val title: String, val start: ZonedDateTime, val end: ZonedDateTime, val study: Boolean, val due: ZonedDateTime? = null)

    data class Inputs(
        val now: ZonedDateTime,
        /** Today's planned slots that ended with nothing done. */
        val passed: List<Slot>,
        /** Today's planned slots still ahead. */
        val ahead: List<Slot>,
        val place: String?,
        val homeSinceMs: Long?,
        val mood: Mood = Mood.NONE,
        val shortNight: Boolean = false,
        /** A film from his list can be offered now. */
        val filmReady: Boolean = false,
    )

    data class Reading(
        /** Slot ids moved off today. */
        val easeOff: List<Slot>,
        /** Slots kept despite it, each with why. */
        val kept: List<Pair<Slot, String>>,
        val offerFilm: Boolean,
        /** Her one line about it, first person. */
        val line: String,
        /** What she read, for the log and the dump. */
        val because: String,
    )

    /** What today says, or null when the plan still fits the day. */
    fun read(i: Inputs): Reading? {
        val hour = i.now.hour
        if (hour < 12 || hour >= 23) return null
        val home = i.place == "HOME" || i.place == "HOSTEL"
        val homeHours = i.homeSinceMs?.let { Duration.ofMillis(i.now.toInstant().toEpochMilli() - it).toHours() } ?: 0L
        val stayingIn = home && homeHours >= HOME_HOURS
        val reasons = mutableListOf<String>()
        if (i.passed.size >= IGNORED_ENOUGH) reasons += "${i.passed.size} planned slots went by"
        if (stayingIn) reasons += "home ${homeHours} h"
        when (i.mood) {
            Mood.RESTING -> reasons += "you said you're resting"
            Mood.GAMING -> reasons += "you said you're gaming"
            Mood.UNWELL -> reasons += "you're not feeling well"
            else -> Unit
        }
        if (i.shortNight) reasons += "short night"
        val notHisDay =
            i.mood == Mood.UNWELL ||
                (i.mood == Mood.RESTING || i.mood == Mood.GAMING) && (i.passed.isNotEmpty() || stayingIn) ||
                i.passed.size >= IGNORED_ENOUGH && (stayingIn || hour >= 17 || i.shortNight)
        if (!notHisDay || i.mood == Mood.STUDYING) return null
        val (keep, ease) = i.ahead.partition { s -> s.due != null && Duration.between(i.now, s.due).toHours() < KEEP_DUE_HOURS }
        // Only work moves: a class, an event or a call is not Skye's to move.
        val moving = ease.filter { it.study }
        val dueSoon = keep.filter { it.study }.map { s -> s to "due ${dueWords(s.due!!, i.now)}" }
        val film = i.filmReady && hour in FILM_HOURS && i.mood != Mood.UNWELL && keep.none { Duration.between(i.now, it.due).toHours() < 12 }
        if (moving.isEmpty() && !film) return null
        val line =
            buildString {
                append(if (i.passed.isNotEmpty()) "Today isn't going to plan, and that's fine. " else "Noted. ")
                if (moving.isNotEmpty()) append("I've moved ${names(moving)} to tomorrow's daytime. ")
                if (dueSoon.isNotEmpty()) append("${names(dueSoon.map { it.first })} stays: ${dueSoon.first().second}. ")
                if (film) append("How about a film tonight instead?")
                else if (i.mood == Mood.UNWELL) append("Rest up; an early night helps.")
            }.trim()
        return Reading(moving, dueSoon, film, line, reasons.joinToString(" · "))
    }

    private fun names(slots: List<Slot>): String {
        val t = slots.map { it.title.substringBefore(" — ").take(28) }.distinct()
        return when (t.size) {
            1 -> t[0]
            2 -> "${t[0]} and ${t[1]}"
            else -> "${t.dropLast(1).joinToString(", ")} and ${t.last()}"
        }
    }

    private fun dueWords(due: ZonedDateTime, now: ZonedDateTime): String {
        val clock = "%02d:%02d".format(due.hour, due.minute)
        return when (due.toLocalDate()) {
            now.toLocalDate() -> "today $clock"
            now.toLocalDate().plusDays(1) -> "tomorrow $clock"
            else -> due.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() } + " " + clock
        }
    }
}
