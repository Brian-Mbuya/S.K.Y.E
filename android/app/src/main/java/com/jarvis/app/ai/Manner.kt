package com.jarvis.app.ai

import com.jarvis.app.brain.ClassChanges
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.ScheduleEngine
import java.time.LocalTime
import java.util.Locale

/**
 * J.A.R.V.I.S.'s manners, in code (2026-10-22, Brian: "compare Skye and fictional Jarvis … use what we currently have
 * to close the gap"). The bench showed the gap was not facts but manner: "thanks" was saved as a note, "I'm tired" as a
 * statement, "how are you" got the help line. The films' J.A.R.V.I.S. answers those in a breath, with a fact from the
 * moment and a dry turn of phrase. So does Skye now — instantly, no model on the way (CLAUDE.md: no LLM on a path he
 * waits on), every number from his own day.
 */
object Manner {
    enum class Kind { THANKS, HOW_ARE_YOU, WHO, TIRED, BORED, STRESSED, GOOD_NIGHT, JOKE, THERE, SORRY, PRAISE, HUNGRY }

    private val PATTERNS =
        listOf(
            Kind.THANKS to Regex("""^(?:thanks?(?: you)?|thank u|thx|ty|asante(?: sana)?|cheers|appreciated?)(?:\s+(?:skye|jarvis|bro|man|sir|so much|a lot))*[\s!.]*$"""),
            Kind.HOW_ARE_YOU to Regex("""^(?:how\s+are\s+you|how\s+are\s+u|how'?s\s+it\s+going|how\s+do\s+you\s+do|you\s+good|uko\s+(?:aje|poa|sawa)|niaje\s+skye|how\s+have\s+you\s+been)(?:\s+(?:skye|jarvis|today|bro))?[\s?!.]*$"""),
            Kind.WHO to Regex("""^(?:who\s+are\s+you|what\s+are\s+you|what\s+can\s+you\s+do|what'?s\s+your\s+name|who\s+is\s+skye|introduce\s+yourself)[\s?!.]*$"""),
            Kind.TIRED to Regex("""^(?:i'?m|i\s+am|im|am|feeling|i\s+feel)\s+(?:so\s+|very\s+|really\s+|a\s+bit\s+|kinda\s+)?(?:tired|exhausted|sleepy|drained|knackered|worn\s+out|choka|nimechoka)[\s!.]*$|^nimechoka[\s!.]*$"""),
            Kind.BORED to Regex("""^(?:i'?m|i\s+am|im|am)\s+(?:so\s+|very\s+)?bored[\s!.]*$|^(?:nothing\s+to\s+do|what\s+can\s+i\s+do\s+now)[\s?!.]*$"""),
            Kind.STRESSED to Regex("""^(?:i'?m|i\s+am|im|am|feeling)\s+(?:so\s+|very\s+|really\s+)?(?:stressed|overwhelmed|anxious|worried|behind)[\s!.]*$"""),
            Kind.GOOD_NIGHT to Regex("""^(?:good\s*night|goodnight|gn|night\s+skye|i'?m\s+(?:going\s+to|off\s+to)\s+(?:bed|sleep)|going\s+to\s+(?:bed|sleep)|time\s+to\s+sleep|lala\s+salama)[\s!.]*$"""),
            Kind.JOKE to Regex("""^(?:tell\s+me\s+a\s+joke|say\s+something\s+funny|make\s+me\s+laugh|a\s+joke|joke)[\s?!.]*$"""),
            Kind.THERE to Regex("""^(?:(?:are\s+)?you\s+there|you\s+awake|skye\??|jarvis\??|hello\s+\?|anyone\s+there)[\s?!.]*$"""),
            Kind.SORRY to Regex("""^(?:sorry|my\s+bad|oops|pole)[\s!.]*$"""),
            Kind.PRAISE to Regex("""^(?:good\s+job|well\s+done|nice\s+(?:one|work)|you'?re\s+(?:the\s+best|great|amazing|smart)|great\s+work|love\s+(?:it|you))(?:\s+(?:skye|jarvis))?[\s!.]*$"""),
            Kind.HUNGRY to Regex("""^(?:i'?m|i\s+am|im|am)\s+(?:so\s+|very\s+)?(?:hungry|starving)[\s!.]*$|^nina\s+njaa[\s!.]*$"""),
        )

