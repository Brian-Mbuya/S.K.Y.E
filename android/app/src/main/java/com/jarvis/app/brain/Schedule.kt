package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.TravelRow
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Where a class stands, from the clock, the place and what he said. */
enum class ClassState {
    UPCOMING,
    PREPARE,
    LEAVE_NOW,
    TRAVELLING,
    ARRIVED,
    RUNNING_LATE,
    IN_CLASS,
    MISSED,
    SKIPPED,
    DONE,
}

/**
 * One class today, with the times Jarvis worked out for it (§4): when to
 * start getting ready, when to be out of the door, when he should be there.
 * Nothing here is typed per class — it is the timetable, his own travel
 * history and a margin.
 */
data class ClassEvent(
    /** "class:COSC 434:2026-09-21" — one id for the screen, the notification and the log. */
    val id: String,
    val code: String,
    val venue: String?,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    /** The place category of the venue; every lecture hall is on campus. */
    val destination: String,
    val prepareMinutes: Int,
    val travel: TravelEstimate,
    val marginMinutes: Int,
    /** Where he was when the trip should have begun, if known. */
    val departurePlace: String?,
    val state: ClassState,
) {
    val leaveAt: ZonedDateTime
        get() = start.minusMinutes((travel.minutes + marginMinutes).toLong())

    val prepareAt: ZonedDateTime
        get() = leaveAt.minusMinutes(prepareMinutes.toLong())

    val expectedArrival: ZonedDateTime
        get() = leaveAt.plusMinutes(travel.minutes.toLong())

    /** Live: he should be doing something about it, or is in it. */
    val active: Boolean
        get() = state in ACTIVE

    companion object {
        val ACTIVE = setOf(ClassState.PREPARE, ClassState.LEAVE_NOW, ClassState.TRAVELLING, ClassState.ARRIVED, ClassState.RUNNING_LATE, ClassState.IN_CLASS)
    }
}

/**
 * The timetable, resolved to today and to now (§4, §10).
 *
 * Preparation, travel and margin add up backwards from the start time:
 *
 *     13:00 class, at home, prepare 20, travel 25 (his median), margin 10
 *     → prepare at 12:05, leave by 12:25, expected there 12:50
 *
 * The state is read off the clock and the place. He is TRAVELLING when the
 * place he was leaving from is no longer the place he is at; RUNNING_LATE
 * when it still is, past the margin; ARRIVED when he is on campus before
 * the class; MISSED when it has been running twenty minutes and he is not.
 * "I'm going" and "Skip" from the notification override what the sensors
 * can see. Pure Kotlin: every transition is pinned on the JVM.
 */
object ScheduleEngine {
    const val DEFAULT_PREPARE_MINUTES = 20
    const val MARGIN_MINUTES = 10

    /** Past this many minutes into the class, still away, it is missed rather than late. */
    const val LATE_GRACE_MINUTES = 20L

    /** Places from which there is no trip to make to a lecture. */
    val ON_CAMPUS = setOf("CAMPUS", "LECTURE_HALL", "LIBRARY")

    /** Places a class is left from. */
    val AWAY = setOf("HOME", "HOSTEL", "TOWN", "GYM")

    const val CLASS_DESTINATION = "CAMPUS"

    data class Slot(val code: String, val venue: String?, val start: ZonedDateTime, val end: ZonedDateTime)

    /** Today's classes, in order, in the phone's zone. */
    fun today(slots: List<CachedSlot>, now: ZonedDateTime): List<Slot> =
        slots
            .mapNotNull { slot ->
                val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: now.zone
                val local = now.withZoneSameInstant(zone)
                if (slot.weekday != local.dayOfWeek.value - 1) return@mapNotNull null
                val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: return@mapNotNull null
                val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: start.plusHours(1)
                val day = local.toLocalDate()
                Slot(slot.courseCode, slot.venue, day.atTime(start).atZone(zone).withZoneSameInstant(now.zone), day.atTime(end).atZone(zone).withZoneSameInstant(now.zone))
            }
            .sortedBy { it.start }

    /**
     * The class that matters now: one in progress, else the next one today
     * that has not been given an outcome, with its state. Null on a day
     * with nothing left.
     *
     * @param place where he is now, as a category, or null when unknown.
     * @param placeAt when [place] was last confirmed (epoch millis).
     * @param departurePlace where he was around the prepare time, from the place log.
     * @param responses what he said about each class id: "going" / "skipped".
     */
    fun current(
        slots: List<CachedSlot>,
        now: ZonedDateTime,
        place: String?,
        placeAt: Long?,
        travelHistory: List<TravelRow>,
        responses: Map<String, String> = emptyMap(),
        departurePlaceOf: (Slot) -> String? = { null },
        prepareMinutes: Int = DEFAULT_PREPARE_MINUTES,
        priors: Map<Pair<String, String>, Int> = emptyMap(),
    ): ClassEvent? {
        val classes = today(slots, now)
        for (slot in classes) {
            if (!slot.end.isAfter(now)) continue
            val event = resolve(slot, now, place, placeAt, travelHistory, responses, departurePlaceOf(slot), prepareMinutes, priors)
            // A skipped class is over as far as the day is concerned: the next one is what matters.
            if (event.state == ClassState.SKIPPED) continue
            return event
        }
        return null
    }

