package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Reading a conversation, not a notification (2026-09-23 evening).
 *
 * What the day showed. Silvia wrote "4pm class iko" in EB1/CS/23 — *iko*, "it
 * is on": she was confirming his 16:00, and the screen offered "Reply to
 * EB1/CS/23" in a group only admins can write in. The Rotaract club posted
 * "This Wednesday which is tomorrow … 📍 BSR 302 ⏱ 7:00 PM" (a Tuesday post
 * forwarded on Wednesday) and then "It's today guys" — and Jarvis saw nothing.
 *
 * So a message is read as a line in its conversation: who said it, in which
 * group, after what. Each becomes one [Reading] — a kind and one sentence he
 * can take in at a glance — and the kinds that matter carry what they point
 * at: the class a confirmation confirms, the event an announcement announces.
 * No model: Swahili and Sheng words people actually use, his timetable, and
 * the conversation's last few lines. What the rules cannot place, but that
 * clearly says *something* (a time, a room, a class), is flagged for the
 * Dell's model to read later — never waited on, never trusted with an action.
 *
 * Pure Kotlin, pinned on the JVM.
 */
object MessageReader {
    enum class Kind { NOISE, FYI, ASK, CONFIRM, CHANGE, EVENT, TASK, REMINDER, LISTING }

    /** One message as a line of its conversation. */
    data class Line(val convoTitle: String, val sender: String?, val text: String, val at: Long, val group: Boolean) {
        /** "EB1/CS/23" and "eb1/cs/23 " are one conversation. */
        val convo: String
            get() = convoTitle.trim().lowercase(Locale.ROOT)
    }

    /** What Jarvis made of a line: one kind, one sentence, and what it points at. */
    data class Reading(
        val kind: Kind,
        val summary: String,
        /** "class:COSC 464:2026-09-23" for a confirmation; the event's own id for an event. */
        val ref: String? = null,
        /** An event, as a proposal that can go on the timeline. */
        val event: ScheduleChange? = null,
        /** Says something the rules could not place — worth the Dell model's reading. */
        val askModel: Boolean = false,
    )

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    // --- the notification, as a conversation line ----------------------------------------------

