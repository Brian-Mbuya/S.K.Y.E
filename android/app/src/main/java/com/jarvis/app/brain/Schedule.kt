package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Sensors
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
    /** How he actually sets off for classes like this one, learned ([Forecasts.habit]); null until it is. */
    val habit: DepartureHabit? = null,
    /** When he set off for this one (the first TRAVELLING), once he has. */
    val departedAt: Long? = null,
    /** How likely he is to make it, from this unit's own record — a prediction, never a verdict. */
    val attendance: Assessed<Double>? = null,
    /** An event from a chat, not a class on his timetable ([ScheduleEngine.Slot.optional]). */
    val optional: Boolean = false,
) {
    /** The plan: out of the door in time for the trip and the margin. A fact about the clock, not a forecast. */
    val leaveAt: ZonedDateTime
        get() = start.minusMinutes((travel.minutes + marginMinutes).toLong())

    /**
     * How much later than the plan he habitually sets off — the minutes the
     * heads-up comes forward by. The prediction changes when Jarvis speaks,
     * never the leave time itself.
     */
    val slipMinutes: Int
        get() = Forecasts.slipMinutes(habit, travel.minutes, marginMinutes)

    val prepareAt: ZonedDateTime
        get() = leaveAt.minusMinutes((prepareMinutes + slipMinutes).toLong())

    val expectedArrival: ZonedDateTime
        get() = leaveAt.plusMinutes(travel.minutes.toLong())

    /** When he will probably set off, by his habit; null until there is one. */
    val usualDeparture: ZonedDateTime?
        get() = habit?.let { start.minusMinutes(it.leadMinutes.toLong()) }

    /** Setting off at his usual time, how late he would be — null when he would be on time. */
    val lateAtUsualMinutes: Int?
        get() = habit?.let { (travel.minutes - it.leadMinutes).takeIf { late -> late > 0 } }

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
 * when it still is, past the margin; ARRIVED only when he is *in the room*;
 * MISSED when it has been running twenty minutes and he is somewhere else.
 * "I'm going" and "Skip" from the notification override what the sensors
 * can see. Pure Kotlin: every transition is pinned on the JVM.
 *
 * 2026-09-23 evening: on campus is not in the room. In the library at 15:25
 * for a 16:00 class, the old rule read "on campus" as ARRIVED — a silent
 * state — so "get ready" and "leave now" never came and the only word was a
 * late one. Now the room is its own place: learned ([VenueBook]) when he
 * sits in it, otherwise unknown, and the library is never the room.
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

    /** [optional]: an event from a chat, not a class — a heads-up if he is going, never "late" or "missed". */
    data class Slot(val code: String, val venue: String?, val start: ZonedDateTime, val end: ZonedDateTime, val optional: Boolean = false)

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
                Slot(slot.courseCode, slot.venue, day.atTime(start).atZone(zone).withZoneSameInstant(now.zone), day.atTime(end).atZone(zone).withZoneSameInstant(now.zone), optional = slot.id.startsWith("event:"))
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
        /** Learned rooms, by [VenueBook.key]. */
        venues: Map<String, NamedSpot> = emptyMap(),
        fix: Sensors.Fix? = null,
        spots: List<NamedSpot> = emptyList(),
        /** His departure habit for a slot ([Forecasts.habit]); none by default. */
        habitOf: (Slot) -> DepartureHabit? = { null },
        /** When he set off for a class id, once he has. */
        departedAtOf: (String) -> Long? = { null },
        /** How likely he is to make a unit, by code. */
        attendanceOf: (String) -> Assessed<Double>? = { null },
    ): ClassEvent? {
        val classes = today(slots, now)
        var missed: ClassEvent? = null
        for (slot in classes) {
            if (!slot.end.isAfter(now)) continue
            val id = "class:${slot.code}:${slot.start.toLocalDate()}"
            val event =
                resolve(slot, now, place, placeAt, travelHistory, responses, departurePlaceOf(slot), prepareMinutes, priors, venues, fix, spots, habitOf(slot))
                    .copy(departedAt = departedAtOf(id), attendance = attendanceOf(slot.code))
            // A skipped class is over as far as the day is concerned: the next one is what matters.
            if (event.state == ClassState.SKIPPED) continue
            // So is a missed one, while a later class still can be made (2026-09-23: a
            // 13:00–16:00 written off at 13:20 held the stage until 16:00, and the 16:00
            // class could not say "get ready"). With nothing after it, it stays — the outcome.
            if (event.state == ClassState.MISSED) {
                if (missed == null) missed = event
                continue
            }
            return event
        }
        return missed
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
        venues: Map<String, NamedSpot> = emptyMap(),
        fix: Sensors.Fix? = null,
        spots: List<NamedSpot> = emptyList(),
        habit: DepartureHabit? = null,
    ): ClassEvent {
        val id = "class:${slot.code}:${slot.start.toLocalDate()}"
        val nowMs = now.toInstant().toEpochMilli()
        val here = place?.uppercase()
        val room = slot.venue?.let { venues[VenueBook.key(it)] }
        // Where the trip starts: where he was an hour before, else where he is if
        // that is somewhere a class is left from (the library included), else home.
        val from = departurePlace ?: place?.takeIf { it.uppercase() in AWAY || PlaceAreas.onCampus(it) } ?: "HOME"
        // On campus the trip is a walk to the room — by the map once the room is
        // learned, ten minutes until then. From off campus, his own trips.
        // An online class is joined from wherever he is: no trip, no margin, never "missed" for
        // not being in a room (repair notes M4, 2026-10-08).
        val online = remote(slot.code, slot.venue, slot.start, slot.optional)
        val travel =
            if (online) TravelEstimate(0, 0, if (!slot.venue.isNullOrBlank() || REMOTE_WORDS.containsMatchIn(slot.code)) "online" else "no place named")
            else if (PlaceAreas.onCampus(from)) VenueBook.walk(room, fix, from, spots, nowMs)
            else TravelTimeEstimator.estimate(travelHistory, from, CLASS_DESTINATION, slot.start, priors)
        val margin = if (online) 0 else MARGIN_MINUTES
        val leaveAt = slot.start.minusMinutes((travel.minutes + margin).toLong())
        // A habitual late start brings the heads-up forward; the leave time stays the plan.
        val prepareAt = leaveAt.minusMinutes((prepareMinutes + Forecasts.slipMinutes(habit, travel.minutes, MARGIN_MINUTES)).toLong())
        // In the room: a sharp fix inside the learned room, or a lecture hall he named.
        // The library, home, town are never the room; plain campus Wi-Fi may be.
        val inRoom = VenueBook.inRoom(room, fix, nowMs) ?: (here == "LECTURE_HALL")
        val elsewhere = here != null && (here in AWAY || here == "LIBRARY") && !inRoom
        val maybeInRoom = inRoom || (here == "CAMPUS" && room == null)
        val response = responses[id]
        val state =
            when {
                response == "skipped" -> ClassState.SKIPPED
                !now.isBefore(slot.end) -> ClassState.DONE
                online -> if (!now.isBefore(slot.start)) ClassState.IN_CLASS else if (now.isBefore(prepareAt)) ClassState.UPCOMING else ClassState.PREPARE
                !now.isBefore(slot.start) ->
                    when {
                        inRoom || response == "arrived" -> ClassState.IN_CLASS
                        maybeInRoom -> ClassState.IN_CLASS
                        response == "going" && !elsewhere -> ClassState.IN_CLASS
                        now.isBefore(slot.start.plusMinutes(LATE_GRACE_MINUTES)) -> ClassState.RUNNING_LATE
                        else -> ClassState.MISSED
                    }
                now.isBefore(prepareAt) -> ClassState.UPCOMING
                inRoom -> ClassState.ARRIVED
                response == "going" -> ClassState.TRAVELLING
                now.isBefore(leaveAt) -> ClassState.PREPARE
                left(place, placeAt, from, leaveAt) -> ClassState.TRAVELLING
                now.isBefore(leaveAt.plusMinutes(MARGIN_MINUTES.toLong())) -> ClassState.LEAVE_NOW
                else -> ClassState.RUNNING_LATE
            }.let { s ->
                // An event from a chat he has not said he is going to (a club's fellowship, a movie night): never
                // "running late", never "missed" — once it has started without him, it is simply not his (2026-10-09).
                if (!slot.optional || response == "going") s
                else when (s) {
                    ClassState.RUNNING_LATE -> if (now.isBefore(slot.start)) ClassState.LEAVE_NOW else ClassState.SKIPPED
                    ClassState.MISSED -> ClassState.SKIPPED
                    else -> s
                }
            }
        return ClassEvent(
            id = id,
            code = slot.code,
            optional = slot.optional,
            venue = slot.venue,
            start = slot.start,
            end = slot.end,
            destination = CLASS_DESTINATION,
            prepareMinutes = prepareMinutes,
            travel = travel,
            marginMinutes = margin,
            departurePlace = from,
            state = state,
            habit = habit,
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

    private val REMOTE_WORDS = Regex("""\b(online|virtual|zoom|g?meet|google meet|teams|webinar|call|link)\b""", RegexOption.IGNORE_CASE)

    /**
     * A meeting with no room that is held on a screen (2026-11-16: "COSC 482 group meeting" at 22:00, roomless, had him
     * leaving for campus at 21:47). Its own words say so ("virtual debate", "zoom"), or it is a roomless event from a chat
     * set for the night (20:00 to 06:00), when nobody meets on campus. A timetabled class keeps its room and its trip.
     */
    fun remote(title: String, venue: String?, start: ZonedDateTime, optional: Boolean): Boolean {
        if (REMOTE_WORDS.containsMatchIn(title)) return true
        // The room and the night are one rule, kept in one place ([Links.noTrip]).
        return Links.noTrip(venue, start, optional)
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
        // His usual departure, once passed by its scatter, is a moment too (Interventions.usualPassed).
        val usualPassed = event.habit?.let { h -> event.usualDeparture?.plusMinutes(maxOf(5, h.spreadMinutes).toLong()) }
        return listOfNotNull(
                event.prepareAt,
                event.leaveAt,
                event.leaveAt.plusMinutes(event.marginMinutes.toLong()),
                event.expectedArrival,
                event.start,
                event.start.plusMinutes(LATE_GRACE_MINUTES),
                event.end,
                usualPassed,
            )
            .filter { it.isAfter(now) }
            .distinct()
            .sorted()
    }
}
