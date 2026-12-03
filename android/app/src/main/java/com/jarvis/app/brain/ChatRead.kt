package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Reading a chat the way he would — across its lines (2026-10-01, Brian: "make sure whatsapp reader is
 * top tier coz i really don't want to open whatsapp ever coz i need to check for assignments or tasks,
 * remove the need for that").
 *
 * One message rarely says everything. In COSC 434 GROUP WORK on the night of 30 Sep a meeting was
 * proposed ("Let's have the meeting kesho"), timed ("Around 11am?") and agreed ("That will be cool",
 * "I'll see you all then") across four lines, and no single line held all three. "@Brian kindly help
 * set up the repo" was a job for him. "presentations start next week" was the project's due date. None
 * of it reached him. Each reading here takes the line with the conversation's recent lines.
 *
 * Pure; pinned against his real chats ([ChatReplayTest]).
 */
object ChatRead {
    // --- a clock time, the way a chat writes one ---------------------------------------------------

    private val AMPM = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)(?![a-z])""")
    private val HHMM = Regex("""(?<![\d.:/])([01]?\d|2[0-3])[:.]([0-5]\d)(?![\d.:/])""")
    private val BARE = Regex("""\b(?:at|from|around|about|till|until)\s+(\d{1,2})(?![\d:.])(?!\s*(?:am|pm|%|marks|pages?|people|groups?|members|min|mins|minutes|hours?|days?|weeks?)\b)""")

    /** The hours a bare "at 7" can mean. */
    private val WAKING = LocalTime.of(6, 0)..LocalTime.of(22, 59)

    /**
     * The clock time a chat line means, read as sent at [sentAt]. "9pm" and "13:00" are as written; a
     * bare "at 7", "From 1" or "4:15" is the next such time after it was sent, in waking hours — "4:15"
     * sent in the afternoon is 16:15, where a plain parser reads 04:15. Null when it names none.
     */
    fun clock(text: String, sentAt: LocalDateTime): LocalTime? {
        val low = text.lowercase(Locale.ROOT)
        SwahiliTime.time(low)?.let { return it }
        AMPM.find(low)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h in 1..12 && min in 0..59) {
                val pm = m.groupValues[3].startsWith("p")
                if (pm && h < 12) h += 12
                if (!pm && h == 12) h = 0
                return LocalTime.of(h, min)
            }
        }
        HHMM.find(low)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            return if (h in 1..11) nextOf(h, min, sentAt) else LocalTime.of(h, min)
        }
        BARE.find(low)?.let { m ->
            val h = m.groupValues[1].toInt()
            if (h in 1..12) return nextOf(h, 0, sentAt)
        }
        return null
    }

    private fun nextOf(h: Int, min: Int, sentAt: LocalDateTime): LocalTime {
        val options = if (h == 12) listOf(LocalTime.of(12, min)) else listOf(LocalTime.of(h, min), LocalTime.of(h + 12, min))
        val now = sentAt.toLocalTime()
        return options.firstOrNull { it.isAfter(now) && it in WAKING } ?: options.firstOrNull { it in WAKING } ?: options.first()
    }

    // --- a meeting the chat agreed -----------------------------------------------------------------

    /** How far back a proposal is looked for. */
    const val MEETING_WINDOW_MIN = 120L

    private val MEET = Regex("""\b(meeting|meet|meetup|session|call|discussion|mkutano|tukutane|tuonane|kukutana)\b""")
    private val PLATFORM = Regex("""\b(?:google\s+meet|gmeet)\b|meet\.google\.com\S*""")
    private const val YES_MAX_CHARS = 160
    private val ANNOUNCE =Regex("""\b(reminder|we are meeting|we're meeting|we will meet|we'll meet|meeting (?:is|will be|starts?|at)|meet at)\b""")
    private val AGREE =
        Regex("""(?:^|[\s,.!])(ok|okay|sawa|poa|cool|that works|works|agreed|agree|yes|yeah|yep|yup|sure|fine|perfect|good idea|see you(?: all)?(?: then)?|i'?ll be there|tuonane|it'?s time|done)(?:$|[\s,.!])|[👍👌✅💯]""")
    private val ONLINE = Regex("""\b(online|zoom|google meet|gmeet|teams|virtual)\b|meet\.google\.com|zoom\.us""")
    private val LINK = Regex("""(?:https?://)?(?:meet\.google\.com/[a-z0-9-]+|[\w.-]*zoom\.us/\S+|teams\.microsoft\.com/\S+)""")
    private val DAY_WORD = Regex("""\b(today|tonight|leo|tomorrow|kesho|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    private val WEEKDAYS =
        mapOf(
            "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY,
            "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
        )

    /** A meeting on his timeline: what, when, and where it was agreed. */
    data class Agreed(val title: String, val at: LocalDateTime, val online: Boolean, val link: String?, val basis: String)

    /**
     * A meeting the conversation has settled, as of [line]. Either the line announces one outright with
     * its time ("Reminder we are meeting briefly at 7"), or it completes one: a proposal in the last
     * [MEETING_WINDOW_MIN] minutes, a time said from it on, and a yes after it from anyone — and [line]
     * is that time or that yes, so the meeting is kept once, when it becomes true. Group chats only;
     * never a time already gone.
     */
    fun meeting(line: MessageReader.Line, history: List<MessageReader.Line>, units: Set<String>, now: ZonedDateTime): Agreed? {
        if (!line.group) return null
        val low = line.text.lowercase(Locale.ROOT)
        val sent = sentAt(line, now)
        if (MEET.containsMatchIn(low.replace(PLATFORM, " ")) && ANNOUNCE.containsMatchIn(low) && !MessageReader.isQuestion(line.text)) {
            clock(line.text, sent)?.let { t ->
                val at = dayOf(listOf(line.text), sent.toLocalDate()).atTime(t)
                if (at.isAfter(now.toLocalDateTime())) return agreed(line, listOf(line), units, at)
            }
        }
        val window =
            (history.filter { it.convo == line.convo && it.at <= line.at && line.at - it.at <= MEETING_WINDOW_MIN * 60_000L } + line)
                .distinctBy { it.at to it.text }
                .sortedBy { it.at }
        // "Google Meet" is where, not a proposal to meet (2026-10-08: a club's game-night poster on Meet,
        // then their installation poster with a ✅ in it, became "Rotaract meeting (online)").
        val start = window.indexOfFirst { MEET.containsMatchIn(it.text.lowercase(Locale.ROOT).replace(PLATFORM, " ")) }
        if (start < 0) return null
        val thread = window.drop(start)
        val proposal = thread.first()
        val timed = thread.mapNotNull { l -> clock(l.text, sentAt(l, now))?.let { l to it } }.lastOrNull() ?: return null
        // A yes is a short reply, not a poster that happens to hold a ✅.
        fun yes(l: MessageReader.Line) = l !== proposal && l.text.length <= YES_MAX_CHARS && AGREE.containsMatchIn(" ${l.text.lowercase(Locale.ROOT)} ") && !MessageReader.isQuestion(l.text)
        val saidYes = thread.any(::yes)
        val completes = line === timed.first || yes(line)
        if (!saidYes || !completes) return null
        val at = dayOf(thread.map { it.text }, sentAt(proposal, now).toLocalDate()).atTime(timed.second)
        if (!at.isAfter(now.toLocalDateTime())) return null
        return agreed(line, thread, units, at)
    }

    private fun agreed(line: MessageReader.Line, thread: List<MessageReader.Line>, units: Set<String>, at: LocalDateTime): Agreed {
        val lows = thread.map { it.text.lowercase(Locale.ROOT) }
        val online = lows.any { ONLINE.containsMatchIn(it) }
        val link = lows.firstNotNullOfOrNull { LINK.find(it)?.value }
        val unit = MessageReader.unitIn(line.convoTitle.lowercase(Locale.ROOT).replace(Regex("""([a-z]{3,4})(\d{3})"""), "$1 $2"), units)
            ?: lows.firstNotNullOfOrNull { MessageReader.unitIn(it, units) }
        val name = unit?.let { "$it group meeting" } ?: "${MessageReader.shortName(line.convoTitle).ifBlank { "Group" }} meeting"
        return Agreed(if (online) "$name (online)" else name, at, online, link, "agreed in ${line.convoTitle.take(40)}")
    }

    // --- a plan in a direct chat -------------------------------------------------------------------

    /** A plan someone made with him one-to-one: who, and when. */
    data class Plan(
        val who: String,
        val at: LocalDateTime,
        /** "Run with Stacy", when the chat names what they will do. */
        val title: String? = null,
        /** "if it doesn't rain": what the plan hangs on, as they said it. */
        val condition: String? = null,
        /** The other side said yes to it ([agreedInChat]); a bare time said to him is only a question. */
        val agreed: Boolean = false,
    )

    /** His own lines in a chat ([MessageIntake.MINE]). */
    private const val MINE_SENDER = "You"

    /** How far back a direct chat's proposal is looked for: "kesho 5:30am?" at 07:51, "yeah" at 08:14. */
    const val CHAT_PLAN_WINDOW_MIN = 18 * 60L

    /** "if it doesn't rain", "kama hakutanyesha", "kama haitanyesha", "if no rain". */
    private val NO_RAIN = Regex("""\bif (?:it )?(?:don'?t|doesn'?t|does not|do not|isn'?t|is not|won'?t|will not) rain(?:ing)?\b|\bif no rain\b|\bkama (?:haita|hakuta|hakuna |hai)nyesh?a?\w*|\bkama mvua (?:haita|haina|hai)\w*""")

    /** What two people agree to do together, as an English word for the title. */
    private val DOING =
        linkedMapOf(
            "run" to Regex("""\b(run|runs|running|jog|jogging|kukimbia|tukimbie|morning runs?)\b"""), "walk" to Regex("""\b(walk|walking|tembea|kutembea)\b"""),
            "gym" to Regex("""\b(gym|workout|train|training)\b"""), "breakfast" to Regex("""\b(breakfast|chai|tea)\b"""),
            "lunch" to Regex("""\b(lunch|kula)\b"""), "dinner" to Regex("""\b(dinner|supper)\b"""), "study" to Regex("""\b(study|revise|revision|library|soma|kusoma)\b"""),
            "church" to Regex("""\b(church|kanisa|service)\b"""), "movie" to Regex("""\b(movie|film|cinema)\b"""), "meet" to Regex("""\b(meet|tuonane|tukutane|link up|hang ?out)\b"""),
        )

    /**
     * A plan agreed across a one-to-one chat (2026-11-19, Brian and Stacy): one side names a clock ("…kesho 5:30am?", his
     * own line, kept by [MessageIntake.heardMine]), the other says yes after it ("Yeah. If it dont rain we will run"), maybe
     * with a condition. [line] must be that yes or that clock, so the plan is made once, when it becomes true. The clock is
     * exact code ([clock]); the day is the first day word from the proposal on ("kesho" = tomorrow), else the proposal's day.
     * Never a time already gone or more than a week off; never a unit's chat.
     */
    fun agreedInChat(line: MessageReader.Line, history: List<MessageReader.Line>, units: Set<String>, now: ZonedDateTime): Plan? {
        if (line.group || MessageText.service(line.convoTitle)) return null
        val window =
            (history.filter { it.convo == line.convo && it.at <= line.at && line.at - it.at <= CHAT_PLAN_WINDOW_MIN * 60_000L } + line)
                .distinctBy { it.at to it.text }
                .sortedBy { it.at }
        if (window.any { MessageReader.unitIn(it.text.lowercase(Locale.ROOT), units) != null }) return null
        fun said(l: MessageReader.Line): Boolean {
            val low = l.text.lowercase(Locale.ROOT)
            return AMPM.containsMatchIn(low) || HHMM.containsMatchIn(low) || BARE.containsMatchIn(low) || SwahiliTime.find(low) != null
        }
        val proposalAt = window.indexOfLast(::said)
        if (proposalAt < 0) return null
        val proposal = window[proposalAt]
        val t = clock(proposal.text, sentAt(proposal, now)) ?: SwahiliTime.find(proposal.text.lowercase(Locale.ROOT))?.time ?: return null
        val mine = proposal.sender.equals(MINE_SENDER, true)
        // A yes from the other side, after the clock: a short line with a yes word, not a question.
        fun yes(l: MessageReader.Line) =
            l !== proposal && l.sender.equals(MINE_SENDER, true) != mine && l.text.length <= YES_MAX_CHARS &&
                AGREE.containsMatchIn(" ${l.text.lowercase(Locale.ROOT)} ") && !MessageReader.isQuestion(l.text)
        val after = window.drop(proposalAt)
        val yes = after.lastOrNull(::yes) ?: return null
        if (line !== yes && line !== proposal && !(line.at == yes.at && line.text == yes.text)) return null
        val sent = sentAt(proposal, now)
        val at = dayOf(window.drop((proposalAt - 2).coerceAtLeast(0)).map { it.text }, sent.toLocalDate()).atTime(t)
        if (!at.isAfter(now.toLocalDateTime()) || at.isAfter(now.toLocalDateTime().plusDays(7))) return null
        val who = MessageReader.shortName(line.convoTitle).ifBlank { line.convoTitle }.trim()
        val talk = window.joinToString(" ") { it.text.lowercase(Locale.ROOT) }
        val what = DOING.entries.firstOrNull { it.value.containsMatchIn(talk) }?.key
        val title =
            when (what) {
                null, "meet" -> "Meet $who"
                "run", "walk", "study" -> "${what.replaceFirstChar { it.uppercase() }} with $who"
                "gym" -> "Gym with $who"
                "church" -> "Church with $who"
                "movie" -> "Movie with $who"
                else -> "${what.replaceFirstChar { it.uppercase() }} with $who"
            }
        val condition = if (after.any { NO_RAIN.containsMatchIn(it.text.lowercase(Locale.ROOT)) } || window.any { NO_RAIN.containsMatchIn(it.text.lowercase(Locale.ROOT)) }) "if it doesn't rain" else null
        return Plan(who, at, title, condition, agreed = true)
    }

    /**
     * A time said to him in a direct chat (2026-10-10: Michelle, "Its from 4:00pm" — he had made plans, and the
     * reader filed it as nothing; [meeting] reads group chats only). Only the other side is heard — his own words
     * never reach the phone — so this is a card he answers with one tap, never an act. Not a class (a unit named),
     * an explicit time only ("4pm", "16:00", "at 4"), never one already gone or more than a week off.
     */
    fun plan(line: MessageReader.Line, units: Set<String>, now: ZonedDateTime): Plan? {
        if (line.group || MessageText.service(line.convoTitle)) return null
        val low = line.text.lowercase(Locale.ROOT)
        if (MessageReader.unitIn(low, units) != null) return null
        if (!(AMPM.containsMatchIn(low) || Regex("""\b\d{1,2}:\d{2}\b""").containsMatchIn(low) || BARE.containsMatchIn(low))) return null
        val sent = sentAt(line, now)
        val t = clock(line.text, sent) ?: return null
        val at = dayOf(listOf(line.text), sent.toLocalDate()).atTime(t)
        if (!at.isAfter(now.toLocalDateTime()) || at.isAfter(now.toLocalDateTime().plusDays(7))) return null
        val who = MessageReader.shortName(line.convoTitle).ifBlank { line.sender ?: line.convoTitle }.trim()
        return Plan(who, at)
    }

    /** The day the thread means: the first day word in it, else the day the proposal was made. */
    private fun dayOf(texts: List<String>, base: LocalDate): LocalDate {
        for (t in texts) {
            val word = DAY_WORD.find(t.lowercase(Locale.ROOT))?.value ?: continue
            return when (word) {
                "today", "tonight", "leo" -> base
                "tomorrow", "kesho" -> base.plusDays(1)
                else -> base.with(TemporalAdjusters.nextOrSame(WEEKDAYS.getValue(word)))
            }
        }
        return base
    }

    // --- a job for him ------------------------------------------------------------------------------

    /** A request in so many words: "kindly", "please", "can you", "naomba"… */
    private val ASKING = Regex("""\b(kindly|please|pls|plz|help|can you|could you|would you|will you|unaeza|naomba|saidia|tusaidie|tuguide)\b""")
    /** …or an order straight after his name: "@Brian set up the repo", "Brian, add us". */
    private val ORDER = Regex("""^(set ?up|add|send|share|create|make|fix|check|review|push|upload|guide|post|finish|update|merge|deploy|install|look)\b""")
    /** A deed someone can ask of him in a one-to-one chat. */
    // Asked, in so many words, as the line's opening: "can you call me", "please send", "naomba unitumie". A bank's
    // "please check your balance" or "I went to help my friend" is not (the replay of his 3,901 notifications).
    private val DEED =
        Regex("""^(?:hi|hey|hello|sasa|niaje|babe|bro|sis)?[\s,!.]*(?:(?:can|could|would|will) you (?:please |pls |kindly )?|(?:please|pls|plz|kindly) (?:can you )?)(call|ring|send|bring|pick|buy|come|meet|pay|text|share|forward|lend|remind|book|print)\b|^(?:naomba|tafadhali)?\s*(nipigie|niletee|nitumie|unipigie|uniletee|unitumie)\b""")
    private const val LONG_POST = 240
    private val THANKS =Regex("""^\s*(thanks|thank you|thx|asante)\b""")
    /** WhatsApp wraps a mention in isolate marks: "@⁨Brian⁩". */
    private val ISOLATES = Regex("[⁦-⁩]")
    /** "~ Msoo: …" — a sender left in the words (a line kept before WhatsApp's labels were read right). */
    private val SENDER_PREFIX = Regex("""^\s*~?\s*[^:\n@]{1,40}?:\s+""")

    /**
     * A message that names him and asks something of him ("@Brian kindly help set up the repo and add
     * us as collaborators") — the task, in plain words, with who asked. It has to ask: "kindly",
     * "can you", or an order straight after his name. Thanks are not tasks, and nor is someone telling
     * him what *they* did (2026-10-01: "Thanks @Brian … if I create a ticket …" became "For you").
     */
    fun requestForHim(line: MessageReader.Line, names: Set<String>): String? {
        val text = line.text.replace(ISOLATES, "").replaceFirst(SENDER_PREFIX, "")
        val low = text.lowercase(Locale.ROOT)
        // In a chat with one person, a request is to him whether or not it names him: "Can you call me at 7:50
        // please" (2026-10-12, his corpus: it was only "asked"). It must ask, and ask for a deed.
        val direct = !line.group && DEED.containsMatchIn(low) && !line.convoTitle.equals("You", true) && !line.sender.equals("You", true)
        if (!direct && !MessageReader.addressesHim(text, names)) return null
        if (THANKS.containsMatchIn(low)) return null
        // A bank's notice names him in full and says "please contact customer care": a receipt, not a request (KCB, 09-25).
        if (Regex("""\b(kes|ksh|m-?pesa|transaction|account|customer care|balance)\b""").containsMatchIn(low) && Regex("""\d""").containsMatchIn(low)) return null
        val afterName =
            names.firstNotNullOfOrNull { n -> Regex("""@?\b${Regex.escape(n)}\b[\s,:!.-]*""").find(low)?.let { low.substring(it.range.last + 1) } }.orEmpty()
        if (!direct && !ASKING.containsMatchIn(low) && !ORDER.containsMatchIn(afterName)) return null
        // In a long post, the ask is the line that names him, not the whole post (2026-10-08: the GDG
        // "TEAM ALERTS" schedule named him in one line, "…team up with @Brian to support backend/frontend").
        val about =
            if (text.length <= LONG_POST) text
            else text.split(Regex("""\n+|(?<=[.!?])\s+""")).firstOrNull { MessageReader.addressesHim(it, names) } ?: text
        if (about !== text && !ASKING.containsMatchIn(about.lowercase(Locale.ROOT)) && !Regex("""(?i)\b(to|will|must|should|need|needs)\b""").containsMatchIn(about)) return null
        val ask =
            about
                .replace(Regex("""@\S+"""), " ")
                .replace(Regex("""(?i)\b(${names.joinToString("|") { Regex.escape(it) }})\b,?"""), " ")
                .replace(Regex("""(?i)\b(kindly|please|pls|plz)\b"""), " ")
                .replace(Regex("""[^\p{L}\p{N}\s.,:'&/-]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .trimEnd('.', ',', '!', '?')
        if (ask.length < 6) return null
        val who = line.sender?.trim()?.takeIf { it.isNotBlank() } ?: line.convoTitle
        // "Can you call me at 7:50" from Michelle is "Call Michelle at 7:50".
        val first = who.split(Regex("""\s+""")).firstOrNull()?.trim('~', '@', ' ').orEmpty()
        val said =
            if (direct && first.length >= 2) ask.replace(Regex("""(?i)^(?:can|could|would|will) you\s+"""), "").replace(Regex("""(?i)\bme\b"""), first) else ask
        // The ask itself, not the whole message: the sentence that asks, cut at a word, and who asked always kept
        // (2026-10-13, his list: "Hi ... I'm finding out that we are supposed to run a set up file and there's also
        // something about node.js Can" — the ask and the asker were both cut off by the length limit).
        val sentences = said.split(Regex("""(?<=[.?!])\s+|\s*\.\.\.+\s*|\n+""")).map { it.trim() }.filter { it.length >= 4 }
        val asking = sentences.lastOrNull { ASKING.containsMatchIn(it.lowercase(Locale.ROOT)) || DEED.containsMatchIn(it.lowercase(Locale.ROOT)) } ?: said
        val short = if (asking.length <= 100) asking else asking.take(100).substringBeforeLast(' ') + "…"
        return "${short.trimEnd('.', ',', ' ').replaceFirstChar { it.uppercase() }} — ${who.take(28)}"
    }

    // --- when coursework is due ---------------------------------------------------------------------

    /** Coursework news: [unit]'s work is due at [at]. [final] is the work's own due; otherwise a group's inner deadline. */
    data class Due(val unit: String, val work: String, val at: LocalDateTime, val final: Boolean, val why: String)

    private val WORK = Regex("""\b(assignment|cat\s?\d?|project|presentations?|present|report|write-?up|notes|prototype|group work|coursework|essay|proposal|demo|task)\b""")
    private val DUE = Regex("""\b(due|deadline|submit|submission|hand ?in|to be submitted)\b""")
    private val PRESENTING = Regex("""\b(present|presentations?|presenting)\b""")
    private val NEXT_WEEK = Regex("""\b(next week|wiki ijayo)\b""")
    private val TIMELINE = Regex("""\b(timelines?|when (?:this|it) should be done|deadline|done by|finish(?:ed)? by)\b""")

    /**
     * When coursework is due, from what the chat said:
     *  - "present each week starting next week" / "presentations start next week" — the unit's first
     *    class that coming week (weeks run Sunday to Saturday, as the phone counts them);
     *  - "the assignment is due Friday 5pm", "submit by 30th Oct" — that moment;
     *  - "Let's set timelines…" then "9pm it is" — the group's own deadline tonight (not [Due.final]).
     * The unit comes from the line, else the chat's name ("COSC 434 GROUP WORK"), else the conversation.
     */
    fun due(line: MessageReader.Line, history: List<MessageReader.Line>, units: Set<String>, slots: List<CachedSlot>, now: ZonedDateTime): Due? {
        val low = line.text.lowercase(Locale.ROOT)
        val sent = sentAt(line, now)
        val convoLow = line.convoTitle.lowercase(Locale.ROOT)
        // The line just before, from the same person (2026-12-02, EB1/CS/23: "Tell the students to send the assignment here
        // tooedna4@gmail.com", then three minutes later "submit today"): the work and where it goes are said there.
        val prev = history.lastOrNull { it.convo == line.convo && it.at < line.at && line.at - it.at <= 20 * 60_000L && it.sender == line.sender }
        val prevLow = prev?.text?.lowercase(Locale.ROOT).orEmpty()
        val unit =
            MessageReader.unitIn(spaced(low), units)
                ?: MessageReader.unitIn(spaced(convoLow), units)
                ?: MessageReader.unitIn(spaced(prevLow), units)
                ?: unitByEmail(listOf(line.text, prev?.text.orEmpty()), history, units)
                ?: history
                    .filter { it.convo == line.convo && it.at <= line.at && line.at - it.at <= 12 * 3_600_000L }
                    .asReversed()
                    .firstNotNullOfOrNull { MessageReader.unitIn(spaced(it.text.lowercase(Locale.ROOT)), units) }
                ?: return null
        val groupish = "group" in convoLow || "group" in low || PRESENTING.containsMatchIn(low)
        val work = if (groupish) "group project" else "assignment"
        val workSaid = WORK.containsMatchIn(low) || "group work" in convoLow || "project" in convoLow || WORK.containsMatchIn(prevLow)
        val sendTo = EMAIL.find(line.text)?.value ?: prev?.text?.let { EMAIL.find(it)?.value }
        val future = { at: LocalDateTime -> at.isAfter(now.toLocalDateTime()) }

        // Presentations (or the work) start next week: the unit's first class then.
        if (NEXT_WEEK.containsMatchIn(low) && PRESENTING.containsMatchIn(low) && workSaid) {
            val at = firstClassInWeekAfter(unit, slots, sent.toLocalDate()) ?: return null
            return Due(unit, work, at, final = true, why = "presentations start the week of ${at.toLocalDate()}").takeIf { future(at) }
        }
        // The work is due at a day or a time.
        if (workSaid && DUE.containsMatchIn(low) && !MessageReader.isQuestion(line.text)) {
            val date = CaptureParser.parse(line.text, sent.toLocalDate(), units)?.date
            val time = clock(line.text, sent)
            if (date != null || time != null) {
                val at = (date ?: sent.toLocalDate()).atTime(time ?: LocalTime.of(23, 59))
                return Due(unit, work, at, final = true, why = (sendTo?.let { "send to $it · " } ?: "") + "said due in ${line.convoTitle.take(40)}").takeIf { future(at) }
            }
        }
        // A timeline the thread just set: "Let's set timelines…" then "9pm it is".
        if (!MessageReader.isQuestion(line.text) && line.text.length <= 40) {
            val time = clock(line.text, sent) ?: return null
            val asked = history.any { it.convo == line.convo && it.at <= line.at && line.at - it.at <= 30 * 60_000L && TIMELINE.containsMatchIn(it.text.lowercase(Locale.ROOT)) }
            if (asked) {
                val at = sent.toLocalDate().atTime(time).let { if (it.isAfter(sent)) it else it.plusDays(1) }
                return Due(unit, work, at, final = false, why = "the group set it in ${line.convoTitle.take(40)}").takeIf { future(at) }
            }
        }
        return null
    }

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    /**
     * The unit whose lecturer the address belongs to: "tooedna4@gmail.com" and, days before in the same chat, "COSC 451 …
     * edna saf: Good evening. We will have our class…". A name of four letters or more said beside a unit, inside the
     * address. Null when no line ties a name to one unit.
     */
    fun unitByEmail(texts: List<String>, history: List<MessageReader.Line>, units: Set<String>): String? {
        val local = texts.firstNotNullOfOrNull { EMAIL.find(it)?.value }?.substringBefore('@')?.lowercase(Locale.ROOT)?.filter { it.isLetter() } ?: return null
        val found = history.asReversed().mapNotNull { h ->
            val hl = h.text.lowercase(Locale.ROOT)
            val unit = MessageReader.unitIn(spaced(hl), units) ?: return@mapNotNull null
            val names = Regex("""[a-z]{4,}""").findAll(hl).map { it.value }.filter { it in local && it !in NOT_NAMES }.toList()
            if (names.isEmpty()) null else unit
        }.distinct()
        return found.singleOrNull()
    }

    private val NOT_NAMES = setOf("class", "mail", "gmail", "cosc", "meet", "join", "link", "link", "student", "students", "assignment", "send", "here", "today")

    /** "cosc434" → "cosc 434", so a code written without its space is still his unit. */
    private fun spaced(low: String): String = low.replace(Regex("""\b([a-z]{3,4})(\d{3})\b"""), "$1 $2")

    /** The unit's first class in the week after [date]'s, Sunday to Saturday. */
    private fun firstClassInWeekAfter(unit: String, slots: List<CachedSlot>, date: LocalDate): LocalDateTime? {
        val sunday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).plusWeeks(1)
        return (0L..6L)
            .map { sunday.plusDays(it) }
            .flatMap { d ->
                slots.filter { it.courseCode.equals(unit, ignoreCase = true) && it.weekday == d.dayOfWeek.value - 1 }
                    .mapNotNull { s -> runCatching { LocalTime.parse(s.startTime) }.getOrNull()?.let { d.atTime(it) } }
            }
            .minOrNull()
    }

    // --- what was posted ----------------------------------------------------------------------------

    /** A file or notes posted for a unit; [mayBeWork] when its name says it could be something to do. */
    data class Posted(val unit: String?, val what: String, val mayBeWork: Boolean) {
        /** "COSC 464: activity file posted — may be work to do". */
        fun line(where: String): String =
            (unit?.let { "$it: " } ?: "$where: ") + "$what posted" + if (mayBeWork) " — may be work to do" else ""
    }

    private val DOC = Regex("""^\W*(.+?\.(?:pdf|docx?|pptx?|xlsx?|txt|zip|rar))(?:\s*\(\d+\s*pages?\))?\s*$""", RegexOption.IGNORE_CASE)
    private val NOTES = Regex("""^\s*(?:additional\s+)?([a-z]{3,4}\s?\d{3})\s+notes\s*$""", RegexOption.IGNORE_CASE)
    private val WORKISH = Regex("""\b(assignment|cat|activity|task|project|lab|exercise|questions?|test|exam|quiz|practical|tutorial)\b""", RegexOption.IGNORE_CASE)

    /** "📄 COURSE OUTLINE COSC 464.doc", "Activity File for COSC 461-COSC 464.docx", "COSC 428 notes". */
    fun posted(line: MessageReader.Line, units: Set<String>): Posted? {
        val text = line.text.trim()
        DOC.find(text)?.let { m ->
            val name = m.groupValues[1]
            val low = name.lowercase(Locale.ROOT).replace('_', ' ').replace('-', ' ')
            val unit = MessageReader.unitIn(spaced(low), units) ?: MessageReader.unitIn(spaced(line.convoTitle.lowercase(Locale.ROOT)), units)
            val what =
                name.substringBeforeLast('.')
                    .replace(Regex("""(?i)\b[a-z]{3,4}\s?-?\s?\d{3}\b"""), " ")
                    .replace(Regex("""(?i)\b(for|and|of)\s*$"""), " ")
                    .replace(Regex("""[_()\[\]-]"""), " ")
                    .replace(Regex("""\(\d+\)"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                    .trimEnd(',')
                    .lowercase(Locale.ROOT)
                    .removeSuffix(" for")
                    // "COSC 482 and end of semester project documentation" read "open the and end of…" (2026-12-03).
                    .replace(Regex("""^(?:and|for|of|the|&)\s+"""), "")
                    .ifBlank { "a file" }
            return Posted(unit, what, WORKISH.containsMatchIn(low))
        }
        NOTES.find(text)?.let { m -> return Posted(MessageReader.unitIn(spaced(m.groupValues[1].lowercase(Locale.ROOT)), units) ?: m.groupValues[1].uppercase(Locale.ROOT), "notes", false) }
        return null
    }

    private fun sentAt(line: MessageReader.Line, now: ZonedDateTime): LocalDateTime =
        Instant.ofEpochMilli(line.at).atZone(now.zone).toLocalDateTime()
}
