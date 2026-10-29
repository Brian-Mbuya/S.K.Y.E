package com.jarvis.app.brain

import kotlin.coroutines.cancellation.CancellationException

/**
 * What a read of his data came back as (2026-10-29, ChatGPT review: `runCatching { … }.getOrDefault(emptyList())` made
 * "the table is empty" and "the table could not be read" the same, so a failed read said "no classes today").
 * [Found] is the truth, even when empty; [Stale] is old but still the best there is; [Unavailable] is no answer at all.
 */
sealed interface Read<out T> {
    data class Found<T>(val value: T) : Read<T>

    data class Stale<T>(val value: T, val ageMs: Long) : Read<T>

    data class Unavailable(val error: Throwable) : Read<Nothing>

    companion object {
        /** [block]'s result as [Found], or [Unavailable] when it throws; cancellation still cancels. */
        inline fun <T> of(block: () -> T): Read<T> =
            try {
                Found(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Unavailable(e)
            }
    }
}

/** A [Read.Found] older than [limitMs] becomes [Read.Stale]; an unknown age leaves it as it is. */
fun <T> Read<T>.staleAfter(ageMs: Long?, limitMs: Long): Read<T> = if (this is Read.Found && ageMs != null && ageMs > limitMs) Read.Stale(value, ageMs) else this

/** The rows to plan with: found or stale ones, none when unavailable (say so with [Read.Unavailable], never as "none"). */
fun <T> Read<List<T>>.rows(): List<T> =
    when (this) {
        is Read.Found -> value
        is Read.Stale -> value
        is Read.Unavailable -> emptyList()
    }
