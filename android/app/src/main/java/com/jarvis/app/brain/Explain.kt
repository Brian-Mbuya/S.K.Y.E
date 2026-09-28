package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Jarvis, asked to account for himself (pre-LLM hardening §10, 2026-09-28):
 *  - what did you think was happening?
 *  - why did you notify me, or why didn't you?
 *  - what evidence did you use?
 *  - what did you predict, and what happened after?
 *  - what did you change?
 *
 * Each answer is read off the event log and the one context, never made up afterwards.
 * They are said without message text, coordinates or anything else that stays private.
 */
object Explain {
    enum class Question(val label: String) {
        THOUGHT("What I thought"),
        NOTIFIED("Why I said it"),
        HELD("Why I didn't"),
        PREDICTED("What I predicted"),
        AFTER("What happened after"),
        CHANGED("What I changed"),
    }

    data class Entry(val at: Long, val question: Question, val line: String)

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** What Jarvis reads the moment as, with how sure and on what. */
    fun thought(ctx: JarvisContext): List<String> {
        val a = ctx.assessment
        fun pct(c: Double) = "${(c * 100).toInt()}%"
        return listOfNotNull(
            "Place: ${ctx.place?.lowercase()?.replace('_', ' ') ?: "unknown"}" + (ctx.placeAt?.let { " (since ${Instant.ofEpochMilli(it).atZone(ctx.now.zone).format(CLOCK)})" } ?: ""),
            "Doing: ${a.activity.value.name.lowercase().replace('_', ' ')} · ${pct(a.activity.confidence)} ${a.activity.basis.name.lowercase()}" + (a.activity.why.firstOrNull()?.let { " — $it" } ?: ""),
            "Attention: ${ctx.attention.value.name.lowercase().replace('_', ' ')}" + (ctx.attention.why.firstOrNull()?.let { " — $it" } ?: ""),
            ctx.nextClass?.let { c -> "Next class: ${c.code} at ${c.start.format(CLOCK)}, ${c.state.name.lowercase().replace('_', ' ')}, leave by ${c.leaveAt.format(CLOCK)} (${c.travel.minutes} min, ${c.travel.basis})" },
            ctx.nextPlace?.let { "Probably next: ${it.place.lowercase()} · ${pct(it.confidence)} on ${it.samples} trips" },
        )
    }

