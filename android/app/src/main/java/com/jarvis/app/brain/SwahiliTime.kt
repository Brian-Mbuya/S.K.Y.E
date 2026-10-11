package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * Time as his groups write it in Swahili (2026-10-11, Brian: "make sure … they know what real world
 * stuff is"). The day's hours are counted from 06:00, so "saa nane" is 14:00, "saa mbili asubuhi" 08:00
 * and "saa moja usiku" 19:00 — read by the rules, because a model and an English clock both read
 * "saa 8" as 08:00. The cases are shared with the Dell's reader: `shared/world/swahili_time.jsonl`.
 */
object SwahiliTime {
    /** A clock said the Swahili way, and where in the text it was said. */
    data class Found(val time: LocalTime, val range: IntRange)

    private val NUMBERS = mapOf("moja" to 1, "mbili" to 2, "tatu" to 3, "nne" to 4, "tano" to 5, "sita" to 6, "saba" to 7, "nane" to 8, "tisa" to 9, "kumi" to 10)
    private const val NUMBER = """kumi\s+na\s+(?:moja|mbili)|moja|mbili|tatu|nne|tano|sita|saba|nane|tisa|kumi|1[0-2]|[1-9]"""
    private val SAA =
        Regex(
            """(?<![a-z])saa\s+($NUMBER)(?:[:.]([0-5]\d))?(?![\d:])""" +
                """(?:\s*(am|pm|a\.m\.|p\.m\.)(?![a-z]))?""" +
                """(\s+(?:na\s+nusu|na\s+robo|kasoro\s*robo|kasorobo))?""" +
                """(?:\s+(asubuhi|mchana|jioni|usiku|alfajiri))?""",
            RegexOption.IGNORE_CASE,
        )

    /** "kwa saa moja" (for an hour), "baada ya saa mbili" (after two hours): a length of time, not a clock. */
    private val DURATION_BEFORE = Regex("""(?:\bkwa|\bmasaa|\bbaada\s+ya|\bndani\s+ya)\s*$""", RegexOption.IGNORE_CASE)

    private fun number(raw: String): Int? {
        val r = raw.lowercase(Locale.ROOT).split(Regex("""\s+""")).joinToString(" ")
        r.toIntOrNull()?.let { return it }
        if (r.startsWith("kumi na ")) return NUMBERS[r.removePrefix("kumi na ")]?.let { 10 + it }
        return NUMBERS[r]
    }

    /** Whether a 24-hour hour is the part of the day the word names. */
    private fun fits(hour: Int, part: String?): Boolean =
        when (part) {
            "asubuhi" -> hour in 5..11
            "mchana" -> hour in 11..16
            "jioni" -> hour in 15..19
            "usiku" -> hour >= 19 || hour <= 5
            "alfajiri" -> hour in 3..6
            else -> true
        }

    /** The Swahili hour [n] (1–12, counted from 06:00 or 18:00) as a 24-hour hour. */
    private fun to24(n: Int, part: String?): Int {
        val english = if (n <= 6) n + 6 else n - 6
        if (part == "usiku" || part == "alfajiri") return if (english in 7..11) english + 12 else if (english == 12) 0 else english
        return if (english in 7..12) english else english + 12
    }

    /** The first clock said the Swahili way, or null. "saa 8pm" is English hours; "saa 8 asubuhi" is 08:00. */
    fun find(text: String): Found? {
        for (m in SAA.findAll(text)) {
            if (DURATION_BEFORE.containsMatchIn(text.substring(0, m.range.first))) continue
            val n = number(m.groupValues[1]) ?: continue
            if (n !in 1..12) continue
            var minute = m.groupValues[2].ifEmpty { "0" }.toInt()
            val part = m.groupValues[5].lowercase(Locale.ROOT).ifEmpty { null }
            val ampm = m.groupValues[3].lowercase(Locale.ROOT).replace(".", "")
            var hour =
                if (ampm.isNotEmpty()) {
                    n % 12 + if (ampm == "pm") 12 else 0
                } else {
                    val swahili = to24(n, part)
                    if (fits(swahili, part)) swahili else {
                        // "saa 8 asubuhi": 14:00 is not morning, so the English 8 am is meant.
                        val english = n % 12 + if ((part == "jioni" || part == "usiku") && n < 12) 12 else 0
                        if (fits(english, part)) english else swahili
                    }
                }
            when (m.groupValues[4].trim().lowercase(Locale.ROOT).split(Regex("""\s+""")).joinToString(" ")) {
                "na nusu" -> minute += 30
                "na robo" -> minute += 15
                "kasorobo", "kasoro robo" -> minute -= 15
            }
            val total = Math.floorMod(hour * 60 + minute, 24 * 60)
            hour = total / 60
            return Found(LocalTime.of(hour, total % 60), m.range)
        }
        return null
    }

    fun time(text: String): LocalTime? = find(text)?.time

    private val DAYS =
        mapOf(
            "jumatatu" to DayOfWeek.MONDAY,
            "jumanne" to DayOfWeek.TUESDAY,
            "jumatano" to DayOfWeek.WEDNESDAY,
            "alhamisi" to DayOfWeek.THURSDAY,
            "ijumaa" to DayOfWeek.FRIDAY,
            "jumamosi" to DayOfWeek.SATURDAY,
            "jumapili" to DayOfWeek.SUNDAY,
        )

    /** A day said in Swahili (keshokutwa, jana, juzi, Jumatano), from [today]; null otherwise. "kesho"/"leo" are read where the English words are. */
    fun day(text: String, today: LocalDate): LocalDate? = dayAt(text, today)?.first

    /** [day], and where the word was, so a title can leave it out. */
    fun dayAt(text: String, today: LocalDate): Pair<LocalDate, IntRange>? {
        val low = text.lowercase(Locale.ROOT)
        Regex("""\bkeshokutwa\b""").find(low)?.let { return today.plusDays(2) to it.range }
        Regex("""\bjana\b""").find(low)?.let { return today.minusDays(1) to it.range }
        Regex("""\bjuzi\b""").find(low)?.let { return today.minusDays(2) to it.range }
        for ((word, dow) in DAYS) {
            Regex("""\b$word\b""").find(low)?.let { return today.plusDays(((dow.value - today.dayOfWeek.value + 7) % 7).toLong()) to it.range }
        }
        return null
    }
}