    private val COUNT = Regex("""\s*\(\d+ messages?\)\s*""")
    private val SENDER_IN_TEXT = Regex("""^\s*~?[\s  ]*([^:\n]{1,40}?)\s*:\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
    /**
     * WhatsApp's labels where a name should be: "Mentioned all", "📣 Mentioned you", "⤷ You got a reply",
     * "3 new messages" — with or without the mark before them (2026-10-01: "⤷" and "📣" slipped past, and
     * "⤷ You got a reply" became the sender of every reply to him).
     */
    private val NOT_A_SENDER =
        Regex("""^(?:[↳⤷].*|[^\p{L}\p{N}]*(?:mentioned (?:all|you|your group|everyone)|you got a reply|replied to you|\d+ new messages?))$""", RegexOption.IGNORE_CASE)

    /**
     * One line from what a notification says. WhatsApp titles a group message
     * "EB1/CS/23: Silvia", or "The ROTARACT club … (2 messages): ~ Mel", or
     * "…: Mentioned all" with the sender inside the text ("~ Mel: 📷 First
     * things…"). A direct chat is titled with the person. [conversationTitle],
     * [isGroup] and [sender] come from the notification's MessagingStyle when
     * the app provides one, and win.
     */
    fun line(title: String, text: String, at: Long, conversationTitle: String? = null, isGroup: Boolean? = null, sender: String? = null): Line {
        val cleanTitle = title.replace(COUNT, " ").trim().trimEnd(':').trim()
        var convo = conversationTitle?.replace(COUNT, " ")?.trim()?.takeIf { it.isNotBlank() }
        var who = sender?.let(::cleanName)?.takeIf { it.isNotBlank() && !NOT_A_SENDER.matches(it) }
        var body = text.trim()
        var groupish = isGroup
        if (convo == null) {
            val split = cleanTitle.indexOf(':')
            if (split > 0) {
                convo = cleanTitle.substring(0, split).trim()
                val rest = cleanName(cleanTitle.substring(split + 1))
                if (who == null && rest.isNotBlank() && !NOT_A_SENDER.matches(rest)) who = rest
                if (groupish == null) groupish = true
            } else {
                convo = cleanTitle
            }
        }
        // "~ Mel: First things first…" — the sender inside the text. Only in a group
        // (or WhatsApp's "~" for someone not in his contacts): in a direct chat
        // "Reminder: pay rent" is the message, not a sender.
        val tilde = body.trimStart().startsWith("~")
        SENDER_IN_TEXT.find(body)?.let { m ->
            val name = cleanName(m.groupValues[1])
            // With the sender already known from the title, only its own echo is stripped —
            // "Tomorrow classes: …" is what Silvia said, not who said it.
            val isSender = if (who != null) name.equals(who, ignoreCase = true) else (groupish == true || tilde)
            if (isSender && name.isNotBlank() && !name.contains("http", ignoreCase = true) && name.length <= 30) {
                if (who == null) who = name
                body = m.groupValues[2].trim()
                if (groupish == null) groupish = true
            }
        }
        val group = groupish ?: false
        if (!group && who == null) who = convo
        return Line(convoTitle = convo ?: cleanTitle, sender = who, text = body, at = at, group = group)
    }

    private fun cleanName(raw: String): String = raw.replace(Regex("""[~  ⁨⁩]"""), " ").replace(Regex("""\s+"""), " ").trim()

    // --- noise ------------------------------------------------------------------------------

    private val MEDIA_ONLY = Regex("""^(?:[📷🎥🎤📄🎵🖼️]\s*)?(?:sent an? )?(photo|video|sticker|gif|voice message|audio|document|contact|location|image)s?$""", RegexOption.IGNORE_CASE)
    private val SYSTEM =
        Regex(
            """doing work in the background|checking for new messages|mentioned your group privately|new messages from|missed (voice|video) call|this message was deleted|you were added|joined using this group|changed the group|changed their phone number|is now an admin|left$|security code changed|messages and calls are end-to-end|^sending (?:a )?(?:file|photo|video|document|audio|image)\b|(?:incoming|ongoing) (?:voice|video) call""",
            RegexOption.IGNORE_CASE,
        )
    private val PROMO = Regex("""\*\d{2,4}(\*\d+)*#|\breply with \d\b|\bdial \*|\bbundle\b|\boffer\b|\bpromo""", RegexOption.IGNORE_CASE)

    /** Media with no words, system lines, and the network's promotions: nothing to read. */
    fun isNoise(line: Line): Boolean {
        val t = line.text.trim()
        if (t.isBlank()) return true
        if (MEDIA_ONLY.matches(t)) return true
        if (SYSTEM.containsMatchIn(t)) return true
        // "2 missed voice calls" is WhatsApp's own title over "Osborne & 6 others, COSC 434 GROUP WORK".
        if (SYSTEM.containsMatchIn(line.convoTitle)) return true
        // A short-code sender ("20836", "SAF_Balance") selling bundles is not a conversation.
        val shortcode = line.convoTitle.matches(Regex("""\d{3,6}""")) || line.convoTitle.contains('_')
        return shortcode && PROMO.containsMatchIn(t) || (!line.group && PROMO.containsMatchIn(t) && t.contains('#'))
    }

    // --- is it a question -------------------------------------------------------------------

    private val QUESTION_START = Regex("""^(who|what|when|where|which|why|how|is there|are there|is it|are we|do we|does|did|can|could|will|would|should|anyone|any1|je|nani|lini|wapi|mnaeza|unaeza)\b""")

    /** A question by its punctuation or its first word; Swahili "iko" alone is a statement. */
    fun isQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.endsWith("?")) return true
        return t.length <= 120 && QUESTION_START.containsMatchIn(t.lowercase(Locale.ROOT))
    }

    /**
     * He is spoken to: "@Brian", "Brian," — a group question only needs an answer then. WhatsApp writes a
     * mention as "@⁨Brian⁩", the name between isolate marks; they are dropped first (2026-10-01: every
     * @-mention of him had read as not naming him).
     */
    fun addressesHim(text: String, names: Set<String>): Boolean {
        val low = text.replace(Regex("[⁦-⁩]"), "").lowercase(Locale.ROOT)
        return names.any { n -> n.isNotBlank() && Regex("""(^|[@\s,])${Regex.escape(n.lowercase(Locale.ROOT))}\b""").containsMatchIn(low) }
    }

    // --- confirmations ----------------------------------------------------------------------

    /** "It is on", as class groups say it. */
    private val CONFIRM =
        Regex(
            """\b(iko|ipo|ziko|ziko on|iko on|is on|are on|still on|on as usual|as usual|as scheduled|as planned|confirmed|is confirmed|tuko|kuna (?:class|lecture|darasa|lec)|(?:class|lecture|lec) (?:is )?(?:still )?(?:on|happening|there)|itakuwa|will (?:still )?(?:be )?(?:happening|holding|on)|we (?:are|r) (?:having|meeting))\b""",
        )
    private val NEGATIVE = Regex("""\b(haiko|haziko|hakuna|hapana|no class|no lecture|not on|off today|is off|cancel\w*|postpon\w*|haitakuwa|hatuna|won'?t|will not|isn'?t|not happening)\b""")
    private val CLASS_WORD = Regex("""\b(class|classes|lecture|lec|lesson|darasa|session)\b""")
    private val UNIT = Regex("""\b([a-z]{3,4})\s?-?\s?(\d{3})\b""")

    /**
     * "4pm class iko": the class it confirms — by the unit if named, else by
     * the time against his timetable today (or the next day that has one),
     * else the unit a recent line in the same conversation named. Null when
     * it is not a confirmation, or confirms nothing of his.
     */
    fun confirmation(line: Line, slots: List<CachedSlot>, units: Set<String>, now: ZonedDateTime, history: List<Line> = emptyList()): Reading? {
        val low = line.text.lowercase(Locale.ROOT)
        // "Cosc 451 7am", bare from the rep, at the class's own time, is "it's on" too (2026-10-08).
        // With a time: "COSC 451 notes" is a file, not the class (2026-10-08).
        val bareLine = ClassChanges.bare(low) && UNIT.containsMatchIn(low) && CaptureParser.parse(line.text, now.toLocalDate(), emptySet())?.time != null
        if ((!CONFIRM.containsMatchIn(low) && !bareLine) || NEGATIVE.containsMatchIn(low) || isQuestion(line.text)) return null
        val known = units + slots.map { it.courseCode.uppercase(Locale.ROOT) }
        val unit = unitIn(low, known)
        val parsed = CaptureParser.parse(line.text, now.toLocalDate(), known)
        val time = parsed?.time
        if (unit == null && time == null && !CLASS_WORD.containsMatchIn(low)) return null
        val day = parsed?.date
        val upcoming =
            (0L..2L)
                .flatMap { d -> ScheduleEngine.today(slots, now.plusDays(d)) }
                .filter { it.end.isAfter(now) && (day == null || it.start.toLocalDate() == day) }
        val hit =
            upcoming.firstOrNull { s -> (unit == null || s.code.equals(unit, ignoreCase = true)) && (time == null || s.start.toLocalTime() == time) && (unit != null || time != null) }
                ?: if (unit == null && time == null) {
                    // "Class iko" alone: the unit the conversation was just talking about, else his only class left today.
                    val talked = history.asReversed().filter { now.toInstant().toEpochMilli() - it.at <= 12 * 3_600_000L }.firstNotNullOfOrNull { unitIn(it.text.lowercase(Locale.ROOT), known) }
                    talked?.let { u -> upcoming.firstOrNull { it.code.equals(u, ignoreCase = true) } }
                        ?: upcoming.filter { it.start.toLocalDate() == now.toLocalDate() }.singleOrNull()
                } else null
        hit ?: return null
        val who = line.sender ?: line.convoTitle
        val whenText = if (hit.start.toLocalDate() == now.toLocalDate()) "at ${hit.start.format(CLOCK)}" else "${dayWord(hit.start.toLocalDate(), now.toLocalDate())} at ${hit.start.format(CLOCK)}"
        return Reading(Kind.CONFIRM, "$who: ${hit.code} $whenText is on", ref = "class:${hit.code}:${hit.start.toLocalDate()}")
    }

    // --- events -----------------------------------------------------------------------------

    private val PIN = Regex("""📍\s*([^\n📍⏱⏰🕖]{2,40})""")
    private val ROOM = Regex("""\b((?:srpr|srp|bsl|bsr|lt|lh|elh|msb|csb|lab|hall|room)\s?[a-z]?\d{1,4}[a-z]?)\b""")
    private val PIN_LABEL = Regex("""(?i)^(venue|platform|location|where|place)\s*[:-]\s*""")
    private val ROOM_THEN_WORDS = Regex("""^([A-Za-z]{2,5}\s?[A-Za-z]?\d{1,4}[A-Za-z]?)\s+[A-Z][a-z]""")

    /** "Venue: BSR 302 Come learn, connect…" → "BSR 302": the place, without its label or the next sentence. */
    private fun pinned(raw: String): String {
        val v = raw.trim().replace(PIN_LABEL, "").trim().trimEnd('.', ',')
        return ROOM_THEN_WORDS.find(v)?.groupValues?.get(1) ?: v
    }
    private val EVENT_WORD =
        Regex(
            """\b(meeting|meetup|meet up|fellowship|event|party|games?|game night|kick-?off|kick off|masterclass|sprint|installation|training|workshop|seminar|talk|hangout|vibe|vibing|sociali[sz]\w*|networking|gathering|service|mass|rehearsal|practice|match|tournament|bash|launch|webinar|forum|conference|activity|plot|outreach|dinner|lunch|concert|show|mentorship|bootcamp|hackathon|visit|trip|excursion|tour|pop-?up|clean-?up|retreat|hike|picnic|fundraiser|charity|exhibition|fair)\b""",
        )
    private val WEEKDAY = Regex("""\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday|jumatatu|jumanne|jumatano|alhamisi|ijumaa|jumamosi|jumapili)\b""")
    private val TODAY_WORD = Regex("""\b(today|tonight|leo|this evening|this afternoon|usiku wa leo)\b""")
    private val TOMORROW_WORD = Regex("""\b(tomorrow|kesho)\b""")
    private val DAY_FOLLOW_UP = Regex("""\b(?:it'?s|its|it is|ni)\s+(today|tonight|leo|tomorrow|kesho)\b|^\s*(today|tonight|leo)\b""")

    private val WEEKDAYS =
        mapOf(
            "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
            "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
            "jumatatu" to DayOfWeek.MONDAY, "jumanne" to DayOfWeek.TUESDAY, "jumatano" to DayOfWeek.WEDNESDAY,
            "alhamisi" to DayOfWeek.THURSDAY, "ijumaa" to DayOfWeek.FRIDAY, "jumamosi" to DayOfWeek.SATURDAY, "jumapili" to DayOfWeek.SUNDAY,
        )

    /**
     * An announcement of something happening somewhere at a time — a club
     * meeting, a talk, a match. Not a class of his (those are changes). The
     * day: a date wins, then a weekday, then "today"/"tomorrow"; a forwarded
     * "this Wednesday which is tomorrow" read on the Wednesday is today.
     */
    /** Whether [text] speaks of an event: a meeting, a talk, a party, a session online. */
    fun eventish(text: String): Boolean {
        val low = text.lowercase(Locale.ROOT)
        return EVENT_WORD.containsMatchIn(low) || ONLINE_TEXT.containsMatchIn(low) || text.contains("📍")
    }

    private val ONLINE_TEXT = Regex("""\b(online|virtual|via (?:google )?meet|google meet|zoom|gmeet)\b|meet\.google\.com|zoom\.us""")

    fun event(line: Line, units: Set<String>, now: ZonedDateTime): Reading? {
        val low = line.text.lowercase(Locale.ROOT)
        if (unitIn(low, units.map { it.uppercase(Locale.ROOT) }.toSet()) != null) return null
        if (isQuestion(line.text) && !line.text.contains("📍")) return null
        val parsed = CaptureParser.parse(line.text, now.toLocalDate(), emptySet())
        val time = parsed?.time ?: return null
        val venue =
            PIN.find(line.text)?.groupValues?.get(1)?.let(::pinned)?.takeIf { it.isNotBlank() }
                ?: ROOM.find(low)?.groupValues?.get(1)?.uppercase(Locale.ROOT)?.replace(Regex("""\s+"""), " ")
        if (venue == null && !EVENT_WORD.containsMatchIn(low)) return null
        // Held on a call: no room, no trip ("Tune in online at 8:30 PM").
        val place = venue ?: "Online".takeIf { ONLINE_TEXT.containsMatchIn(low) }
        if (venue == null && !line.group) return null
        val date = eventDay(low, parsed.date, now.toLocalDate()) ?: if (time.isAfter(now.toLocalTime())) now.toLocalDate() else return null
        val start = date.atTime(time).atZone(now.zone)
        if (start.isBefore(now.minusHours(1))) return null
        // The event's own name when the post gives one ("Cyber Masterclass"), else the group's (2026-10-08:
        // every GDG post was "GDG Chuka Main", and one talk posted in five groups was five names).
        val title = MessageText.headline(line.text) ?: shortName(line.convoTitle).ifBlank { EVENT_WORD.find(low)?.value?.replaceFirstChar { it.uppercase() } ?: "Event" }
        val change =
            ScheduleChange(
                kind = ScheduleChange.Kind.EVENT,
                unit = title,
                date = date,
                time = time,
                venue = place,
                source = listOfNotNull(line.convoTitle.take(40), line.sender).joinToString(" · "),
                excerpt = firstSentence(line.text),
                confidence = if (venue != null) 0.75 else 0.6,
            )
        // What it costs, when the post says (2026-10-19, Brian's pack: "Prison Visit" with KSh 350 transport).
        val cost = cost(line.text)
        val summary = "$title · ${dayWord(date, now.toLocalDate())} ${time.format(CLOCK)}" + (place?.let { " · $it" } ?: "") + (cost?.let { " · $it" } ?: "")
        val said = if (cost != null && !change.excerpt.contains(cost.substringAfter("KSh ").substringBefore(' '))) change.copy(excerpt = "${change.excerpt} ($cost)") else change
        return Reading(Kind.EVENT, summary, ref = "event:${line.convo}:$date", event = said)
    }

    private val COST = Regex("""(?i)\b(?:(transport|entry|entrance|ticket|tickets|fee|fare|contribution|charges?)\W{0,3}(?:is\s+|of\s+|:\s*)?)?(?:ksh?s?|kes|sh)\.?\s?(\d[\d,]{1,6})\b""")
    private val COST_FOR = Regex("""(?i)\b(transport|entry|entrance|ticket|fee|fare|contribution)\b""")

    /** "KSh 350 transport", "KSh 200 entry", "KSh 500": the first amount a post names, with what it is for. */
    fun cost(text: String): String? {
        val m = COST.find(text) ?: return null
        val amount = m.groupValues[2].replace(",", "").toIntOrNull()?.takeIf { it in 10..100_000 } ?: return null
        val what = m.groupValues[1].lowercase(Locale.ROOT).ifBlank { null } ?: COST_FOR.find(text)?.value?.lowercase(Locale.ROOT)
        return "KSh $amount" + (what?.let { " $it" } ?: "")
    }

    /** "It's today guys" after an announcement: the day it now says, or null. */
    fun dayFollowUp(line: Line, today: LocalDate): LocalDate? {
        val low = line.text.lowercase(Locale.ROOT)
        val m = DAY_FOLLOW_UP.find(low) ?: return null
        val word = m.groupValues[1].ifBlank { m.groupValues[2] }
        return if (word in setOf("tomorrow", "kesho")) today.plusDays(1) else today
    }

    private fun eventDay(low: String, parsedDate: LocalDate?, today: LocalDate): LocalDate? {
        // An explicit date ("23 Sep", "23/9") beats everything.
        if (parsedDate != null && Regex("""\d""").containsMatchIn(low) && !TOMORROW_WORD.containsMatchIn(low) && !TODAY_WORD.containsMatchIn(low)) return parsedDate
        WEEKDAY.find(low)?.let { m ->
            val dow = WEEKDAYS.getValue(m.value)
            // "This Wednesday", read on Wednesday, is today — whatever "tomorrow" beside it says.
            return today.with(TemporalAdjusters.nextOrSame(dow))
        }
        if (TOMORROW_WORD.containsMatchIn(low)) return today.plusDays(1)
        if (TODAY_WORD.containsMatchIn(low)) return today
        return parsedDate
    }

    /** "The ROTARACT club of Chuka University" → "Rotaract"; "GDG Chuka Main" stays. */
    fun shortName(convoTitle: String): String {
        var t = convoTitle.replace(Regex("""[^\p{L}\p{N}\s/&'-]"""), " ").replace(Regex("""\s+"""), " ").trim()
        t = t.replace(Regex("""^(?i)the\s+"""), "")
        t = t.split(Regex("""(?i)\s+(club|society|association|community|group|chapter|of|at|-|\|)\s+|(?i)\s+(club|society|group)$""")).first().trim()
        if (t.isBlank()) return ""
        val words = t.split(' ')
        val tidy = words.joinToString(" ") { w -> if (w.length > 4 && w == w.uppercase(Locale.ROOT)) w.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() } else w }
        return tidy.take(28)
    }

    // --- is it worth the model's time -------------------------------------------------------

    private val SIGNAL = Regex("""\b(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)|[01]?\d:[0-5]\d|today|tonight|tomorrow|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday|class|lecture|cat|exam|test|assignment|deadline|due|venue|room|meeting|submit|project)\b""")

    /** The line says something time- or class-shaped the rules did not place. */
    fun hasSignal(line: Line): Boolean {
        val low = line.text.lowercase(Locale.ROOT)
        return line.text.length >= 6 && (SIGNAL.containsMatchIn(low) || ROOM.containsMatchIn(low) || line.text.contains("📍"))
    }

    // --- helpers ----------------------------------------------------------------------------

    fun unitIn(low: String, units: Set<String>): String? {
        for (m in UNIT.findAll(low)) {
            val code = "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}"
            if (code in units) return code
        }
        return null
    }

    private fun dayWord(date: LocalDate, today: LocalDate): String =
        when (date) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            else -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        }

    /** The lines that say when and where ("This Wednesday…", "📍 BSR 302", "⏱ 7:00 PM"); else the first two. */
    private fun firstSentence(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
        val telling =
            lines.filter { l ->
                val low = l.lowercase(Locale.ROOT)
                l.contains("📍") || l.contains("⏱") || l.contains("⏰") || WEEKDAY.containsMatchIn(low) || TODAY_WORD.containsMatchIn(low) ||
                    TOMORROW_WORD.containsMatchIn(low) || Regex("""\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)\b""").containsMatchIn(low) || ROOM.containsMatchIn(low)
            }
        return (telling.ifEmpty { lines.take(2) }).take(3).joinToString(" · ").replace(Regex("""\s+"""), " ").take(160)
    }
}
