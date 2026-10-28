package com.jarvis.app.ui

import com.jarvis.app.brain.EventType
import com.jarvis.app.di.AppContainer
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * `resolveRange(from, to)` as a Flow (Brian's spec §5, step 3): resolved again on every worker tick and every change he
 * makes ([AppContainer.ticks]), off the main thread. TODAY and WEEK collect it, so the two always agree.
 */
class CommitmentRepository(private val container: AppContainer) {
    fun resolveRange(from: LocalDate, to: LocalDate): Flow<List<ResolvedCommitment>> =
        container.ticks.map { once(from, to) }.flowOn(Dispatchers.Default)

    suspend fun once(from: LocalDate, to: LocalDate, now: ZonedDateTime = ZonedDateTime.now()): List<ResolvedCommitment> {
        val ctx = container.context.build(now)
        val since = from.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val log = runCatching { container.database.eventDao().ofType(EventType.CLASS_STATE, since) }.getOrDefault(emptyList())
        return Resolve.range(ctx, from, to, log)
    }
}
