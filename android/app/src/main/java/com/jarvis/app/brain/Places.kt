package com.jarvis.app.brain

import com.jarvis.app.data.local.PlaceCandidateRow
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Geo
import com.jarvis.app.sensors.Sensors

/** Where the phone is, as a category, and how it knows. */
data class ResolvedPlace(val place: String, val basis: String, val at: Long)

/**
 * A place on the way is not a place he went (2026-10-09: library, then "kings" 14:34, the gym 14:37,
 * campus 14:38, home 14:52, each logged as an arrival; the gym "prediction" and "you have charged at the
 * gym before" came from walking past it). A spot or a network counts once it has held for [DWELL_MS] —
 * "KINGS" came from a Wi-Fi the phone joined in passing — and is dated from when he was first seen there;
 * his word counts at once. Until then he is where he was.
 */
object PlaceDwell {
    const val DWELL_MS = 5 * 60_000L

    /** On a network or among access points he has been at: these do not reach far, and joining one takes a while. */
    const val WIFI_DWELL_MS = 90_000L

    /** A spot, once he has stopped moving: he is not walking past it. */
    const val STILL_DWELL_MS = 2 * 60_000L
    private val AT_ONCE = setOf("you said", "fresh", "history")

    /**
     * How long [basis] must hold before HOME changes (2026-11-04, Brian: "can't we make it more precise and update faster").
     * Five minutes only while he is moving through a spot, or when motion is unknown.
     */
    fun dwellFor(basis: String?, motion: Pair<String, Long>?): Long =
        when {
            // A network he is joined to is quick; access points only seen (a print) hold like a spot (2026-12-01: prints
            // flipped HOME between three nearby places in minutes).
            basis == "wifi" || basis == "wifi+spot" -> WIFI_DWELL_MS
            basis == "print" -> DWELL_MS
            motion?.first == "STATIONARY" -> STILL_DWELL_MS
            else -> DWELL_MS
        }

    /**
     * Moving now, or within five minutes: a sharper fix is worth its battery. A "walking" with no word since counts for half
     * an hour only: a lost "still" transition must not keep GPS on, or stop a place learning, for the rest of the day.
     */
    fun moving(motion: Pair<String, Long>?, nowMs: Long): Boolean {
        val age = nowMs - (motion?.second ?: return false)
        return age < 5 * 60_000L || (motion.first != "STATIONARY" && age < 30 * 60_000L)
    }

    /**
     * Whether the last fix is worth replacing now. Past ±100 m or 8 minutes always; past 2 minutes while he is using the
     * phone or moving; past ±50 m while moving. Still and not looking, it costs nothing.
     */
    fun wantsFix(accuracyM: Int?, atMillis: Long?, nowMs: Long, interactive: Boolean, moving: Boolean): Boolean {
        if (accuracyM == null || atMillis == null) return true
        val age = nowMs - atMillis
        return accuracyM > 100 || age > 8 * 60_000L || ((interactive || moving) && age > 2 * 60_000L) || (moving && accuracyM > 50)
    }

    /** [place] is where he is now (null: in none of his places); [since] when he got there; [pending] a place not yet sure of. */
    data class Step(val place: String?, val since: Long, val pending: Pair<String, Long>?) {
        /** Waiting to be sure of a new place: nothing new is known about where he is. */
        val holding: Boolean get() = pending != null
    }

    fun step(previous: String?, pending: Pair<String, Long>?, resolved: ResolvedPlace?, nowMs: Long, dwellMs: Long = DWELL_MS): Step {
        val place = resolved?.place ?: return Step(null, nowMs, null)
        if (place.equals(previous, ignoreCase = true) || resolved.basis in AT_ONCE) return Step(place, nowMs, null)
        if (pending != null && pending.first == place) {
            return if (nowMs - pending.second >= dwellMs) Step(place, pending.second, null) else Step(previous, nowMs, pending)
        }
        return Step(previous, nowMs, place to nowMs)
    }

