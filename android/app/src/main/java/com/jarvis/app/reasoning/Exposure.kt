package com.jarvis.app.reasoning

import com.jarvis.app.brain.JarvisContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * How far a piece of what Jarvis knows may travel toward a reasoning model (pre-LLM
 * hardening §7, 2026-09-25). The model is a replaceable reader. What it may read is
 * decided here, in code and field by field, before it reads anything. It is never
 * decided by the model.
 */
enum class Exposure {
    /** Any reasoning provider, every turn: states, times, counts, codes, confidences. */
    SAFE,

    /** Only when the request needs it: his own words for tasks, the workout, what Jarvis believes about him. */
    ON_NEED,

    /** Only with his say-so for this request: money amounts and balances, heart rate, steps. */
    SENSITIVE,

    /** Never off the phone, whatever is asked: coordinates, Wi-Fi names, calendar titles, contacts, tokens. */
    NEVER,
}

/** One field of the model boundary, with how far it may travel and why. */
data class Field(val path: String, val exposure: Exposure, val why: String)

/**
 * The model boundary: [JarvisContext.toJson] seen through a grant. Every key it emits
 * is classified in [FIELDS]. A key that is *not* classified is treated as [Exposure.NEVER],
 * so a new field stays on the phone until someone decides otherwise. On top of that, the
 * finished view is checked for anything that must never leave ([leaks]); if one is found,
 * the whole view is refused rather than cleaned up, because a scrubbed view would teach
 * the next field that leaking is fine (the 7D rule, on the phone).
 */
object Boundary {
    val FIELDS: List<Field> =
        listOf(
            Field("now", Exposure.SAFE, "the clock"),
            Field("currentState", Exposure.SAFE, "what he is doing, by rule"),
            Field("currentPlace", Exposure.SAFE, "a place category (HOSTEL, CAMPUS), never coordinates"),
            Field("battery", Exposure.SAFE, "phone battery percent"),
            Field("charging", Exposure.SAFE, "whether it is charging"),
            Field("screenOn", Exposure.SAFE, "screen on or off"),
            Field("screenOnMinutes", Exposure.SAFE, "minutes of screen today, a count"),
            Field("nextEvent", Exposure.SAFE, "the next class's unit code"),
            Field("eventState", Exposure.SAFE, "that class's state"),
            Field("startsAt", Exposure.SAFE, "its start, HH:mm"),
            Field("leaveAt", Exposure.SAFE, "his leave time, HH:mm"),
            Field("destination", Exposure.SAFE, "the room, as the timetable names it"),
            Field("travelEstimate", Exposure.SAFE, "minutes of travel"),
            Field("travelBasis", Exposure.SAFE, "what the estimate rests on"),
            Field("activeTasks", Exposure.ON_NEED, "his tasks in his own words"),
            Field("remindersToday", Exposure.SAFE, "a count, not the reminders"),
            Field("workout", Exposure.ON_NEED, "today's workout name"),
            Field("workoutProgress", Exposure.ON_NEED, "exercises done of the day's"),
            Field("budgetState", Exposure.SENSITIVE, "money: spent, budgets, balance (from M-Pesa)"),
            Field("interventions", Exposure.SAFE, "type:state:level, never their words"),
            Field("watch", Exposure.SAFE, "the watch's link, presence, battery"),
            Field("watch.heartRate", Exposure.SENSITIVE, "health: heart rate"),
            Field("watch.heartRateAgeMin", Exposure.SENSITIVE, "health: how old the heart rate is"),
            Field("watch.steps", Exposure.SENSITIVE, "health: steps today"),
            Field("assessment", Exposure.SAFE, "the fused read, each with confidence and provenance"),
            Field("predicted", Exposure.SAFE, "forecasts, each with confidence and samples"),
            Field("memory", Exposure.ON_NEED, "what Jarvis believes about him, by kind"),
            Field("sessions", Exposure.SAFE, "the day as stretches: kinds, times, place categories"),
        )

