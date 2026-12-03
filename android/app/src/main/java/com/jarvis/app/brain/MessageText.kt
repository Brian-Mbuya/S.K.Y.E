package com.jarvis.app.brain

/**
 * A message's words as the readers need them (2026-09-28). WhatsApp's notification text
 * carries invisible direction marks and line separators, and a rep's listing pasted from
 * a table loses its spaces: "1:00 PMCOSC 435S303" is "1:00 PM", "COSC 435", "S303".
 * The unit readers match on word boundaries, so glued words made "COSC 435S303" no unit
 * at all and "PMCOSC" no time. This puts the boundaries back, and nothing else.
 */
object MessageText {
    /**
     * A company's sender, not a person (2026-10-14: 216 of JTL's "Your subscription for Daily 500MB" texts on one
     * day were counted as chats for the P4, and read as plans "With JTL · 19:01"). His network, M-Pesa, the banks
     * and the power company by name; otherwise an SMS sender id in capitals ("KPLC", "NCBA") or a short code
     * ("22141"). A contact he saved — "Mum", "lewis.dev", "Davis" — is none of these.
     */
    fun service(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return false
        if (t.lowercase().replace(Regex("""[^a-z0-9]"""), "") in SERVICES) return true
        return (Regex("""^[A-Z0-9][A-Z0-9_-]{1,10}$""").matches(t) && t.any { it.isLetter() }) || Regex("""^\d{3,6}$""").matches(t)
    }

    private val SERVICES =
        setOf(
            "jtl", "faiba", "faiba4g", "safaricom", "safaricomplc", "airtel", "airtelke", "telkom", "mpesa", "fuliza", "mshwari",
            "kplc", "kenyapower", "equity", "equitybank", "kcb", "ncba", "coopbank", "absa", "stanbic", "zuku", "bonga", "dstv",
            "gotv", "tala", "hustlerfund", "ecitizen", "kra", "helb", "nhif", "sha",
        )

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

    // --- what a club's post calls its event (2026-10-08, from his own groups) --------------------

    private val URL = Regex("""https?://\S+|\b\S+\.(?:com|org|net|dev|gle|ly)/\S*""")
    /** A date or a clock in it: "Thurs, 8th Oct, 8PM EAT" is when, not what. */
    private val WHEN = Regex("""(?i)\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)\b|\b\d{1,2}:\d{2}\b|\b\d{1,2}(?:st|nd|rd|th)\b|\b(?:mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\b,""")
    // 🎟 and 👉 too (2026-12-03): "🎟️ Free entry" became the exhibition's name on his Friday.
    private val INFO_LINE =Regex("""^\s*(?:📍|📅|🗓|⏰|🕐|🕒|💰|🔗|📌|☎|📞|💻|🎟|🎫|👉)""")
    private val SYMBOLS = Regex("""[^\p{L}\p{N}\s&'’:!?.,/+()-]""")

    /** Openers that announce rather than name: "HAPPENING THIS SATURDAY", "TONIGHT:", "GDG CHUKA:". */
    private val MARKER =
        Regex(
            """(?i)^(?:happening\s+(?:this|today|tomorrow|tonight)(?:\s+\w+day)?|tonight|today|tomorrow|this\s+\w+day|reminder|weekly\s+\w+\s+alert|team\s+alerts?|alert|update|announcement|gdg\s+chuka|rotaract|calling\s+all\s+\w+|breaking|new)\s*[:!-]*\s*""",
        )

    /** A line or sentence that is never the event's name. */
    private val NOT_A_NAME =
        Regex(
            """(?i)^(?:hi|hello|hey|dear|good\s+\w+|greetings|register|rsvp|join|link|date|time|venue|platform|kindly|please|click|tag|bring|come|why|how|what|when|where|who|have you|ever|want|are you|do you|did you|if you|we are|we're|you|your|this is|here|it'?s|let'?s|for|and|but|so|also|note|nb|ps|\d+[.)])\b|(?:lead|host|hosted by|speaker|facilitator|guest|moderator|by|with)\b\s*:|google\s+meet|zoom|just got|more fun|don'?t|your turn|get ready|for you\b|thanks|thank you|good night|regards|be blessed|see you""" +
                // Labels ("Meeting point: Gate F", "Destination: Mungoni Primary") and reassurance ("Worry not!"), from his groups (2026-10-12).
                """|(?:meeting\s+point|destination|location|dress\s+code|theme|fee|charges|contact|deadline|pick\s*up|assembly\s+point)\s*:|worry\s+not|no\s+worries|guess\s+what|good\s+news|big\s+news|exciting\s+news|attention""",
        )

    /** Shouting words inside a sentence name the thing: "our initiative is ADOPT A TREE". */
    private val LOUD = Regex("""\b([A-Z]{2,}(?:\s+[A-Z]{1,}){1,5})\b""")
    private val NOT_LOUD = setOf("REMINDER", "RSVP", "EAT", "PM", "AM", "GDG", "CHUKA", "UPDATE", "ALERT", "NB", "TONIGHT", "TODAY", "TOMORROW", "ALL")

