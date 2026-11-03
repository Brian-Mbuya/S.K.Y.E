package com.jarvis.app.brain

import com.jarvis.app.sensors.Geo
import java.util.Locale

/** What the phone's geocoder said about a point: the parts of one address. Plain values, so it is pinned on the JVM. */
data class Geocoded(
    /** The feature: a named place ("Chuka University Library"), a house number, or a plus code. */
    val feature: String? = null,
    val premises: String? = null,
    val thoroughfare: String? = null,
    val subLocality: String? = null,
    val locality: String? = null,
    val admin: String? = null,
    /** The address lines, for words the fields above do not carry. */
    val lines: List<String> = emptyList(),
)

/**
 * Naming a place from the map, not from him (2026-09-29, Brian: "opening google maps and pasting a
 * link is also friction … can't it use maps from the OS to automatically know my location and name
 * … and only add a custom location when not possible").
 *
 * Android's geocoder turns a point into an address — the same map data Google Maps has. A named
 * place ("Chuka University Library", "Naivas Supermarket", "PCEA Chuka Parish") is named and
 * filed by itself: a known kind (library, campus, gym, hostel, town) as that category, anything
 * else under its own name, like the places he names. A bare street or a plus code is not a
 * place: it becomes a one-tap question with the street already written.
 */
object PlaceKinds {
    /** The name to show, the category it files under (null: its own name), and whether it can be saved without asking. */
    data class Guess(val label: String, val category: String?, val confident: Boolean)

    private val PLUS_CODE = Regex("""^[23456789CFGHJMPQRVWX]{4,8}\+[23456789CFGHJMPQRVWX]{2,3}\b""", RegexOption.IGNORE_CASE)
    private val NUMBERISH = Regex("""^[\d\s/,.-]+[a-z]?$""", RegexOption.IGNORE_CASE)

    /** Order matters: a gym called "Iron Temple" is a gym, a library inside a university is the library. */
    private val KINDS: List<Pair<Regex, String>> =
        listOf(
            Regex("""\blibrary\b""") to "LIBRARY",
            Regex("""\b(gym|gymnasium|fitness|health club|crossfit)\b""") to "GYM",
            // A church (2026-10-07): "PCEA Chuka Parish" was filed under its own name, so the weekly
            // Church block (place CHURCH) never matched where he stood. After the gym: "Iron Temple Gym".
            Regex("""\b(church|parish|cathedral|chapel|mosque|masjid|temple|sanctuary|pcea|ack|sda|catholic|aipca|tabernacle|ministries)\b""") to "CHURCH",
            // A hospital, a clinic, a chemist (2026-10-11, World): quiet, and nothing that can wait.
            Regex("""\b(hospital|clinic|dispensary|health cent(?:re|er)|medical cent(?:re|er)|pharmacy|chemist|maternity)\b""") to "HOSPITAL",
            Regex("""\b(hostel|hostels|halls of residence)\b""") to "HOSTEL",
            Regex("""\b(university|college|campus|polytechnic|institute of|school of)\b""") to "CAMPUS",
            // Somewhere to eat; in Kenya a "hotel" is usually a restaurant.
            Regex("""\b(restaurant|cafe|café|cafeteria|canteen|eatery|hotel|kibanda|fast food|pizza|chicken|grill|kitchen|java house|kfc)\b""") to "EATERY",
            // The market is its own kind, inside the town area (PlaceAreas): errands are done there.
            Regex("""\b(market|supermarket|mall|shopping|naivas|quickmart|carrefour|magunas|chandarana|tuskys|shop|duka)\b""") to "MARKET",
            // Where matatus leave from: a journey is starting.
            Regex("""\b(stage|bus park|bus station|matatu|terminus|bus stop)\b""") to "STAGE",
            Regex("""\b(stadium|pitch|sports ground|playing field|football field|sports field|sports complex)\b""") to "FIELD",
            Regex("""\b(cbd|town centre|town center|plaza|arcade|bank)\b""") to "TOWN",
        )

    /**
     * The geocoder's guess, unless it named nothing (a street, the town: "Chuka", 2026-11-03): then the nearest named place
     * on OpenStreetMap, if he is within [near] metres of it, else "near" the closest one, still a question.
     */
    fun withNearby(guess: Guess, pois: List<com.jarvis.app.places.NearbyPlaces.Poi>, near: Int = 60): Guess {
        if (guess.confident || pois.isEmpty()) return guess
        val p = pois.first()
        val kind = kindOfName("${p.name} ${osmKind(p.kind)}")
        return if (p.metres <= near) Guess(p.name.take(40), kind, confident = true) else Guess("near ${p.name}".take(40), null, confident = false)
    }