    /** The place to show and plan by now: a spot not yet held for [DWELL_MS] shows as the last place. */
    fun shown(resolved: ResolvedPlace?, last: Pair<String, Long>?, pending: Pair<String, Long>?, nowMs: Long, dwellMs: Long = DWELL_MS): ResolvedPlace? {
        val s = step(last?.first, pending, resolved, nowMs, dwellMs)
        return if (s.holding && last != null) ResolvedPlace(last.first, "history", last.second) else resolved
    }
}

/**
 * Places inside places (Brian, 2026-09-23: "Library is in campus"). The
 * library and the lecture halls are *on* campus: being there means no trip to
 * a class, a move between them is a walk across a courtyard rather than a
 * journey, and neither is a separate destination for "leave by".
 */
object PlaceAreas {
    val CAMPUS_PARTS = setOf("CAMPUS", "LECTURE_HALL", "LIBRARY")

    /** The parts of town (2026-10-07): the market is in town, and goes to the Dell as town. */
    val TOWN_PARTS = setOf("TOWN", "MARKET", "STAGE")

    /** The area a place belongs to: CAMPUS for the library and the halls, TOWN for the market, itself otherwise. */
    fun area(place: String?): String? =
        place?.uppercase()?.let {
            when (it) {
                in CAMPUS_PARTS -> "CAMPUS"
                in TOWN_PARTS -> "TOWN"
                else -> it
            }
        }

    fun onCampus(place: String?): Boolean = area(place) == "CAMPUS"

    /** The Dell's closed place vocabulary (app/context/policy.py). A place he named himself goes as UNKNOWN. */
    val DELL_PLACES = setOf("HOME", "CAMPUS", "LECTURE_HALL", "LIBRARY", "HOSTEL", "GYM", "TOWN", "UNKNOWN")

    fun forDell(place: String): String = place.uppercase().let { p -> if (p in TOWN_PARTS) "TOWN" else p.takeIf { it in DELL_PLACES } ?: "UNKNOWN" }

    /**
     * Minutes to walk between two parts of campus while the class venue's own
     * position is not learned yet. It was 5 (2026-09-23 morning); that evening
     * the 16:00 class's "leave now" reached him in the library three minutes
     * before the start — "the locations are way different". Once a venue is
     * learned ([VenueBook]) the map distance replaces this.
     */
    const val ON_CAMPUS_WALK_MINUTES = 10

    /**
     * Walking minutes between two named spots, from the map: a straight line
     * at 70 m a minute, a third again for paths that are not straight, and a
     * couple of minutes to get out of the door. Home to Chuka's main gate
     * (~460 m) is 12 minutes — which is why a learned "47" was wrong.
     */
    fun walkMinutes(distanceM: Double): Int = kotlin.math.ceil(distanceM / 70.0 * 1.3).toInt() + 3

    /**
     * A map prior for every pair of areas both of which have a named spot: the
     * shortest spot-to-spot distance between them, as walking minutes.
     */
    fun priors(spots: List<NamedSpot>, routed: (NamedSpot, NamedSpot) -> Int? = { _, _ -> null }): Map<Pair<String, String>, Int> {
        val out = mutableMapOf<Pair<String, String>, Int>()
        for ((pair, spotPair) in nearestPairs(spots)) {
            val (x, y) = spotPair
            // The map's walking route when it has been asked (2026-10-27, Brian: "stop trying to approximate something
            // that's already in the map"); the straight line until then.
            out[pair] = routed(x, y) ?: walkMinutes(Geo.distanceM(x.lat, x.lon, y.lat, y.lon))
        }
        return out
    }

    /** For each pair of areas with named spots, the two spots nearest each other: the trip the map is asked to route. */
    fun nearestPairs(spots: List<NamedSpot>): Map<Pair<String, String>, Pair<NamedSpot, NamedSpot>> {
        val byArea = spots.groupBy { area(it.place) ?: it.place }
        val out = mutableMapOf<Pair<String, String>, Pair<NamedSpot, NamedSpot>>()
        for ((a, sa) in byArea) for ((b, sb) in byArea) {
            if (a == b) continue
            out[a to b] = sa.flatMap { x -> sb.map { y -> x to y } }.minByOrNull { (x, y) -> Geo.distanceM(x.lat, x.lon, y.lat, y.lon) } ?: continue
        }
        return out
    }
}

