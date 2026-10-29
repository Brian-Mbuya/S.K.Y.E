package com.jarvis.app.brain

import kotlin.coroutines.cancellation.CancellationException

/**
 * What a read of his data came back as (2026-10-29, ChatGPT review: `runCatching { … }.getOrDefault(emptyList())` made
 * "the table is empty" and "the table could not be read" the same, so a failed read said "no classes today").
 * [Found] is the truth, even when empty; [Stale] is old but still the best there is; [Unavailable] is no answer at all.
 */
sealed interface DataRead<out T> {
    data class Found<T>(val value: T) : DataRead<T>

    data class Stale<T>(val value: T, val ageMs: Long) : DataRead<T>

    data class Unavailable(val error: Throwable) : DataRead<Nothing>

    companion object {
        /** [block]'s result as [Found], or [Unavailable] when it throws; cancellation still cancels. */
        inline fun <T> of(block: () -> T): DataRead<T> =
            try {
                Found(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Unavailable(e)
            }
    }
}

/** A [DataRead.Found] older than [limitMs] becomes [DataRead.Stale]; an unknown age leaves it as it is. */
fun <T> DataRead<T>.staleAfter(ageMs: Long?, limitMs: Long): DataRead<T> = if (this is DataRead.Found && ageMs != null && ageMs > limitMs) DataRead.Stale(value, ageMs) else this

/** The rows to plan with: found or stale ones, none when unavailable (say so with [DataRead.Unavailable], never as "none"). */
fun <T> DataRead<List<T>>.rows(): List<T> =
    when (this) {
        is DataRead.Found -> value
        is DataRead.Stale -> value
        is DataRead.Unavailable -> emptyList()
    }