    /** OSM's tag value said in the words [KINDS] knows ("place_of_worship" → "church", "fitness_centre" → "gym"). */
    private fun osmKind(k: String?): String =
        when (k) {
            "place_of_worship" -> "church"
            "fitness_centre", "sports_centre" -> "gym"
            "university", "college", "school" -> "campus"
            "restaurant", "cafe", "fast_food", "food_court" -> "restaurant"
            "dormitory", "hostel" -> "hostel"
            "hospital", "clinic", "pharmacy", "doctors" -> "clinic"
            "library" -> "library"
            "marketplace", "supermarket" -> "market"
            "bus_station" -> "bus station"
            null -> ""
            else -> k.replace('_', ' ')
        }

    /** The kind a name says ("PCEA_CHUKA_PARISH" → CHURCH), or null when it says none. */
    fun kindOfName(name: String): String? {
        val words = name.replace('_', ' ').lowercase(Locale.ROOT)
        return KINDS.firstOrNull { (re, _) -> re.containsMatchIn(words) }?.second
    }

    fun classify(g: Geocoded): Guess {
        val poi = listOfNotNull(g.premises, g.feature).map { it.trim() }.firstOrNull { isName(it, g) }
        val area = listOfNotNull(g.subLocality, g.locality).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val words = (listOfNotNull(poi) + g.lines).joinToString(" ").lowercase(Locale.ROOT)
        val kind = if (poi != null) KINDS.firstOrNull { (re, _) -> re.containsMatchIn(poi.lowercase(Locale.ROOT)) }?.second else null
        return when {
            // A place with a name: saved by itself, under its kind or its own name.
            poi != null -> Guess(poi.take(40), kind, confident = true)
            // A street, then the area: a question, not a place.
            g.thoroughfare != null && !NUMBERISH.matches(g.thoroughfare.trim()) -> Guess((listOf(g.thoroughfare.trim()) + area.take(1)).joinToString(", ").take(40), kindOfArea(words), confident = false)
            area.isNotEmpty() -> Guess(area.joinToString(", ").take(40), kindOfArea(words), confident = false)
            else -> Guess(g.lines.firstOrNull()?.take(40) ?: "Here", null, confident = false)
        }
    }

    /** Only town shows through a bare address ("… Market Road, Chuka"); the rest need a named place. */
    private fun kindOfArea(words: String): String? = if (Regex("""\b(market|cbd|town centre|stage)\b""").containsMatchIn(words)) "TOWN" else null

    /** A feature that names something: not a number, not a plus code, not just the street or the town again. */
    private fun isName(s: String, g: Geocoded): Boolean =
        s.isNotBlank() &&
            !NUMBERISH.matches(s) &&
            !PLUS_CODE.containsMatchIn(s) &&
            !s.equals(g.thoroughfare, ignoreCase = true) &&
            !s.equals(g.locality, ignoreCase = true) &&
            !s.equals(g.subLocality, ignoreCase = true) &&
            !s.equals(g.admin, ignoreCase = true) &&
            s.length >= 3

    /** Where a named place files: its kind, or its own name (as his own places are). */
    fun placeOf(guess: Guess): String = guess.category ?: MapLinks.category(guess.label)

    // --- staying somewhere: the moment to look it up -----------------------------------------

    /** Where he has been standing still, since when, and whether it was looked up already. */
    data class Anchor(val lat: Double, val lon: Double, val since: Long, val lastAt: Long, val done: Boolean = false)

    /** A stay: sharp fixes within this of the first one. */
    const val STAY_RADIUS_M = 120.0

    /** Long enough to be somewhere, not passing through. */
    const val STAY_MINUTES = 30L

    /** A gap this long without a sharp fix starts the stay over. */
    const val STAY_GAP_MINUTES = 45L

    /** Fold one sharp fix, taken while no known place holds him, into the stay. */
    fun step(anchor: Anchor?, lat: Double, lon: Double, nowMs: Long): Anchor {
        if (anchor == null || nowMs - anchor.lastAt > STAY_GAP_MINUTES * 60_000L) return Anchor(lat, lon, nowMs, nowMs)
        return if (Geo.distanceM(anchor.lat, anchor.lon, lat, lon) <= STAY_RADIUS_M) anchor.copy(lastAt = nowMs) else Anchor(lat, lon, nowMs, nowMs)
    }

    /** Stayed long enough, and not looked up yet. */
    fun dwelt(anchor: Anchor?): Boolean = anchor != null && !anchor.done && anchor.lastAt - anchor.since >= STAY_MINUTES * 60_000L
}
