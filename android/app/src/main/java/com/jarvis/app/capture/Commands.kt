package com.jarvis.app.capture

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** What an instruction may touch, from least to most: the policy each command runs under. */
enum class CommandTier { READ, WRITE, DEVICE }

/**
 * One instruction in a closed, structured form (2026-09-24, §25–§26). Typed
 * lines are parsed into it here; a future model will be asked for exactly this
 * shape (see [toJson] / [fromJson]) — and either way the deterministic runner
 * is the one that acts, and says no to anything outside this list.
 */
sealed interface Command {
    val tier: CommandTier

    /** "what's next" — read only. */
    data object WhatsNext : Command { override val tier = CommandTier.READ }

    /** "status", "brief me" — where things stand, said out loud (2026-09-25). Read only. */
    data object Status : Command { override val tier = CommandTier.READ }

    /** "snooze" — the reminder ringing, or the alert on show. */
    data object Snooze : Command { override val tier = CommandTier.WRITE }

    /** "done" — the alert on show gets its "yes" (I'm going, Done). */
    data object Done : Command { override val tier = CommandTier.WRITE }

    /** "timer 20" — a Jarvis alarm in so many minutes. */
    data class Timer(val minutes: Int) : Command { override val tier = CommandTier.WRITE }

    /** "start gym" / "stop gym" — today's session, begun or finished. */
    data class Gym(val start: Boolean) : Command { override val tier = CommandTier.WRITE }

    /** "open whatsapp" — the app whose name matches. */
    data class OpenApp(val query: String) : Command { override val tier = CommandTier.DEVICE }

    /** "take me home" — directions to a place he named. */
    data class Navigate(val place: String) : Command { override val tier = CommandTier.DEVICE }

    /** "find my watch" — buzz it. */
    data object FindWatch : Command { override val tier = CommandTier.DEVICE }

    /** "pause music", "next song". */
    data class Media(val key: String) : Command { override val tier = CommandTier.DEVICE }

    /** Anything else: the capture parser's (a reminder, a deadline, a task, a removal). */
    data class Capture(val text: String) : Command { override val tier = CommandTier.WRITE }
}

/**
 * The command language without a model (§25): whole-line patterns, a few
 * aliases each, deterministic. A line with a date or a time in it is never a
 * device command ("open the report at 9" is a reminder), and anything not
 * recognised falls through to the capture parser untouched — so no line he
 * could type before means something new now, except the commands themselves.
 */