/**
 * Where each lecture room actually is, learned from the phone (2026-09-23).
 *
 * "Library is in campus" was true and not enough: the library and SRP B01A
 * are a real walk apart, and Jarvis counted being in the library as having
 * arrived at the 16:00 class — so it said nothing until three minutes before.
 * A room is learned the only honest way: a sharp fix taken while its class is
 * running, from somewhere that is not one of his other places. The centre is
 * the densest cluster of those fixes (a skipped class spent at the canteen is
 * one stray point, not the room). Nothing is typed; nothing is assumed.
 */
object VenueBook {
    /** How sharp a fix must be to say which building he is in. */
    const val LEARN_ACCURACY_M = 50

    /** Fixes within this of each other are one room. */
    const val CLUSTER_M = 80.0

    /** A room's radius once learned. */
    const val RADIUS_M = 90

    /** "SRP B01A", "srp b01a" and "SRPB01A" are one room. */
    fun key(venue: String): String = venue.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /**
     * Whether this fix, taken now, may teach a room's position: a class of
     * his is running there (ten minutes in, ten before the end), the fix is
     * sharp and fresh, and it is not inside a spot he named as somewhere else.
     */
    fun learnable(fix: Sensors.Fix, nowMs: Long, running: Boolean, spots: List<NamedSpot>): Boolean {
        if (!running) return false
        if (fix.accuracyM !in 1..LEARN_ACCURACY_M || nowMs - fix.atMillis > 5 * 60_000L) return false
        val insideOther =
            spots.any { spot ->
                spot.place.uppercase() !in setOf("CAMPUS", "LECTURE_HALL") &&
                    Geo.distanceM(fix.lat, fix.lon, spot.lat, spot.lon) <= spot.radiusM
            }
        return !insideOther
    }

    /** The room's centre: the mean of the largest cluster of its fixes; null until two agree. */
    fun centre(venue: String, fixes: List<Pair<Double, Double>>): NamedSpot? {
        if (fixes.size < 2) return null
        val best =
            fixes
                .map { f -> fixes.filter { g -> Geo.distanceM(f.first, f.second, g.first, g.second) <= CLUSTER_M } }
                .maxByOrNull { it.size } ?: return null
        if (best.size < 2) return null
        return NamedSpot("venue · $venue", best.map { it.first }.average(), best.map { it.second }.average(), RADIUS_M, "LECTURE_HALL")
    }

    /**
     * Walking time to a class from where he is, on campus: from the fix (or
     * the named spot he is at) to the learned room; the flat campus walk
     * until the room is known.
     */
    fun walk(venue: NamedSpot?, fix: Sensors.Fix?, place: String?, spots: List<NamedSpot>, nowMs: Long): TravelEstimate {
        if (venue == null) return TravelEstimate(PlaceAreas.ON_CAMPUS_WALK_MINUTES, 0, "on campus")
        val from =
            fix?.takeIf { it.accuracyM in 1..PlaceResolver.SPOT_ACCURACY_M && nowMs - it.atMillis <= PlaceResolver.FIX_MINUTES * 60_000L }?.let { it.lat to it.lon }
                ?: place?.let { p -> spots.firstOrNull { it.place.equals(p, ignoreCase = true) } }?.let { it.lat to it.lon }
                ?: return TravelEstimate(PlaceAreas.ON_CAMPUS_WALK_MINUTES, 0, "on campus")
        val d = (Geo.distanceM(from.first, from.second, venue.lat, venue.lon) - venue.radiusM / 2.0).coerceAtLeast(0.0)
        return TravelEstimate(PlaceAreas.walkMinutes(d), 0, "map · ${d.toInt()} m to the room")
    }