    /** The last day's log as answers, newest first. */
    fun trail(events: List<EventRow>, zone: ZoneId, limit: Int = 40): List<Entry> {
        val out = mutableListOf<Entry>()
        fun at(e: EventRow) = Instant.ofEpochMilli(e.at).atZone(zone).format(CLOCK)
        fun what(ref: String?) = ref?.let { r ->
            when {
                r.startsWith("class:") -> r.removePrefix("class:").substringBeforeLast(':')
                r.startsWith("change:") -> "a timetable change"
                r.startsWith("errand:") -> "an errand"
                r.startsWith("routine:gym") -> "the gym"
                r.startsWith("budget:") -> "the budget"
                r.startsWith("adjust:") -> "a routine adjustment"
                else -> r.substringBefore(':')
            }
        } ?: "it"
        for (e in events.sortedByDescending { it.at }) {
            val why = EventFields.string(e, "why")
            val line: Pair<Question, String>? =
                when (e.type) {
                    EventType.INTERVENTION_SHOWN -> Question.NOTIFIED to "${at(e)} ${what(e.refId)} (${EventFields.string(e, "status")?.lowercase()?.replace('_', ' ') ?: "said"}): ${why ?: "a new state"}"
                    EventType.JARVIS_SPOKE -> Question.NOTIFIED to "${at(e)} ${EventFields.string(e, "action")?.lowercase()?.replace('_', ' ') ?: "a nudge"}: ${why ?: "the rule's gates passed"}"
                    EventType.INTERVENTION_DEFERRED -> Question.HELD to "${at(e)} held ${what(e.refId)}: ${why ?: "not a good moment"} — owed, said when it is"
                    EventType.INTERVENTION_SUPPRESSED -> Question.HELD to "${at(e)} dropped ${what(e.refId)}: ${why ?: "no longer needed"}"
                    EventType.SCHEDULE_CHANGE ->
                        when (e.outcome) {
                            "new", "supersedes", "contradicts_accepted" -> Question.NOTIFIED to "${at(e)} ${EventFields.string(e, "unit") ?: "a class"} ${EventFields.string(e, "kind")?.lowercase() ?: "change"}: ${EventFields.string(e, "urgency")?.lowercase() ?: "a card"} — ${EventFields.string(e, "why") ?: ""}".trimEnd(' ', '—')
                            "duplicate", "over", "not_his", "restates" -> Question.HELD to "${at(e)} ${EventFields.string(e, "unit") ?: "a class"} ${EventFields.string(e, "kind")?.lowercase() ?: "change"}: ${e.outcome!!.replace('_', ' ')} — ${EventFields.string(e, "why") ?: ""}".trimEnd(' ', '—')
                            "accepted", "ignored" -> Question.CHANGED to "${at(e)} you ${e.outcome} a timetable change"
                            else -> null
                        }
                    EventType.PREDICTION_CREATED -> Question.PREDICTED to "${at(e)} ${EventFields.string(e, "kind")?.lowercase() ?: "a prediction"}: ${e.refId?.takeIf { it.startsWith("class:") }?.let { r -> what(r) + (EventFields.string(e, "expected")?.takeIf { PredictionLedger.kindOf(e) == PredictionKind.ATTENDANCE }?.let { x -> " — $x" } ?: "") } ?: e.refId ?: EventFields.string(e, "about") ?: "?"}" + (EventFields.double(e, "confidence")?.let { " · ${(it * 100).toInt()}%" } ?: "") + (EventFields.long(e, "samples")?.let { " on $it" } ?: "")
                    EventType.PREDICTION_CONFIRMED -> Question.AFTER to "${at(e)} ${EventFields.string(e, "kind")?.lowercase() ?: "a prediction"} came true"
                    EventType.PREDICTION_WRONG -> Question.AFTER to "${at(e)} ${EventFields.string(e, "kind")?.lowercase() ?: "a prediction"} was wrong" + (EventFields.string(e, "actual")?.let { " — it was $it" } ?: "")
                    EventType.INTERVENTION_RESPONSE -> Question.AFTER to "${at(e)} you said ${e.outcome ?: "something"} to ${what(e.refId)}"
                    EventType.CLASS_STATE -> e.outcome?.takeIf { it in setOf("missed", "completed", "skipped", "cancelled") }?.let { Question.AFTER to "${at(e)} ${what(e.refId)}: ${it}" + (if (EventFields.string(e, "via") == "correction") " (you corrected it)" else "") }
                    EventType.RHYTHM_ADJUST -> Question.CHANGED to "${at(e)} routine ${e.outcome ?: "changed"}: ${EventFields.string(e, "field") ?: EventFields.string(e, "added") ?: e.refId ?: ""}"
                    EventType.COMMAND_RUN -> Question.CHANGED to "${at(e)} ${e.refId ?: "a command"} (${EventFields.string(e, "actor")?.lowercase() ?: "you"}): ${e.outcome ?: EventFields.string(e, "result") ?: "done"}"
                    EventType.RECOVERY_VERIFIED -> Question.CHANGED to "${at(e)} fixed ${e.refId ?: "something"} — checked, it works"
                    EventType.RECOVERY_FAILED -> Question.CHANGED to "${at(e)} tried to fix ${e.refId ?: "something"} — it did not take"
                    else -> null
                }
            line?.let { (q, l) -> out += Entry(e.at, q, l) }
            if (out.size >= limit) break
        }
        return out
    }
}
