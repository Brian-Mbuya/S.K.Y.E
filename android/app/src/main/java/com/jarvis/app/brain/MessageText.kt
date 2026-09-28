package com.jarvis.app.brain

/**
 * A message's words as the readers need them (2026-09-28). WhatsApp's notification text
 * carries invisible direction marks and line separators, and a rep's listing pasted from
 * a table loses its spaces: "1:00 PMCOSC 435S303" is "1:00 PM", "COSC 435", "S303".
 * The unit readers match on word boundaries, so glued words made "COSC 435S303" no unit
 * at all and "PMCOSC" no time. This puts the boundaries back, and nothing else.
 */
object MessageText {
    private val SEPARATORS = Regex("""[  \u0085]""")
    private val INVISIBLE = Regex("""[​-‏‪-‮⁠-⁩﻿]""")

    /** "PMCOSC" → "PM COSC": only capitals, so "10 amazing" is never "10 am azing". */
    private val MERIDIEM_GLUED = Regex("""(\d\s?(?:AM|PM|A\.M\.|P\.M\.))(?=[A-Z])""")

    /** "COSC 435S303" → "COSC 435 S303": a unit code's three digits glued to a room. */
    private val UNIT_GLUED = Regex("""\b([A-Za-z]{3,4}\s?-?\s?\d{3})(?=[A-Za-z]{1,5}\s?\d)""")

    fun normalize(text: String): String =
        text.replace(SEPARATORS, "\n")
            .replace(INVISIBLE, " ")
            .replace(' ', ' ')
            .replace(MERIDIEM_GLUED) { it.value + " " }
            .replace(UNIT_GLUED) { it.value + " " }
}
