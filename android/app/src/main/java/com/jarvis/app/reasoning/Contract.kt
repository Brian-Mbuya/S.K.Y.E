package com.jarvis.app.reasoning

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * What a reasoning provider may answer, and nothing else (pre-LLM hardening §8). The
 * shapes are closed. A provider that answers outside them is read as a refusal, so it
 * can never be read as permission.
 */
sealed interface Decision {
    /** Words for him. Nothing changes. */
    data class Respond(val text: String) : Decision

    /** Something it suggests: shown as a proposal, and run only on his yes. */
    data class Propose(val summary: String, val calls: List<ToolCall>) : Decision

    /** One action. The executor's rules decide whether it runs, waits for him, or is refused. */
    data class Act(val call: ToolCall) : Decision

    /** It needs him to say which. */
    data class Clarify(val question: String, val options: List<String>) : Decision

    /** Nothing to do. Said so, with why. */
    data class NoOp(val reason: String) : Decision

    /** It will not. Said so. */
    data class Refuse(val reason: String) : Decision

    /** It does not know enough: what is missing, and how sure it is. */
    data class Uncertain(val what: String, val confidence: Double) : Decision
}

object Decisions {
    const val MAX_TEXT = 600
    const val MAX_OPTIONS = 5
    const val MAX_CALLS = 3

    /**
     * A provider's answer as a [Decision], or null when it is not one: an unknown
     * type, a tool that is not in [registry], arguments the tool refuses, empty words,
     * or a confidence that is not a probability. Unknown keys are ignored. They can
     * never add authority, because nothing here reads them.
     */
    fun fromJson(o: JsonObject, registry: ToolRegistry): Decision? {
        fun str(k: String, max: Int = MAX_TEXT): String? = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }
        fun call(e: Any?): ToolCall? {
            val c = e as? JsonObject ?: return null
            val tool = (c["tool"] as? JsonPrimitive)?.contentOrNull ?: return null
            val spec = registry.spec(tool) ?: return null
            val args =
                (c["args"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: return null } ?: emptyMap()
            val out = ToolCall(tool, args)
            return out.takeIf { JarvisTools.invalid(spec, out) == null }
        }
        return when ((o["type"] as? JsonPrimitive)?.contentOrNull) {
            "respond" -> str("text")?.let { Decision.Respond(it) }
            "act" -> call(o["call"])?.let { Decision.Act(it) }
            "propose" -> {
                val summary = str("summary") ?: return null
                val calls = (o["calls"] as? JsonArray)?.takeIf { it.size in 1..MAX_CALLS }?.map { call(it) ?: return null } ?: return null
                Decision.Propose(summary, calls)
            }
            "clarify" -> {
                val q = str("question") ?: return null
                val options = (o["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() && s.length <= 80 } }.orEmpty()
                if (options.size > MAX_OPTIONS) return null
                Decision.Clarify(q, options)
            }
            "noop" -> str("reason")?.let { Decision.NoOp(it) }
            "refuse" -> str("reason")?.let { Decision.Refuse(it) }
            "uncertain" -> {
                val what = str("what") ?: return null
                val c = (o["confidence"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..1.0 } ?: return null
                Decision.Uncertain(what, c)
            }
            else -> null
        }
    }

    /** The same shapes back to JSON: what the fake provider says, and what a real one is asked for. */
    fun toJson(d: Decision): JsonObject {
        fun call(c: ToolCall) = JsonObject(mapOf("tool" to JsonPrimitive(c.tool), "args" to JsonObject(c.args.mapValues { JsonPrimitive(it.value) })))
        return JsonObject(
            when (d) {
                is Decision.Respond -> mapOf("type" to JsonPrimitive("respond"), "text" to JsonPrimitive(d.text))
                is Decision.Act -> mapOf("type" to JsonPrimitive("act"), "call" to call(d.call))
                is Decision.Propose -> mapOf("type" to JsonPrimitive("propose"), "summary" to JsonPrimitive(d.summary), "calls" to JsonArray(d.calls.map { call(it) }))
                is Decision.Clarify -> mapOf("type" to JsonPrimitive("clarify"), "question" to JsonPrimitive(d.question), "options" to JsonArray(d.options.map { JsonPrimitive(it) }))
                is Decision.NoOp -> mapOf("type" to JsonPrimitive("noop"), "reason" to JsonPrimitive(d.reason))
                is Decision.Refuse -> mapOf("type" to JsonPrimitive("refuse"), "reason" to JsonPrimitive(d.reason))
                is Decision.Uncertain -> mapOf("type" to JsonPrimitive("uncertain"), "what" to JsonPrimitive(d.what), "confidence" to JsonPrimitive(d.confidence))
            },
        )
    }
}
