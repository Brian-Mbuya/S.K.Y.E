package com.jarvis.app.reasoning

import com.jarvis.app.brain.Belief
import com.jarvis.app.capture.Commands
import kotlinx.serialization.json.JsonObject

/*
 * The LLM seam (pre-LLM hardening §8, 2026-09-25): the shape a model plugs into, built
 * before there is a model. The two pipelines are
 *
 *   SENSORS → LOCAL STORAGE → JARVIS CONTEXT → PREDICTION → RELEVANCE → ATTENTION POLICY
 *     → INTERVENTION → SURFACE → USER OUTCOME → LEARNING           (deterministic, always on)
 *
 *   LLM → REASONING → TOOL SELECTION → PROPOSAL/ACTION → DETERMINISTIC EXECUTOR
 *                                                              (optional, replaceable)
 *
 * The second only ever reaches the world through the executor. It reads the context only
 * through the boundary, and it never decides a permission. With no [ReasoningProvider]
 * the first pipeline is the whole of Jarvis.
 */

/** The context a provider reads: the boundary's view ([Boundary.view]), never the database. Null means refused. */
fun interface ContextProvider {
    suspend fun context(grant: Set<Exposure>): JsonObject?
}

/** What Jarvis believes, by kind and strength, read-only: the memory a provider may consult. */
fun interface MemoryProvider {
    suspend fun beliefs(): List<Belief>
}

/** What a provider is asked: his words, the context it may read, the tools there are, and whether the turn is tainted. */
data class ReasoningRequest(
    val utterance: String,
    val context: JsonObject,
    val tools: List<ToolSpec>,
    /** The turn read someone else's words: whatever it answers is capped at READ. */
    val untrusted: Boolean,
)

/**
 * A reasoning layer: optional, replaceable, and never trusted with authority. It
 * answers in the closed contract ([Decisions]). The executor decides what that answer
 * may do.
 */
interface ReasoningProvider {
    val name: String

    suspend fun decide(request: ReasoningRequest): JsonObject
}

/** What one turn came to: how it was read, what was decided, and what the executor did with each call. */
data class TurnResult(
    /** "rules" when the closed command list placed it; the provider's name when one read it. */
    val via: String,
    val decision: Decision?,
    val results: List<ToolResult> = emptyList(),
) {
    val result: ToolResult?
        get() = results.firstOrNull()
}

/**
 * One turn of his words through the seam. It runs the rules first, then the provider
 * if there is one, then the executor. With no provider the words the rules cannot place
 * come back as [ToolResult.Status.NOT_A_TOOL], and the capture parser takes them (a
 * reminder, a deadline, a task), exactly as before there was a seam.
 */
class Reasoning(
    private val context: ContextProvider,
    private val registry: ToolRegistry,
    private val executor: ActionExecutor,
    private val provider: ReasoningProvider? = null,
    /**
     * How an always-asked call is put to him: the call made exact (the chat his "Kevin" means) and the
     * question ("Send “on my way” to Kevin on WhatsApp?"), or null and why it cannot be asked.
     */
    private val asking: suspend (ToolCall) -> Pair<ToolCall?, String> = { it to "" },
) {
    val enabled: Boolean
        get() = provider != null

    suspend fun turn(utterance: String, untrusted: Boolean = false, grant: Set<Exposure> = setOf(Exposure.SAFE)): TurnResult {
        // 1) The closed command list: no model, same words, same act.
        JarvisTools.of(Commands.parse(utterance))?.let { call ->
            // A message he dictates is read back and sent on his yes: a misheard word is a sent word.
            if (call.tool in JarvisTools.ALWAYS_ASK) return TurnResult("rules", Decision.Propose("", listOf(call)), listOf(ask(call, Origin(Actor.USER, untrusted))))
            return TurnResult("rules", Decision.Act(call), listOf(executor.execute(call, Origin(Actor.USER, untrusted))))
        }
        // 2) No provider: Jarvis is whole without one.
        val p = provider ?: return TurnResult("rules", null, listOf(ToolResult(ToolResult.Status.NOT_A_TOOL, "For the capture parser.")))
        // 3) A provider reads what the boundary lets it, and answers in the contract.
        val ctx = context.context(grant) ?: return TurnResult(p.name, Decision.Refuse("The context was refused at the boundary."))
        val raw = runCatching { p.decide(ReasoningRequest(utterance, ctx, registry.tools(), untrusted)) }.getOrNull()
        val decision = raw?.let { Decisions.fromJson(it, registry) } ?: Decision.Refuse("No answer Jarvis could read.")
        val origin = Origin(Actor.MODEL, untrusted)
        val results =
            when (decision) {
                is Decision.Act -> listOf(executor.execute(decision.call, origin))
                // A proposal is his to accept: each call waits for his yes, whatever its tier.
                is Decision.Propose -> decision.calls.map { executor.propose(it, origin) }
                else -> emptyList()
            }
        return TurnResult(p.name, decision, results)
    }

    private suspend fun ask(call: ToolCall, origin: Origin): ToolResult {
        val (ready, question) = asking(call)
        ready ?: return ToolResult(ToolResult.Status.NO_OP, question)
        val r = executor.propose(ready, origin)
        return if (r.status == ToolResult.Status.NEEDS_CONFIRMATION && question.isNotBlank()) r.copy(message = question) else r
    }
}
