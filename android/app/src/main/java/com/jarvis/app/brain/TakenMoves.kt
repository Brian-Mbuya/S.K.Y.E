package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.LocalReminders
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * Moving a taken offer moves everything that holds its time (2026-10-27, device audit D1/D2, audit 2 N3): the pick, its
 * reminder here and on the Dell, and no plan overlay left behind. From the edit sheet or the bar alike, so "move gym to 4pm"
 * and dragging the block end in the same place.
 */
object TakenMoves {
    /** Move the pick shown as [key] on [day] to start at [at]; false when no pick has that key. */
    suspend fun move(container: AppContainer, context: Context, day: LocalDate, key: String, at: ZonedDateTime): Boolean {
        val (old, moved) = DayOptimizer.movePick(context, day, key, at.toInstant().toEpochMilli()) ?: return false
        PlanMoves.forget(context, day, key)
        val now = System.currentTimeMillis()
        val dao = container.database.reminderDao()
        val linked = runCatching { dao.upcoming(now - 60_000L) }.getOrDefault(emptyList()).filter { DayOptimizer.madeFor(it, old.title, old.startMs) }
        for (r in linked) LocalReminders.remove(container, context, r)
        // The reminder follows only when it was there to follow, and only to a time still ahead.
        val title = linked.firstOrNull()?.title
        if (title != null && moved.startMs > now + 60_000L) LocalReminders.add(container, context, title, at)
        EventLog.record(container.database, EventType.RHYTHM_ADJUST, "move:$key", mapOf("to" to at.toLocalTime().toString(), "via" to "pick", "reminders" to linked.size), outcome = "moved")
        return true
    }

    /**
     * After the bar moved a reminder from [fromMs] to [at]: the pick it was made for goes with it, so the day does not show
     * the old block beside the new reminder. Nothing when the reminder was not a taken offer's.
     */
    fun followReminder(context: Context, title: String, fromMs: Long, at: ZonedDateTime) {
        val day = java.time.Instant.ofEpochMilli(fromMs).atZone(at.zone).toLocalDate()
        // A pick belongs to its day; a reminder moved to another day leaves the block where it was.
        if (at.toLocalDate() != day) return
        val words = LocalReminders.displayTitle(title).substringBefore(" · ")
        val pick = DayOptimizer.picks(context, day).firstOrNull { kotlin.math.abs(it.startMs - fromMs) < 60_000L && it.title.equals(words, ignoreCase = true) } ?: return
        val key = DayOptimizer.keyOf(pick)
        DayOptimizer.movePick(context, day, key, at.toInstant().toEpochMilli())
        // Moved by his hand: the late-gym rule leaves it where he put it (as moveBlock does).
        HandMoved.mark(context, day, key)
        PlanMoves.forget(context, day, key)
    }
}
