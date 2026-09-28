package com.jarvis.app.brain

import java.net.URLDecoder
import java.util.Locale

/**
 * A place from Google Maps (2026-09-28: "add new place from maps"). When he shares a
 * place from Maps, Jarvis gets text: usually the place's name, its address, and a link.
 * The link carries the coordinates in one of a few shapes, or it is a short link that has
 * to be followed first ([shortLink]). Nothing here goes to the network.
 */
object MapLinks {
    data class Found(val name: String?, val lat: Double, val lon: Double)

    private const val NUM = """(-?\d{1,3}\.\d{3,})"""
    private val SHAPES =
        listOf(
            // …/@-0.33184,37.64691,17z  (the map's centre)
            Regex("""@$NUM,$NUM"""),
            // …!3d-0.33184!4d37.64691  (the place itself: preferred when both are there)
            Regex("""!3d$NUM!4d$NUM"""),
            // ?q=-0.33184,37.64691   ?ll=…   ?query=…   ?destination=…
            Regex("""[?&](?:q|ll|query|destination|center|daddr)=$NUM(?:,|%2C)\s*$NUM"""),
            // geo:-0.33184,37.64691
            Regex("""geo:$NUM,$NUM"""),
            // plain "-0.33184, 37.64691"
            Regex("""(?<![\d.])$NUM\s*,\s*$NUM(?![\d.])"""),
        )
    private val SHORT = Regex("""https?://(?:maps\.app\.goo\.gl|goo\.gl/maps)/[A-Za-z0-9_-]+""")
    private val URL = Regex("""https?://\S+""")

    /** The coordinates and the name in what Maps shared; null when it holds no position (yet). */
    fun parse(shared: String): Found? {
        val text = runCatching { URLDecoder.decode(shared, "UTF-8") }.getOrDefault(shared)
        // The place's own pin beats the map's centre.
        val hit = SHAPES.drop(1).take(1).firstNotNullOfOrNull { it.find(text) } ?: SHAPES.firstNotNullOfOrNull { it.find(text) } ?: return null
        val lat = hit.groupValues[1].toDoubleOrNull() ?: return null
        val lon = hit.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Found(name(shared), lat, lon)
    }

    /** A maps.app.goo.gl link to follow to where the coordinates are, or null. */
    fun shortLink(shared: String): String? = SHORT.find(shared)?.value

    /**
     * The place's name as Maps shares it: the first line that is not a link or an address
     * fragment ("St. Andrew's Church\nChuka, Kenya\nhttps://…"), or the name inside a
     * /place/ link ("…/place/Chuka+University/@…").
     */
    fun name(shared: String): String? {
        Regex("""/place/([^/@?]+)""").find(shared)?.let { m ->
            val n = runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(m.groupValues[1]).replace('+', ' ').trim()
            if (n.isNotBlank() && !Regex("""^-?\d""").containsMatchIn(n)) return n.take(40)
        }
        return shared.lines().map { it.trim() }.firstOrNull { line -> line.isNotBlank() && !URL.containsMatchIn(line) && !Regex("""^-?\d+\.\d+""").containsMatchIn(line) }?.take(40)
    }

    /** A place he names ("St. Andrew's Church") as the category Jarvis keeps it under ("ST_ANDREWS_CHURCH"). */
    fun category(name: String): String =
        name.uppercase(Locale.ROOT).replace(Regex("""[^A-Z0-9]+"""), "_").trim('_').take(24).ifBlank { "PLACE" }
}