    /** An event's own noun, with the words naming it: "Cyber Masterclass", "joint GAME NIGHT", "family meeting". */
    private val EVENT_NOUN =
        Regex(
            """(?i)\b((?:[\p{L}\p{N}&'’]+\s+){0,3}?)(game night|masterclass|webinar|hackathon|workshop|bootcamp|meetup|fellowship|installation|career talk|tech talk|study sprint|kickoff|kick-off|induction|training|seminar|conference|summit|mentorship series|family meeting|general meeting|team meeting|prayer meeting)\b""",
        )
    private val FILLER = setOf("a", "an", "the", "our", "this", "that", "weekly", "joint", "another", "with", "for", "to", "of", "in", "at", "on", "back", "us", "we", "are", "is", "will", "have", "be", "and", "your", "next")

    /**
     * The name a club's post gives its event — "Inside the Recruiter's Mind", "Cybersecurity &
     * Networking Kickoff", "Cyber Masterclass" — or null when it gives none worth saying. Read from
     * the first lines: announcers ("HAPPENING THIS SATURDAY", "TONIGHT:"), greetings, questions, hype
     * and the date/venue/link lines are passed over. Styled letters (𝗠𝘁) are read as plain ones.
     */
    fun headline(raw: String): String? {
        val text = java.text.Normalizer.normalize(normalize(raw), java.text.Normalizer.Form.NFKC)
        val lines = text.split('\n').map { it.replace(URL, " ").trim() }.filter { it.isNotBlank() }.take(6)
        // A shared link's preview "🔗 site · tagline | Page Title": the page title after the bar is a name worth reading.
        val linkTitles = lines.filter { it.trimStart().startsWith("🔗") && " | " in it }.map { it.substringAfterLast(" | ").trim() }
        for (l in lines + linkTitles) {
            // "📍 Starwoods Garden", "📅 Tuesday", "⏰ 8 PM": the where and when, never the what.
            if (INFO_LINE.containsMatchIn(l)) continue
            val line = l.replace(SYMBOLS, " ").replace(Regex("""\s+"""), " ").trim()
            for (piece in line.split(Regex("""(?<=[!?])\s+|(?<=[a-z]{2}\.)\s+|\s[–|]\s"""))) {
                var s = piece.trim()
                repeat(3) { s = s.replace(MARKER, "").trim().trimStart(',', ';', '-', ':', ' ') }
                if (s.endsWith("?") || NOT_A_NAME.containsMatchIn(s) || WHEN.containsMatchIn(s)) continue
                s = s.trimEnd('!', '.', ',', ' ')
                if (':' in s) {
                    val left = s.substringBefore(':').trim()
                    s = if (left.split(' ').size >= 2) left else s.replace(Regex("""\s*:\s*"""), ": ")
                }
                s = s.replace(Regex("""(?i)\s+(kicks? off|kicking off|is here|starts?|starting|begins?|is coming|coming to|has arrived|is back)\b.*$"""), "").trim()
                s = s.replace(Regex("""(?i)\s+(today|tonight|tomorrow|this\s+(?:week|weekend|\w+day))$"""), "").trim()
                // "Backend Track Kickoff is (TONIGHT)", "Day 1 of the Build with Google AI".
                s = s.replace(Regex("""(?i)\s+(?:is|are|was|on|at|this)$"""), "").replace(Regex("""(?i)^day\s+\d+\s+of\s+(?:the\s+)?"""), "").trim()
                val words = s.split(' ').filter { it.isNotBlank() }
                val acronym = words.size == 1 && s.length in 3..8 && s == s.uppercase() && s.any { it.isLetter() }
                // A name is written like one — Title Case or capitals — where hype is a sentence ("Mid-week plot sorted!").
                val long = words.filter { w -> w.count { it.isLetter() } > 3 }
                val titled = long.isNotEmpty() && long.count { it.first().isUpperCase() } * 2 >= long.size
                if ((words.size in 2..8 && s.length <= 48 && titled) || acronym) return tidy(s)
            }
        }
        EVENT_NOUN.find(text.replace(URL, " "))?.let { m ->
            val lead = m.groupValues[1].trim().split(Regex("""\s+""")).filter { it.isNotBlank() }.dropWhile { it.lowercase() in FILLER }
            return tidy((lead + m.groupValues[2]).joinToString(" "))
        }
        for (l in lines) {
            if (INFO_LINE.containsMatchIn(l)) continue
            val shout = LOUD.findAll(l).map { it.groupValues[1].trim() }
                .firstOrNull { p -> p.length >= 8 && p.split(Regex("""\s+""")).none { it in NOT_LOUD } }
            if (shout != null) return tidy(shout)
        }
        return null
    }

    /** "TECH TRACKS KICKOFF" → "Tech Tracks Kickoff"; "AI" and mixed case stay as written. */
    private fun tidy(s: String): String {
        if (' ' !in s && s.length <= 8) return s // "RYLA" stays RYLA
        val loud = s.count { it.isUpperCase() } > s.count { it.isLowerCase() }
        val out = if (!loud) s else s.split(' ').joinToString(" ") { w -> if (w.length <= 3 && w.all { !it.isLowerCase() }) w else w.lowercase().replaceFirstChar { it.uppercase() } }
        return out.replaceFirstChar { it.uppercase() }.take(48)
    }
}