    /** Is he in the room: a sharp, fresh fix inside the learned spot. Null when it cannot be told. */
    fun inRoom(venue: NamedSpot?, fix: Sensors.Fix?, nowMs: Long): Boolean? {
        if (venue == null || fix == null) return null
        if (fix.accuracyM !in 1..PlaceResolver.SPOT_ACCURACY_M || nowMs - fix.atMillis > PlaceResolver.FIX_MINUTES * 60_000L) return null
        return Geo.distanceM(fix.lat, fix.lon, venue.lat, venue.lon) <= venue.radiusM + fix.accuracyM.coerceAtMost(50)
    }
}

/**
 * The place, by rule (§2), in this order:
 *
 *  1. a Wi-Fi name he has named — refined by a sharp fix inside a spot of
 *     the same area (campus Wi-Fi + a fix in the library = LIBRARY);
 *  2. a spot he has named, by a sharp fix;
 *  3. the last place the phone confirmed, while nothing contradicts it: a
 *     rough fix whose circle still covers that place keeps it (2026-09-23:
 *     sitting in the library, ±2.3 km fixes made the place flicker between
 *     LIBRARY, CAMPUS and nothing — "the location keeps changing in the same
 *     place"); a rough fix that cannot contain it, or a sharp fix outside
 *     every spot, ends it;
 *
 * and nothing asks him to type a location. A network the phone has not
 * seen before becomes a *candidate* once he has stayed on it a while, and
 * one tap names it; until then the fix and the history stand in.
 *
 * Pure Kotlin except for the one call that reads the OS.
 */
object PlaceResolver {
    /**
     * His named spots, and where the phone learned a place from its Wi-Fi (2026-12-02, Brian: "combine both, gps and wifi, gps
     * is obviously more accurate but the internet has the name of the place"): a place a network names (the hostel, the gym)
     * gets its GPS point from the sharp fixes taken there, and from then on GPS can say it too. A spot he named wins.
     */
    fun withLearned(spots: List<NamedSpot>, learned: List<NamedSpot>): List<NamedSpot> =
        spots + learned.filter { l -> spots.none { it.place.equals(l.place, ignoreCase = true) } }