    /**
     * What the context holds but never emits, named so the tests can prove each stays
     * home. The rule is that none of these is ever a key in [FIELDS] at any exposure.
     */
    val NEVER_OFF_DEVICE: List<String> =
        listOf(
            "wifi: the network name",
            "fix: coordinates of any kind",
            "calendar: his calendars' event titles (CLAUDE.md, 2026-09-25)",
            "device: the app in front, calls, audio route",
            "knownSockets: where he charges",
            "message text and senders from his chats",
            "notification contents",
            "contacts and phone numbers",
            "M-Pesa counterparties and SMS text",
            "the Dell's address and token",
        )

    private val byPath = FIELDS.associateBy { it.path }

    /** A path's exposure: its own entry, else its parent's, else [Exposure.NEVER]. */
    fun exposureOf(path: String): Exposure = byPath[path]?.exposure ?: path.substringBeforeLast('.', "").takeIf { it.isNotEmpty() }?.let { exposureOf(it) } ?: Exposure.NEVER

    /**
     * The context as a provider may read it under [grant]. [Exposure.NEVER] cannot be
     * granted. The result is null (refused whole) if anything that must stay on the phone
     * turned up in it.
     */
    fun view(ctx: JarvisContext, grant: Set<Exposure> = setOf(Exposure.SAFE), secrets: List<String> = emptyList()): JsonObject? {
        require(Exposure.NEVER !in grant) { "NEVER cannot be granted" }
        val out = filter(ctx.toJson(), "", grant)
        return out.takeIf { leaks(it.toString(), ctx, secrets).isEmpty() }
    }

    private fun filter(o: JsonObject, prefix: String, grant: Set<Exposure>): JsonObject =
        JsonObject(
            buildMap<String, JsonElement> {
                for ((k, v) in o) {
                    val path = if (prefix.isEmpty()) k else "$prefix.$k"
                    if (exposureOf(path) !in grant) continue
                    // A nested object is filtered by its own children's entries (watch.heartRate).
                    put(k, if (v is JsonObject && FIELDS.any { it.path.startsWith("$path.") }) filter(v, path, grant) else v)
                }
            },
        )

    private val COORDINATE = Regex("""-?\d{1,3}\.\d{4,}\s*,\s*-?\d{1,3}\.\d{4,}""")
    private val PHONE = Regex("""(?:\+?254|\b0)7\d{8}\b""")
    private val JWT = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")
    private val EMAIL = Regex("""\b[\w.+-]+@[\w-]+\.[\w.]+\b""")

    /**
     * What in [json] must never leave: the Wi-Fi name, his coordinates, a calendar title,
     * a token, a phone number, an e-mail address, or any of [secrets] (the Dell's token,
     * say). Each hit is named. A calendar title that is also a unit code on his timetable
     * is not a leak, because the timetable says it anyway.
     */
    fun leaks(json: String, ctx: JarvisContext, secrets: List<String> = emptyList()): List<String> {
        val hits = mutableListOf<String>()
        ctx.wifi?.takeIf { it.length >= 4 && json.contains(it) }?.let { hits += "wifi" }
        ctx.fix?.let { f ->
            if (json.contains("%.4f".format(java.util.Locale.ROOT, f.lat)) || json.contains("%.4f".format(java.util.Locale.ROOT, f.lon))) hits += "coordinates"
        }
        if (COORDINATE.containsMatchIn(json)) hits += "coordinates"
        val codes = ctx.slots.map { it.courseCode.lowercase() }.toSet()
        ctx.calendar.map { it.title }.filter { it.length >= 6 && it.lowercase() !in codes && json.contains(it) }.forEach { _ -> hits += "calendar title" }
        if (JWT.containsMatchIn(json)) hits += "token"
        if (PHONE.containsMatchIn(json)) hits += "phone number"
        if (EMAIL.containsMatchIn(json)) hits += "e-mail address"
        secrets.filter { it.length >= 8 && json.contains(it) }.forEach { _ -> hits += "secret" }
        return hits.distinct()
    }
}