object Commands {
    private val FILLER = Regex("""^(?:jarvis[,:]?\s+|hey\s+jarvis[,:]?\s+|please\s+)+""")
    private val TRAILING = Regex("""\s*(?:please|thanks|thank you)?[.!?]*$""")
    private val HAS_TIME = Regex("""\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b|\b\d{1,2}:\d{2}\b|\b(?:today|tonight|tomorrow|morning|afternoon|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")

    private val STATUS = Regex("""^(?:status(?: report)?|brief me|briefing|how(?:'s| is) my day\??|what'?s my status\??|good morning(?: jarvis)?)$""")
    private val WHATS_NEXT = Regex("""^(?:what'?s|whats|what is)\s+next\??$|^next\??$|^what now\??$""")
    private val SNOOZE = Regex("""^snooze(?:\s+(?:it|that|this))?$|^not now$""")
    private val DONE = Regex("""^(?:done|i'?m done|did it|i'?m going|going)$""")
    private val TIMER =
        listOf(
            Regex("""^(?:start|set)?\s*(?:a\s+)?timer\s+(?:for\s+)?(\d{1,3})\s*(m|min|mins|minute|minutes|h|hr|hrs|hour|hours)?$"""),
            Regex("""^(\d{1,3})\s*(m|min|mins|minute|minutes|h|hr|hrs|hour|hours)\s+timer$"""),
        )
    private val GYM_START = Regex("""^(?:start(?:ing)?\s+(?:the\s+)?(?:gym|workout|training)|gym\s+now|log\s+(?:a\s+)?workout|at\s+the\s+gym)$""")
    private val GYM_STOP = Regex("""^(?:stop|end|finish(?:ed)?)\s+(?:the\s+)?(?:gym|workout|training)$|^(?:gym|workout)\s+(?:done|over|finished)$""")
    private val OPEN = Regex("""^(?:open|launch|start|run)\s+(?:the\s+)?(.+?)(?:\s+app)?$""")
    private val NAVIGATE = Regex("""^(?:take\s+me|navigate|directions|route|walk\s+me)\s*(?:to\s+)?(?:the\s+)?(.+)$|^(?:go|get\s+me)\s+(home)$""")
    private val FIND_WATCH = Regex("""^(?:find|buzz|ring|where'?s|where\s+is)\s+my\s+watch\??$""")
    private val MEDIA =
        listOf(
            Regex("""^(?:pause|stop)\s+(?:the\s+)?(?:music|song|audio)$""") to "pause",
            Regex("""^(?:play|resume)\s+(?:the\s+)?(?:music|song|audio)$""") to "play",
            Regex("""^(?:next|skip)\s+(?:song|track)$|^skip$""") to "next",
            Regex("""^(?:previous|last|back)\s+(?:song|track)$""") to "previous",
        )

    fun normalize(line: String): String = line.trim().lowercase().replace(FILLER, "").replace(TRAILING, "").replace(Regex("""\s+"""), " ").trim()

    fun parse(line: String): Command {
        val s = normalize(line)
        if (s.isEmpty()) return Command.Capture(line.trim())
        if (WHATS_NEXT.matches(s)) return Command.WhatsNext
        if (STATUS.matches(s)) return Command.Status
        if (SNOOZE.matches(s)) return Command.Snooze
        if (DONE.matches(s)) return Command.Done
        for (t in TIMER) {
            t.matchEntire(s)?.let { m ->
                val n = m.groupValues[1].toInt()
                val unit = m.groupValues[2]
                val minutes = if (unit.startsWith("h")) n * 60 else n
                if (minutes in 1..24 * 60) return Command.Timer(minutes)
            }
        }
        if (GYM_START.matches(s)) return Command.Gym(start = true)
        if (GYM_STOP.matches(s)) return Command.Gym(start = false)
        if (FIND_WATCH.matches(s)) return Command.FindWatch
        for ((re, key) in MEDIA) if (re.matches(s)) return Command.Media(key)
        // A date or a time makes it something to remember, not something to do now.
        if (!HAS_TIME.containsMatchIn(s)) {
            NAVIGATE.matchEntire(s)?.let { m ->
                val place = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()
                if (!place.isNullOrBlank()) return Command.Navigate(place)
            }
            OPEN.matchEntire(s)?.let { m ->
                val q = m.groupValues[1].trim()
                // "start the timer" and "start gym" are handled above; a bare "start" is nothing.
                if (q.isNotBlank() && q !in setOf("timer", "gym", "workout")) return Command.OpenApp(q)
            }
        }
        return Command.Capture(line.trim())
    }

    // --- the future model's boundary: the same commands as JSON ---------------------------

    fun toJson(c: Command): JsonObject =
        JsonObject(
            buildMap {
                put("tier", JsonPrimitive(c.tier.name))
                when (c) {
                    Command.WhatsNext -> put("command", JsonPrimitive("whats_next"))
                    Command.Status -> put("command", JsonPrimitive("status"))
                    Command.Snooze -> put("command", JsonPrimitive("snooze"))
                    Command.Done -> put("command", JsonPrimitive("done"))
                    Command.FindWatch -> put("command", JsonPrimitive("find_watch"))
                    is Command.Timer -> { put("command", JsonPrimitive("timer")); put("minutes", JsonPrimitive(c.minutes)) }
                    is Command.Gym -> { put("command", JsonPrimitive(if (c.start) "gym_start" else "gym_stop")) }
                    is Command.OpenApp -> { put("command", JsonPrimitive("open_app")); put("query", JsonPrimitive(c.query)) }
                    is Command.Navigate -> { put("command", JsonPrimitive("navigate")); put("place", JsonPrimitive(c.place)) }
                    is Command.Media -> { put("command", JsonPrimitive("media")); put("key", JsonPrimitive(c.key)) }
                    is Command.Capture -> { put("command", JsonPrimitive("capture")); put("text", JsonPrimitive(c.text)) }
                }
            },
        )

    private val MEDIA_KEYS = setOf("pause", "play", "next", "previous")

    /**
     * A command from structured JSON — a model's output, say. Anything outside
     * the closed list, or out of range, is refused (null): the model proposes,
     * this decides what is even expressible.
     */
    fun fromJson(o: JsonObject): Command? {
        fun str(k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        fun int(k: String): Int? = (o[k] as? JsonPrimitive)?.intOrNull
        return when (str("command")) {
            "whats_next" -> Command.WhatsNext
            "status" -> Command.Status
            "snooze" -> Command.Snooze
            "done" -> Command.Done
            "find_watch" -> Command.FindWatch
            "timer" -> int("minutes")?.takeIf { it in 1..24 * 60 }?.let { Command.Timer(it) }
            "gym_start" -> Command.Gym(true)
            "gym_stop" -> Command.Gym(false)
            "open_app" -> str("query")?.take(60)?.let { Command.OpenApp(it) }
            "navigate" -> str("place")?.take(60)?.let { Command.Navigate(it) }
            "media" -> str("key")?.takeIf { it in MEDIA_KEYS }?.let { Command.Media(it) }
            "capture" -> str("text")?.take(500)?.let { Command.Capture(it) }
            else -> null
        }
    }

    // --- matching names --------------------------------------------------------------------

    /**
     * The best of [candidates] for what he typed, or null when nothing is close:
     * an exact name, then a name that starts with it, then one containing it, then
     * a near-spelling (one slip in five letters) — "whatsap" still opens WhatsApp.
     */
    fun bestMatch(query: String, candidates: List<String>): String? {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return null
        val lower = candidates.associateBy { it.lowercase() }
        lower[q]?.let { return it }
        candidates.filter { it.lowercase().startsWith(q) }.minByOrNull { it.length }?.let { return it }
        candidates.filter { it.lowercase().contains(q) }.minByOrNull { it.length }?.let { return it }
        val scored = candidates.map { it to distance(q, it.lowercase()) }.minByOrNull { it.second } ?: return null
        val allowed = maxOf(1, q.length / 5)
        return scored.first.takeIf { scored.second <= allowed }
    }

    /**
     * Edit distance where swapping two neighbouring letters is one slip, not two
     * (optimal string alignment): "gmial" is one away from "gmail".
     */
    fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
        }
        return d[a.length][b.length]
    }
}