    /** What kind of social line [text] is, or null for anything that is not one. */
    fun kind(text: String): Kind? {
        val low = text.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
        return PATTERNS.firstOrNull { (_, r) -> r.matches(low) }?.first
    }

    /** Dry, short, his own: a few for each, turned by the minute so the same words are not said twice running. */
    private fun pick(options: List<String>, salt: Int): String = options[Math.floorMod(salt, options.size)]

    private val JOKES =
        listOf(
            "I would tell you a UDP joke, sir, but you might not get it.",
            "There are 10 kinds of people: those who read binary and those who don't. You, sir, are clearly the first.",
            "A SQL query walks into a bar, sees two tables and asks: may I join you?",
            "I tried to revise for you once. The library said assistants need their own card.",
            "Your Wi-Fi and I have an understanding, sir: it disappears, I pretend not to notice.",
            "I asked the P4 for a joke. It is still thinking about it.",
        )

    /**
     * The reply to a social line of [kind], from [ctx]. Every figure in it is his: the battery, last night, what is next,
     * tomorrow's first thing and his wake. [next] is the "what's next" line the watch shows.
     */
    fun reply(kind: Kind, ctx: JarvisContext, next: String, salt: Int = ctx.now.minute): String {
        val hour = ctx.now.hour
        val battery = ctx.battery?.let { "${it.pct}%${if (it.charging) ", charging" else ""}" }
        val lastNight = ctx.sleepNights.lastOrNull()?.takeIf { !it.date.isBefore(ctx.now.toLocalDate().minusDays(1)) }
        val nextLine = next.removePrefix("Next: ").removePrefix("Now: ").trimEnd('.')
        return when (kind) {
            Kind.THANKS -> pick(listOf("Always, sir.", "My pleasure.", "Any time, sir.", "Happy to help."), salt)
            Kind.HOW_ARE_YOU -> {
                val parts = listOfNotNull(battery?.let { "phone at $it" }, if (ctx.watch.connected) "the watch linked" else "the watch out of reach", "nothing on fire")
                "All systems running, sir: " + parts.joinToString(", ") + ". And you?"
            }
            Kind.WHO -> "Skye, sir: your assistant on this phone, with the Dell for the heavier thinking. I keep your day, your classes, your messages and your money in order, and I tell you before it matters."
            Kind.TIRED -> {
                val slept = lastNight?.let { n -> "You slept ${n.minutes / 60}h ${n.minutes % 60}m last night" + if (n.minutes < 6 * 60) ", short of what you need" else "" }
                val free = freeFor(ctx)
                listOfNotNull(slept?.let { "$it." }, if (free != null && free >= 30) "Nothing is due for ${hours(free)}: a 20-minute rest would fit, and I'll keep watch." else if (nextLine.isNotBlank()) "Next is $nextLine; rest after it if you can." else "Rest if you can; I'll keep watch.")
                    .joinToString(" ")
            }
            Kind.BORED ->
                runCatching { Advisor.options(ctx).firstOrNull() }.getOrNull()?.let { "Then may I suggest ${it.what.replaceFirstChar { c -> c.lowercase() }}, sir — ${it.why}." }
                    ?: "Nothing is due, sir. A rare luxury; enjoy it."
            Kind.STRESSED -> {
                val due = ctx.coursework.firstOrNull { it.due != null }?.let { "${it.title}, due ${it.due!!.dayOfWeek.name.lowercase().replaceFirstChar { c -> c.uppercase() }}" }
                listOfNotNull("One thing at a time, sir.", due?.let { "The nearest is $it." }, if (nextLine.isNotBlank()) "Right now: $nextLine." else null).joinToString(" ")
            }
            Kind.GOOD_NIGHT -> {
                val tomorrow = tomorrowFirst(ctx)
                "Good night, sir." + (tomorrow?.let { " Tomorrow starts with $it." } ?: " Nothing on the timetable tomorrow morning.") + if (hour in 0..4) " It's late; the rest will do you good." else ""
            }
            Kind.JOKE -> pick(JOKES, salt)
            Kind.THERE -> "At your service, sir." + if (nextLine.isNotBlank()) " $next" else ""
            Kind.SORRY -> pick(listOf("No harm done, sir.", "Already forgotten.", "Not at all."), salt)
            Kind.PRAISE -> pick(listOf("I do try, sir.", "Thank you, sir. I'll try not to let it go to my processors.", "Kind of you, sir."), salt)
            Kind.HUNGRY -> {
                val free = freeFor(ctx)
                "Then eat, sir." + if (free != null && free >= 45) " You have ${hours(free)} before anything is due." else if (nextLine.isNotBlank()) " Something quick: next is $nextLine." else ""
            }
        }
    }