    fun resolve(
        slot: Slot,
        now: ZonedDateTime,
        place: String?,
        placeAt: Long?,
        travelHistory: List<TravelRow>,
        responses: Map<String, String>,
        departurePlace: String?,
        prepareMinutes: Int,
        priors: Map<Pair<String, String>, Int> = emptyMap(),
    ): ClassEvent {
        val id = "class:${slot.code}:${slot.start.toLocalDate()}"
        // Where the trip starts: where he was an hour before, else where he is if
        // that is somewhere a class is left from — the library counts, it is on
        // campus (a five-minute walk, not "25 min from library") — else home.
        val from = departurePlace ?: place?.takeIf { it.uppercase() in AWAY || PlaceAreas.onCampus(it) } ?: "HOME"
        val travel = TravelTimeEstimator.estimate(travelHistory, from, CLASS_DESTINATION, slot.start, priors)
        val leaveAt = slot.start.minusMinutes((travel.minutes + MARGIN_MINUTES).toLong())
        val prepareAt = leaveAt.minusMinutes(prepareMinutes.toLong())
        val onCampus = PlaceAreas.onCampus(place)
        val response = responses[id]
        val state =
            when {
                response == "skipped" -> ClassState.SKIPPED
                !now.isBefore(slot.end) -> ClassState.DONE
                !now.isBefore(slot.start) ->
                    when {
                        onCampus || response == "arrived" -> ClassState.IN_CLASS
                        now.isBefore(slot.start.plusMinutes(LATE_GRACE_MINUTES)) -> ClassState.RUNNING_LATE
                        else -> ClassState.MISSED
                    }
                now.isBefore(prepareAt) -> ClassState.UPCOMING
                onCampus -> ClassState.ARRIVED
                response == "going" -> ClassState.TRAVELLING
                now.isBefore(leaveAt) -> ClassState.PREPARE
                left(place, placeAt, from, leaveAt) -> ClassState.TRAVELLING
                now.isBefore(leaveAt.plusMinutes(MARGIN_MINUTES.toLong())) -> ClassState.LEAVE_NOW
                else -> ClassState.RUNNING_LATE
            }
        return ClassEvent(
            id = id,
            code = slot.code,
            venue = slot.venue,
            start = slot.start,
            end = slot.end,
            destination = CLASS_DESTINATION,
            prepareMinutes = prepareMinutes,
            travel = travel,
            marginMinutes = MARGIN_MINUTES,
            departurePlace = from,
            state = state,
        )
    }

    /**
     * Has he left? The place is no longer the one he was leaving from — or
     * the phone lost its place after the leave time, which on a walk with
     * no Wi-Fi is what leaving looks like.
     */
    private fun left(place: String?, placeAt: Long?, from: String, leaveAt: ZonedDateTime): Boolean {
        if (place == null) return placeAt != null && placeAt >= leaveAt.minusMinutes(20).toInstant().toEpochMilli()
        return place.uppercase() != from.uppercase()
    }

    /** When to be out of the door for a class at [start], from [place] (or home), by his travel history. */
    fun leaveAt(start: ZonedDateTime, place: String?, travelHistory: List<TravelRow>, priors: Map<Pair<String, String>, Int> = emptyMap()): ZonedDateTime {
        val from = place?.uppercase()?.takeIf { it in AWAY || PlaceAreas.onCampus(it) } ?: "HOME"
        val travel = TravelTimeEstimator.estimate(travelHistory, from, CLASS_DESTINATION, start, priors)
        return start.minusMinutes((travel.minutes + MARGIN_MINUTES).toLong())
    }

    /** The instants today at which the state can change on its own, for exact alarms. */
    fun ticks(event: ClassEvent?, now: ZonedDateTime): List<ZonedDateTime> {
        if (event == null) return emptyList()
        return listOf(
                event.prepareAt,
                event.leaveAt,
                event.leaveAt.plusMinutes(event.marginMinutes.toLong()),
                event.expectedArrival,
                event.start,
                event.start.plusMinutes(LATE_GRACE_MINUTES),
                event.end,
            )
            .filter { it.isAfter(now) }
    }
}
