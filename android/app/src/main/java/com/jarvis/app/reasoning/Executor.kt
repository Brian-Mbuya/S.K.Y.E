package com.jarvis.app.reasoning

/** Who asked for something to be done. */
enum class Actor {
    /** He did: a tap, a typed command, a yes to a proposal. */
    USER,

    /** A reasoning provider did. It never acts with more authority than the policy below gives it. */
    MODEL,

    /** One of Jarvis's own deterministic rules did. */
    RULE,
}

/**
 * Who is asking, and whether this turn read outside words. This is the Rule of Two
 * (CLAUDE.md): a turn that took in untrusted content, such as a message, a notification
 * or anything a stranger wrote, is capped at READ whoever asks.
 */
data class Origin(val actor: Actor, val untrusted: Boolean = false) {
    companion object {
        val USER = Origin(Actor.USER)
        val MODEL = Origin(Actor.MODEL)
    }
}

/** What the phone does for a tool. This is the only place a tool touches the world. */
fun interface ToolEffects {
    suspend fun perform(call: ToolCall): ToolResult
}

/** Where every run is written: the tool, its tier, who asked, and what came of it. Never the words of a text argument. */
fun interface Audit {
    suspend fun record(spec: ToolSpec?, call: ToolCall, origin: Origin, result: ToolResult)
}

/** The one door every action goes through, whoever asks for it (pre-LLM hardening §8–§9). */
interface ActionExecutor {
    suspend fun execute(call: ToolCall, origin: Origin): ToolResult

    /** Park [call] for his yes, whatever its tier. It is checked like [execute] and never run. */
    suspend fun propose(call: ToolCall, origin: Origin): ToolResult

    /** He said yes to a proposal ([ToolResult.Status.NEEDS_CONFIRMATION]'s token): run it as his act. */
    suspend fun confirm(token: String): ToolResult
}

/**
 * The executor, deterministic:
 *  1. a tool not in the registry is refused, and so are arguments its spec refuses;
 *  2. the policy is decided here, in code:
 *     - RESTRICTED never runs;
 *     - a tainted turn gets READ only;
 *     - a model's call to anything that needs confirming waits for his yes, with a
 *       token only his tap can spend;
 *  3. the same act again within its window is not done twice;
 *  4. what the phone did is taken as it is: a failure is FAILED, never DONE;
 *  5. every attempt, refused or not, is audited.
 *
 * Nothing a provider writes reaches step 2 as anything but data.
 */
class DeterministicExecutor(
    private val registry: ToolRegistry,
    private val effects: ToolEffects,
    private val audit: Audit = Audit { _, _, _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
    private val tokens: () -> String = { java.util.UUID.randomUUID().toString() },
) : ActionExecutor {
    /** How long a proposal waits for his yes. */
    val pendingMs = 15 * 60_000L

    private val recent = LinkedHashMap<String, Pair<Long, ToolResult>>()
    private val pending = LinkedHashMap<String, Pair<Long, ToolCall>>()

    override suspend fun execute(call: ToolCall, origin: Origin): ToolResult {
        val spec = registry.spec(call.tool) ?: return logged(null, call, origin, ToolResult(ToolResult.Status.REFUSED, "Jarvis has no “${call.tool}”."))
        JarvisTools.invalid(spec, call)?.let { return logged(spec, call, origin, ToolResult(ToolResult.Status.REFUSED, "Not done: $it.")) }
        policy(spec, call, origin)?.let { return logged(spec, call, origin, it) }
        val now = clock()
        val key = key(spec, call)
        val repeat =
            synchronized(this) {
                recent.entries.removeIf { now - it.value.first > MAX_DEDUPE_MS }
                recent[key]?.takeIf { spec.dedupeMs > 0 && now - it.first <= spec.dedupeMs }
            }
        if (repeat != null) return logged(spec, call, origin, repeat.second.copy(status = ToolResult.Status.DUPLICATE, message = "Already done a moment ago."))
        val result = runCatching { effects.perform(call) }.getOrElse { ToolResult(ToolResult.Status.FAILED, "Could not do that (${it.javaClass.simpleName}).") }
        if (result.done && spec.dedupeMs > 0) synchronized(this) { recent[key] = now to result }
        return logged(spec, call, origin, result)
    }

    override suspend fun propose(call: ToolCall, origin: Origin): ToolResult {
        val spec = registry.spec(call.tool) ?: return logged(null, call, origin, ToolResult(ToolResult.Status.REFUSED, "Jarvis has no “${call.tool}”."))
        JarvisTools.invalid(spec, call)?.let { return logged(spec, call, origin, ToolResult(ToolResult.Status.REFUSED, "Not done: $it.")) }
        refusal(spec, origin)?.let { return logged(spec, call, origin, it) }
        return logged(spec, call, origin, park(spec, call))
    }

    override suspend fun confirm(token: String): ToolResult {
        val now = clock()
        val call =
            synchronized(this) {
                pending.entries.removeIf { now - it.value.first > pendingMs }
                pending.remove(token)?.second
            } ?: return ToolResult(ToolResult.Status.REFUSED, "That has expired or was never asked. Ask again.")
        // His yes makes it his act, and his act is still not above the policy.
        return execute(call, Origin.USER)
    }

    /** Why [spec] may not run for [origin] now, as the result to give, or null when it may. */
    private fun policy(spec: ToolSpec, call: ToolCall, origin: Origin): ToolResult? =
        refusal(spec, origin)
            ?: if (origin.actor == Actor.MODEL && spec.tier != Tier.READ && (spec.confirm || spec.tier == Tier.SENSITIVE)) park(spec, call) else null

    /** What is never allowed: a restricted tool, or anything but reading on a tainted turn. */
    private fun refusal(spec: ToolSpec, origin: Origin): ToolResult? =
        when {
            spec.tier == Tier.RESTRICTED -> ToolResult(ToolResult.Status.REFUSED, "Not allowed: ${spec.name} is restricted.")
            origin.untrusted && spec.tier != Tier.READ -> ToolResult(ToolResult.Status.REFUSED, "This turn read someone else's words, so it may only read (Rule of Two).")
            else -> null
        }

    /** Hold [call] for his yes: the token goes to his screen, never back to the model. */
    private fun park(spec: ToolSpec, call: ToolCall): ToolResult {
        val token = tokens()
        synchronized(this) { pending[token] = clock() to call }
        return ToolResult(ToolResult.Status.NEEDS_CONFIRMATION, "Waiting for your yes: ${spec.description}", token = token)
    }

    private fun key(spec: ToolSpec, call: ToolCall): String =
        spec.name + ":" + (call.id ?: spec.idempotentOn.joinToString("|") { call.args[it].orEmpty().trim().lowercase() })

    private suspend fun logged(spec: ToolSpec?, call: ToolCall, origin: Origin, result: ToolResult): ToolResult {
        runCatching { audit.record(spec, call, origin, result) }
        return result
    }

    companion object {
        /** The longest any tool's repeat window is kept. */
        const val MAX_DEDUPE_MS = 10 * 60_000L
    }
}