    private fun hm(t: java.time.ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)

    /**
     * What is next, as he would want it said once (the bench: the watch's line repeated the room twice): "Next: COSC 428
     * at 10:00 in SRP B01C — leave by 09:25." or "Now: COSC 428 until 13:00, SRP B01C." Else the watch's own line.
     */
    fun nextLine(ctx: JarvisContext, fallback: String): String {
        val c = ctx.nextClass ?: return fallback
        val room = c.venue?.takeIf { it.isNotBlank() }
        return when {
            !c.start.isAfter(ctx.now) && c.end.isAfter(ctx.now) -> "Now: ${c.code} until ${hm(c.end)}" + (room?.let { ", $it" } ?: "") + "."
            c.start.isAfter(ctx.now) && c.start.toLocalDate() == ctx.now.toLocalDate() ->
                "Next: ${c.code} at ${hm(c.start)}" + (room?.let { " in $it" } ?: "") + (c.leaveAt.takeIf { it.isAfter(ctx.now) && it.isBefore(c.start) }?.let { " — leave by ${hm(it)}" } ?: "") + "."
            else -> fallback
        }
    }

    /**
     * "Status", as J.A.R.V.I.S. gives it (the bench: Skye answered with its own notes about him in the third person): the
     * time, what is next, the phone, the money — each only when known.
     */
    fun status(ctx: JarvisContext, fallback: String): String {
        val parts = mutableListOf("It's ${hm(ctx.now)}, sir.")
        parts += nextLine(ctx, fallback).takeIf { it.isNotBlank() } ?: "Nothing more on the timetable today."
        ctx.battery?.let { parts += "Phone at ${it.pct}%${if (it.charging) ", charging" else ""}." }
        ctx.money?.runway?.takeIf { it.haveKes > 0 && !it.days.isInfinite() }?.let { r ->
            parts += "KSh ${"%,d".format(r.haveKes.toLong())} on M-Pesa, about ${kotlin.math.floor(r.days).toInt()} days at your usual pace."
        }
        if (!ctx.watch.connected) parts += "The watch is out of reach."
        return parts.joinToString(" ")
    }

    /** Minutes until the next class starts today, or null with none ahead. */
    private fun freeFor(ctx: JarvisContext): Long? =
        runCatching { ScheduleEngine.today(ClassChanges.apply(ctx.slots, ctx.now.toLocalDate(), ctx.changes), ctx.now) }.getOrDefault(emptyList())
            .firstOrNull { it.start.isAfter(ctx.now) && !it.optional }
            ?.let { java.time.Duration.between(ctx.now, it.start).toMinutes() }

    private fun hours(m: Long): String = if (m >= 90) "${m / 60} hours" + if (m % 60 >= 15) " ${m % 60} minutes" else "" else "$m minutes"

    /** "COSC 435 at 7:00 am" — tomorrow's first class, or null with none. */
    private fun tomorrowFirst(ctx: JarvisContext): String? {
        val day = ctx.now.toLocalDate().plusDays(1)
        return runCatching { ScheduleEngine.today(ClassChanges.apply(ctx.slots, day, ctx.changes), day.atTime(LocalTime.NOON).atZone(ctx.now.zone)) }.getOrDefault(emptyList())
            .firstOrNull { !it.optional }
            ?.let { "${it.code} at ${com.jarvis.app.brain.Briefing.spokenTime(it.start.toLocalTime())}" }
    }
}
