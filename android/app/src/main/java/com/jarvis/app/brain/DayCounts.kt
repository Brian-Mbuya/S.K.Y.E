package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Yesterday in numbers, for the Dell (2026-11-03, the week review: offers taken, plans kept and alarms in class could not be
 * measured, because they live only in the phone's Room and a release build cannot be read over adb). Once a day the
 * phone sends counts, never words: offers made / taken / declined / ignored, planned blocks done / skipped / moved, and
 * alarms rung / rung during a class. They go as a `device` context event of type `day_counts` through the outbox, which
 * the Dell already takes.
 */
object DayCounts {
    private const val PREFS = "jarvis_day_counts"

    data class Counts(
        val offersMade: Int,
        val offersTaken: Int,
        val offersDeclined: Int,
        val blocksDone: Int,
        val blocksSkipped: Int,
        val blocksMoved: Int,
        val alarmsRung: Int,
        val alarmsInClass: Int,
        /** How long HOME took to name a new place, and how sharp the fix was then (medians; null with no arrivals). */
        val placeLagSeconds: Long? = null,
        val placeAccuracyM: Long? = null,
        val arrivals: Int = 0,
    ) {
        val offersIgnored: Int get() = (offersMade - offersTaken - offersDeclined).coerceAtLeast(0)
    }

    /** [day]'s counts from its events; [classes] are that day's class windows (epoch millis). Pure. */
    fun count(events: List<EventRow>, day: LocalDate, zone: ZoneId, classes: List<Pair<Long, Long>>): Counts {
        val on = events.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == day }
        fun of(type: String) = on.filter { it.type == type }
        val decided = of(EventType.SUGGESTION_DECIDED).filter { it.refId != "film" }
        val rung = of(EventType.REMINDER_SHOWN).filter { EventFields.string(it, "mode") != "find" }
        val moves = of(EventType.PLACE_CHANGED)
        fun median(key: String) = moves.mapNotNull { EventFields.long(it, key) }.sorted().let { it.getOrNull(it.size / 2) }
        return Counts(
            placeLagSeconds = median("lag_s"),
            placeAccuracyM = median("accuracy_m"),
            arrivals = moves.size,
            offersMade = of(EventType.INTERVENTION_SHOWN).count { it.refId?.startsWith("suggest:") == true },
            offersTaken = decided.count { it.outcome == OfferLearning.TAKEN },
            offersDeclined = decided.count { it.outcome == OfferLearning.DECLINED },
            blocksDone = of(EventType.BLOCK_JUDGED).count { it.outcome == "seen" } + of(EventType.CHORE_DONE).size,
            blocksSkipped = of(EventType.BLOCK_JUDGED).count { it.outcome == "not_seen" },
            blocksMoved = of(EventType.RHYTHM_ADJUST).count { it.refId?.startsWith("move:") == true && it.outcome == "moved" },
            alarmsRung = rung.size,
            alarmsInClass = rung.count { r -> classes.any { (a, b) -> r.at in a until b } },
        )
    }

    fun features(day: LocalDate, c: Counts): Map<String, Any> =
        listOfNotNull(c.placeLagSeconds?.let { "place_lag_s" to it }, c.placeAccuracyM?.let { "place_accuracy_m" to it }, ("arrivals" to c.arrivals)).toMap<String, Any>() + mapOf(
            "day" to day.toString(),
            "offers_made" to c.offersMade, "offers_taken" to c.offersTaken, "offers_declined" to c.offersDeclined, "offers_ignored" to c.offersIgnored,
            "blocks_done" to c.blocksDone, "blocks_skipped" to c.blocksSkipped, "blocks_moved" to c.blocksMoved,
            "alarms_rung" to c.alarmsRung, "alarms_in_class" to c.alarmsInClass,
        )

    /** Yesterday, once: the day to send now, or null when it went already. */
    fun due(context: Context, now: ZonedDateTime): LocalDate? {
        val yesterday = now.toLocalDate().minusDays(1)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return yesterday.takeIf { p.getString("sent", null) != it.toString() }
    }

    fun sent(context: Context, day: LocalDate) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("sent", day.toString()).apply()
}