    /**
     * His word, placed (2026-12-02, found on the test phone): "I'm at the gym" saves where the gym is only when a sharp fix
     * is in hand that second, and often none is (the GPS was asleep), so the gym stayed a word. A tick within half an hour of
     * his word, standing still, with a fix taken after it and sharp to [SAID_FIX_M], saves the spot then. Not where one of
     * his spots for that place already covers the point.
     */
    fun saidSpot(said: Pair<String, Long>?, fix: Sensors.Fix?, moving: Boolean, spots: List<NamedSpot>, nowMs: Long): NamedSpot? {
        val (place, saidAt) = said ?: return null
        if (fix == null || moving || nowMs - saidAt !in 0..SAID_TEACH_MS) return null
        if (fix.accuracyM !in 1..SAID_FIX_M || fix.atMillis < saidAt - 2 * 60_000L || nowMs - fix.atMillis > 10 * 60_000L) return null
        if (spots.any { it.place.equals(place, ignoreCase = true) && Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) <= it.radiusM + 50 }) return null
        // Inside another of his places (home, say), the word and the point disagree: keep the word, save no point.
        if (spots.any { !it.place.equals(place, ignoreCase = true) && Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) <= it.radiusM }) return null
        return NamedSpot(label = "${place.lowercase().replace('_', ' ')} · you said", lat = fix.lat, lon = fix.lon, radiusM = 80, place = place)
    }

    const val SAID_TEACH_MS = 30 * 60_000L
    const val SAID_FIX_M = 40

    /** How long a Wi-Fi has to be around before it is worth asking about. */
    const val DWELL_MINUTES = 30L

    /** How long a confirmed place is still believed with no fresh signal. */
    const val HISTORY_MINUTES = 45L

    /** How old a fix may be and still place him. */
    const val FIX_MINUTES = 30L

    /** A fix good enough to say "he is at that building": ±[SPOT_ACCURACY_M] or better, and fresh. */
    const val SPOT_ACCURACY_M = 100

    /**
     * A fix may place him at a spot only if it is fine-grained enough to tell
     * one building from the next. A network fix good to ±2.9 km (Tuesday
     * 16:28) is not evidence of anything a 150 m spot can say.
     */
    fun goodForSpot(fix: Sensors.Fix, now: Long): Boolean =
        fix.accuracyM in 1..SPOT_ACCURACY_M && now - fix.atMillis <= FIX_MINUTES * 60_000L

    /** How long the last place stands on rough evidence alone (a fix that covers it, nothing sharper). */
    const val ROUGH_HOLD_MINUTES = 180L

    /** How long his own word about where he is outranks the phone's guess (2026-09-28: "I arrive late sometimes"). */
    const val SAID_HOLD_MINUTES = 90L

    /** How long home stands once its own network is gone and nothing sharper says where he is. */
    const val OFF_NETWORK_MINUTES = 15L

    /** Networks that stay inside their walls: a home's. A campus or a café's reaches the places around it. */
    val PRIVATE_NETWORKS = setOf("HOME", "HOSTEL")

    fun resolve(
        now: Long,
        wifi: String?,
        wifiPlaces: Map<String, String>,
        fix: Sensors.Fix?,
        spots: List<NamedSpot>,
        lastPlace: Pair<String, Long>?,
        /** Where he said he is, and when. */
        said: Pair<String, Long>? = null,
    ): ResolvedPlace? {
        val fresh = fix != null && now - fix.atMillis <= FIX_MINUTES * 60_000L
        val sharp = fresh && fix!!.accuracyM in 1..SPOT_ACCURACY_M
        // His word stands for a while. It gives way only to a network or a sharp fix that puts him in another area
        // entirely (he said "library" and has since walked home), never to a guess within the same area.
        said?.takeIf { (_, at) -> now - at in 0..SAID_HOLD_MINUTES * 60_000L }?.let { (place, at) ->
            // A public network reaches past its walls (2026-10-10: campus Wi-Fi at the gym overrode "I'm at the gym"):
            // only his home's own network, or a sharp fix in another of his places, outranks his word.
            val byWifi = wifi?.let { wifiPlaces[it] }?.takeIf { it.uppercase() in PRIVATE_NETWORKS }
            val bySpot =
                if (sharp) spots.map { it to Geo.distanceM(fix!!.lat, fix.lon, it.lat, it.lon) }.filter { (sp, d) -> d <= sp.radiusM + fix!!.accuracyM.coerceAtMost(50) }.minByOrNull { it.second }?.first?.place else null
            val elsewhere = listOfNotNull(byWifi, bySpot).firstOrNull { PlaceAreas.area(it) != PlaceAreas.area(place) }
            if (elsewhere == null) return ResolvedPlace(place, "you said", at)
        }
        // The nearest spot a sharp fix falls in — not the first one named. Two
        // spots on one campus (CAMPUS, LIBRARY) overlap; the closer is the one.
        val spotHit =
            if (sharp) {
                val hits =
                    spots
                        .map { it to Geo.distanceM(fix!!.lat, fix.lon, it.lat, it.lon) }
                        .filter { (spot, d) -> d <= spot.radiusM + fix!!.accuracyM.coerceAtMost(50) }
                // A fix inside two of his places, one within the other (the library inside campus), is in the smaller one:
                // the nearest centre is not enough, campus's centre can be nearer than the library's (2026-11-24, 16:18:
                // at the library, the spot said CAMPUS for an hour and a half, and Skye called him free).
                // A place whose centre lies inside another of his places is inside it (his library on campus, both r=150).
                val inner = hits.filter { (sp, d) -> d <= sp.radiusM && hits.any { (o, _) -> o.place != sp.place && Geo.distanceM(sp.lat, sp.lon, o.lat, o.lon) <= o.radiusM } }
                val nearest = inner.minByOrNull { it.second } ?: hits.minByOrNull { it.second }
                // Where he already is holds while the fix cannot tell it from the nearer one: his library and gym are
                // 120 m apart, and a ±50 m fix wandering 70 m made a gym visit out of an afternoon of reading (2026-10-12).
                val stay = lastPlace?.let { (p, _) -> hits.filter { it.first.place.equals(p, ignoreCase = true) }.minByOrNull { it.second } }
                if (stay != null && nearest != null && stay.second - nearest.second < fix!!.accuracyM) stay.first else nearest?.first
            } else null
        wifi?.let { name ->
            wifiPlaces[name]?.let { byWifi ->
                // Campus Wi-Fi covers the whole campus; a sharp fix in the library says which part.
                if (spotHit != null && spotHit.place != byWifi && PlaceAreas.area(spotHit.place) == PlaceAreas.area(byWifi)) {
                    return ResolvedPlace(spotHit.place, "wifi+spot", now)
                }
                // A sharp fix inside another of his places beats a public network that reaches there (2026-10-10: at the
                // gym on campus Wi-Fi the phone said "campus" for half an hour). His home's network is not overruled.
                if (spotHit != null && spotHit.place != byWifi && byWifi.uppercase() !in PRIVATE_NETWORKS) {
                    return ResolvedPlace(spotHit.place, "spot", fix!!.atMillis)
                }
                return ResolvedPlace(byWifi, "wifi", now)
            }
        }
        if (spotHit != null) return ResolvedPlace(spotHit.place, "spot", fix!!.atMillis)
        val (place, at) = lastPlace ?: return null
        val age = now - at
        // A sharp fix in none of his places: he has left the last one.
        if (sharp) return null
        // Home known by its own network (2026-10-29, 17:07: Skye said "home" with him across town on mobile data):
        // on another network he has left; off any network it is believed only briefly.
        val ownNet = place.uppercase() in PRIVATE_NETWORKS && wifiPlaces.values.any { it.equals(place, ignoreCase = true) }
        if (ownNet && wifi != null) return null
        if (fresh && fix!!.accuracyM > SPOT_ACCURACY_M) {
            // A rough fix: keep the last place while its circle still covers it. With no spot to check it against,
            // a rough fix says nothing, so the place lasts only as long as plain history.
            val anchor = spots.filter { it.place.equals(place, ignoreCase = true) }
            val covers = anchor.isEmpty() || anchor.any { Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) <= fix.accuracyM + it.radiusM }
            if (!covers) return null
            val hold = when { ownNet -> OFF_NETWORK_MINUTES; anchor.isEmpty() -> HISTORY_MINUTES; else -> ROUGH_HOLD_MINUTES }
            return if (age <= hold * 60_000L) ResolvedPlace(place, "history", at) else null
        }
        if (age <= (if (ownNet) OFF_NETWORK_MINUTES else HISTORY_MINUTES) * 60_000L) return ResolvedPlace(place, "history", at)
        return null
    }

    /**
     * A Wi-Fi he has not named, seen again: the candidate row to keep. It is
     * worth asking about once it has been around for [DWELL_MINUTES]. The
     * fix is remembered so the spot can be named with it in one tap.
     */
    fun candidate(existing: PlaceCandidateRow?, wifi: String, fix: Sensors.Fix?, now: Long): PlaceCandidateRow {
        val useFix = fix?.takeIf { now - it.atMillis <= FIX_MINUTES * 60_000L && it.accuracyM <= 150 }
        return if (existing == null) {
            PlaceCandidateRow(ssid = wifi, lat = useFix?.lat, lon = useFix?.lon, firstSeenAt = now, lastSeenAt = now, samples = 1, declined = false)
        } else {
            // A gap of a day starts the dwell over: the same café twice is not a home.
            val fresh = now - existing.lastSeenAt > 24 * 60 * 60_000L
            existing.copy(
                lat = useFix?.lat ?: existing.lat,
                lon = useFix?.lon ?: existing.lon,
                firstSeenAt = if (fresh) now else existing.firstSeenAt,
                lastSeenAt = now,
                samples = if (fresh) 1 else existing.samples + 1,
            )
        }
    }

    fun worthAsking(row: PlaceCandidateRow, now: Long): Boolean =
        !row.declined && row.samples >= 2 && row.lastSeenAt - row.firstSeenAt >= DWELL_MINUTES * 60_000L && now - row.lastSeenAt <= 2 * 24 * 60 * 60_000L
}
